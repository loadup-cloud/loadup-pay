# Acquire 架构

Acquire 管理订单、收银台会话、付款金额占用、退款业务主单、可退余额和商户通知。提交付款意图后，由 Payment 生成付款及渠道退款执行证据。 [应用接入](README.md)

## 身份与同步委托

AcquireActor 只包含本地 tenantId、稳定 scopeHash 和 permissions；scopeHash 仍按原 tenant/type/sub/merchant 元组计算。JwtAcquireActorProvider 的主体类型、商户绑定及权限来源保持原样。

基础设施 DelegatedCredentialResolver 在每次准入出站前先调用既有 ActorProvider 校验，再从当前已认证 Jwt credentials 读取原 token。它不缓存、持久化或换成机器身份；入站和目标 Resource Server 保留各自验证。OrderAdmissionHttpClient 先拒绝事务内网络调用，再解析凭证；本地缺身份/凭证仍为 ACTION_FORBIDDEN，远端认证/协议失败仍为 DEPENDENCY_UNAVAILABLE。业务用例和幂等摘要不接收裸 token。

[README](README.md) 维护接入、API 和配置；本文维护订单、付款占用、会话、费用与通知规则。跨服务身份和数据库基线遵循 [总体架构](../ARCHITECTURE.md)。

## 所有权与持久化

Acquire 持有创单意图、订单、冻结合约、付款占用与结果回执，以及退款主单、退款分配、可退余额和费用调整。Payment 持有渠道执行及证据，MerchantCenter 提供准入与商业条款，Realtime 按来源维护查询投影。

持久化使用参数化 JDBC/生成 Mapper 与 MapStruct，维护版本、逻辑删除及审计字段；业务表无 tenant_id。完整结构以 infrastructure 的 PostgreSQL 迁移为准。恢复命令使用本地 `PaymentIntentSnapshot`，校验 owner、格式、索引与哈希，保留原金额/期限/规则/输入引用；不按当前公开 Command 的校验规则或新合约重建旧意图。

本地 payload_hash 校验持久副本，不能冒充 merchantcenter 的 compiled_terms_hash。远端调用位于本地写事务之外；上下文绑定 helper 不等于只读事务。运行详情使用独立 REPEATABLE_READ 只读快照，写操作重新加锁核验。

发起、冻结意图和恢复均使用 Acquire 本地的 `PaymentAcceptanceRequest`。持久化适配器通过原 `pay.acquire.payment-intent.v2` 快照读写，HTTP 适配器才构造 Payment 的 `PaymentExecuteCommand`。HTTP 路径、错误码和幂等标识保持不变。架构测试约束 Acquire app 对该远端命令的依赖。`PaymentAcceptanceHttpClient` 为每次同步 Payment 调用绑定 8s 调用方总预算（`HttpTemplate.withDeadline`），覆盖连接池等待、建连与完整响应读取；超时或传输失败映射依赖不可用且不自动重试，已白名单业务错误码保持不变，结果未知保留占用并由恢复任务按原 paymentId 查证。

## 创单与原付款意图

```mermaid
sequenceDiagram
    actor Merchant as 商户
    participant Acquire as Acquire
    participant Product as Product Center
    participant Pay as Payment
    Merchant->>Acquire: 使用原商户订单号创单
    Acquire->>Acquire: A0 保存原请求与 orderId
    Acquire->>Product: 在本地事务外请求准入
    Product-->>Acquire: 冻结条款与准入结果
    Acquire->>Acquire: A1 保存订单、快照与到期任务
    Merchant->>Acquire: 以 actionKey 发起付款
    Acquire->>Acquire: A2 保存原占用、付款 ID 和恢复任务
    Acquire->>Pay: 在本地事务外准备输入并受理
    Pay-->>Acquire: 受理响应
    Pay->>Acquire: 交付可信付款结果
    Acquire->>Acquire: A3 按证据确认或释放占用
```

## 创单 A0/A1

1. A0 以部署租户、收款商户、merchantOrderNo 固定原调用主体、入口模式及 orderId。ORDER/CHECKOUT/DIRECT_PAY 不可互换；同键改参冲突，逻辑删除不释放业务键。
2. 提交 A0 后请求 merchantcenter；网络失败保留 INIT，以原 orderId/命令恢复。同步准入调用通过 `HttpTemplate.withDeadline` 绑定 6s 调用方总预算，覆盖连接池等待、建连与响应读取，超时映射依赖不可用且不自动重试。首次准入检查当前商户、合约及额度，完成后的重放不重新准入。
3. A1 锁原意图，复核准入身份、条款、摘要和 materializeBefore。到达精确截止即拒绝首次落单；拒绝/过期结果先持久化，不能因合约恢复而重开同号意图。
4. 订单、冻结快照、INIT 整单费用、首次会话（如有）、到期任务及 COMPLETED 同事务提交；任一失败回滚。唯一键竞争/瞬态冲突整事务最多重试 3 次，不能通过另号掩盖失败。

