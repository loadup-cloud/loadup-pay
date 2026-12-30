# 契约所有权与转换位置

提供方 client 的 HTTP 声明使用 Spring 传输注解。事件生产使用目标无关的业务事实，投递任务按目标路由。付款完整证据可用于支持该类型的终态消费，退款最新累计查询与原冻结查证按消费者规则处理。

`*-client` 是提供方公开契约，不包含领域聚合和实现依赖。对外枚举放在本服务 client，
本服务 domain 可以依赖这些纯契约类型；client 不反向依赖 domain。

消费方应用端口使用自己的模型。基础设施 HTTP 适配器通过构造器注入 `RemoteContractConverter`，
将本地请求映射为提供方请求，将远端响应映射为本地结果。HTTP 认证、事务外调用、错误码处理与重试策略仍由原有适配器负责。
分页转换保留 result、pageInfo 和行顺序；付款交互及动作的 sealed 子类型显式配置 MapStruct 子类映射。

跨服务事件是独立事实契约，按发布方组织。公共生命周期枚举是事件格式的一部分，可以被发布方及消费方使用；
业务内部的恢复状态、执行状态等按本服务归属，不能因多个服务使用就迁到公共事件包。

Payment 的接受请求携带 Payment 自己的冻结条款表示，避免 `payment-client` 传递依赖 `productcenter-client`。
Acquire 维护本地订单准入和付款操作表示，避免其公开响应直接嵌入其他服务 Java DTO。
事件校验仍检查事件来源、身份、版本和金额不变量；本次重构没有增加历史格式分支或兼容转发。

