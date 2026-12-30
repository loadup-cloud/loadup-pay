# limitcenter 架构

Payment 提交额度确认与安全释放。Acquire 在退款业务落账后提交退款额度恢复命令，LimitCenter 与本地付款确认回执绑定。

接入及配置见 [README](README.md)，跨服务协议与数据库基线见 [总体架构](../ARCHITECTURE.md)。

## 额度生命周期

```mermaid
flowchart TD
    Policy["Product Center 发布策略"] --> Reserve["多规则原子预占"]
    Reserve --> Gate{"原门禁决策"}
    Gate -->|许可| Execute["记录许可并进入 EXECUTING"]
    Gate -->|未执行且过期| Fence["关闭执行窗口"]
    Execute --> Evidence["可信付款结果"]
    Evidence -->|确认收款| Confirm["额度确认"]
    Evidence -->|安全释放条件满足| Release["释放预占"]
    Fence --> Release
    Confirm -->|可信退款事实| Restore["按原桶和策略恢复额度"]
```

## 激活协议

LimitPolicyActivateCommand 包含 policyId、policyVersion、policyHash、payeeMerchantId、refundAmountRestore、refundCountRestore
和完整 rules。规则最多64条，AMOUNT 单位为分，PAYMENT_COUNT 单位为笔；CNY、DAY/WEEK/MONTH/LIFETIME，weekStart 按 ISO
1至7。meteringEnabled 必须为 true；enforcementEnabled=false 仍持续累计，仅跳过新预占的阈值检查。退款配置值为
NO_RESTORE/ORIGINAL_BUCKETS 和 NO_RESTORE/FULL_PAYMENT_REFUNDED_ONCE，由退款恢复流程按原策略和可信退款证据执行。

发布方和本服务共用 contracts-commercial 的 LimitPolicyHash.compute(command) 计算规范化 SHA-256，再构造携带该 hash 的命令。hash
自身不进入输入；算法 v1 包含协议名、policyId、version、payee、两项退款策略、规则数量和按稳定身份排序后的全部规则字段。每字段为
UTF-8，前置四字节大端字节长度；整数使用十进制字符串、布尔使用 true/false。JSON 格式或规则输入顺序不影响结果，long 不经过
double。服务端重新计算，读库存量解释也重新验证 hash、行身份和字段约束。

- policyId 和 ruleScopeId 由可信发布方保持稳定；不得以换 ID 规避累计额度。新版本必须从1开始逐次递增。
- policy_head 行锁序列化同一策略的激活与新预占。相同版本同 hash 返回原 activatedAt；不同 hash 冲突。重放旧 ACK 不会回写旧
  runtime 阈值。
- 同一策略后续版本只能调整阈值、是否执行阈值门禁及退款恢复解释；不得改收款商户、增删/改名规则、改变指标/币种/窗口/周起点。runtime
  稳定键归属于原策略，其他策略不得接管。此保守约束避免把规则迁移伪装成累计清零；新规则/改历法需要后续显式迁移流程。
- 当前只接受规则 merchantId 等于 policy 的 payeeMerchantId。父商户共享桶和规则迁移需要单独可靠发布协议，暂不支持；遇到父级规则明确拒绝。
- 不可变 revision 保存原规则；runtime 保存最新阈值。原 pending 订单使用旧 policy 引用仍可预占，但按当前 runtime 阈值判断，既有
  used/held 不清零。降阈值允许历史 used+held 超过新阈值，此时后续新预占拒绝。

## 预占与事务

原始 initiatedAt 按业务 Clock 的本地时区转换，要求微秒精度、年份1970至9998且首次预占不能晚于当前时间。DAY/WEEK/MONTH 使用该原始时间归桶，LIFETIME
使用固定窗口。桶键不含 policyVersion。每个 AMOUNT 桶占本笔 amountMinor，每个 PAYMENT_COUNT 桶占1；一次请求命中的全部规则一起成功或一起回滚。

写操作使用主库 READ_COMMITTED 独立事务，拒绝已有本地外层事务。预占锁顺序为 operation_gate → policy_head → runtime
按稳定身份 → bucket 按稳定身份与窗口 → reservation/items；激活为 policy_head →
runtime。纯领域模型先生成全部桶变更提案，再以行版本条件写回所有桶、reservation/items 和 OPEN
gate，同一事务提交。缺行插入由唯一约束兜底；唯一键竞争或瞬时数据库冲突整事务回滚后重试，最多3次，耗尽返回
LIMIT_CONCURRENT_UPDATE，调用方以相同意图重试。

同一 operationId/paymentId 唯一；重复请求逐项核对付款、订单、商户、金额/币种、policyId/version/hash、原
initiatedAt、requestDigest 与调用服务。相同请求返回已存 reservation，不重复占额或刷新过期时间。预占有效期默认首次成功建单时间加120秒，可配置1至86400秒；该值用于
BeginExecution 门禁，并由 LimitCenter 自动回收超期预占。FENCED gate 不得被迟到 Reserve 重新打开。

