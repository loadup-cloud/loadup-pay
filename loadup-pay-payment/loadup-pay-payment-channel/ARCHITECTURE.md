# 支付渠道组件架构

支付渠道位于 Payment 的 `loadup-pay-payment-channel`，采用 Mode B（多 Provider 共存）。SPI 定义适配器接口，core 维护不可变注册表，
厂商 binder 处理协议。消费应用（当前为 Payment）维护支付状态和业务约束；统一入口为 `ChannelPaymentFacade`，由上游选择的
channel 和原冻结绑定决定策略。

契约按支付收单语义建模。`ChannelPaymentIdentity` 的 payment/attempt、`PreparedChannelPayment` 的 executionEpoch、
支付宝、微信和银联账户身份和动作类型均属于支付收单语义，新增厂商需要同时扩展 API 表示契约。

## 包与依赖

Payment infrastructure 依赖 `loadup-pay-payment-channel`。单个 JAR 按职责分为四个包。

| 包 | 职责 |
|---|---|
| `api` | 内部 Facade、Provider SPI 与厂商动作编解码 SPI |
| `core` | Facade 实现、不可变策略注册表、结果核验与恢复并发控制 |
| `alipay` | 支付宝协议、签名验签、凭证及支付、退款和通知适配 |
| `unionpay` | 银联全渠道直连，按绑定修订选择 KMS 签名密钥和固定验签证书 |
| `wechat` | 微信协议、签名验签、凭证及支付、退款、通知和账单适配 |

`core` 和厂商适配器各自依赖 `api`。Payment domain/app 通过自己的执行端口使用 `loadup-pay-payment-execution`。
Acquire 等调用模块依赖业务接口和共享契约。Payment 选择并冻结商户绑定，渠道内的注册表按原渠道分派。

```mermaid
flowchart LR
    P[Payment 选路与绑定冻结] --> G[PaymentChannelGateway]
    G --> F[ChannelPaymentFacade]
    F --> R[Provider 注册表]
    R --> A[支付宝适配器]
    R --> W[微信适配器]
    R --> U[银联直连适配器]
    A --> T[LoadUp HTTP / KMS]
    W --> T
```

## 设计模式

- **Facade**：`ChannelPaymentFacade` 统一预检、提交、查单、恢复、关单和退款；回调使用独立的 `ChannelNotificationFacade`。
- **Strategy**：每个渠道实现 `ChannelProvider`，通过 `channel()` 声明所属渠道。同一策略处理直连/服务商及商户/子商户差异。
- **Registry**：Spring 收集策略，由 `ChannelStrategyRegistry` 构造不可变 Channel→Provider 映射，支付和通知 Facade
  共用注册规则；相同渠道重复注册即失败。缺少策略或能力时明确拒绝，没有默认渠道或跨账户回退。注册后的映射不随原集合变更。
- **Adapter**：`PaymentChannelGatewayImpl` 只把支付领域调用桥接到 Facade；插件内部的适配器负责厂商报文和协议语义。

### 动作快照 SPI

`ChannelActionCodec` 是对消费应用的统一门面；core 的 `RegistryChannelActionCodec` 只做注册表分发，不引用任何厂商动作类型。
各 binder 为每个动作实现 `ChannelActionTypeCodec` 并注册为 Bean：

```text
ChannelActionCodec (core registry)
  -> kind / actionType unique
  -> payload size, SHA-256, unknown kind
  -> ChannelActionTypeCodec (binder)
       -> strict JSON + record validation
```

重复 `kind`、重复 `actionType`、未注册 kind 或 codec 返回 null/错误类型都在启动或解码时明确失败。新增厂商只新增 API 表示契约、
binder codec 与 AutoConfiguration，不修改 core 的 switch 或工厂。

### 自动配置顺序

同一个 `AutoConfiguration.imports` 登记公共逻辑、支付宝、微信和银联四个自动配置。厂商自动配置按各自的 `enabled` 属性注册
Provider 与 `ChannelActionTypeCodec` Bean。core 通过 `ObjectProvider` 收集策略，`ChannelRecoveryConcurrency` 通过构造器依赖
`ResilienceRegistries`。

### 上游参数与统一调用

例如上游传入 `choice={"channel":"WECHAT","method":"H5"}`，payment 用商户合约与路由规则选定并冻结微信收款绑定，
基础设施调用 `ChannelPaymentFacade.submit(context, request)`，core 从注册表取得 `WechatChannelProvider`。
上游改为 `ALIPAY` 时走支付宝策略，payment 不增加 `if/switch` 厂商执行分支。`method` 是同一渠道内的产品选择，
由对应插件检查支持情况；不支持时明确拒绝。策略集合的注入顺序不决定渠道，选定策略异常也不触发另一渠道提交。

