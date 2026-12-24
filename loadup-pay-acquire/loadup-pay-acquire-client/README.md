# Acquire 收单 · 客户端契约接入

发布 Acquire 收单的消费方契约。创单和原订单操作的命令、DTO 及 Facade，以及商户退款申请命令、付款结果和渠道退款执行结果入口。

## Maven 工件

`io.github.loadup-cloud:loadup-pay-acquire-client`。版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。

## 使用入口

通过 [`AcquireOrderCreationFacade`](src/main/java/io/github/loadup/acquire/client/facade/AcquireOrderCreationFacade.java)、[`AcquireHttpService`](src/main/java/io/github/loadup/acquire/client/http/AcquireHttpService.java) 查阅本地 Facade 或声明式 HTTP 契约。Payment 回传渠道退款结果使用 [RefundExecutionOutcomeHttpService](src/main/java/io/github/loadup/acquire/client/http/RefundExecutionOutcomeHttpService.java)。跨服务调用方在自己的基础设施中注册 HTTP 代理，为声明的目标提供基础地址和对应认证。服务路径与权限见 [服务接入说明](../README.md)。

本地调用 `MerchantNotificationQueryFacade.page`、`MerchantNotificationOperationsFacade.wakes` 和 `CheckoutSessionManagementFacade.revocations` 时，请在事务外发起。每次调用在同一数据库快照中读取总数和当前页，跨页请求仍可能看到新提交的变化。

`MerchantNotificationOperationsFacade.wake` 仅恢复原窗口内的任务。运维补发已耗尽的退款通知使用 `redeliverRefund`，参数沿用 `MerchantNotificationWakeCommand`。详见[补发条件和示例](../README.md#补发已耗尽的退款通知)。

[本层架构](ARCHITECTURE.md) · [服务接入](../README.md)
