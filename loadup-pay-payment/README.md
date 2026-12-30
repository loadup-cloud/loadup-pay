# Payment 付款与退款执行

Payment 拥有付款、attempt、渠道退款执行、渠道绑定和路由事实。Acquire 管理订单、退款申请与可退余额，LimitCenter 管理商户额度。内部调用契约见 [client 架构](loadup-pay-payment-client/ARCHITECTURE.md)，执行与恢复约束见 [ARCHITECTURE](ARCHITECTURE.md)。

## 付款有效期

微信和支付宝在提交前按整秒截止时间检查至少剩余 60 秒。若额度申请期间窗口不足，Payment 会在本地结束未提交的付款并投递未收款证据。已获得提交权的付款只有在明确的联网前拒绝且原尝试仍匹配时才能按未提交处理。超时、查无交易和历史未决记录须继续查证。

## 能力与入口

- 内部 HTTP：安全输入、付款受理/查证/关闭、父订单围栏、attempt 启动、付款结果；主路径为 `/api/internal/v1/payment/operations/`，另有 captures/statements/verifications。见 client 架构。
- 渠道退款执行使用 `POST /api/internal/v1/payment/refund-executions/{accept,detail}`。Acquire 以已冻结的退款分配 ID 幂等提交和读取执行结果，专用权限为 `pay:payment:refund-execution`。
- 运维 HTTP：POST `/api/payment/operations/recovery/tasks/detail` 检查原任务，`tasks/retry` 在准确观察前提下审计并重试 FAILED 任务；POST `/api/payment/operations/recovery/unknown/list` 查询 UNKNOWN 付款、待查证的 CLOSING 付款和 UNKNOWN 和 PROCESSING 子退款。需要受信运维 SERVICE 及对应权限。
- `ChannelBindingController`、`RoutingProfileController` 提供绑定/路由管理；`PaymentChannelCallbackController` 接收 Acquire 经内部地址转交的通知，并按原付款绑定验签。
- 后置对账通过独立 `PaymentCaptureHttpService`、`PaymentStatementHttpService`、`PaymentVerificationHttpService` 提供封存快照、账单下载及只读查证，不直接执行差错资金处置。

## 装配与配置

启动工件为 `loadup-pay-payment-bootstrap`。数据库连接使用 `PAYMENT_JDBC_URL`、`PAYMENT_JDBC_USERNAME` 和
`PAYMENT_JDBC_PASSWORD`。资源端使用 `JWT_ISSUER_URI` 和 `JWT_JWK_SET_URI`，入站 audience 为应用名 `payment`。