Checkout 固定首次 sessionId 和原始 returnTargetCode，完成重放返回同一会话/期限，不续期；独立 session.create 使用新 requestKey。DirectPay 还固定首笔 actionKey、金额、choice 和输入种类，原始敏感输入不入创单库。

## 付款 A2/A3 与恢复

创单保留原始标题（最多 200 个 UTF-16 代码单元，拒绝空白、控制字符和未配对代理项），收银台展示与创单幂等摘要沿用原值。首次付款在预占前按渠道和付款方式生成标题，写入分配快照的 `subject`。同一操作重试、补录付款输入和恢复受理均读取冻结值。不同付款可从同一原始标题分别生成渠道标题。

- A1 落单前检查总额可付清，DirectPay 同时检查冻结首笔。A2 在订单锁内扣除已成功、在途和本次付款的金额与次数后复核余款。正余款所需最少笔数为 `1 + (余款 - 1) / 单笔上限`（整数除法），不能超过剩余次数。若不允许小额尾款，该笔数还必须不超过 `余款 / 单笔下限`。增加笔数只会提高所需最低总额。释放在途款时同步恢复次数和金额，可按原金额补付。
- 小额尾款以订单总额减累计实收为准。订单锁内要求在途金额和在途笔数均为零，且冻结条款允许小额尾款。若在途占用使剩余可分配金额低于单笔下限，订单和收银台摘要的 `availableToPayMinor` 返回零，原付款仍可重放或恢复。满足单笔下限的并行付款仍可留下将来付清的小额尾款。
- A2 为每笔付款冻结 `payableUntil`。CLOSE 使用当时的 `orderDueAt`，KEEP_PENDING 使用首次预占时间加原合约的 `order.waitSeconds`。支付宝单笔截止时间再取首次预占后 15 天与原截止时间的较早值。订单查询、收银台和新占用均按冻结条款检查可付窗口。新占用要求至少剩余 65 秒，按整秒传输时保留 60 秒渠道窗口。重放、恢复和后续订单延期都沿用付款快照。
- 原动作重放后，A2 在订单锁内对新分笔检查冻结的全额退款条款。按订单总额识别分笔，付清剩余金额也可能是分笔。沿用 MerchantCenter 的最长收款期判定，拒绝无界收款或退款窗口不足的组合。原占用恢复和已受理结果仍按原身份处理，每笔退款窗口仍从各自成功时间计算。

- A2 锁订单，按原调用主体与 actionKey 固定 allocationId/paymentId、金额、choice 和冻结条款，检查可付款窗口、单笔上下限/尾款例外及包含占用的次数上限。HELD 占用、订单版本、恢复游标与首轮 Task 同事务提交。
- 事务外准备 payment 加密输入并受理；acquire 只保存 opaque inputRef，原锁下最多 CAS 附加一次。敏感值/HMAC 指纹归 payment；超时、拒绝、回复错配不释放已经提交的占用，也不换 key、输入或渠道重扣。
- A3 从 payment 权威结果/事实读取确认信息，锁序为订单→allocation→fee。正终态需要版本、成功 attempt 与证据；负终态还需持久 FENCED。无记录、超时或证据不足不能当作未收款。
- HELD→CONSUMED 累计 gross 已付额；HELD→RELEASED 仅归还占用。订单、结果回执、满额费用确认及对应快照/通知登记同事务。`0 <= paid + reserved <= amount`；PAID/CLOSED 不重开，退款不减少 gross 或原成功事实。
- 原 delivery 完整摘要重放返回首次语义 ACK，不依赖远端再次在线；同资金事实的新 delivery 仍由结果回执去重。同版本冲突、倒退和来源错配拒绝。

商户/cashier/后台恢复复用同一原意图与 A3，不创建新 A2。NOT_OBSERVED、INPUT_REQUIRED 都不是未付款证明；只有 RESOLVED 携带的权威结果或未受理关闭证据才允许收敛。

