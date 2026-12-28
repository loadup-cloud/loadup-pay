# Payment 付款 HTTP 契约

payment-client 持有 Facade、Command/Query/DTO、结果码和标准 HTTP Service 接口；提供端由 MVC Controller 调用既有 app Facade，
消费端在 acquire/limitcenter/reconciliation 的 infrastructure 注册代理，显式逐次传递 SERVICE bearer。完整 JWT 和业务权限继续校验。

| 标准接口 | `/api/internal/v1/payment/` 路径 | 数据 |
| --- | --- | --- |
| PaymentHttpService | operations 下的付款操作 | 复用原 Command/Query/DTO，返回 `ServiceResult<T>` |
| RefundExecutionHttpService | refund-executions/accept、refund-executions/detail | Acquire SERVICE，`pay:payment:refund-execution`。受理固定的 `RefundExecutionCommand`，详情通过 `IdQuery.id` 传入退款分配 ID，两者均返回 `ChannelRefundExecutionDTO` |
| PaymentCaptureHttpService | captures/create、retry、detail、lines | 返回 `ServiceResult<T>`；lines 返回 `ServiceResult<PageDTO<PaymentLedgerLineDTO>>`，业务拒绝为 HTTP 200 失败 |
| PaymentStatementHttpService | statements/download | PaymentStatementDTO，JSON Base64 原文/证据，16 MiB 原文与 32 KiB 证据保持原上限 |
| PaymentVerificationHttpService | verifications/verify | 只读观察，Money 和原查询绑定；不是执行许可或收款证明 |

内部 Controller 使用 `@InternalApi` 返回 `ServiceResult`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403；Java Facade 返回 DTO 并抛 `CommonException`。Service Client 返回 `ServiceResult`，消费方 infrastructure 通过 `ServiceInvoker` 和 `RemoteErrorMapper` 白名单解包业务拒绝，认证、系统、传输或解码失败分别处理。
普通调用使用框架默认超时；statement download 保留独立 60s/32 MiB 有界组，复用同一个 payment 目标（按应用名约定）。
客户端不自动重试，未知结果按原工作流恢复；超时或未知结果保持占用与恢复语义，不变成普通业务拒绝，异常不保留令牌或原报文。

PaymentCaptureContracts 保留旧 Wire 验证的状态/字段存在性、金额/计数、scope、时间与分页/序号约束；
PaymentEvidenceContracts 与 DTO 构造器保留 statement 字节哈希和 verification 状态/证据约束。
敏感 interaction 使用现有显式 subtype 白名单，DiagnosticHidden 只控制诊断输出，不抹除实际内部请求内容。

Acquire 和 Realtime 使用 contracts-events 的事件 DTO 与 EventEnvelope。付款受理、付款终态、目标持久 ACK 和商户送达各有独立完成条件。 [付款与退款执行](../ARCHITECTURE.md#从受理到结果交付)

退款执行结果回传 Acquire 的 `/api/internal/v1/acquire/events/refund-execution`。商户在 Acquire 发起退款，在 Realtime 查询结果。 [Acquire 结果契约](../../loadup-pay-acquire/loadup-pay-acquire-client/ARCHITECTURE.md)

[客户端接入](README.md)
