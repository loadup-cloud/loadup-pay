# Pay 共享支付契约架构

## 职责与依赖

本工件维护跨服务共用的支付词汇与数据结构。Payment 管理付款、退款和渠道绑定，Acquire 管理订单和付款占用，LimitCenter 管理额度。HTTP 方法及其权限由提供方 client 定义，业务事实的事件格式由 [事件契约](../loadup-pay-contracts-events/ARCHITECTURE.md) 维护。Payment 的渠道执行模型与厂商协议分别归 [Payment Execution](../../loadup-pay-payment/loadup-pay-payment-execution/ARCHITECTURE.md) 和 [Payment Channel](../../loadup-pay-payment/loadup-pay-payment-channel/ARCHITECTURE.md)。

生产依赖为 Framework 的 `commons-dto`、`commons-json`、`commons-error`，以及 Jackson 注解、Jakarta Validation API 和 Swagger 注解。各服务按需依赖这些纯类型，事件工件也可引用它们。商户规则、状态迁移、数据表和事务由对应服务维护。

## 契约约束

- `PaymentAmounts` 在支付边界校验固定 `CNY` 和非负整数分，复用 Framework 的 `Money`。零金额与执行层是否允许该笔交易由具体业务语义决定。
- `PaymentInteractionDTO` 使用 JSON 字段 `type` 区分无交互、付款码、渠道身份和 H5 场景。动作由 `PaymentActionDTO` 包装类型、有效期和具体数据。修改子类型时需同步调用方的映射、校验和 JSON 样例。
- 部分 DTO 在构造时将时间转换到业务时区。付款码、身份值、动作内容和额度许可中的敏感字段按各类型标注从诊断输出隐藏。
- `PaymentOutcomeDTO` 携带 Payment 已持久化的付款快照、执行围栏状态、原额度操作号和收款商户号。成功时还携带渠道凭据确认的成功时间。`PaymentChoiceDTO` 只表达品牌和支付方式，实际渠道开通、路由及执行资格由业务服务判定。

[本模块接入](README.md) · [Pay 契约所有权](../ARCHITECTURE.md)