恢复 HELD 占用时，若已到达 `payableUntil`，无论是否需要输入，都先关闭原单笔付款。受理过程中跨过截止时间并返回 `PAYMENT_EXPIRED` 时也走该路径。关闭与受理共用 Payment 门禁，已受理则刷新权威结果，未受理则校验单笔关闭凭证后由 A3 幂等释放该笔金额和次数。调用超时、证据不完整或结果未决时保留占用。单笔过期不关闭父订单。

InputLookup 仅查询原输入元数据，不解密、续期或重新生成场景。InputExpire 只在从未受理且已过期时保存原单笔关闭证明；不封禁父订单，不调用渠道。原合法 NONE 输入只按原固定摘要恢复，不把缺引用猜成 NONE。DirectPay 整体恢复只续办已有 A0/首笔，不因查无记录分配新 ID。

后台付款恢复与关单恢复任务使用持久化权威 RUNNING 任务的剩余租约：调用预算为剩余租约扣除 250ms 本地提交预留，并通过单个总截止作用域覆盖该次恢复的全部 Payment HTTP 调用（包括付款恢复、结果刷新、父门禁与每批最多 16 笔的关闭循环）。剩余租约不足时不发起 HTTP 并以依赖不可用失败重投；缺失或过期租约在业务锁前拒绝。

## 关闭与延期

C0 在订单锁下固定首个关闭请求、原因和 closeEpoch，将可关闭订单改为 CLOSING，阻止新付款/会话并登记后台任务。事务外先 fenceParent，再按 paymentId 分批关闭 HELD（每轮最多 16 笔），游标按 intent.rowVersion 推进，旧响应不能回退游标。

已受理付款复用 A3。未受理付款必须有 payment=null、持久封禁和 noCollectionEvidenceId，才写 NOT_ACCEPTED/0 版本事实；不能构造假 CLOSED payment。只有父门禁覆盖当前 epoch、所有子付款收敛、本地零占用且回执完整才进入 CLOSED。在途成功可先形成 PAID，部分收款关单不自动退款。

延期核对原主体、requestKey、expectedVersion、原冻结条款和原始截止；新截止严格晚于当前截止及当前时间，累计上限始终是 originalDueAt + extensionMaxSeconds。CLOSING/PAID/CLOSED 不可新延期；原回执重放不再次延长。

orderDueAt、订单版本、deadlineVersion、不可变回执与新到期任务同事务提交。延期不改变金额、费用、条款、付款执行期限或旧会话有效期。

## 收银台会话与浏览器

会话管理详情按查询时刻返回状态。达到 `expiresAt` 时，未终结会话显示为 `EXPIRED`，已完成或取消的会话保留原状态。撤销标记独立返回，查询不写库，版本号不变。

会话绑定原租户、主体、订单、requestKey 和审核过的 returnTargetCode，只允许原合约的安全回跳 code，不接受任意 URL。新会话限可续付 INIT/PENDING；CLOSE 取 sessionSeconds 与原 orderDueAt 较早值，KEEP_PENDING 使用原 sessionSeconds，向下对齐秒且必须仍有效。

会话 HMAC 绑定 sessionId/nonce/密钥引用与版本，库中只存 token_hash 等必要元数据。重放使用原版本重建并核验；旧键缺失/同版本替换返回 SESSION_UNAVAILABLE，不能偷偷续期或换 token。删键不等于撤销。

capability 限原订单摘要、本会话付款及进度/恢复，逐次校验 token 摘要、scope、状态、期限、Origin 和原归属；重复认证头拒绝。X-Checkout-Tenant 不是商户身份或任意 schema 选择权。买方 token 无商户创建、退款或会话管理权限。

撤销在订单→会话锁下永久设置 revoked_at，与幂等审计回执同事务。新认证/新预占拒绝旧链接，原已提交意图仍履约；不隐含关单或退款，不承诺阻断所有在途读。另签链接需新 key 且订单可续付。

浏览器规则：

- token 仅来自 URL fragment，读后移除 fragment，只保存在页面内存；不得写 query、cookie、localStorage 或日志。
- sessionStorage 在发起 HTTP 前写入并读回最小恢复信息（actionKey、金额、choice、paymentId），按租户/订单/会话隔离；不存 token、原输入或完整支付地址。存储损坏不能自动丢弃旧动作另扣。
- 金额使用 BigInt 整数分；缺少安全数字解析时拒绝不精确大整数。服务端复核金额、次数和状态。
- 回复丢失先 recover，已知原 paymentId 再 progress；只有 A3 收敛终态才清理动作。轮询默认 3 秒、每轮最多 30 次，后台标签暂停，人工刷新可续一轮；不以超时/返回页面判定成功失败。
- 同源脚本/样式/API、CSP、no-store、no-referrer 与 textContent；收银台 API 的 `Cache-Control: no-store` 和 `Referrer-Policy: no-referrer` 由宿主 `loadup.webmvc.response-headers` 统一提供，页面与静态响应由 Controller 控制响应头；支付链接只打开原验证的未过期 HTTPS URL，链接 referrer 为 strict-origin。跨标签/设备不承诺全局恢复。
- JSAPI 桥接只允许固定方法/参数，原生回调只触发查询，不作资金证明；微信静态码在 Cashier通过 wechat-oauth 换取 OpenID，浏览器不能指定付款身份。摘要和新付款共同校验客户端、部署能力与冻结合约。授权码失效时核对原付款，不能依据前端返回重建付款。

