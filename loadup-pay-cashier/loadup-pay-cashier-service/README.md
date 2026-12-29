# Cashier 请求编排

[收银台](../README.md) · [模块架构](ARCHITECTURE.md)

坐标 `io.github.loadup-cloud:loadup-pay-cashier-service`。使用 HttpTemplate 和分受众服务令牌。HostedCashier 处理会话代理和授权，微信网页授权在静态码创单前兑换。配置由 [宿主](../loadup-pay-cashier-bootstrap/src/main/resources/application.yml) 注入。入口示例为 `CollectionFacade.checkout(merchantId, amountMinor, nonce, null)`。