消费应用中账户 DTO、JSAPI 唤起参数及 Facade DTO 属于公开表示契约；它们不能包含厂商 HTTP 调用、签名、
凭证读取或选路执行。包边界测试约束适配器只通过内部 SPI 接入渠道公共逻辑。已有交易的查询、关闭、退款沿原冻结身份调用相同 Facade，
后续上游参数或路由配置变化不改变其原渠道。

账户身份通过多态提供 `channel()`、`accessMode()`、`collectingAccountId()`。支付宝以 sellerId、微信直连以 merchantId、微信服务商以
subMerchantId 表示实际收款主体。payment 根据统一接口计算账户作用域摘要，不按厂商类型分支计算；切换应用或凭证版本不能改变同一实际收款主体的资金唯一性范围。

## 路由与交易约束

1. 上游指定 `PaymentChoiceDTO(channel, method)`；payment 根据已准入合约的 `routingProfileRef` 获取有序 `bindingCode`
   /接入模式规则，选择商户绑定，冻结 channel、binding revision、账户作用域和支付方式。调用方不能直接指定密钥或绑定版本。
2. 基础设施使用可信租户加载原 revision，构造 `ChannelExecutionContext`；请求不能提供任意渠道 URL 或密钥路径。
3. Facade 按请求原身份的 channel 选择策略，并核验租户、原绑定和账户作用域。付款预检/提交还核验支付方式能力。
4. 插件解析原绑定并处理协议，返回统一观察与可选唤起动作；Facade 核验结果属于原身份和原金额。
5. payment 在本地事务中落状态、证据、动作与 Task。真实渠道调用在本地事务外进行；未知结果保留未知，不能因网络超时换渠道重扣。

渠道绑定发布不维护支付宝/微信白名单，也不把发布成功当成插件可用的证明。类型化账户身份校验 channel 与 accessMode 一致；实际支付预检由
Facade 查找已注册 Provider，并由渠道策略判断支付方式、接入模式及参数。停用或未装配插件时明确拒绝执行。新增渠道的表示契约仍需同步，但无需修改
payment 绑定服务中的厂商条件。

查单、恢复、关单和退款始终使用原渠道和原账户版本。当前商户路由的变更不能重定向在途交易。渠道回调先验签再查证，通过同一结果收敛流程落库。

## 扩展方式与当前边界

新增渠道时增加厂商包、对应类型化契约和 Provider 自动配置，并在渠道 JAR 的装配清单登记。新渠道不需要修改 Facade
的路由分支。涉及新的公开账户或动作结构时，同步更新 API/客户端 DTO/Facade 和白名单快照编码；这些属于表示契约，不承担支付选路或厂商协议执行。

bootstrap 随 Payment 基础设施加载渠道 JAR。付款、退款和回调均通过 Facade 调用策略。各厂商包负责 HTTP operation、
凭证解析、签名验签和原生 ACK。

通用回调 Controller 不维护厂商签名头白名单，只采集原始 body 和有界、多值 HTTP headers。上限为 64 个头名称、每个名称 8 个值、单值
2048 字符、全部值 16384 字符，body 上限为 65536 字节；超限拒绝，不截断签名字段。ChannelNotificationInput
统一大小写并保留重复值，插件选择自己的协议头并拒绝不允许的重复签名。HTTP headers 始终是不可信输入，不能提供租户、渠道、商户或密钥路由；endpointRef
对应的服务端配置和原交易冻结绑定决定这些身份。原始 headers/body 在诊断输出中隐藏。

支付宝已有付款码/JSAPI、查询、关闭、退款和回调策略源码；直连 H5 源码已补，服务商 H5 待补。微信已条件注册直连/服务商
JSAPI/H5、查询/关闭及普通退款 Provider，支付通知已有原字节验签/解密与 Y3 接线，退款通知也已接独立退款结果流程；V2
付款码已接入首提、查单、撤销及资金冲突登记，异常退回需人工核对。H5 的场景映射、固定 operation 与官方跳转 URL 校验属于微信插件；payment
只传类型化输入和保存统一动作。银联插件实现直连主扫和手机网页支付。当前支持范围与待验收项见各 binder 接入文档。

加密通知的定位阶段需要可信原绑定：Notification Facade 的 identify (context,input) 先获得服务端 endpointRef
固定的上下文；微信在验签/解密后提取订单号，支付宝继续解析自身 form。定位结果只用于寻找原 attempt，后续仍需 target
精确核验及原渠道查询。通知 ACK 携带协议 HTTP 状态，payment Controller 不改写失败为 200。

