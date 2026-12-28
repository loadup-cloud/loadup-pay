# Realtime Client

Maven 坐标：`io.github.loadup-cloud:loadup-pay-realtime-client:0.0.1-SNAPSHOT`。

本模块定义 Realtime 投影接收和交易查询所需的 Facade、DTO、查询对象、结果码、`RealtimeHttpService` 与 `MerchantTradeQueryHttpService`。acquire/payment 投影生产方依赖本模块提交完整事件信封；查询调用方依赖本模块请求交易读模型。调用方需配置 Realtime 服务地址和目标 audience 对应的服务令牌；商户主体被限定到自身 merchant_id，具备权限的 SERVICE 主体可全局查询并用可选 payeeMerchantId 过滤。

投影 API 为 POST `/api/internal/v1/realtime/projections/{order,payment,refund,refund-summary,refund-request}`；退款子单、汇总和退款主单由 Acquire 提交投影，支付投影由 Payment 提交。公开交易查询为 POST `/api/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}`；Admin 等内部调用使用 `MerchantTradeQueryHttpService` 定义的 POST `/api/internal/v1/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}`。内部投影和内部交易查询接口均通过 `@InternalApi` 返回 `ServiceResult`（交易查询分页为 `ServiceResult<PageDTO<...>>`），业务失败为 HTTP 200 `ServiceResult`，系统失败 5xx，认证/授权失败 401/403；内部交易查询仅允许具备 `pay:realtime:trade:read` 的 SERVICE 主体。Java Facade 返回 DTO 并以 `CommonException` 表达业务失败。业务事实和来源版本定义见 `loadup-pay-contracts-events`。

客户端请求、响应与 ACK 约束见[HTTP 契约架构](ARCHITECTURE.md)、[Realtime 服务架构](../ARCHITECTURE.md)和[Pay 总体架构](../../ARCHITECTURE.md)。