compiled_rules 使用 TEXT 保存并校验完整 payload，诊断中隐藏；表、约束及组件快照以本应用迁移为准。

## 执行门禁与过期

BeginExecution 首次要求原记录为 RESERVED，服务端当前时间严格早于 reserveExpiresAt，且无 previousAttemptEvidenceId。它与
expire 争用同一 operation_gate 行锁；先读取定位并校验服务归属，取得门禁锁后重读状态，再锁 policy_head。成功时在同一事务写
immutable execution_grant（operation/payment/attempt/epoch/requestKey/keyId/permitHash）并把 reservation 转为
EXECUTING，epoch从1开始。依赖签名失败、唯一键冲突、CAS或提交失败均不会部分提交。

已进入 EXECUTING 的同 attempt + requestKey 重试用原 keyId 重算同一许可，即使预占期限已过也不刷新额度或增加 epoch。更改
requestKey/先前证据字段拒绝；不同 attempt 返回 LIMIT_OUTCOME_UNKNOWN，即使传入任意 evidenceId 也不启用换尝试。可信渠道查证和封禁旧执行的接入后续实施。

许可复用框架
commons-util.DigestUtils.hmacSha256，输出64位小写十六进制；协议v1以UTF-8字节长度加冒号分帧，绑定租户、原调用服务、reservation/operation/payment/order/payee、金额/币种、原policy/version/hash、意图摘要、原initiatedAt、attempt、epoch、requestKey和keyId。数据库只保存
SHA-256 (permit) 与 keyId；不存原许可或HMAC密钥。诊断隐藏输入permit、持久摘要和配置密钥。此为 limitcenter 内部许可，不是 JWT
或渠道扣款凭证，HMAC密钥不得下发给商户/payment/浏览器。

verifyExecution 使用原服务权限，核对当前 EXECUTING 状态、payment/attempt/epoch、金额/币种与许可摘要（恒定时间比较）。返回
valid 与 VALID/NOT_EXECUTING/PERMIT_MISMATCH；认证/资源归属/存储损坏仍为规范业务失败。它是锁内某时刻的观察，不能与跨服务
payment 数据库形成原子事务，也不证明渠道只提交了一次；payment 的本地 epoch/attempt CAS、重试和查证仍承担渠道执行约束；资源端许可检查不能替代该边界。

expire 只在 RESERVED 且当前时间达到期限时，按原不可变policy/hash/受理时间核对完整明细，锁原桶并同时归还本次 held、保留其他
used/held，再CAS变更为 EXPIRED。重复调用不重复释放；早于期限返回 RESERVED；EXECUTING/CONFIRMED
等状态返回当前状态且绝不按TTL释放。缺桶/缺明细或数量不一致拒绝并回滚，不新建空桶。EXPIRED 后不能 BeginExecution，同operation
Reserve只返回原终态；新付款须使用新的权威payment/operation。

Begin 在过期边界返回 LIMIT_RESERVATION_EXPIRED，不在抛异常的事务中偷偷释放；调用方可显式 expire 并确认
EXPIRED。不存在的operation返回 NOT_FOUND，不等于持久无扣款证明，也不替代后续 Release-before-Reserve 的 FENCED tombstone
协议。LimitCenter 每次调度最多领取 100 笔到期的 RESERVED 预留，按到期时间和 ID 分页。完整遍历使用固定截止时间，扫到不足一页时重置游标和截止时间。
副本在短事务内用 `FOR UPDATE SKIP LOCKED` 选择预留并写入一分钟租约。领取时用共享 Clock 更新 `updated_at`，租约到期仍按独立租约时间判断。更新行数必须等于锁定数，否则回滚本批领取。逐笔释放在独立事务中领取 operation gate，复核状态和到期时间。
被跳过、释放失败或副本退出时，仍为 RESERVED 的预留在租约到期后可由后续轮次重新领取。
默认每 15 秒执行，可用 `LIMITCENTER_EXPIRY_CRON` 调整。付款终态与订单占用仍由各自的结算流程处理。

## 付款终态确认与安全释放

LimitSettlementFacade 提供 及内部 POST `/api/internal/v1/limitcenter/operations/confirm`、`/api/internal/v1/limitcenter/operations/release`，分别要求指定 payment SERVICE 身份和
pay:limit:confirm/release。confirm 接 LimitConfirmCommand 返回 LimitReservationDTO；release 接 LimitReleaseCommand，现返回
LimitReleaseDTO，含 fenced、付款版本/证据及可空 reservation。释放早于预占到达时只有持久 gate/回执，不构造假 reservation。

