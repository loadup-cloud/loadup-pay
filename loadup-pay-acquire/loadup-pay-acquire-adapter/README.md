# Acquire 收单 · Web 适配接入

提供 Acquire 收单的 Web 适配。公开入口和授权方式见 [服务 API](../README.md)。

## Maven 工件

`io.github.loadup-cloud:loadup-pay-acquire-adapter`。版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。

## 使用入口

商户接口使用 /api/acquire。CashierPaymentController 与 CashierSummaryController 在 /api/internal/v1/acquire/cashier 接收受信服务请求，静态创单使用独立授权。

[本层架构](ARCHITECTURE.md) · [服务接入](../README.md)
