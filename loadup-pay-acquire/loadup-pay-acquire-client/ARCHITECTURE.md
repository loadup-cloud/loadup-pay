# Acquire 收单 HTTP 契约

| POST 路径 | 调用方 | 入参与回执 |
| --- | --- | --- |
| `/api/acquire/refunds/create` | 商户，`pay:acquire:refund:create` | `AcquireRefundCommand` 提交原订单、商户退款号、金额分和原因。成功返回 `RefundRequestSnapshotDTO` |
| `/api/internal/v1/acquire/events/payment-outcome` | Payment SERVICE，`pay:acquire:payment:outcome` | `EventEnvelope<PaymentOutcomeEventDTO>`，成功返回 `PaymentOutcomeAckDTO` |
| `/api/internal/v1/acquire/events/refund-execution` | Payment SERVICE，`pay:acquire:refund:execution-outcome` | `ChannelRefundExecutionDTO`，成功回执为原退款分配 ID |

内部服务使用 `AcquireHttpService` 和 `RefundExecutionOutcomeHttpService`，以 Acquire 为令牌受众。付款回执绑定原投递，退款回执绑定原分配和不可变执行身份。退款详情由 Realtime 提供。 [服务接入](../README.md) · [Realtime HTTP 契约](../../loadup-pay-realtime/loadup-pay-realtime-client/ARCHITECTURE.md)