- HTTP 默认 8080，`local` profile 为 8081。消费者普通读取 3 秒，账单下载使用独立超时和响应大小上限。 [本地配置](loadup-pay-payment-bootstrap/src/main/resources/application-local.yml)
- 向 acquire、realtime、limitcenter 调用分别配置可信租户、服务身份、目标 audience，并通过共享 OAuth2 客户端获取服务令牌，详见 bootstrap 的 `application.yml`。
- 安全输入使用独立的 PKCS12 AES 密钥和单独配置的指纹键。Payment 启动时验证输入密钥的加解密能力。部署方式见 [Payment 密钥库](../deploy/config/README.md#payment-安全输入密钥库)。
- Local Scheduler 默认每 30 秒扫描，Task 默认批量 100、最大 5 次、租约 5 分钟、失败重试间隔 1 分钟。业务正常轮询与 native 失败重试有不同语义。
- 恢复 Bulkhead 按进程/渠道共享，默认并发 16、等待 0；首提不纳入恢复预算。
- 异常库存采样默认关闭，通过 `PAYMENT_RECOVERY_INVENTORY_ENABLED` 和可信租户范围显式启用。
- `METRICS_ENABLED` 默认 false。 [指标采集](../deploy/observability/README.md)

完整参数及默认值以 [应用配置](loadup-pay-payment-bootstrap/src/main/resources/application.yml) 为准。Payment 业务迁移位于 payment-infrastructure，Task 和 Sequence 迁移由 Framework 提供。 [部署流程](../deploy/README.md)

## 验证边界

实际部署时须配置渠道回调端点和冻结绑定。退款的未知结果由恢复任务继续查证，待明确终态后再由 Acquire 结转业务余额。 [回调配置与权限](../deploy/config/README.md#退款与渠道回调授权)

## 应用间 HTTP

付款结果查询 `PaymentOutcomeDTO` 返回原额度操作号和收款商户号。成功时还返回渠道凭据中的 `succeededAt`。接入方须使用原成功时间核算退款窗口。

出站调用按目标应用名使用 `http://<app>:8080`，本地 profile 覆盖为 Acquire 8082、Realtime 8086、LimitCenter 8084。调用使用目标受众的 SERVICE JWT，保留业务幂等和未知结果恢复边界。capture 明细通过内部协议返回 `ServiceResult<PageDTO<PaymentLedgerLineDTO>>`，账单使用 JSON Base64 和单独的 60s / 32 MiB 读取配置。 [总体架构](../ARCHITECTURE.md#应用间-http)

渠道回调 Controller 通过 `ProtocolResponse` 保留原生正文、内容类型和 HTTP 状态。Payment 按渠道协议验签，提交结果后返回 ACK。内部付款、capture、退款执行和恢复运维 Controller 使用 `@InternalApi` 并返回 `ServiceResult`；绑定/路由等 Web 管理 Controller 返回 `SuccessResponse`，Java Facade 以 DTO 返回成功并以 `CommonException` 表达业务失败。宿主通过 `loadup.webmvc.response-headers` 为 `/api/payment/operations/recovery/**` 配置 `Cache-Control: no-store`。

Payment 将完整付款证据投递给 Acquire 落账，额度确认和释放也使用付款证据。退款执行结果投递给 Acquire，由 Acquire 计算退款金额汇总、费用和额度恢复证据。 [渠道退款执行与结果投递](ARCHITECTURE.md#渠道退款执行与结果投递)

## 子模块入口

| 工件职责 | 接入 | 设计 |
| --- | --- | --- |
| 客户端契约 | [README](loadup-pay-payment-client/README.md) | [ARCHITECTURE](loadup-pay-payment-client/ARCHITECTURE.md) |
| 启动装配 | [README](loadup-pay-payment-bootstrap/README.md) | [ARCHITECTURE](loadup-pay-payment-bootstrap/ARCHITECTURE.md) |
| Web 适配 | [README](loadup-pay-payment-adapter/README.md) | [ARCHITECTURE](loadup-pay-payment-adapter/ARCHITECTURE.md) |
| 应用编排 | [README](loadup-pay-payment-app/README.md) | [ARCHITECTURE](loadup-pay-payment-app/ARCHITECTURE.md) |
| 领域模型 | [README](loadup-pay-payment-domain/README.md) | [ARCHITECTURE](loadup-pay-payment-domain/ARCHITECTURE.md) |
| 内部执行模型 | [README](loadup-pay-payment-execution/README.md) | [ARCHITECTURE](loadup-pay-payment-execution/ARCHITECTURE.md) |
| 渠道协议适配 | [README](loadup-pay-payment-channel/README.md) | [ARCHITECTURE](loadup-pay-payment-channel/ARCHITECTURE.md) |
| 基础设施 | [README](loadup-pay-payment-infrastructure/README.md) | [ARCHITECTURE](loadup-pay-payment-infrastructure/ARCHITECTURE.md) |

### 支付宝生产关单核对

支付宝关单查到 `TRADE_CLOSED`，或支付宝付款码、JSAPI、已发布的生产 H5 链接及微信 H5、JSAPI 在原付款截止时间后关单查无交易时，Payment 保留占用并记录异常。恢复任务在原代次重试，
耗尽后进入 `COLLECTION` 失败任务列表。按付款 ID 和尝试 ID 关联 `payment_channel_receipt` 与 `payment_result_anomaly` 核对。

| 原因码 | 核对重点 |
| --- | --- |
| `ALIPAY_CLOSE_INTENT` | 已验签的待付款状态、支付宝交易号、原请求号及关单上下文，仅说明已准备关单 |
| `ALIPAY_CLOSE_TRADE_CONFLICT` | 同一关单上下文查到不同交易号，本次关单请求已阻止 |
| `ALIPAY_EXPIRED_H5_NOT_FOUND` | 原收款账户、链接截止时间、交易及对账单，确认是否曾收款 |
| `ALIPAY_EXPIRED_NOT_FOUND` | 支付宝付款码或 JSAPI 到期查无交易，核对原请求号、渠道流水及对账单 |
| `WECHAT_EXPIRED_NOT_FOUND` | 微信 H5 或 JSAPI 到期查无订单，核对原商户号、请求号及对账单 |
| `ALIPAY_CLOSED_UNCONFIRMED` | 核对关单回执、支付及退款流水，排除全额退款 |
| `ALIPAY_CLOSED_WITH_PAYMENT_DATE` | 查询包含付款时间，优先排查已收款及退款情况 |

通过只读查证和渠道账单核对后，在[失败恢复任务](#失败恢复任务)中填写核对依据并重试原任务。
重试只重新查证，不能强制释放。仍缺少明确证据时保留占用并向渠道核实，禁止直接修改终态或换号收款。

### 微信付款码接入与撤销

新付款码扣款默认关闭。先核对原绑定的 V2 密钥、服务器 IP、V3 凭证及直连或服务商撤销权限，联调通过后再将绑定版本加入
`loadup.payment.channel.wechat.codepay.reverse-bindings`。未启用的历史尝试仍能查单，无法证明结果时进入人工核对。

```yaml
loadup:
  payment:
    channel:
      wechat:
        codepay:
          server-ips:
            wx-revision-1: "203.0.113.10"
          reverse-bindings: [wx-revision-1]
```

示例地址仅用于文档。实际接入替换为本机调用地址和已发布的绑定版本 ID。付款码只用于首次提交。
首次提交满 30 秒仍未明确时，恢复任务查原单并按需撤销。已取得撤销回执则只复查原单。

按尝试 ID 核对 `payment_channel_receipt` 和 `payment_result_anomaly`。遇到 `WECHAT_REVOKED_REQUIRES_COMPENSATION`、
`WECHAT_REVERSE_FUNDS_REVIEW`、`WECHAT_CODEPAY_TRANSACTION_CONFLICT` 或 `WECHAT_SUCCESS_DURING_REVERSAL` 时，核对微信支付流水、资金退回记录和本地付款事实。
此类冲突阻止自动结转，禁止重复退款或手工释放占用。遇到 `WECHAT_REVERSE_UNRESOLVED` 时排查原账户、接口权限和回执，
核对后按[失败恢复任务](#失败恢复任务)重试。

### 微信付款动作过期或丢失

H5 链接或 JSAPI 凭证到期后，下一次付款恢复任务会查证并尝试关闭原交易。首次提交已开始但没有动作记录时，
从提交开始计时，满 60 秒后按同一流程处理。付款到期和显式关单不受这段等待时间限制。

查到已付款时按成功结转。原交易确认未收款且金额和额度释放后，订单仍允许付款时可重新发起付款。
关单超时或查无交易时保留占用，按下节排查。

### 微信关单响应丢失

从 `unknown/list` 定位长期 `CLOSING` 的付款，按原商户、渠道请求号和金额核对微信交易记录及本地关单证据。若 `COLLECTION` 恢复任务已失败，按下节流程记录核对依据并重试原任务。若仍无法取得[有效关单回执](loadup-pay-payment-channel/ARCHITECTURE.md#微信关单回执丢失)，保留金额和额度占用并向渠道核实，禁止手工改终态或重新下单。

### 微信退款查证

上线前核对原绑定版本的退款通知地址，可通过 `refund-notify-urls` 指定，也可在微信商户平台配置。确认通知能到达
`/api/acquire/channel-callbacks/<endpointRef>/refund`。如果只有查单返回 `CLOSED`，Payment 会保留退款占用，
直到验签通过的关闭通知和查单指向同一笔微信退款。通知缺失时占用可能长期保留。

遇到冲突时按退款执行 ID 核对 `payment_refund_channel_receipt` 和 `payment_refund_result_anomaly`。
成功通知与关闭查单冲突后，可通过原单再次查证成功。两种终态通知互相矛盾、关闭通知与成功查单冲突或微信退款号不一致时，
需人工核对微信退款明细，重试不会解除隔离。不要换号重退或直接释放占用。

### 失败恢复任务

UPMS 用户通过 Admin 的 `POST /api/admin/payment/recovery/tasks/failed` 查询，提交 `kind`（`COLLECTION`、`REFUND_CHILD`、`FINANCIAL_DELIVERY` 或 `PROJECTION_DELIVERY`）、`limit`（1–100）和可选的 `afterTaskId`。下一页使用响应中的 `nextTaskId`。付款和子退款返回当前代、业务仍未终结的 `FAILED` 任务。资金投递和投影投递返回允许重放的 `FAILED` 任务，即使付款或退款已经终结。

`/detail` 查看单个任务。`REFUND_CHILD` 使用 Payment 的渠道退款执行 ID 作为 `subjectId`。这两类投递使用原生任务 ID 作为 `subjectId`，`generation` 固定为 0，`businessKey` 为原投递 ID。`FINANCIAL_DELIVERY` 可重排付款落账、额度结算、风控结果及渠道退款执行结果投递。退款结果的业务键为 `executionId.version`，重排前核对原退款执行及版本，不重新发起渠道退款。`PROJECTION_DELIVERY` 可重放付款快照投递。重试保留原始任务载荷及接收端幂等键。`/retry` 提交原 `kind`、`subjectId`、`generation`，将列表中的 `nativeTaskId`、`attempts` 和 `nextExecuteAt` 分别填入 `expectedTaskId`、`expectedAttempts` 和 `expectedNextExecuteAt`，并提供稳定的 `requestKey` 和 `reason`。查看和重试分别要求 `pay:payment:recovery:read` 和 `pay:payment:recovery:retry`。Payment 重新核对原任务及业务状态后重排同一任务，重复请求返回已有回执，金融结果仍由原恢复处理器判定。经 Admin 提交重试时，Payment 将已认证的 UPMS 操作员 ID 与原任务、请求键及决定同事务保存。同一操作员可重放原请求，其他操作员复用该请求键会收到幂等冲突。

## 首次提交调度

默认新付款的第零代任务为 `pay.payment.collection.initial`，每实例两个专用执行线程。后继仍走
`pay.payment.collection.progress`。默认轮询与空闲间隔均为 1 秒。两种任务共用同一游标、执行许可和运营恢复入口。
分阶段部署时可先设置 PAYMENT_SEPARATE_INITIAL=false，待消费者全部就绪后启用。若按 task-type 分进程运行，
需同时部署 initial 和 progress 消费者。回滚应先关闭新任务生成，处理完存量 initial 任务再移除消费者。

子退款查询和 refund 库存以首次提交时间为计时起点，沿用 firstUnknownAt 游标。正常轮询不重置等待时间。升级仅提示核对，资金占用仍由终态证据决定。失败任务仅统计当前未完成代次及非终态业务，缺失订单或游标、非终态业务游标异常完成单独计入 integrity。

Admin 以 SERVICE 身份和 `pay:admin:payment:routing:read` 调用 `POST /api/internal/v1/payment/routing-profiles/detail`，传 payeeMerchantId 和 profileRef。该权限只能读取匹配商户的已发布方案。Admin 通过独立授权的内部接口管理账户和发布方案，原渠道管理服务保留原权限。门店配置见[多门店收款](../loadup-pay-merchantcenter/README.md#多门店收款)。

## 付款和退款的门店归属

`payment_order` 保存原订单准入条款中的商户、门店和收款方案。`payment_refund_order` 通过付款 ID、原订单 ID 和商户 ID 继承付款归属。渠道账户版本仍以实际付款尝试为准。
