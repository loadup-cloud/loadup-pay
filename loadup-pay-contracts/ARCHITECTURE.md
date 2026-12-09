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
支付选择、付款交互及结果、限额结果和固定 CNY 金额校验归 [共享支付契约](loadup-pay-contracts-payment/ARCHITECTURE.md)。
Payment 的 HTTP 业务命令和应答归 `payment-client`，执行模型和渠道 SPI 归 Payment 内部。

ProductCenter 内部的商业解析与编译共享既有公开条款、AcquiringTermsDTO、compilerVersion/schemaVersion 与规范化哈希协议。内部领域片段不进入 CompiledAcquiringTerms；消费方 acquire/payment 的 DTO 与 RemoteContractConverter 保持原结构。

BusinessEventTypes 和 BusinessFact 定义业务事实，FrozenEventTypes 限定已冻结标签的读取范围。业务事实不含目标/deliveryId；每目标投递仍使用原 EventEnvelope 字段，data 为原不可变 DTO。新增生产只写 canonical 类型；原冻结目标标签只在指定载荷/消费入口读取，既有 digest 不归一化。名称变化不增加金融证据，也不改变 JWT、安全范围或查证要求。

PaymentFinancialEvidence 和 RefundFinancialEvidence 将外层 DTO 与 proof 绑定；完整证据使用独立新类型且不得缺 proof 降级。
