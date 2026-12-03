# Pay 商业契约架构

本工件定义合约引用、准入、条款快照和额度策略的数据结构。`ContractReference` 标识原始商业修订与已编译条款，
产品中心负责发布规则和编译条款，消费服务按各自用例使用快照。

条款中的 `ChannelCapabilityDTO` 复用 [共享支付契约](../loadup-pay-contracts-payment/ARCHITECTURE.md) 的品牌、支付方式和接入模式。
其余生产依赖为 Framework 的 `commons-dto`、`commons-error`、`commons-json`，以及 Jakarta Validation API 和 Swagger 注解。
服务 client 和领域层可消费本工件，HTTP 接口归提供方 client，跨服务事实事件归 [事件契约](../loadup-pay-contracts-events/ARCHITECTURE.md)。

[本模块接入](README.md) · [Pay 契约所有权](../ARCHITECTURE.md)