退款通知在同一 Facade/Provider 中使用类型化 identifyRefund/verifyRefund，不把支付 target 与退款 target 混用。微信协议复用签名/解密后按
refund 资源校验；退款 App 服务只查原计划、验原身份、查原渠道退款并调用既有退款结果事务。原回调控制器复用采集逻辑并增加独立退款路径，不添加业务厂商路由。

## 恢复舱壁边界

统一 Facade 对恢复、查询和关闭执行 ChannelRecoveryConcurrency，使用 LoadUp ResilienceRegistries 中的标准 Bulkhead。
每个 Channel 一个固定命名实例，付款/退款相关恢复入口共享，不按 businessId/tenant 创建实例。原路由鉴权和绑定检查先执行，满额不能泄露或覆盖其错误。
持有名额的范围是 Provider 操作，finally 释放；没有重试、自动降级或跨渠道 fallback 装饰。
首提 submit/submitRefund 及本地预检不装饰，避免在已持久化的一次提交权后新增拒绝点。前移首提并发准入需另有覆盖 Y2 的设计和验证。
渠道 JAR 引入 Resilience4j 支持。默认装配拒绝缺少 registry 或非零等待配置。
当前只提供单 JVM 恢复并发上限；集群配额、首提准入与 QPS 不在此能力范围，吞吐及公平性需实测。

## 只读账单来源策略

ChannelStatementFacade/Provider 使用独立 Registry，复用原 ChannelExecutionContext
和不可变账户作用域，不把账单读取作为付款/退款动作。渠道插件拥有申请/下载/验签/校验和，core 复核 scope/摘要；payment
解析原历史绑定并提供受权服务契约。下载不跨本地数据库事务，结果不认定批次完成。当前微信 strategy 返回有界私有原件和来源凭证；File/Transfer
封存与首次有效提交属于 reconciliation，相关接线需运行验收，不复用 MANUAL_UPLOAD
冒充官方来源。详见 [官方来源设计](ARCHITECTURE.md)。

支付宝提供独立后端账单 grant 申请及私有原始响应凭证，下载/解析/StatementProvider 尚未实现；不会把 grant 当成
ChannelStatement 结果。现有微信 receipt 的官方 SHA1 字段不能为支付宝伪造，后续须连同
RPC/来源表显式扩展完整性模型。见 [支付宝来源边界](ARCHITECTURE.md)。

## 基础契约归属

`loadup-pay-contracts-payment` 提供 PaymentBrand、AccessMode、PaymentMethod 和 PaymentAmounts。
API、core、binder 与共享词汇的消费方按需直接依赖它，不再从 commons-dto 引入支付词汇。
渠道装配测试覆盖支付宝和微信同时注册。真实渠道的协议与资金链路以部署验收结果为准。

## 支付宝生产关单

