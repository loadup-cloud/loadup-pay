# LoadUp Pay 架构

Acquire 受理交易，Payment 执行渠道付款和退款，LimitCenter 管理额度，Realtime 提供交易投影。除无数据库和 Redis 的 Cashier 外，各应用使用独立 PostgreSQL 数据边界，内部调用使用 HTTP。 [接入与应用导航](README.md) · [部署架构](deploy/ARCHITECTURE.md)

[收银台选约与恢复](loadup-pay-cashier/ARCHITECTURE.md) 说明按商户和产品选约、创单冻结合约版本及 Cashier 无库方案。Cashier 已作为无状态请求编排服务接入交易域名。

## Facade 调用日志

Pay 的 Facade 接口统一标注 `@ServiceDigest`，由 Framework Observability 的 Spring AOP 拦截器记录公开调用的方法签名、耗时、异常类型和结果码。代理外的直接调用和同实例内部调用不会生成独立摘要。正常返回代表方法没有抛异常，交易结果以业务状态为准。日志同时写入控制台和 Pod 文件，Alloy 只采集容器输出，避免重复入库。查看[查询和轮转说明](deploy/observability/README.md#排查-pay-调用)。

## 应用与事实归属

| 应用 | 权威事实与职责 |
|---|---|
| admin | 自有 UPMS 账号、权限与审计；商户/产品和 OAuth 客户端管理；通过 Realtime 查询交易 |
| oauth2-server | 机器/商户客户端注册、授权及 client_credentials 令牌签发 |
| cashier | 无持久事实；静态码与订单收银台契约编排、钱包识别和拉起 |
| merchantcenter | 商户主档、资格、关系、授权、合约、准入和额度准备 |
| productcenter | 条件、条件组、产品、方案和冻结定义 |
| acquire | 收单订单、付款金额占用、订单终态、退款主单与分配、可退余额、费用和商户通知 |
| payment | 付款、attempt、渠道退款执行、渠道绑定及证据 |
| limitcenter | 周期限额、预占、执行凭证、消耗、释放及退款恢复 |
| realtime | 订单、付款、退款主单、退款分配与退款汇总投影，为商户及管理端提供查询 |
| notificationcenter | Gotone 通用通知受理、异步渠道投递与用户收件箱 |

Admin 在自己的数据库中保存 UPMS 和审计数据，通过 BFF 调用 MerchantCenter、ProductCenter 和 OAuth2 Server。
签约前在事务外读取产品方案。商户事实、合约写入与状态锁由 merchantcenter 负责。
realtime 不裁定支付结果、不修改交易资金事实。渠道协议适配由 [Payment 内部渠道模块](loadup-pay-payment/README.md#loadup-pay-payment-channel) 提供。
网关仅发布显式列出的公开路由，内部接口和 Actuator 不公开，具体以 [网关配置](deploy/gateway/README.md) 为准。

## 交易主链路与后置观察

```mermaid
flowchart LR
    Merchant["商户或收银台"] --> Acquire["Acquire 收单"]
    Acquire --> Product["Product Center 准入"]
    Product --> Merch["Merchant Center 资格"]
    Acquire --> Payment["Payment 付款与退款"]
    Payment --> Limit["LimitCenter 执行许可与结算"]
    Payment --> Channel["支付渠道"]
    Payment --> Acquire
    Acquire --> RT["Realtime 投影"]
    Payment --> RT
```

## 统一术语与运行边界

- 应用名使用上表十个名称；Maven 目录使用 `loadup-pay-*`。`CustomerHttpService` 等现存 Java 类型、迁移文件名与错误码按源码保留，不据此推导额外服务。
- 收银台与管理端各自使用独立 Gateway 和 EnvoyProxy，分别路由到 cashier 与 admin；`/collect`、`/checkout`、`/api/cashier/**` 和公开 `/api/collect/**` 属于收银台入口，`/api/merchantmng/**`、`/api/productmng/**` 与 `/api/trades/**` 由管理端后台处理。商户直连 API 使用独立 API Gateway 把订单、付款、退款、订单关闭、会话撤销和通知查询转发到 Acquire；渠道回调由独立回调 Gateway 只转发 `/api/acquire/channel-callbacks/**` 到 Acquire，两者都不经过 Cashier。Realtime、Payment 和 NotificationCenter 不作为入口网关后端；Admin 的操作员交易查询通过集群内部 `/api/internal/v1/realtime/trades` 调用 realtime Service，不经过网关。
- Pay 数据库基线为 PostgreSQL。业务时间列使用 `timestamp(6) without time zone`，JSON 文本使用 `TEXT`；JVM、业务 Clock 与数据库会话采用一致的本地时区。商户主档和合约归 merchantcenter，目录归 productcenter。
- 一套部署服务一个租户，`loadup.database.schema` 固定连接 schema，`loadup.deployment.code` 固定部署标识；JWT 提供主体、audience 与权限，不要求也不携带 `tenant_id`。业务表无租户列，不存在运行时动态 schema 路由。
- admin/UPMS 负责操作员登录；oauth2-server 负责 SERVICE/MERCHANT_APP/MERCHANT 的 client_credentials。内部调用通过 OAuth2 客户端获取短期令牌，不挂载预签发服务 JWT 文件。

## 分层与入口

普通服务适配器用 `TransactionGuard.requireAbsent` 检查事务边界，再以 `ServiceInvoker.invokeLocal` 解包并保留调用预算。需要单独解释远端业务码的适配器仍在本地处理。写入前通过 `requireWritable` 核对当前事务和数据源。

跨服务契约按提供方归属，详细规则见 [契约架构](loadup-pay-contracts/ARCHITECTURE.md)。client 不依赖 domain 或其他 Pay 服务 client；
消费方 app/domain 使用本地模型，远端 client 仅由 infrastructure 依赖，通过 Spring 管理的 MapStruct Converter 转换。
`loadup-pay-contracts-events` 只保留按发布方分包的事件及公开事件生命周期枚举，不再承载付款请求响应或产品条款树。

cashier 也采用 `client/service/bootstrap`，但无数据库、Redis 或持久化迁移，只持有请求级数据。页面工程独立为 `loadup-pay-cashier` 模块内的 `loadup-pay-cashier-ui`，使用 React、Vite 和 TypeScript，构建产物随 bootstrap JAR 发布，不单独部署前端容器。merchantcenter、productcenter、limitcenter 和 realtime 按 `client/service/bootstrap` 拆分：client 保存 Facade、DTO、错误码及传输契约；service 在同一 JAR 内保留 domain/app/infrastructure 包边界，实现领域模型、用例编排和持久化；bootstrap 负责启动与装配。ProductCenter 和 LimitCenter 的 HTTP adapter 位于 service。MerchantCenter 在 service 的 contract 包中处理签约、准入和额度发布。payment、acquire 等复杂服务继续按 `client/domain/app/infrastructure/adapter/bootstrap` 分层发布。所有 client 不依赖 service 实现，service 是可复用的普通 JAR。

Payment 的内部渠道 JAR 按包组织 SPI、公共策略分派、支付宝、微信和银联云闪付。Acquire 通过 Payment 的 HTTP 业务接口发起支付和查询结果。
跨服务共用的支付类型归 [共享支付契约](loadup-pay-contracts/ARCHITECTURE.md#loadup-pay-contracts-payment-实现)。Payment 的 domain/app 使用 [内部执行模型](loadup-pay-payment/ARCHITECTURE.md#loadup-pay-payment-execution-实现) 和自己的执行端口，
基础设施桥接内部渠道 JAR，bootstrap 随基础设施加载渠道自动配置。分层服务配置以 `*-bootstrap/src/main/resources/application.yml` 为准，admin/notificationcenter/oauth2-server 使用本模块 `src/main/resources/application.yml`。各应用的迁移位置以其 `spring.flyway.locations` 为准。

## 金额、状态与执行边界

- Acquire 管理应收、已付、退款业务和在途占用。Payment 执行付款与原路退款，LimitCenter 管理额度。
- 订单遵守 `0 <= paid + reserved <= amount`；UNKNOWN 保留占用，超时不能作为未收款的证据。
- PAID/CLOSED 订单不重新开放。退款使用独立请求和子退款，不减少原订单累计付款金额，也不修改原成功付款事实。
- 首次渠道执行前提交本地资格/attempt，再在事务外发起外部调用，独立事务应用结果。查询/恢复沿用原金融请求身份，不因任务重试创建新付款或退款。
- 本地业务变更、任务及接收回执按业务边界同事务提交；跨服务调用不共享本地事务。
- `guarded` 只做业务错误映射，`readSnapshot` 提供只读快照，`writeLocal` 管理本地写事务。不能把错误映射 helper 当成只读事务。
- 来源版本、事件身份和接收 receipt 防止重复投递与旧快照覆盖；退款额度、商户通知、费用和 realtime 投递分别保留目标 ACK。

## 支付证据接口

Payment 提供渠道账单、交易证据归档和只读查证接口。部署可通过 `PAYMENT_EVIDENCE_CONSUMER_SERVICE_ID` 授权一个具备相应权限的服务。配置留空时接口拒绝证据请求。

详细模块行为见各模块 README；支付恢复约束见 [payment 架构](loadup-pay-payment/ARCHITECTURE.md)。

## 应用间 HTTP

应用间使用 Spring HTTP Service Clients + RestClient。以提供方 `client.http` 与对应 Controller 确认接口和权限。

### 契约与分层

各提供方的 client 持有纯 Java Facade、Command/Query/DTO、结果码及 client.http 下的标准声明接口。
标准接口只使用 Spring HTTP 注解/头类型；HttpTemplate、RestClient 实现和连接池配置属于消费方 infrastructure。
app/domain 不直接引用 client.http。MVC Controller 将请求交给既有 app Facade，身份、事务和业务判断继续由原负责层承担。

远端请求响应经消费方基础设施转换为本地模型；共享事件由独立 contracts-events 持有，不直接复用源服务的内部模型。无跨服务数据库依赖。

### 身份与业务结果

应用内部入口通常位于 `/api/internal/v1/`，Resource Server 校验 JWT 签名、issuer、audience、有效期与 token_use。
主体来自验证后的 claims，producer、请求体和普通 Header 不是可信身份；部署租户由本地配置绑定。商户委托保留原主体和受众，不能替换成更高权限 SERVICE token。
消费方在装配 Framework 具名 HTTP 客户端时绑定 SERVICE 凭证。loadup-components-service-auth 按 service/audience 缓存和续取 token，HTTP 客户端自动写入 Authorization，资源端经 JWKS 本地验签及授权。Admin 入口由 UPMS 权限控制，出站客户端绑定 admin 服务身份。Acquire → MerchantCenter 下单链路通过普通具名客户端传递原商户令牌。OAuth 服务只为已授权下单及产品准入的 Acquire 商户令牌配置内部受众，各服务继续核验自身受众和业务权限。
网络调用位于本地事务外，未知受理结果、幂等身份和 Task 工作流保持原语义。

普通 Web 管理和商户查询响应使用 HTTP 200 的 `SuccessResponse`/`FailureResponse`，分页为平面 `PageResponse`；普通内部 API 使用 `@InternalApi`，Controller 返回 `ServiceResult<T>`，分页为 `ServiceResult<PageDTO<T>>`。内部成功和业务拒绝均为 HTTP 200，系统失败 5xx，认证/授权失败 401/403；`InternalExceptionHandler` 与 `ApiErrorController` 负责映射。Java Facade 返回 DTO，业务失败抛 `CommonException`，不暴露响应信封。渠道回调、收银台等特殊协议通过 `ProtocolResponse` 保留原报文和状态。
服务 Client 返回 `ServiceResult`，消费方 infrastructure 通过 `ServiceInvoker` 和 `RemoteErrorMapper` 白名单解包。内部失败区分远端业务拒绝、远端系统失败、传输/通信失败和协议/解码失败，分别由 `RemoteBusinessException` 与 `HttpCallException` 表达；未知码、401/403、5xx、超时、无响应或 JSON 失败不得降级为普通业务拒绝。付款/退款超时或未知结果保持原占用、attempt 与恢复语义，绝不转换为普通支付失败。
远端文案、凭证和载荷不进入错误或日志。JSON 严格整数/枚举、BigDecimal、缺字段与显式零值、状态/金额/字节哈希约束见各 client 的契约校验类型与模块架构文档。

### 地址、资源与发布

Service Client 以目标应用名命名，默认地址 `http://<目标应用名>:8080`，共享已有 HttpTemplate 命名连接池与 Boot Observation。
K8s 普通 ClusterIP Service DNS 直接适用；本地 profile 只覆盖对应 localhost 端口，环境变量仍可按需覆盖特殊环境。
无需 K8s API 权限或独立注册中心。表中十三个跨应用客户端以及 Cashier 的 `wechat-oauth` 外部客户端、Acquire 的 `payment-callback` 中继客户端、Payment 渠道 profile 客户端的超时与连接池均显式配置并受静态预算校验，请求体大小限制在显式声明时使用配置值，其余仍用框架默认值。客户端不自动重试、不跟随重定向；业务可靠重投由原 Task/任务负责。网关沿用相同的请求重试边界。

共享配置默认由 HttpClientDefaults 绑定 loadup.http.client；模块显式配置优先。service-auth 注册项只声明 scopes，调用方、租户、
目标 audience 和 client-id 按应用名约定推导，个别环境可覆盖。令牌缓存由 Service Auth 管理。业务应用的入站 audience 取 `spring.application.name`，Admin 的操作员令牌使用自己的 issuer 和 audience。

### HTTP 静态预算

十三个跨应用客户端在各自 bootstrap 的 `loadup.http.clients` 中显式设置 `acquire-timeout`、`connect-timeout`、`read-timeout`（正整数加 `ms` 或 `s`，每项 1ms 至 86400000ms）以及 `max-connections`、`max-connections-per-route`（每项 1 至 2147483647，且单路不超过全池），不依赖框架默认超时。当前配置均为全池 20、单路 20，连接池等待 250ms、建立连接 750ms，读取超时如下：

| 调用方 → 提供方 | 读取超时 | 失败时 |
| --- | --- | --- |
| cashier → acquire | 10s | 静态码创单与会话代理失败映射依赖不可用，不自动重试；保留原 nonce 或 actionKey，由用户重试或查证原付款；静态码创单整链另受 12s 总预算约束 |
| cashier → merchantcenter | 5s | 静态码预览或品牌读取失败时返回不可用 |
| cashier → oauth2-server | 2s | 读取服务令牌或静态创单令牌失败映射依赖不可用，不自动重试 |
| acquire → merchantcenter | 6s | 准入网络失败保留 INIT，调用方沿原 orderId 和命令恢复 |
| acquire → payment | 8s | 超时为结果未知，保留占用；由 acquire 付款恢复任务按原 paymentId 查证，耗尽后经 acquire 恢复重试接口重投；退款由原派发任务恢复 |
| acquire → realtime | 5s | 订单快照 outbox 任务重试；FAILED 后经 Acquire 运营接口审计重投 |
| acquire → limitcenter | 4s | 退款额度恢复任务重试；FAILED 后经 Acquire 运营接口审计重投 |
| merchantcenter → productcenter | 3s | 读取冻结方案失败时中止签约 |
| merchantcenter → limitcenter | 4s | 策略激活 outbox 任务重试；FAILED 后由操作员通过 replay 重新入队 |
| payment → limitcenter | 4s | Payment 后台恢复任务在事务外取得额度许可，未取得许可不得首次提交渠道。确认与释放由结算任务恢复 |
| payment → acquire | 5s | 结果投递 outbox 任务重试，耗尽后经 pay-ops 恢复接口重投；acquire 付款恢复任务也会按原 paymentId 轮询 payment 收敛 |
| payment → realtime | 5s | 快照投递 outbox 任务重试，耗尽后经 pay-ops 恢复接口重投；仅影响投影 |

`scripts/http_budget.py` 要求 Cashier 调用 Acquire 的读取超时大于 Acquire 调用 MerchantCenter 的连接池等待、建连和读取超时之和。Acquire 直接委托 MerchantCenter 准入，连接池等待、建连与读取共享 6s 调用预算。超时只终止单次等待，客户端不自动重试；金融请求必须沿用原身份查证，恢复和重投以原 paymentId 或退款身份继续，不创建新付款或退款。

Acquire 的同步 Payment 客户端 `PaymentAcceptanceHttpClient` 每次调用均以 8s 总预算绑定 `HttpTemplate.withDeadline`，覆盖连接池等待、建连和完整响应读取；超时或传输失败映射依赖不可用且不自动重试，结果未知保留原占用并由付款恢复任务按原 paymentId 查证，已白名单的幂等冲突、输入过期和参数错误映射保持不变。框架截止作用域等待连接时仍取剩余预算与 `acquire-timeout` 的较小值，连接池饱和按配置等待时间失败并记录 `loadup.http.pool.acquire` 的 timeout/interrupted 结果。

除表中调用外，Cashier 的 `wechat-oauth` 外部客户端配置 250ms 连接池等待、750ms 连接、2s 读取、全池/单路 20；Acquire 的 `payment-callback` 中继客户端配置 250ms 连接池等待、750ms 连接、5s 读取、全池/单路 20；Payment 的可选 `application-payment-alipay.yml` 与 `application-payment-wechat.yml` profile 中，`alipay`、`wechat`、`wechat-v2` 为 3s/3s/20s、50/20，`wechat-bill-download` 与 `wechat-bill-download-backup` 为 3s/3s/30s、8/4。银联直连 profile `application-payment-unionpay.yml` 的 `unionpay` 客户端为 250ms/750ms/3s、50/20。静态校验覆盖这些显式客户端。

### 调用预算登记

恢复与投递任务用 `TaskExecution.requireLeaseBudget` 从已核验的租约中扣除 250ms 提交预留。可用时间不足时沿用各模块的 `DEPENDENCY_UNAVAILABLE`。付款捕获还取渠道策略上限，商户通知保留发送前的独立判断。

下表按调用段登记负责应用、调用方总预算、连接池等待/建连/读取、下游处理与本地预留、并发上限和恢复责任方。嵌套 `withDeadline` 取最早截止时间；客户端不自动重试、不跟随重定向。

| 调用段 | 负责应用 | 调用方总预算 | 池等待 / 建连 / 读取 | 下游处理与本地预留 | 并发上限 | 恢复责任方 |
| --- | --- | --- | --- | --- | --- | --- |
| cashier 静态码预览 | Cashier / MerchantCenter | 读取超时 5s | 250ms / 750ms / 5s | 预览与品牌读取不进入付款热路径；失败映射不可用 | 20 / 20 | 用户刷新重试，不创建任务 |
| cashier 静态码创单 | Cashier / OAuth2 Server / Acquire | 12s，覆盖静态令牌、微信换码与 Acquire 调用 | 250ms / 500ms / 10s；oauth2-server 250ms / 500ms / 2s；wechat-oauth 250ms / 750ms / 2s | Acquire 内部继续受 6s 准入预算约束；Cashier 不落库 | 20 / 20 | 用户以原 nonce 重试或查证原付款；不新建付款 |
| cashier 会话操作 | Cashier / Acquire | API 15s 上限内，读取超时 10s | 250ms / 500ms / 10s | Acquire 校验服务身份、会话、冻结条款与金额；Cashier 仅转发受控头 | 20 / 20 | 用户重新查询进度或恢复原付款；不自动重试 |
| acquire → merchantcenter（同步准入） | Acquire / MerchantCenter | 6s | 250ms / 750ms / 6s | 超时返回依赖不可用 | 20 / 20 | 沿原 orderId 与命令恢复 INIT，客户端不自动重试 |
| acquire → payment（同步受理/查询/关闭） | Acquire / Payment | 8s；后台恢复任务内同时受剩余租约总预算约束 | 250ms / 750ms / 8s | Payment 幂等处理位于总预算内；Acquire 调用后本地落库不在该预算内；超时保留占用 | 20 / 20 | Acquire 付款与关单恢复按原 paymentId 和退款任务查证，耗尽后 ops 重投 |
| payment → limitcenter（许可/确认/释放） | Payment / LimitCenter | 剩余任务租约 - 250ms；读取超时 4s 为传输上限 | 250ms / 750ms / 4s | 无许可不得首次提交；事务外调用；本地提交预留 250ms | 20 / 20 | Payment 恢复与结算任务按原任务恢复，确认/释放 outbox 重试，耗尽后 pay-ops 重投 |
| payment → channel（首提/恢复/退款/对账） | Payment / 渠道适配器 | 恢复任务剩余租约 - 250ms；首提位于 Y2 唯一提交权内；对账读取再取政策超时上限 | unionpay 为 250ms / 750ms / 3s，alipay/wechat/wechat-v2：3s / 3s / 20s；账单下载：3s / 3s / 30s | 渠道超时结果未知，不构成未收款证明；查询与关闭沿原请求 | 渠道客户端 50 / 20（账单 8 / 4）；恢复每渠道 Bulkhead 16、等待 0ms；首提不占恢复名额 | Payment 原恢复任务按原请求查询/关闭；渠道退款按原退款号查证；运营重试原任务 |
| acquire → realtime（订单和退款快照投递） | Acquire / Realtime | 每个快照独享剩余任务租约减 250ms | 250ms / 750ms / 5s | 本地提交预留 250ms；仅影响查询投影 | 20 / 20 | 按单个快照任务重试，FAILED 后经 Acquire 运营接口审计重投 |
| acquire → limitcenter（退款额度恢复） | Acquire / LimitCenter | 剩余任务租约 - 250ms | 250ms / 750ms / 4s | 本地提交预留 250ms；携带已提交累计退款证据 | 20 / 20 | Acquire 退款额度恢复任务重试；FAILED 后人工排查 |
| merchantcenter → limitcenter（策略激活） | MerchantCenter / LimitCenter | 剩余任务租约 - 250ms | 250ms / 750ms / 4s | 本地提交预留 250ms | 20 / 20 | MerchantCenter 策略激活 outbox 任务重试；FAILED 后操作员 replay |
| payment → acquire（结果投递） | Payment / Acquire | 剩余任务租约 - 250ms | 250ms / 750ms / 5s | 本地提交预留 250ms；仅交付既有资金结果 | 20 / 20 | Payment 结果投递 outbox 任务重试，耗尽后 pay-ops 重投；Acquire 付款恢复按原 paymentId 查证 |
| payment → realtime（快照投递） | Payment / Realtime | 剩余任务租约 - 250ms；任务内多次投影调用共享一个预算作用域 | 250ms / 750ms / 5s | 本地提交预留 250ms；仅影响投影 | 20 / 20 | Payment 快照投递 outbox 任务重试，耗尽后 pay-ops 重投 |
| acquire payment-callback 中继 | Acquire / Payment | 入站中继受 5s 读取超时约束，不创建业务重试 | 250ms / 750ms / 5s | 原始回调字节透传；Payment 原生 ACK 与非 2xx 状态原样返回 | 20 / 20 | 渠道重试由 Payment 回调协议负责；中继超时返回 502，不自动重试 |

本地校验执行 `python3 scripts/http_budget.py`（可用 `--root` 指定仓库根目录）；测试执行 `python3 scripts/test_http_budget.py`（依赖 PyYAML），CI 在 verify 步骤运行同一测试。字段缺失、非正整数、超出单项范围、非法单位、布尔值、单路超过全池或内层不严格小于外层时以非零状态退出，错误只提示宿主应用、客户端、字段和允许范围，不回显配置值或 YAML 解析内容。Acquire、MerchantCenter、Payment、Cashier 的 bootstrap 配置为 `loadup.http.calls` 与 `loadup.http.pool.acquire` 启用 `percentiles-histogram`，并固定 `slo` 桶（调用 10ms–16s，连接池等待 1ms–2s）；校验脚本同时核对两个开关为布尔 true、桶使用正时长、范围合法且严格递增，避免 P99 采集配置静默缺失。指标导出仍受 `METRICS_ENABLED` 控制，部署环境仍需抓取 Prometheus 并实测 P99。运行时环境变量覆盖、端到端 P99 deadline 以及真实多进程网络下的断连饱和演练仍需单独验证；任务剩余租约目前已覆盖商户通知发送、Acquire 订单快照与 Payment 付款快照的 Realtime 投影 outbox，Payment → Acquire 结果、Payment → LimitCenter 结算确认/释放 outbox 投递，MerchantCenter → LimitCenter 策略激活 outbox，Payment 渠道退款结果投递任务，以及 Acquire 付款恢复与关单恢复任务、Acquire 退款分配派发/Realtime 退款投影/额度恢复任务、Payment 付款与退款恢复进度查证、Payment 对账采集渠道源读取及 Payment 风控结果查证/确认任务（同一任务内多次调用共享一个总截止时间），以及同步准入链 acquire → merchantcenter（6s）：后台预算为剩余租约扣除 250ms 本地提交预留，剩余租约不足时不发起 HTTP 并以依赖不可用失败重投；所有会发起出站调用的后台任务类别均已覆盖，Acquire 到期唤醒任务只执行本地写事务和快照发布，不发起 HTTP。

`PaymentAcceptanceHttpClientTest` 使用本地回环 `HttpServer`、真实 `HttpTemplate` 和具名 `payment` 客户端验证本地传输边界：服务端完整读取 accept POST 后无响应断开时仅发送一次并映射依赖不可用，单连接池饱和时第二个调用按 acquire-timeout 失败且连接归还后可查询 detail，HTTP 200 已知业务拒绝只恢复本地白名单错误且不泄露远端信息。该验证仅覆盖单进程本地回环、合成数据与静态配置边界，不代表跨进程故障恢复、真实网络抖动、JWT/JWKS/TLS 集成或端到端 P99 deadline 已验证。

`PaymentChannelCallbackHttpClientTest` 使用本地回环 `HttpServer`、真实 `HttpTemplate` 和具名 `payment-callback` 客户端验证回调中继：请求携带 SERVICE 身份与原始回调字节，Payment 的 HTTP 200 原生 ACK 及非 2xx 状态（如 503 retry）原样返回；读超时和无响应断开映射为 502 且不自动重试，单连接池饱和时第二个调用按 acquire-timeout 失败并返回 502，连接归还后同一中继可恢复。该验证仅覆盖单进程本地回环、合成数据与静态配置边界，不代表跨进程故障恢复、真实网络抖动、渠道验签、JWT/JWKS/TLS 集成或端到端 P99 deadline 已验证。

`MerchantNotificationServiceTest` 与 `HttpMerchantNotificationTransportTest` 使用固定时钟、mock 传输与 mock HTTP 交换验证商户通知发送预算：预算取剩余任务租约扣除 250ms 提交预留与政策超时的较小值，剩余租约不足时不发起 HTTP 并保留已登记后继，传输层拒绝零或负预算并按预算设置截止时间。该验证不代表真实租约过期、多 Pod 接管、网络抖动或端到端 P99 deadline 已验证。

`OrderSnapshotDeliveryTest`、`PaymentRealtimeDeliveryTest` 使用固定时钟和 mock 客户端验证 Realtime 投影投递预算扣除 250ms 本地提交预留，剩余租约不足时拒绝发送并抛出依赖不可用以供任务退避重投；`AcquireRealtimeHttpClientTest` 与 `PaymentRealtimeHttpClientTest` 验证调用方预算传入 `HttpTemplate.withDeadline` 且本地事务内不触发网络调用。`HttpTemplateTest` 使用本地回环验证 Service Client 调用在预算耗尽时取消在途请求且不自动重试。该验证不代表真实租约过期、多 Pod 接管、网络抖动或端到端 P99 deadline 已验证。
`PaymentAcquireOutcomeDeliveryTest`、`PaymentLimitOutcomeDeliveryTest` 验证 Payment 结果与结算投递同样扣除 250ms 本地提交预留、剩余租约不足时不调用下游并可退避重投；`PaymentAcquireHttpClientTest` 与 `PaymentLimitHttpClientTest` 验证调用方预算传入 `HttpTemplate.withDeadline` 且本地事务内不触发网络调用。

`AllocationRecoveryServiceTest` 与 `OrderClosureRecoveryServiceTest` 使用固定时钟和 mock 调用截止作用域验证付款恢复与关单恢复共享同一剩余租约预算：多次恢复/刷新/关闭调用位于同一次预算作用域内，剩余租约不超过 250ms 预留时不发起下游调用并保留可重试游标，缺失或过期权威租约在业务锁前拒绝；`HttpOutboundCallDeadlineTest` 验证应用端口将预算转发至 `HttpTemplate.withDeadline` 并保留其预算校验。该验证不代表真实租约过期、多 Pod 接管、网络抖动或端到端 P99 deadline 已验证。

`RefundBusinessTaskConfigurationTest` 用固定时钟和模拟 HTTP 客户端覆盖退款分配派发、Realtime 退款投影和额度恢复的租约预算。每个投影快照独享一次调用预算，缺少租约或剩余时间不足时不请求下游。用例覆盖 3,000 笔分配的载荷拆分、乱序、回执丢失后的独立重试及错误回执。真实多 Pod 接管、网络抖动和端到端 P99 仍需单独验证。

`RefundExecutionOutcomeTaskHandlerTest` 使用固定时钟和 mock `HttpTemplate` 验证 Payment 渠道退款结果投递任务以剩余租约扣除 250ms 本地提交预留作为总预算：剩余租约不足或缺失时不发起下游调用，回执不匹配仍以依赖不可用失败，下游异常不被包装改写。该验证不代表真实租约过期、多 Pod 接管、网络抖动或端到端 P99 deadline 已验证。

`PaymentRecoveryServiceTest`、`RefundRecoveryServiceTest` 使用固定时钟和 mock 调用截止作用域验证付款与退款恢复的进度查证在两次本地事务之间以权威任务剩余租约扣除 250ms 提交预留为预算执行，剩余租约不足时跳过查证并保留可重试游标；`PaymentCaptureServiceTest` 验证对账采集源读取预算取剩余租约扣除提交预留与政策读取超时的较小值，剩余租约不足时不读取源；`PaymentRiskOutcomeDeliveryTest` 验证风控查证与结果确认共享一次剩余租约预算，缺失或不足租约时不调用风控网关。该验证不代表真实租约过期、多 Pod 接管、网络抖动或端到端 P99 deadline 已验证。

`OrderAdmissionHttpClientTest` 使用 mock `HttpTemplate` 验证同步准入链调用方总预算：Acquire → MerchantCenter 为 6s，截止时间异常或预算耗尽映射为依赖不可用且不继续调用下游；`PaymentAcceptanceHttpClientTest` 验证 Acquire → Payment 每次调用绑定 8s 总预算、预算耗尽映射依赖不可用且保留白名单业务码，并通过本地回环验证单连接池饱和时在配置 `acquire-timeout` 内失败并记录框架池等待超时指标；Payment 的 `HttpOutboundCallDeadlineTest` 验证应用端口将预算转发至 `HttpTemplate.withDeadline` 并保留其预算校验。框架已提供 `X-Loadup-Deadline-Ms` 跨进程传播与 `CallDeadlineFilter`，并由内嵌 Servlet 与回环测试覆盖；本仓库仍不代表多进程真实网络抖动、渠道验签或端到端 P99 deadline 已验证。

## PostgreSQL 与事务

生产由迁移账号先初始化，应用仅使用独立运行账号。所有自有表必须登记生命周期，变更查询索引时同步执行计划采集和静态规则。详见[数据库操作手册](deploy/sql/README.md#生产账号与初始化)。

Pay 的字段字典、状态契约、版本边界、审计列和冲突键命名见[表结构规范](deploy/sql/ARCHITECTURE.md)。[部署 SQL 手册](deploy/sql/README.md)列出分库只读巡检及静态校验入口。

除 Cashier 无数据库和 Redis 外，acquire、payment、merchantcenter、productcenter、limitcenter、realtime、admin、notificationcenter 和 oauth2-server 各自使用独立数据库或隔离
schema。各应用只读写自己拥有的表，跨域操作使用 HTTP 和可靠任务。Flyway 按应用显式选择 Pay、Framework 和 Modules 的迁移路径。多数应用直接引用 Framework 的 Task/Sequence 迁移并通过 Flyway placeholder 绑定默认表名前缀 `loadup_`。NotificationCenter 直接装配 Framework 的 Task 和 Sequence 迁移。 [部署 SQL](deploy/sql/README.md) · [NotificationCenter 迁移](loadup-pay-notificationcenter/ARCHITECTURE.md#持久化与事务)
共享根 `classpath:db/migration` 会递归扫描 classpath，不能用于隔离应用与依赖 JAR。只在新建的可丢弃开发库上执行初次验证，不对已有库自动执行
Flyway clean、repair 或数据搬迁。

支付应用维护自己的业务初始迁移，只提供 PostgreSQL 版本。Modules 的 File、Transfer、UPMS、Notification 等业务模块维护各自命名空间的迁移，
由应用显式选择。开发期以空库为基准，结构调整直接更新初始迁移。安装 JAR 时应先 clean：旧构建输出可能仍含已删除或已移动的迁移，即使源码目录已经干净也会被 Flyway 扫描。

单数据源装配使用 Spring JDBC 事务管理器，让业务写入、Task 和本地 JDBC 使用同一数据源；Task 会拒绝不匹配的事务管理器。
GlobalUnique 和 Task 的幂等插入使用指定业务唯一键的 `ON CONFLICT DO NOTHING`，不将其他约束错误当作重复请求。Inbox 在事务保存点插入，遇到唯一键冲突后核对接收人和请求键。
事务中必须使用绑定到相同数据源的 Spring 管理连接；真实数据库并发、回滚及事务装配仍需验收。

时间字段使用 `timestamp(6) without time zone`，JVM、业务 Clock、JDBC 和数据库会话采用同一部署本地时区；显式偏移的协议时间仍表示绝对时间。持久化对象继承 `BaseDO`，普通 Spring Data JDBC 聚合 CRUD 由 Framework 自动审计维护 `created_at`/`updated_at`；交易写入、原子条件更新和手写 SQL 继续显式维护审计时间（更新保留 `created_at`），`paid_at`、`closed_at` 等业务时间仍由业务显式赋值，不因自动审计放弃条件更新或影响行数检查。字符串列使用
`C` collation；金额、版本和序列保持整数，证据 JSON 保持 TEXT。身份和分页比较遵循当前 PostgreSQL collation、索引和查询定义，必须在目标数据库上验证业务身份及分页语义。

## 平台入口与观测

收银台与 Admin 各使用独立 Gateway；独立商户 API Gateway 发布 Acquire 的直连 API；独立回调 Gateway 只发布渠道回调子树。内部应用和 Realtime、Payment、NotificationCenter 走 Kubernetes Service DNS，入站以 NetworkPolicy 限制来源。Alloy 在集群内采集 Actuator 指标、Kubernetes 日志与 OTLP 链路。 [网关架构](deploy/gateway/ARCHITECTURE.md) · [HTTP 入站策略](deploy/ARCHITECTURE.md#http-入站网络策略) · [观测架构](deploy/observability/ARCHITECTURE.md)

## 线程模型

基础配置关闭虚拟线程。六个分层应用可显式启用 `virtual-threads` profile 测试 Spring Boot 虚拟线程和 JVM keep-alive，并与已有业务 profile 叠加。任务上下文通过 Boot Micrometer 传播与框架包装传递；后台任务从持久记录重建身份，本地事务始终绑定执行线程。

调整默认线程模型前，用同一镜像、连接池、流量与环境比较平台线程和虚拟线程。核对主体隔离、任务租约与重复投递、P95/P99、错误率、连接等待及下游积压。数据库池、HTTP 池和业务 Bulkhead 继续约束并发。

## 运行验证

- 启动与发布验证覆盖目标版本的空库、schema、时区、JWT/JWKS、网关 TLS、CNI、滚动排空和配置回退。
- 金融链路验证覆盖原商户委托、付款与关单、并发围栏、额度结算、退款、未知结果恢复、渠道签名与原生 ACK、可靠投递和查询隔离。
- 聚焦测试按模块测试 README 选择。Failsafe 在 `verify` 阶段运行 IT，可用 `-Dit.test` 指定类。实际结果随镜像和配置版本记录。 [发布验证](deploy/README.md#发布验证)

## 外部制品版本

Pay BOM 导入 Framework 和 Modules BOM，在 BOM 内通过 `loadup.framework.version` 与 `loadup.modules.version` 固定配套运行时版本。
Pay parent 只导入本仓库同版本的 Pay BOM 和内部测试所需的 Testify BOM；子模块继承依赖管理，实际 Testify 依赖保持 `test` scope。
公开 Pay BOM 不导入 Testify。各 BOM 不继承所属仓库 parent，避免模型循环；构建插件及处理器路径留在 parent。

## Database 编译期处理器

持久化入口使用 Spring Data JDBC 或业务 SQL。普通 Spring Data JDBC 聚合 CRUD 复用 Framework 自动审计；交易手写 SQL、条件更新和业务时间字段显式维护。MapStruct 处理器版本通过 Framework BOM 管理。

## 托管收银台

交易域名将收款码和收银台转交 [Cashier](loadup-pay-cashier/ARCHITECTURE.md)。MerchantCenter 管主档和授权，按商户与稳定产品锁定合约头、生成准入结果，Acquire 持有订单快照与会话，Payment 执行原订单的支付条款。Cashier 无数据库。

## 组件日志边界

Pay 的 Facade 只声明获准记录的标量，渠道门面通过 `@ServiceDigest(component = "channel")` 归类。订单创建、支付发起、受理和尝试用 orderId 或 paymentId 关联，渠道查单和关闭可记录 kind。调用成功与资金终态分别判断。密钥、付款码、渠道原始报文和凭证不进入摘要。[采集与保留](deploy/observability/ARCHITECTURE.md)

## 请求追踪

Cashier、Acquire、Payment 和同步渠道调用在一次请求内共享 traceId。Task 每次执行使用独立 traceId，通过 Span Link 和 originTraceId 关联发布方。静态创单从响应 order.orderId 取值；收银台启动和进度查询记录 orderId、paymentId 和状态。异步恢复和投递从持久化记录及已校验事件恢复标识，不解析任意报文。独立的外部回调与轮询可用订单号定位各自 Trace。
