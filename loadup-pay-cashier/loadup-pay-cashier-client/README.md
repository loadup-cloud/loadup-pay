# Cashier 入口契约

[收银台](../README.md) · [模块架构](ARCHITECTURE.md)

坐标 `io.github.loadup-cloud:loadup-pay-cashier-client`。定义公开品牌与静态创单接口，不暴露商户联系方式。配置由 [宿主](../loadup-pay-cashier-bootstrap/src/main/resources/application.yml) 注入。入口示例为 `CollectionFacade.profile("M1001")`。
