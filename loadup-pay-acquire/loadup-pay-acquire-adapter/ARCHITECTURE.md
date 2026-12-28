# Acquire 收单 · Web 适配架构

## 职责与运行边界

[`OrderCreationController`](src/main/java/io/github/loadup/acquire/adapter/web/OrderCreationController.java)、[`CashierPaymentController`](src/main/java/io/github/loadup/acquire/adapter/web/CashierPaymentController.java) 将 HTTP 请求、可信身份和成功或失败报文映射到应用契约。分别处理商户 API 和持托管会话的买方请求。普通 Web 业务控制器直接返回 `SuccessResponse`/`PageResponse`，由宿主配置通用响应头；渠道回调和收银台页面保留协议控制。内部事件和退款执行结果使用 `@InternalApi` 返回 `ServiceResult`，由 AcquireEventController/AcquireRefundOutcomeController 转给已装配的 Facade；恢复运维接口同属内部协议。Java Facade 以 DTO 表达成功，以 `CommonException` 表达业务失败。 业务状态与本地事务由应用服务维护。

[本层接入](README.md) · [服务整体设计](../ARCHITECTURE.md)
