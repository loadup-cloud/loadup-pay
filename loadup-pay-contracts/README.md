# Pay 跨服务契约

请求、响应、查询和错误码由提供方的 `*-client` 拥有。消费方在自身模型中表达所需数据，
仅 infrastructure 的 HTTP 适配器依赖提供方 client，并通过 Spring 管理的 MapStruct `RemoteContractConverter` 转换。

| 位置 | 所有权 |
|---|---|
| `loadup-pay-payment/loadup-pay-payment-client` | 付款命令、查询、响应、错误码，以及付款接受时冻结的条款快照 |
| `loadup-pay-productcenter/loadup-pay-productcenter-client` | 产品条款与准入接口的契约 |
| 各服务 `client.enums` | 需要对外暴露的状态和参数枚举；domain 可使用这些纯类型 |
| 消费方 `client.dto.<provider>` | 消费方公开接口自身需要的表示，不向上游暴露远端 Java 类型 |
| 消费方 `app.model.<provider>` | 应用端口、持久化快照、业务编排所需的本地模型 |
| [loadup-pay-contracts-commercial](loadup-pay-contracts-commercial/README.md) | 商业合约引用、准入结果、冻结条款和额度策略 |
| [loadup-pay-contracts-payment](loadup-pay-contracts-payment/README.md) | 支付选择、付款交互及结果、限额结果和 CNY 金额约束 |
| [loadup-pay-contracts-events](loadup-pay-contracts-events/README.md) | 按发布方组织的集成事件和事件生命周期枚举 |

`loadup-pay-contracts-events` 在 `io.github.loadup.contracts.event.acquire` 和
`io.github.loadup.contracts.event.payment` 维护按发布方分组的事件、状态、财务证据及投递类型。

依赖规则：

- client 不依赖 domain、应用实现或其他 Pay 服务 client。
- app/domain 不导入其他 Pay 服务 client；消费方基础设施负责处理远端协议。
- 事件工件引用 `loadup-pay-contracts-payment` 中的支付类型与金额规则。渠道执行、凭据和协议归 Payment 内部。
- 使用同一个 reactor 发布版本；包名、类型和调用方按当前模型同步维护，不保留兼容别名或历史适配层。

本地模型与远端模型的字段可以独立演进；调整远端协议时，更新对应基础设施 Converter 以及请求/响应测试。
Converter 保留金额、时间、状态和摘要字段，不承担交易决策、重试或状态迁移。

事件契约区分目标无关业务事实与目标投递路由；原已冻结载荷保持读取与摘要语义，不把事件声明当认证或足够的资金证据。

付款消费端可以使用符合要求的完整付款证据。退款恢复仍可按业务要求读取最新累计结果。 [付款与退款事实](loadup-pay-contracts-events/ARCHITECTURE.md)
