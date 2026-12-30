# Payment 付款与退款执行

Payment 拥有付款、attempt、渠道退款执行、渠道绑定和路由事实。Acquire 管理订单、退款申请与可退余额，LimitCenter 管理商户额度。内部调用契约见 [client 架构](ARCHITECTURE.md#loadup-pay-payment-client-实现)，执行与恢复约束见 [ARCHITECTURE](ARCHITECTURE.md)。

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

从 `unknown/list` 定位长期 `CLOSING` 的付款，按原商户、渠道请求号和金额核对微信交易记录及本地关单证据。若 `COLLECTION` 恢复任务已失败，按下节流程记录核对依据并重试原任务。若仍无法取得[有效关单回执](ARCHITECTURE.md#微信关单回执丢失)，保留金额和额度占用并向渠道核实，禁止手工改终态或重新下单。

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

## 按工件接入

[adapter](#loadup-pay-payment-adapter) · [app](#loadup-pay-payment-app) · [bootstrap](#loadup-pay-payment-bootstrap) · [channel](#loadup-pay-payment-channel) · [client](#loadup-pay-payment-client) · [domain](#loadup-pay-payment-domain) · [execution](#loadup-pay-payment-execution) · [infrastructure](#loadup-pay-payment-infrastructure)

### loadup-pay-payment-adapter

[`PaymentController`](loadup-pay-payment-adapter/src/main/java/io/github/loadup/payment/adapter/web/PaymentController.java)、[`PaymentChannelCallbackController`](loadup-pay-payment-adapter/src/main/java/io/github/loadup/payment/adapter/web/PaymentChannelCallbackController.java) 是典型入口，路由包含 `/api/payment 与 /api/internal/v1/payment`。内部指令与渠道回调各走所属安全链。普通 Web 管理控制器返回 `SuccessResponse`/`PageResponse`，内部付款、capture、退款执行和恢复运维控制器使用 `@InternalApi` 并返回 `ServiceResult`；响应头由宿主 `loadup.webmvc.response-headers` 配置，控制器负责将输入交给 Facade，回调按渠道协议返回。

### loadup-pay-payment-app

查阅 [`PaymentAcceptanceService`](loadup-pay-payment-app/src/main/java/io/github/loadup/payment/app/service/PaymentAcceptanceService.java)、[`PaymentExecutionService`](loadup-pay-payment-app/src/main/java/io/github/loadup/payment/app/service/PaymentExecutionService.java) 对应的业务接口。

### loadup-pay-payment-bootstrap

以 `local` profile 运行 [`PaymentApplication`](loadup-pay-payment-bootstrap/src/main/java/io/github/loadup/payment/PaymentApplication.java)，本地端口为 `8081`。本地参数见 [application-local.yml](loadup-pay-payment-bootstrap/src/main/resources/application-local.yml)。部署时按 [application.yml](loadup-pay-payment-bootstrap/src/main/resources/application.yml) 提供 `PAYMENT_JDBC_URL`、数据库用户名和密码、部署代码与固定 schema。按业务启用渠道 profile，配置渠道身份材料与依赖方地址。服务使用自身数据库 schema 中的业务与任务表。

打包或部署时按 [服务接入说明](README.md) 选择依赖和 profile，环境发布流程见 [配置与发布](../deploy/README.md)。

#### Task 调度容量

本地 Worker 启动立即扫描。默认活跃间隔 2 秒、空闲间隔 5 秒，每种类型每轮最多连续处理 3 批，每批默认 100 条。分别通过 `PAYMENT_TASK_POLL_INTERVAL`、`PAYMENT_TASK_IDLE_POLL_INTERVAL`、`PAYMENT_TASK_MAX_BATCHES_PER_POLL` 和 `PAYMENT_TASK_BATCH_SIZE` 调整。缩短间隔会增加空轮询数据库访问，扩容时同时观察任务积压和连接池等待。

`PAYMENT_TASK_WORKER_THREADS` 控制共享池大小，默认 4。`pay.payment.collection.progress`、`pay.payment.refund.progress` 各使用 1 个专用线程。默认配置下每实例最多使用 6 个投递线程。按副本数评估数据库连接和下游并发预算，各池仍共享这些资源。

### loadup-pay-payment-channel

Payment 基础设施通过统一 SPI 调用支付宝、微信和银联云闪付 binder。Payment 持有付款和渠道退款执行状态、渠道路由与执行证据。
binder 持有厂商协议和凭证。跨服务调用通过 [Payment client](#loadup-pay-payment-client) 接入，共享支付值类型见
[Pay 支付契约](../loadup-pay-contracts/README.md#loadup-pay-contracts-payment)，内部请求、观察与动作快照见
[Payment 执行模型](#loadup-pay-payment-execution)。

#### 包与能力

| Java 包 | 职责 | 能力与限制 |
|---|---|---|
| `api` | 内部 Facade、Provider SPI 与厂商动作编解码 SPI | 不依赖 Spring、数据库或消费应用业务包 |
| `core` | Facade 实现、Provider 注册表、结果核验、动作 codec 注册表 | 重复 Provider/kind/type 明确失败 |
| `alipay` | 支付宝协议、验签、凭证及支付/退款/通知适配 | 服务商 H5 未支持；账单下载、解析与统一来源未完成 |
| `unionpay` | 银联直连 ACP 5.1 | 主扫、H5、查单、退货和回调查证，未接入对账和主动关单 |
| `wechat` | 微信协议、验签、凭证及支付/退款/通知适配 | [付款码撤销按绑定启用](#微信付款码接入与撤销)，资金退回需人工核对，账单接线待验收 |

Payment 基础设施依赖内部渠道 JAR，bootstrap 由此加载公共逻辑和三个渠道的自动配置。

```xml
<dependency>
  <groupId>io.github.loadup-cloud</groupId>
  <artifactId>loadup-pay-payment-channel</artifactId>
</dependency>
```

#### Facade 操作

`ChannelPaymentFacade` 提供预检、支付提交/查询/恢复/关闭，以及退款能力检查、提交/查询/恢复。Facade 根据执行上下文中的不可变渠道和绑定身份
路由；支付和退款查询/恢复必须沿用原请求身份及金额。

- `validate` 只做本地能力与输入检查，不调用渠道，也不授权提交。
- `submit` 表示一次原始支付请求，结果将受理观察与可选的客户唤起动作分开表达。
- `query`、`recover`、`close` 针对原渠道、账户和支付身份；`recover` 不创建新支付。
- `canRefund` 是本地能力查询。退款提交/查询/恢复保留原退款身份和金额；仅在渠道幂等与核验条件满足时才允许恢复原请求。
- 网络调用必须位于消费应用数据库事务之外。

#### 新增渠道

在渠道 JAR 内新增厂商包，实现 `ChannelProvider`，并为每种动作类型注册一个
`ChannelActionTypeCodec` Bean，通过厂商自动配置注册，并在同一份 `AutoConfiguration.imports` 登记。core 收集 Provider 和 codec，拒绝重复注册。

Provider 必须验证厂商响应，并保持原身份与金额。未注册或不支持的能力要明确失败；未知结果保持 UNKNOWN，不能换渠道、账户或请求身份来恢复。

#### 交易约束与验收边界

- 消费应用先校验合约和商户绑定，并冻结 channel、method、binding revision 与账户作用域；调用方不能直接指定密钥或绑定版本。
- 查询、关闭、退款和恢复使用原绑定，不因当前商户路由变化而重定向在途交易。
- Provider 异常或网络超时不能视为未支付，也不能触发新身份重提；只允许在原请求和渠道幂等条件下恢复。
- 并发恢复预算（如消费应用配置）按渠道、按 JVM 生效，不是集群配额或请求速率限制。

本地支付宝沙箱可按种子配置创建 H5 订单，并用渠道异步通知、原生 ACK 和签名退款查单验证链路。 [沙箱接入](../deploy/sql/sandbox/README.md)

渠道结构与协议边界见[架构文档](ARCHITECTURE.md#loadup-pay-payment-channel-实现)。

#### 银联云闪付直连

使用 [银联二维码支付产品规范](https://open.unionpay.com/upload/download/二维码支付产品接口规范2.3.pdf) 的申请二维码流程和 [银联手机网页支付规范](https://open.unionpay.com/upload/download/手机网页支付产品接口规范V2.0.pdf) 的前台消费流程。上线前按商户实际开通的产品版本核对。只支持直连人民币账户。

1. Payment 开启 `payment-unionpay` profile。默认连接测试网关，正式环境需要显式设置 `PAYMENT_UNIONPAY_BASE_URL=https://gateway.95516.com`，同时切换商户、密钥及验签证书。使用最新初始脚本初始化空库。已有库需先处理绑定能力、动作来源、付款方式约束与 Flyway 校验值。
2. 在 Payment 发布绑定，设置 `channel=UNIONPAY`、`accessMode=DIRECT`、`identity={"type":"UNIONPAY_V1","merId":"777290000000000"}`、`capabilities=["QR_CODE","H5"]`、`credentialReference=acp-demo` 和 `credentialVersion=v1`。记录返回的绑定修订 ID。仅签约一种产品时仅发布该能力。
3. 按修订 ID 提供受信配置。以下均为演示值。商户证书十进制序列号与 KMS 对应私钥须匹配。只挂载可信来源确认过的银联签名叶证书，证书轮换前安排新旧交易验签切换。前台返回地址由商户提供，须支持银联表单 POST，展示结果前查询原付款。

```yaml
loadup:
  modules:
    payment:
      channel-callback:
        endpoints:
          acp-demo:
            channel: UNIONPAY
            binding-revision-id: "100001"
  payment:
    channel:
      unionpay:
        accounts:
          "100001":
            mer-id: "777290000000000"
            reference: acp-demo
            version: v1
            signing-key-name: acp-demo
            signing-key-version: 1
            cert-id: "123456789"
            verification-certificate: /run/secrets/unionpay/acp-sign.cer
            back-url: https://callback.example.org/api/acquire/channel-callbacks/acp-demo
            front-url: https://merchant.example.org/payment/return
```

4. 在路由配置中为同一商户绑定分别发布 `UNIONPAY/DIRECT/QR_CODE`、`UNIONPAY/DIRECT/H5` 规则。产品和生效合约通过 `channel.routingProfileRef` 引用该配置，并按需启用 `channel.UNIONPAY.DIRECT.QR_CODE.enabled` 和 `channel.UNIONPAY.DIRECT.H5.enabled`。托管展示可用 `checkout.option.UNIONPAY.QR_CODE.priority`、`checkout.option.UNIONPAY.H5.visible` 控制。历史订单保留原合约快照。
5. 确保公网可 POST 到上述 back-url 及其 `/refund` 子路径。先用测试商户核验主扫、H5、拒绝伪造通知、重复回调、原单查询、部分退款及超时恢复。没有验签通过的终态时保留占用并安排核对。当前未做银联联调，禁止据此认定已具备上线条件。

### loadup-pay-payment-client

`PaymentExecuteCommand.subject` 传入 Acquire 已冻结的渠道付款标题。受理和渠道提交共用 [ChannelPaymentSubject](../loadup-pay-contracts/README.md#能力与入口) 校验，标题不合法时拒绝受理。已经受理的请求按冻结内容完整比对，重放时不重新应用新标题限制。

通过 [`PaymentAcceptanceFacade`](loadup-pay-payment-client/src/main/java/io/github/loadup/payment/client/facade/PaymentAcceptanceFacade.java)、[`PaymentHttpService`](loadup-pay-payment-client/src/main/java/io/github/loadup/payment/client/http/PaymentHttpService.java) 查阅本地 Facade 或声明式 HTTP 契约。跨服务调用方在自己的基础设施中注册 HTTP 代理，为声明的目标提供基础地址和对应认证。服务路径与权限见 [服务接入说明](README.md)。

`PaymentExecuteCommand.payableUntil` 是本笔付款的固定截止时间。首次受理必须早于该时间，重放使用原值。收到 `PAYMENT_EXPIRED` 后，调用方应按原付款身份关闭并核对结果，不能仅凭超时释放占用。

### loadup-pay-payment-domain

先从 [`PaymentOrder`](loadup-pay-payment-domain/src/main/java/io/github/loadup/payment/domain/model/PaymentOrder.java)、[`PaymentExecutionGate`](loadup-pay-payment-domain/src/main/java/io/github/loadup/payment/domain/model/PaymentExecutionGate.java) 确认业务约束，再在应用层编排操作。在基础设施层实现需要的 Gateway，使用项目已有的持久化和远端适配。

### loadup-pay-payment-execution

本工件为 Payment 应用层、领域层、基础设施与渠道适配器提供共用的执行类型。跨服务调用从 [Payment client](#loadup-pay-payment-client) 接入。

#### 能力与入口

| 能力 | 入口 | 使用边界 |
| --- | --- | --- |
| 付款准备、首提与查证 | `PreparedChannelPayment`、`ChannelPaymentRecovery`、`ChannelPaymentTarget`、`ChannelPaymentSubmission` | 从原付款与 attempt 构造参数，通过 Payment 领域的 [`PaymentChannelGateway`](loadup-pay-payment-domain/src/main/java/io/github/loadup/payment/domain/gateway/PaymentChannelGateway.java) 调用。恢复沿用原 attempt。支付宝查单使用 `ChannelPaymentTarget.forQuery` 传入原付款方式，关单同时传入冻结截止时间。 |
| 退款与渠道观察 | `PreparedChannelRefund`、`PaymentObservation`、`RefundObservation` | 保留原付款或退款关联、金额、观察来源和回执标识。 |
| 渠道身份、通知与账单 | `ChannelBindingRevision`、`ChannelNotificationInput`、`VerifiedChannelNotification`、`VerifiedChannelStatement` | 输入与已核验结果使用各自类型，实际核验由渠道适配器处理。 |
| 动作快照 | [`ChannelActionCodec`](loadup-pay-payment-execution/src/main/java/io/github/loadup/payment/execution/codec/ChannelActionCodec.java) | 通过已装配的 codec 读写带类型和校验值的内部动作快照。 |

#### 最小示例

从原 attempt 的身份、金额、支付方式、执行代数和有效期构造恢复参数，交由已装配的 Payment 渠道网关查证。实际用例对照
[`PaymentExecutionService`](loadup-pay-payment-app/src/main/java/io/github/loadup/payment/app/service/PaymentExecutionService.java) 中的观察落库和冲突处理。

```java
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;

var recovery = new ChannelPaymentRecovery(
        savedIdentity, savedAmount, savedMethod, savedExecutionEpoch, savedPayableUntil);
var submission = paymentChannelGateway.recover(recovery);
```

### loadup-pay-payment-infrastructure

由启动模块组装 [`PaymentPersistenceConfiguration`](loadup-pay-payment-infrastructure/src/main/java/io/github/loadup/payment/infrastructure/config/PaymentPersistenceConfiguration.java)、[`PaymentLimitHttpClient`](loadup-pay-payment-infrastructure/src/main/java/io/github/loadup/payment/infrastructure/client/PaymentLimitHttpClient.java) 等适配器。按 [服务配置](README.md) 启用该应用的 Flyway 目录，设置固定 schema，并为外部调用配置地址和身份。

#### 持久化集成测试

`FinancialPersistenceIT`、`PaymentResultPersistenceIT`、`RecoveryPersistenceIT` 和 `RefundRecoveryHandlerPersistenceIT` 使用 `@TestifyTest` 和 PostgreSQL Testcontainers。测试用 `FixtureSession.assertNow()` 按键校验业务产生的行。定向运行时在 Pay 仓库根目录通过 Failsafe 指定 `-Dit.test`。

退款恢复测试仅覆盖 Payment 本地事务和租约接管，详见 [测试边界](loadup-pay-payment-infrastructure/src/test/README.md)。