## 退款业务与余额

| 表 | 数据归属 |
| --- | --- |
| `acquire_refund_request` | 商户退款号、请求参数、业务状态和累计成功/失败金额 |
| `acquire_refund_allocation_plan` | 原付款分配、固定金额及对应的渠道执行 ID、来源版本和终态证据 |
| `acquire_payment_refund_capacity` | 原付款实收、累计已退与在途退款预占 |
| `acquire_order_refund_summary` | 订单级累计已退、退款预占和汇总版本 |

这四张表均有非空的创建和修改时间。申请和分配保留快照创建时刻，容量与汇总取首次写入时刻。手写 SQL 按共享 Clock 维护修改时间，重放不改创建时间。容量用 `payment_id`、汇总用 `order_id` 作主键，各自只允许一行。分配按申请和原付款核对，容量变更同时匹配付款与订单，应用结果按原版本更新。

终态申请没有未知分配。全部成功或失败时对应金额等于申请金额，部分成功时两项都大于零且合计等于申请金额。终态分配必须有执行证据和正执行版本，只有成功分配有成功时间。见[退款关联与金额巡检](../deploy/sql/checks/acquire.sql)。

1. Acquire 在应用成功付款证据的事务内按付款 ID 建立退款额度。

   主动刷新、恢复、关单及付款事件通过同一个订单锁内的收敛入口处理。关单返回已收款时，Acquire 在事务外查询 Payment 结果并核对该笔已围栏的终态。完整事件直接携带证据。首次收款、付款回执、额度、费用和投递任务一起提交或回滚。重复收敛核对原始金融证据，允许后续关单改变围栏标记，保留原始额度和使用量。已确认的同一事件投递直接重放 ACK。

   受理新申请前，按成功付款 ID、分配 ID、付款版本、金额、币种及时间核对额度和已结转的付款。按订单累计实收和成功笔数校验全集，包含过期及已退完的付款。全部通过后才按成功时间、付款 ID 选择可退部分。未确认的在途付款没有可退额度。
2. 受理时在原订单锁内检查商户、冻结退款窗口、部分退款规则和可退余额。可退余额为原付款实收减累计已退和在途预占。按原付款成功时间和付款 ID 顺序分配，业务单、分配、预占和投递任务同事务提交。
3. 创建时只派发第一笔。派发与结果推进均检查前序分配，成功或明确失败后在同一事务登记下一笔任务，未知结果阻塞后续分配。任务将固定分配交给 Payment。Acquire 收到执行结果后在原订单锁内复核归属、金额、币种、执行 ID 和版本。成功结转预占为已退，明确失败释放预占，未知结果继续占用。原订单的 `PAID` 和原始已付金额保留。
4. Acquire 在订单锁内按本次分配的前后状态增量更新申请的成功额、失败额和未知笔数。重复或旧版本结果不推进主单。成功结转时通过 PostgreSQL `UPDATE … RETURNING` 取回当前付款的余额、版本和原始证据，复核归属后发布退款主单、分配与汇总快照。成功退款按原条款计算费用基数并登记额度恢复任务，终态产生对应的商户通知。

仅全退策略在原订单锁内先重放同商户退款号的已受理申请，再对新申请及补偿检查收款终态。付款预占、结果收敛、关闭和退款共用该锁。`INIT`、`PENDING`、`CLOSING` 均不可受理，即使已到期或暂时没有付款占用。只有 `PAID` 或 `CLOSED` 且无在途付款时，累计实收才可作为全退基准。普通申请必须覆盖全部实收，关闭时允许实收低于订单金额。

补偿在原订单锁内校验商户、币种、原单终态和失败总额，按原失败付款逐笔核对金额、窗口和余额。仅允许全退的订单可沿原全额申请链补偿。原单和证据保留，补偿使用新的申请、分配与执行身份，唯一索引限制每张原单只有一张直接补偿单。