应用先在本地事务外使用标准 OAuth2 客户端取得的 SERVICE JWT 请求 payment `/api/internal/v1/payment/operations/facts`，核对
operation/payment/order/商户/金额/币种/原 initiatedAt 及终结版本/证据。confirm 还须为 SUCCEEDED 且成功 attempt
等于原活动尝试；release 必须为 CLOSED/FAILED 并持久执行封禁。HTTP 超时、空记录或仅提供 evidenceId 不修改额度。

锁序为 operation_gate→policy_head→原桶稳定顺序→reservation/items。使用原 policy/version/hash 和原 initiatedAt
恢复全部窗口，确认将所有桶 held→used 并确认全部明细，释放只减少原 held。策略升级不改变原归桶或重置终生额度；EXPIRED
已释放不重复扣减，EXECUTING 永不依赖 TTL 回收。

不可变 limit_settlement_receipt：同 operation 固定 CONFIRM/RELEASE、源版本和证据，业务摘要不含投递 eventId，因此相同语义换投递
ID 不二次记账；改参数或成功/未收款冲突拒绝。release 同事务写 FENCED，迟到 Reserve/BeginExecution
无法再开门禁。原桶、明细、预占状态、门禁和回执原子提交。

## 成功退款恢复与权威事实

内部 `POST /api/internal/v1/limitcenter/operations/restore-refund` 只接受配置的 Acquire SERVICE 和 `pay:limit:refund:restore`。Acquire 的 `LimitRefundRestoreCommand` 携带 `RefundFinancialEvidence`，绑定退款分配 ID、原付款和额度操作、成功退款金额、已提交的付款累计已退额、退款容量版本及终态证据。

首先按原退款分配 ID 查询回执。同参数返回原结果，改参拒绝。首次处理检查命令与证据的一致性，再按原额度操作锁定门禁，复核原始 Payment 所有权、付款已经确认，以及本地确认回执的付款版本、证据和活动尝试。原预占仍为 `RESERVED` 或 `EXECUTING` 时返回 `DEPENDENCY_NOT_READY`，由投递任务重试。

按原付款受理时间和冻结规则读取原桶。累计退款高水位决定金额恢复差额。策略为 `FULL_PAYMENT_REFUNDED_ONCE` 时，累计达到原付款全额才恢复笔数。旧版本和重复投递不会再次恢复。桶变更、恢复高水位和 `limit_refund_receipt` 同事务提交，依据实际差额返回 `RESTORED` 或 `NO_ACTION`。

## 观测

`pay.limitcenter.reservation.inventory` 调度任务默认每 30 秒采样一次 `limit_reservation` 中未终态的 `RESERVED` 与 `EXECUTING`
预占，按 `state` 标签暴露 `loadup.limitcenter.reservation.active.count` 与 `loadup.limitcenter.reservation.active.oldest.age`（Prometheus 导出名分别为 `loadup_limitcenter_reservation_active_count` 与 `loadup_limitcenter_reservation_active_oldest_age_seconds`）
（发起至今秒数）。指标读取内存快照，不在抓取时访问数据库。调度周期可用 `LIMITCENTER_INVENTORY_CRON` 调整。

## 能力限制与待验收

不支持父商户共享桶、规则身份/历法迁移或跨 attempt 安全替换；显式 expire 不释放 EXECUTING。confirm 的 succeededAt 只保留来源元数据，归桶取原 initiatedAt。

数据库行为由 PostgreSQL Testcontainers 集成测试验收：`LimitPersistenceIT` 覆盖激活幂等与历史版本重放、并发预占串行化和限额拒绝、桶/明细/门禁原子回滚、许可签名及轮换后旧键重放、确认与 Release-before-Reserve 围栏；`LimitRefundPersistenceIT` 覆盖退款高水位幂等和回执重放，`LimitExpiryClaimIT` 覆盖多副本过期领取租约；`PaymentEvidenceHttpClientTest` 经本地回环验证带 SERVICE 令牌和部署代码头的权威事实调用、DTO 编解码、事务内拒绝与依赖失败映射，`PaymentControllerFactsTest` 验证真实 Controller 路由、请求体绑定与成功响应信封序列化。部署环境已通过合成不存在付款经 release 路径验证 LimitCenter 到 payment 权威事实端点的真实 SERVICE 令牌调用与依赖失败映射；成功事实结算的完整部署联调仍未验收。

## 工件边界与实现

`io.github.loadup-cloud:loadup-pay-limitcenter-service` 是普通 JAR，保留四个内部包。client 提供接口，bootstrap 装配服务和迁移资源。

### service 内的 adapter 包 实现