关单前通过同步回调提交已验签的待付款证据，失败即中止发送。关单报错时重新查询原交易，保留原支付方式。
关单路径对 `TRADE_CLOSED` 区分是否带付款时间，对生产直连 H5 到期的 `ACQ.TRADE_NOT_EXIST` 单独标识。
这些查询仍为 `UNKNOWN`，触发 [Payment 异常核对](../README.md#支付宝生产关单核对)。普通查单不发起关单或异常处置。
沙箱专用的查无交易规则不适用于生产。

## 微信付款码

V2 首次提交只认验签通过且原商户身份匹配的同步响应。按[付款码支付错误码](https://pay.wechatpay.cn/doc/v2/merchant/4011937125)分流。
`USERPAYING` 等待确认，`ORDERPAID` 立即查原单，系统异常、重复单号和未知错误继续查证。
只有 `AUTHCODEEXPIRE`、`AUTH_CODE_ERROR`、`AUTH_CODE_INVALID`、`NOTENOUGH`、`NOTSUPORTCARD` 可作为明确拒绝。
响应不得携带扣款迹象，返回的原单号、金额和币种必须匹配。缺少原单号时，本地策略还要求同次调用紧接着取得原单签名查证
`404 ORDER_NOT_EXIST`，保存双响应组合摘要。恢复查单不能单独生成拒绝证据。

V3 使用独立的 [直连撤销](https://pay.wechatpay.cn/doc/v3/merchant/4012382161) 和
[服务商撤销](https://pay.wechatpay.cn/doc/v3/partner/4012382181) 操作，复用原账户、绑定版本和商户订单号，禁止重发付款码。
仅已启用撤销的绑定可提交新扣款。撤销回执校验商户、原单号及返回的应用标识。撤销可能涉及资金退回，处理规则见
[Payment 架构](../ARCHITECTURE.md#微信付款码恢复)。

## 微信退款终态查证

微信退款 `CLOSED` 查单保留已校验的 `refund_id`，供 Payment 与验签通知比对。关闭结果不产生成功时间或成功交易认领，
只读核验接口也不将该编号作为成功交易号返回。通知与查单的处理规则见 [Payment 架构](../ARCHITECTURE.md)。

## 微信关单回执丢失

Payment 在联网前提交 `CLOSING`，保存原 attempt 和执行版本。若关单响应丢失，或收到响应后证据未能提交，恢复任务沿用原绑定、商户、商户单号、金额及付款方式查单。普通查单和付款恢复仍将 `CLOSED` 视为未知。

仅关单路径允许重新请求确认。查单须验签并核对原账户、单号和金额。原方式须为绑定支持的 JSAPI 或 H5，返回的交易类型如有值须分别为 JSAPI 或 MWEB。查到 `CLOSED` 且无渠道交易号、成功时间或非零实付金额时，按原直连或服务商身份再关单一次。只有验签通过的空体 204 才能与本次查单摘要组合成 `wechat-reconfirmed-close-v1` 证据。已提交的证据按原执行版本重放，无须再联网。

非 204 后再查一次，成功或已退款按原收款成功处理。重复关单能否取得 204 取决于渠道响应。单独的已关闭错误、查无订单、验签失败和超时均不释放占用。

## 支付宝成功查单的币种校验

回调查单、后台恢复、关单复查和只读查证都取原付款尝试的支付方式。直连绑定支持 H5 且原付款为 H5 时，`TRADE_SUCCESS` 和 `TRADE_FINISHED` 可省略 `trans_currency`，同一绑定还开通 JSAPI 或付款码不影响判断。其他成功查单必须明确返回 CNY。所有路径都拒绝显式非 CNY，继续核对原商户单号、金额、交易号和付款成功时间。

该规则仅用于识别已付款。沙箱查无交易的未收款证据仍限直连 H5 专用绑定及原 H5 付款。

## 支付宝沙箱 H5 到期关单

直连 H5 只生成签名链接。买家未打开链接时，渠道可能没有创建交易。Payment 从原付款意图读取不可延期的支付截止时间，按原渠道请求号续查。只有 H5 网关和服务端 API 都指向官方沙箱、绑定仅支持直连 H5、原截止时间已过至少 60 秒时，才启用以下沙箱判定。

1. 查单、关单、再次查单都须通过验签并返回 `40004 / ACQ.TRADE_NOT_EXIST`。两次查询都须回显原商户单号。关单错误允许省略单号，若返回则必须一致。响应不得含渠道交易号、交易状态或支付时间。
2. 将原截止时间、请求号、关单请求摘要和三次响应摘要合并为 `sandbox-h5-expired:` 证据，沿用 Payment 本地关单证据、付款结果、Acquire 占用释放和 LimitCenter 结算流程。末次查到已付款时按成功处理。
3. 单次查无交易、系统异常、超时或证据冲突均不足以释放。60 秒是本地沙箱容错参数，支付宝未承诺该时间后查无交易即为终态。生产环境仍须取得原交易待付款及渠道关单成功的证据。

Acquire 是否关闭订单由原订单的合约快照决定。新沙箱种子使用 `CLOSE`，存量 `KEEP_PENDING` 订单可在子付款释放后继续保留订单状态。

## 银联直连的交易证据

Payment 在首次出网前把上海时间的 14 位 txnTime、产品标识 H/Q/R 和随机后缀固化到 32 位订单号中。H 表示网页、Q 表示主扫、R 表示退货。退货使用独立订单号和原付款 queryId，reqReserved 携带原付款渠道单号。恢复只查询原交易。

主扫请求经后台接口取得验签后的 qrCode，按受理回执保存。H5 的签名表单按 LOCAL_SIGNED 保存。两种动作都受原付款截止时间约束，提交动作不确认收款。ACP 按键排序，以 UTF-8 原文的 SHA-256 十六进制摘要调用 KMS RSA-SHA256。回包用绑定配置中的银联证书验签，报文携带的证书不能替换信任来源。

通知仅用于定位并触发查询。查单核对原商户、单号、发送时间、类型、金额、币种和流水号，仅在 respCode 和 origRespCode 都为 00 时确认成功。traceTime 使用原交易年份并处理跨年。退货同步受理须继续查询。失败、超时及无法核实的回应保留未知状态。关单入口只查原单，消费撤销可能退回已付款项，不能用于释放未付款占用。H5 在本地签名后、动作提交前中断时，沿原单重建未发布的表单。关单时若在付款锁内确认表单从未发布，可按本地证据收尾。已发布的动作到期后，验签查单返回 34 且无流水和原交易应答码时，按尝试登记冲突并进入有限重试与人工核对。此时不释放占用。尚无银联账单适配。