退款执行使用 `pay.acquire.refund.dispatch.v1`，额度恢复使用 `pay.acquire.refund.limit.v1`。主单、每笔分配和订单退款汇总各自登记一条 Task，类型依次为 `pay.acquire.refund.project.request.v1`、`pay.acquire.refund.project.allocation.v1` 和 `pay.acquire.refund.project.summary.v1`。创建时有 N 笔分配就登记 N + 2 条投影任务，进度更新只登记主单和当前分配，终态额外登记汇总。任一登记失败会回滚本次业务写入。

每条投影任务只携带一个完整事件，以 `deliveryId` 为业务键，复用原事件、目标回执和版本。Realtime 允许不同聚合乱序到达，按各自的来源版本推进，跨投影查询可能短暂不一致。每次领取只执行一次 HTTP 调用，总预算为剩余租约减 250ms 本地提交预留。预算不足时不发请求。超时、回执缺失或身份不符仅重试当前任务，已确认任务不随其他任务重发。超过尝试上限后按原任务核查和重试。

额度恢复命令携带已提交的累计退款证据。 [LimitCenter 恢复规则](../loadup-pay-limitcenter/ARCHITECTURE.md#成功退款恢复与权威事实)。2026-12-15 本地 OrbStack 双 Pod 演练以 `ACQUIRE_TASK_LEASE=PT3S` 和 Payment 表锁阻塞验证 `dispatch` 租约到期接管：旧领取完成被拒（旧 Pod `lease_lost=1`），新领取完成并删除任务，Payment 退款执行单与模拟器提交各一次；演练后恢复单副本与默认配置。未覆盖多节点、真实进程冻结、其余任务类型及额度实际归还。

## 事件边界

付款结果通过 `payment-outcome` 接收，订单快照通过 `pay.acquire.order-snapshot.v1` 发布。渠道退款执行结果通过 `refund-execution` 接收，其回执为原退款分配 ID。订单费用和商户退款通知在 Acquire 的退款结果事务中处理。 [内部 HTTP 契约](#loadup-pay-acquire-client-实现)

## 费用、事件与投影

整单费用只在 A3 恰好付清时由 INIT→CONFIRMED，使用原总额、冻结费率及舍入规则。部分付款不分次计费，退款不回改原费用快照。

Acquire 接到 Payment 的有效退款终态后，按订单和费用记录加锁。从本域累计退款计算并保存费用基数版本和正差额 `acquire_fee_adjustment`。确认前可保存依据，确认时补算。

订单版本变更在原事务写完整快照 Task；会话、输入引用和扫描游标不单独生成订单版本。发送原持久负载，不回查当前交易。订单快照投递调用预算取剩余任务租约扣除 250ms 本地提交预留；剩余租约不足时不发起 HTTP，任务按依赖不可用退避重投。realtime ACK 须绑定 delivery/businessEvent/producer/aggregate/sourceVersion，版本不小于原值，处置为 APPLIED/DUPLICATE/STALE。

## 商户通知

PaymentSucceeded、OrderFullyPaid、OrderClosed、RefundSucceeded、RefundFailed、RefundRequestCompleted 各自使用原冻结通知条款、固定正文与独立 eventId；不保证互相送达顺序。退款通知只登记投递，不改变资金账。内部受理 ACK 与商户送达 ACK 独立。

Acquire 在退款终态事务里登记商户通知。六类商户通知的正文统一使用 `producer=acquire`，发送前严格校验来源、聚合身份和金额。首次登记时开始计算投递窗口，自动重试沿用原事件 ID 和窗口。

投递行和首轮 Task 与来源业务同事务。短事务先登记发送许可/计数和后继任务，再事务外联网；重试沿原事件、代次、次数和期限，自动重试不为 EXHAUSTED 重新授予窗口。框架失败重试不替代业务退避，商户必须按 eventId 去重。

targets/signing-identities 是受控不可变版本且绑定商户，首次解析后冻结路由指纹。只允许审核过的固定 HTTPS 443 目标、POST、无 query/userinfo/fragment；禁止私网放行、代理、自动重定向和任意 credential-ref。请求容量至少 65536 字节，响应不超过 4096 字节，各阶段超时及签名总耗时不得突破原合约预算。

一次发送共享同一个单调时钟截止时间，覆盖 KMS 签名、连接池等待、网络请求、响应读取及 ACK 校验。签名耗尽预算时停止发包，已开始的 HTTP 交换在截止时取消。
登记许可前先锁投递行，再通过 `TaskLeaseGuard` 锁定并验证本次 Task 领取。取得锁后和解析路由指纹后均检查剩余租约。若业务窗口仍有效但剩余租约不超过 250ms，则回滚本次许可事务，由 Task 对原代次执行技术重试，业务次数不增加，也不登记后继。已提交的许可即使因预算不足未发包也不撤回，继续由原后继处理。

发送许可提交后重新计算预算，取任务租约扣除 250ms、通知策略超时和距后继任务到期的剩余时间三者最小值。后继到期时间不晚于投递窗口截止时间。HTTP 适配层再次检查，预算耗尽不发包。最后一次失败直接写 EXHAUSTED，较早代次的迟到失败不能结束新尝试。
每次签同一原 body，生成新 timestamp/nonce，KMS 显式保留原 key/version。只有预算内 2xx 且精确 `{"eventId":"原事件","result":"SUCCESS"}` 才确认；额外/重复字段、错 ID、空正文或异常编码均不能 ACK。正文、URL、凭证和原始响应不进诊断。

人工唤醒按操作主体和请求键查询回执。首次未命中时，在 READ COMMITTED 事务内锁定投递行后再查回执，优先重放等待期间已提交的结果，再检查原版本。同键修改请求参数会返回幂等冲突。

查询仅返回授权范围元数据。wake 要求受信主体、原 rowVersion、稳定 requestKey 和原因，调度变化与审计回执同事务；只处理原期限/次数内缺失或可恢复任务，不抢占 RUNNING/PENDING，不加速未来退避，不复活 ACKED/EXHAUSTED/过期投递。过期或次数耗尽且后继已到期时，wake 在审计事务中将未完成记录修正为 EXHAUSTED，不补发。最后一次许可仍在等待确认时返回 WAITING。

[商户通知补发](README.md#补发已耗尽的商户通知) 可在投递行锁内把已耗尽的商户通知重置为 INIT。补发与 wake 共用运维鉴权、版本检查和幂等回执，摘要区分操作类型。持久化原事件、正文、策略和已冻结的路由指纹，按原策略重置本轮次数和期限。新窗口从操作时间与原下次尝试时间的较晚者开始，投递更新、Task 登记和审计回执同事务提交。

通知 Task 的业务键为 `deliveryId:rowVersion`。首次窗口内每次发送许可都同时递增行版本和尝试次数，沿用原有任务键。耗尽和补发继续递增版本，旧任务不再领取新窗口的许可。对同一投递，行版本减去本轮尝试次数标识所在窗口，迟到的旧窗口结果不能确认或耗尽新窗口。

微信 H5 直付在写入新建单意图前校验 H5_SCENE，付款在创建新分配前校验场景输入。提供场景时两个入口均先校验终端 IP。缺少场景时先识别原请求，避免阻断历史幂等回放。支付宝 H5 仍允许无交互输入。

## 后台任务与人工重试

| 任务 | 绑定与作用 |
|---|---|
| `pay.acquire.payment.intent.progress` | paymentId.generation；恢复原已提交付款意图 |
| `pay.acquire.order.deadline` | orderId.deadlineVersion；CLOSE 登记关单，KEEP_PENDING 保持可续付 |
| `pay.acquire.order.close.progress` | orderId.closeIntentRowVersion；续办原父门禁及子付款游标 |

[退款任务恢复](README.md#退款任务恢复)按原生任务 ID 定位。详情在只读快照内校验，重试先锁订单再读原任务，核对路由、业务键、商户和观察值。派发核对原指令和前序子单，已终态不再派发。额度恢复校验成功证据与原收款，允许后续退款已推进累计值。投影沿用原信封和版本，由 Realtime 判定重复及过期。

handler 校验原 RUNNING 任务、代次、attempts、租约及业务归属。游标与唯一后继同事务提交，旧代/已完成幂等跳过。任务 FAILED、租约到期或 INPUT_REQUIRED 均不提供未收款证明，也不释放占用。

运营 detail 使用独立只读 RR 快照，不取交易排他锁。retry 在订单→allocation→游标锁下重验当前工作及 expectedTaskId/attempts/nextExecuteAt，仅重试原 FAILED/到期任务；缺任务不补建。稳定请求键/原因为不可变审计回执，调度与回执同事务，RETRIED 不表示金融成功或订单已关闭。

## 能力限制与待验收

未完成：首次输入准备在途与地址变更恢复、目标发布前开通验证/紧急吊销迁移、历史密钥保留清理、旧库任务补登记、恢复任务列表/告警、支付宝 JSAPI 身份接入。无跨设备会话恢复或跨原通知窗口补发。

待验收：A0/A1/A2/A3 与费用/Task/任务的 PostgreSQL 原子回滚和并发；乱序/重复资金事实；关闭/延期/旧任务围栏；凭证/会话密钥轮换；真实浏览器存储、CSP、可信代理与渠道交互；商户签名/ACK；进程中断、失败重试和端到端恢复。测试入口见 [持久化测试说明](loadup-pay-acquire-infrastructure/src/test/README.md)。

## 工件边界与实现

### loadup-pay-acquire-adapter 实现

[`OrderCreationController`](loadup-pay-acquire-adapter/src/main/java/io/github/loadup/acquire/adapter/web/OrderCreationController.java)、[`CashierPaymentController`](loadup-pay-acquire-adapter/src/main/java/io/github/loadup/acquire/adapter/web/CashierPaymentController.java) 将 HTTP 请求、可信身份和成功或失败报文映射到应用契约。分别处理商户 API 和持托管会话的买方请求。普通 Web 业务控制器直接返回 `SuccessResponse`/`PageResponse`，由宿主配置通用响应头；渠道回调和收银台页面保留协议控制。内部事件和退款执行结果使用 `@InternalApi` 返回 `ServiceResult`，由 AcquireEventController/AcquireRefundOutcomeController 转给已装配的 Facade；恢复运维接口同属内部协议。Java Facade 以 DTO 表达成功，以 `CommonException` 表达业务失败。 业务状态与本地事务由应用服务维护。

[本层接入](README.md#loadup-pay-acquire-adapter) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-acquire-app 实现

[`OrderCreationService`](loadup-pay-acquire-app/src/main/java/io/github/loadup/acquire/app/service/OrderCreationService.java)、[`PaymentInitiationService`](loadup-pay-acquire-app/src/main/java/io/github/loadup/acquire/app/service/PaymentInitiationService.java) 组合领域规则和 Gateway。先登记原创单意图，再经远端准入落单。发起付款时保留原占用和 actionKey，远端调用独立于本地写事务。 HTTP 报文与具体 JDBC 适配分别由外层模块处理。

[`RefundBusinessService`](loadup-pay-acquire-app/src/main/java/io/github/loadup/acquire/app/service/RefundBusinessService.java) 在订单锁内校验结果身份和版本。当前分配进入终态时只累计一次对应金额，未知笔数先扣除旧状态再计入新状态。其余分配的累计值沿用主单快照。成功与失败合计等于申请金额时，按两项金额判定全部成功、全部失败或部分成功。全量核对见[退款巡检](../deploy/sql/checks/acquire.sql)。

商户通知、人工唤醒记录和收银台会话撤销记录的分页入口在参数及调用身份校验后使用 `OrderCreationTransactions.readSnapshot`。同一请求内的关联记录读取、归属检查、总数统计和当页查询共享一个只读 `REPEATABLE_READ` 事务。调用方不得携带外层事务，否则返回 `ACQUIRE_INVALID_STATE`。不同分页请求各自读取新快照。

商户通知先锁投递行，再核验 Task 租约并登记许可和后继任务。租约不足时由原 Task 重试，许可提交后才允许在事务外发送。人工唤醒等待投递锁后再次查询回执，避免把同一操作的重放判定为版本冲突。

[本层接入](README.md#loadup-pay-acquire-app) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-acquire-bootstrap 实现

可执行应用将领域与应用层、Web Controller、运行时持久化和框架组件组合成一个进程。[`AcquireApplication`](loadup-pay-acquire-bootstrap/src/main/java/io/github/loadup/acquire/AcquireApplication.java) 是启动边界，数据库和服务配置从本模块 [application.yml](loadup-pay-acquire-bootstrap/src/main/resources/application.yml) 注入。

Flyway 从 `classpath:db/migration/pay/postgresql/acquire` 加载服务自己的迁移，与运行连接共用固定 schema。需对齐 merchantcenter、payment 和 realtime 目标。签发与校验托管收银台会话所需的密钥由宿主提供。

[本层接入](README.md#loadup-pay-acquire-bootstrap) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-acquire-client 实现

| POST 路径 | 调用方 | 入参与回执 |
| --- | --- | --- |
| `/api/acquire/refunds/create` | 商户，`pay:acquire:refund:create` | `AcquireRefundCommand` 提交原订单、商户退款号、金额分和原因。成功返回 `RefundRequestSnapshotDTO` |
| `/api/internal/v1/acquire/events/payment-outcome` | Payment SERVICE，`pay:acquire:payment:outcome` | `EventEnvelope<PaymentOutcomeEventDTO>`，成功返回 `PaymentOutcomeAckDTO` |
| `/api/internal/v1/acquire/events/refund-execution` | Payment SERVICE，`pay:acquire:refund:execution-outcome` | `ChannelRefundExecutionDTO`，成功回执为原退款分配 ID |

仅全退订单在收款终结前提交新退款或补偿，返回 `ACQUIRE_REFUND_REQUIRES_FINAL_ORDER`。等待订单进入 `PAID` 或 `CLOSED` 且付款占用清零后，按最终实收或原失败金额提交。已受理的同号同参数请求返回已有结果。

内部服务使用 `AcquireHttpService` 和 `RefundExecutionOutcomeHttpService`，以 Acquire 为令牌受众，Controller 使用 `@InternalApi` 返回 `ServiceResult`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403。`/api/acquire/refunds/create` 仍使用 Web `SuccessResponse`/`FailureResponse`，由独立商户 API Gateway 对外提供；渠道回调使用独立回调 Gateway，两者都不经过 Cashier。消费方 infrastructure 通过 `ServiceInvoker` 和 `RemoteErrorMapper` 白名单解包业务拒绝，认证、系统、传输或解码失败不得解释为业务结果。付款回执绑定原投递，退款回执绑定原分配和不可变执行身份。退款详情由 Realtime 提供。 [服务接入](README.md) · [Realtime HTTP 契约](../loadup-pay-realtime/ARCHITECTURE.md#loadup-pay-realtime-client-实现)

### loadup-pay-acquire-domain 实现

`AcquireOrder.collectionFinalized()` 仅在已付清或已关闭且付款占用金额和笔数均为零时成立。仅全退策略据此锁定实收基准。到期、暂时无可用付款方式或正在关单都不能证明收款已终结。

[`AcquireOrder`](loadup-pay-acquire-domain/src/main/java/io/github/loadup/acquire/domain/model/AcquireOrder.java)、[`OrderPaymentAllocation`](loadup-pay-acquire-domain/src/main/java/io/github/loadup/acquire/domain/model/OrderPaymentAllocation.java) 维护核心领域状态。订单和付款占用归收单侧管理。已付总额与在途占用之和受订单金额限制，终态由权威付款事实驱动。 数据库访问由 Gateway 端口隔离，HTTP 和 JDBC 实现位于外层。

[本层接入](README.md#loadup-pay-acquire-domain) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-acquire-infrastructure 实现

[`AcquirePersistenceConfiguration`](loadup-pay-acquire-infrastructure/src/main/java/io/github/loadup/acquire/infrastructure/config/AcquirePersistenceConfiguration.java)、[`OrderAdmissionHttpClient`](loadup-pay-acquire-infrastructure/src/main/java/io/github/loadup/acquire/infrastructure/client/OrderAdmissionHttpClient.java) 属于基础设施边界。装配订单、占用、会话及回执的本地持久化，将准入、付款和实时投影的 HTTP 交互封装在基础设施。 本地持久化遵循固定 schema 和 Spring 事务，网络交互遵循应用层定义的接口及失败语义。

[`RefundBusinessStoreImpl`](loadup-pay-acquire-infrastructure/src/main/java/io/github/loadup/acquire/infrastructure/repository/RefundBusinessStoreImpl.java) 只在创建退款时按付款时间和付款 ID 锁定订单的可退余额。结果回写按付款 ID、订单 ID 及预占金额条件更新单行。成功时用 `RETURNING` 读取本次写入后的累计已退额、版本及付款证据，失败时只释放预占。分配和申请均按原版本更新，影响行数不符则回滚。

商户通知分页由 `MerchantNotificationGatewayImpl.page` 按收款商户过滤，按事件发生时间和投递 ID 倒序排列。查询只读取 `MerchantNotificationSummary` 的 15 个字段，其中 `retry_max_attempts` 对应响应的 `maxAttempts`。摘要校验版本、次数、时间范围及签收状态。正文、摘要哈希、路由和签名配置仅在读取完整投递记录时加载和校验。

[本层接入](README.md#loadup-pay-acquire-infrastructure) · [服务整体设计](ARCHITECTURE.md)

#### 集成测试的数据边界

本模块使用测试数据库初始化及用例间重置管理数据。Testify 即时断言使用所在事务读取业务行，并将异常直接交给测试方法。行键仅用于查询，数据库重置继续负责清理。
