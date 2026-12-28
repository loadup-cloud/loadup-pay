# Acquire 收单 HTTP 契约

| POST 路径 | 调用方 | 入参与回执 |
| --- | --- | --- |
| `/api/acquire/refunds/create` | 商户，`pay:acquire:refund:create` | `AcquireRefundCommand` 提交原订单、商户退款号、金额分和原因。成功返回 `RefundRequestSnapshotDTO` |
| `/api/internal/v1/acquire/events/payment-outcome` | Payment SERVICE，`pay:acquire:payment:outcome` | `EventEnvelope<PaymentOutcomeEventDTO>`，成功返回 `PaymentOutcomeAckDTO` |
| `/api/internal/v1/acquire/events/refund-execution` | Payment SERVICE，`pay:acquire:refund:execution-outcome` | `ChannelRefundExecutionDTO`，成功回执为原退款分配 ID |

仅全退订单在收款终结前提交新退款或补偿，返回 `ACQUIRE_REFUND_REQUIRES_FINAL_ORDER`。等待订单进入 `PAID` 或 `CLOSED` 且付款占用清零后，按最终实收或原失败金额提交。已受理的同号同参数请求返回已有结果。

内部服务使用 `AcquireHttpService` 和 `RefundExecutionOutcomeHttpService`，以 Acquire 为令牌受众，Controller 使用 `@InternalApi` 返回 `ServiceResult`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403。公开 `/api/acquire/refunds/create` 仍使用 Web `SuccessResponse`/`FailureResponse`。消费方 infrastructure 通过 `ServiceInvoker` 和 `RemoteErrorMapper` 白名单解包业务拒绝，认证、系统、传输或解码失败不得解释为业务结果。付款回执绑定原投递，退款回执绑定原分配和不可变执行身份。退款详情由 Realtime 提供。 [服务接入](../README.md) · [Realtime HTTP 契约](../../loadup-pay-realtime/loadup-pay-realtime-client/ARCHITECTURE.md)