商业合约引用归 `pay-contracts-commercial` 的 `io.github.loadup.contracts.commercial.ContractReference`。
额度策略的规范化 SHA-256 v1 摘要由 `pay-contracts-commercial` 的 `LimitPolicyHash.compute(command)` 提供；发布方与 limitcenter 服务共用同一实现，字节布局即协议，变更需同时验证固定摘要。
支付选择、付款交互及结果、限额结果和固定 CNY 金额校验归 [共享支付契约](#loadup-pay-contracts-payment-实现)。
Payment 的 HTTP 服务声明和专属命令归 `payment-client`，Acquire 和 Payment 共用的输入、关单、围栏和退款执行报文归 `contracts-payment`，执行模型和渠道 SPI 归 Payment 内部。

ProductCenter 与 MerchantCenter 共享方案模型、策略解析、快照编解码及既有公开条款、AcquiringTermsDTO、compilerVersion/schemaVersion 与规范化哈希协议。内部领域片段不进入 CompiledAcquiringTerms；消费方 acquire/payment 的 DTO 与 RemoteContractConverter 保持原结构。

BusinessEventTypes 和 BusinessFact 定义业务事实，FrozenEventTypes 限定已冻结标签的读取范围。业务事实不含目标/deliveryId；每目标投递仍使用原 EventEnvelope 字段，data 为原不可变 DTO。新增生产只写 canonical 类型；原冻结目标标签只在指定载荷/消费入口读取，既有 digest 不归一化。名称变化不增加金融证据，也不改变 JWT、安全范围或查证要求。

PaymentFinancialEvidence 和 RefundFinancialEvidence 将外层 DTO 与 proof 绑定；完整证据使用独立新类型且不得缺 proof 降级。

## 工件边界与实现

### loadup-pay-contracts-commercial 实现

本工件定义合约引用、准入、条款快照和额度策略的数据结构。`ContractReference` 标识原始商业修订与已编译条款，
产品中心发布目录和冻结方案，商户中心签约并编译最终条款。公共包不装配 Spring 服务、数据库或任务。

条款中的 `ChannelCapabilityDTO` 复用 [共享支付契约](#loadup-pay-contracts-payment-实现) 的品牌、支付方式和接入模式。
其余生产依赖为 Framework 的 `commons-dto`、`commons-error`、`commons-json`，以及 Jackson、Jakarta Validation API 和 Swagger 注解。
服务 client 和领域层可消费本工件，HTTP 接口归提供方 client，跨服务事实事件归 [事件契约](#loadup-pay-contracts-events-实现)。

[本模块接入](README.md#loadup-pay-contracts-commercial) · [Pay 契约所有权](ARCHITECTURE.md)

### loadup-pay-contracts-events 实现

Maven 坐标：`io.github.loadup-cloud:loadup-pay-contracts-events:0.0.1-SNAPSHOT`。本工件定义 acquire/payment 发布的跨服务事实 DTO、状态枚举、事件类型及投影回执 `ProjectionAckDTO`，不包含领域聚合、请求响应 API、传输实现或数据库访问。发布方与消费方依赖同一契约版本。

#### 契约内容

- Acquire：完整订单快照及订单生命周期状态。
- Payment：付款和退款快照、付款/退款结果、商户退款通知、订单退款汇总，以及对应状态枚举。
- `BusinessEventTypes` 是业务事实类型词汇；`BusinessFact` 携带业务事件 ID、生产方、类型、schema 版本、聚合 ID/版本、发生时间与不可变数据。每个目的地通过 `delivery(deliveryId)` 派生带独立 delivery ID 的 `EventEnvelope`，delivery 标识不属于业务事实。
- `FrozenEventTypes` 和 DTO 的 `requireEnvelope` 用于验证已冻结投递标签。旧载荷、类型和回执摘要按原形读取，不得重写为新事实或把 delivery ID 解释为业务身份。

#### 金融证据边界

新付款金融事实使用 `pay.payment.financial-outcome.v1`，新退款金融事实使用 `pay.payment.refund-financial-outcome.v1`，schema 版本为 1，必须携带对应 proof。`PaymentFinancialEvidence` 固定原付款身份、金额、状态版本、终态证据、活动尝试、发起/成功时间及执行围栏；`RefundFinancialEvidence` 固定成功退款、累计退款、容量版本和时间，并嵌入原付款证据。结果 DTO 校验 proof 字段与外层结果逐项一致。

旧 canonical 或目标限定 v1 事件继续使用原有无 proof 形态；缺失的旧 JSON 字段按 null 读取且 null 不写出。新金融类型缺少证据必须拒绝，不能降级为旧类型。事件本身不认证发送方：消费端仍须验证实际服务主体、权限、来源身份、版本和幂等性。该契约不单独构成支付成功、退款成功或商户收款证明，资金处置必须遵循对应业务服务的完整校验规则。

#### 事实流转

```mermaid
flowchart LR
    A[acquire 订单事实] --> F[BusinessFact 不可变事实]
    P[payment 付款与退款事实] --> F
    F --> E[按目标生成 EventEnvelope]
    E --> V[消费端认证来源并校验版本与证据]
    V --> R[本地回执与投影或业务更新]
```

各服务的投递事务、重放和验收边界见 [Acquire](../loadup-pay-acquire/ARCHITECTURE.md)、[Payment](../loadup-pay-payment/ARCHITECTURE.md)、[Realtime](../loadup-pay-realtime/ARCHITECTURE.md) 与 [Pay 总体架构](../ARCHITECTURE.md)。

### loadup-pay-contracts-payment 实现

#### 职责与依赖

本工件维护跨服务共用的支付词汇与数据结构。Payment 管理付款、退款和渠道绑定，Acquire 管理订单和付款占用，LimitCenter 管理额度。HTTP 方法及其权限由提供方 client 定义，业务事实的事件格式由 [事件契约](#loadup-pay-contracts-events-实现) 维护。Payment 的渠道执行模型与厂商协议分别归 [Payment Execution](../loadup-pay-payment/ARCHITECTURE.md#loadup-pay-payment-execution-实现) 和 [Payment Channel](../loadup-pay-payment/ARCHITECTURE.md#loadup-pay-payment-channel-实现)。

生产依赖为 Framework 的 `commons-dto`、`commons-json`、`commons-error`，以及 Jackson 注解、Jakarta Validation API 和 Swagger 注解。各服务按需依赖这些纯类型，事件工件也可引用它们。商户规则、状态迁移、数据表和事务由对应服务维护。

#### 契约约束

- `PaymentAmounts` 在支付边界校验固定 `CNY` 和非负整数分，复用 Framework 的 `Money`。零金额与执行层是否允许该笔交易由具体业务语义决定。
- `PaymentInteractionDTO` 使用 JSON 字段 `type` 区分无交互、付款码、渠道身份和 H5 场景。动作由 `PaymentActionDTO` 包装类型、有效期和具体数据。修改子类型时需同步调用方的映射、校验和 JSON 样例。
- 部分 DTO 在构造时将时间转换到业务时区。付款码、身份值、动作内容和额度许可中的敏感字段按各类型标注从诊断输出隐藏。
- `PaymentOutcomeDTO` 携带 Payment 已持久化的付款快照、执行围栏状态、原额度操作号和收款商户号。成功时还携带渠道凭据确认的成功时间。`PaymentChoiceDTO` 只表达品牌和支付方式，实际渠道开通、路由及执行资格由业务服务判定。

[本模块接入](README.md#loadup-pay-contracts-payment) · [Pay 契约所有权](ARCHITECTURE.md)
