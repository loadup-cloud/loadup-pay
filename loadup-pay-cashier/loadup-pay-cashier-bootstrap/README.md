# Cashier 网页宿主

[收银台](../README.md) · [模块架构](ARCHITECTURE.md)

坐标 `io.github.loadup-cloud:loadup-pay-cashier-bootstrap`。CashierApplication 装配无状态安全链和同源网页，local 端口 8091。页面资源来自 [收银台前端](../loadup-pay-cashier-ui/README.md) 的构建产物，通过 `cashier.ui.dist` 激活 `cashier-ui` profile 打包到 classpath `static/`，初期不单独部署前端容器。配置由 [宿主](../loadup-pay-cashier-bootstrap/src/main/resources/application.yml) 注入。入口示例为 `GET /collect?merchantId=M1001`。