[`LimitCenterController`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/adapter/web/LimitCenterController.java)、[`LimitCenterSecurityConfiguration`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/adapter/security/LimitCenterSecurityConfiguration.java) 将 HTTP 请求、可信身份和成功或失败报文映射到应用契约。统一处理九个内部 POST，由资源端验证服务令牌，再按操作检查 scope 与可信主体。 业务状态与本地事务由应用服务维护。

[本层接入](README.md#service-内的-adapter-包) · [服务整体设计](ARCHITECTURE.md)

### service 内的 app 包 实现

[`LimitReservationService`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/app/service/LimitReservationService.java)、[`LimitExecutionService`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/app/service/LimitExecutionService.java) 组合领域规则和 Gateway。分步处理预占、执行门禁和结算。初次预占冻结原请求特征，门禁与过期争用同一规则下的锁，结算按可信付款事实推进。 HTTP 报文与具体 JDBC 适配分别由外层模块处理。

[本层接入](README.md#service-内的-app-包) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-limitcenter-bootstrap 实现

可执行应用将领域与应用层、Web Controller、运行时持久化和框架组件组合成一个进程。[`LimitCenterApplication`](loadup-pay-limitcenter-bootstrap/src/main/java/io/github/loadup/limitcenter/LimitCenterApplication.java) 是启动边界，数据库和服务配置从本模块 [application.yml](loadup-pay-limitcenter-bootstrap/src/main/resources/application.yml) 注入。

Flyway 从 `classpath:db/migration/pay/postgresql/limitcenter` 加载服务自己的迁移，与运行连接共用固定 schema。配置本服务服务令牌、签发 HMAC 执行许可所需的版本化密钥 及到 Payment 的证据查询身份。

[本层接入](README.md#loadup-pay-limitcenter-bootstrap) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-limitcenter-client 实现

client 持有 Facade、Command/Query/DTO、结果码与标准 `LimitCenterHttpService`，不包含 Dubbo/Protobuf 或 Wire mapper。
九个 POST JSON 操作统一位于 `/api/internal/v1/limitcenter/operations/`：activate、reserve、detail、begin、verify、expire、confirm、release、restore-refund。

Controller 调用现有 LimitPolicy/LimitReservation/LimitExecution/LimitSettlement/LimitRefund Facade；身份由 Resource Server 完整 JWT 验证，
服务身份的 service_id、sub 和权限由 ActorProvider 与业务层校验，部署标识在本地配置。Controller 使用 `@InternalApi` 返回 `ServiceResult`，成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403；Java Facade 返回 DTO 并抛 `CommonException`。消费方 infrastructure 通过 `ServiceInvoker` 和 `RemoteErrorMapper` 白名单解包，客户端不会把认证、系统、传输或解码失败当作已结算或限额拒绝。

merchantcenter 使用 activate；Payment 使用 reserve/begin/verify/confirm/release。Acquire 使用 restoreRefund，携带退款落账后生成的 `RefundFinancialEvidence`。
每次出站调用显式传递目标 audience 的 SERVICE 凭证，获取、缓存与续取由 ServiceAccessTokens 负责，不表示每次读取令牌文件。payment 证据目标按应用名约定 http://payment:8080；payment 调用本服务的目标为 http://limitcenter:8080。共享现有 HTTP 管理资源，写调用不自动重试。
release 先于 reserve 的空 reservation、执行 epoch/permit、退款身份与来源版本、ACK 的 policy/version/hash 语义不变。

limitcenter 应用的 payment 证据查证也已迁移 HTTP，出站 Dubbo 装配和 Nacos profile 已删除。
运行与发布验收见 [HTTP 架构](../ARCHITECTURE.md)。

[客户端接入](README.md#loadup-pay-limitcenter-client)

### service 内的 domain 包 实现

[`LimitReservation`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/domain/model/LimitReservation.java)、[`LimitBucket`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/domain/model/LimitBucket.java) 维护核心领域状态。预占和桶按原时间窗口与规则身份计量。原规则维度维持稳定，同一次预占命中的所有桶一起成功或回滚。 数据库访问由 Gateway 端口隔离，HTTP 和 JDBC 实现位于外层。

[本层接入](README.md#service-内的-domain-包) · [服务整体设计](ARCHITECTURE.md)

### service 内的 infrastructure 包 实现

[`LimitCenterPersistenceConfiguration`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/infrastructure/config/LimitCenterPersistenceConfiguration.java)、[`PaymentEvidenceHttpClient`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/infrastructure/client/PaymentEvidenceHttpClient.java) 属于基础设施边界。通过本地持久化维护策略、额度桶、预占、执行门禁和回执。付款证据端口通过标准内部 HTTP 实现。 本地持久化遵循固定 schema 和 Spring 事务，网络交互遵循应用层定义的接口及失败语义。

[本层接入](README.md#service-内的-infrastructure-包) · [服务整体设计](ARCHITECTURE.md)
