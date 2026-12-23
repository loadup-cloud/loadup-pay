# Acquire 收单 · 基础设施架构

## 职责与运行边界

[`AcquirePersistenceConfiguration`](src/main/java/io/github/loadup/acquire/infrastructure/config/AcquirePersistenceConfiguration.java)、[`OrderAdmissionHttpClient`](src/main/java/io/github/loadup/acquire/infrastructure/client/OrderAdmissionHttpClient.java) 属于基础设施边界。装配订单、占用、会话及回执的本地持久化，将准入、付款和实时投影的 HTTP 交互封装在基础设施。 本地持久化遵循固定 schema 和 Spring 事务，网络交互遵循应用层定义的接口及失败语义。

[`RefundBusinessStoreImpl`](src/main/java/io/github/loadup/acquire/infrastructure/repository/RefundBusinessStoreImpl.java) 只在创建退款时按付款时间和付款 ID 锁定订单的可退余额。结果回写按付款 ID、订单 ID 及预占金额条件更新单行。成功时用 `RETURNING` 读取本次写入后的累计已退额、版本及付款证据，失败时只释放预占。分配和申请均按原版本更新，影响行数不符则回滚。

商户通知分页由 `MerchantNotificationGatewayImpl.page` 按收款商户过滤，按事件发生时间和投递 ID 倒序排列。查询只读取 `MerchantNotificationSummary` 的 15 个字段，其中 `retry_max_attempts` 对应响应的 `maxAttempts`。摘要校验版本、次数、时间范围及签收状态。正文、摘要哈希、路由和签名配置仅在读取完整投递记录时加载和校验。

[本层接入](README.md) · [服务整体设计](../ARCHITECTURE.md)

## 集成测试的数据边界

本模块使用测试数据库初始化及用例间重置管理数据。Testify 即时断言使用所在事务读取业务行，并将异常直接交给测试方法。行键仅用于查询，数据库重置继续负责清理。
