# Payment 内部执行模型架构

## 职责与依赖

本工件约束 Payment 内部的渠道请求、观察、绑定快照、回调结果、账单结果和动作快照。它依赖 [共享支付契约](../../loadup-pay-contracts/loadup-pay-contracts-payment/ARCHITECTURE.md) 及 Framework 的 `commons-dto`、`commons-json`、`commons-error`。

Payment 领域定义 Gateway，应用层编排本地事务与渠道调用。基础设施把 Gateway 接到 [渠道适配器](../loadup-pay-payment-channel/ARCHITECTURE.md)，后者负责厂商协议、验签、解密和账户核验。动作 codec 的接口在本工件，渠道模块提供实现，Payment 基础设施负责持久化动作快照。付款和退款状态、凭据装配、恢复任务及事务由 [Payment 服务](../ARCHITECTURE.md) 管理。

## 首提、恢复与证据

[`ChannelSubmissionRejected`](src/main/java/io/github/loadup/payment/execution/error/ChannelSubmissionRejected.java) 仅表示首次提交在调用支付网络前已明确拒绝。渠道适配器只能在本地准备或参数校验阶段产生该异常，禁止包装网络调用、响应解析和查证异常。

- [`ChannelPaymentIdentity`](src/main/java/io/github/loadup/payment/execution/model/ChannelPaymentIdentity.java) 关联付款、attempt、品牌、原绑定修订、账户作用域和渠道请求号。后续查证沿用这些标识及原金额，路由更新适用于后续新交易。
- [`PreparedChannelPayment`](src/main/java/io/github/loadup/payment/execution/model/PreparedChannelPayment.java) 携带原 attempt 元数据及准备输入引用，首提资格由 Payment 执行门禁决定。[`ChannelPaymentRecovery`](src/main/java/io/github/loadup/payment/execution/model/ChannelPaymentRecovery.java) 只携带查证需要的元数据。付款恢复走查询语义，退款恢复可在核验及渠道幂等条件满足时以原身份重试同一笔退款。
- [`ChannelPaymentSubmission`](src/main/java/io/github/loadup/payment/execution/model/ChannelPaymentSubmission.java) 分开表达渠道观察和用户唤起动作。支付宝 H5 本地签出的动作可暂时没有渠道观察。应用层据此保留后续查证路径。
- [`PaymentObservation`](src/main/java/io/github/loadup/payment/execution/model/PaymentObservation.java) 记录金额、来源、回执键和摘要，成功类观察还要求渠道交易号和成功时间。超时、查无记录或未验真的响应保留未知语义，解除占用所需的证据由业务层判定。
- 渠道网络 I/O 由 Payment 编排在本地事务之外。验证后的观察交回 Payment 处理状态与证据入库，回调应答遵循渠道协议及本地提交边界。

[本模块接入](README.md) · [Payment 执行与恢复设计](../ARCHITECTURE.md)
