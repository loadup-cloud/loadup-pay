# Realtime HTTP contracts

client.http.RealtimeHttpService 定义 POST /api/internal/v1/realtime/projections/{order,payment,refund,refund-summary,refund-request}，
接收源服务的 `EventEnvelope<具体快照 DTO>`，内部投影 Controller 使用 `@InternalApi` 返回 `ServiceResult<ProjectionAckDTO>`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403。Acquire 发送订单、退款分配、退款主单和退款汇总，Payment 发送付款。
复用源服务 Java DTO，不复制消息；原 proto、Wire mapper 和 Dubbo 自动装配已删除。

TradeProjectionController 委托既有 TradeProjectionFacade；Resource Server 完整 JWT 验证后，业务层继续检查 SERVICE、租户、producer/aggregate/version。
producer 不是认证身份。显式来源版本 0 合法，缺失/null 版本拒绝，嵌套 DTO 继续验证。
APPLIED、DUPLICATE、STALE 的 ACK 与 source/projected version、accepted 不改写；原 receipt/投影在本地事务中提交。

acquire/payment 的 infrastructure 注册标准代理，目标按应用名约定 http://realtime:8080，逐次获取服务凭证，在事务外发送原完整快照。
交易退款查询由 `MerchantTradeQueryHttpService.refundRequest` 定义，`TradeRefundRequestDetailQuery` 的 `payeeMerchantId` 是可选过滤，并要求唯一的退款查询键（`refundRequestId` 或 `merchantRefundNo`）；未指定商户的 SERVICE 全局查询只能按 `refundRequestId` 定位。 [查询示例与验收](../README.md#退款查询)

订单、支付和退款列表属于公开 Web 查询，通过 `MerchantTradeQueryHttpService.TradePageReply` 接收 HTTP 200 下的两种响应。成功时保留数据数组和分页信息，业务失败时按调用方白名单映射错误码。服务端继续返回 Web `PageResponse` 或 `FailureResponse`；客户端不自动重试，超时不转换为普通查询失败。
