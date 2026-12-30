# ProductCenter

启动 loadup-pay-productcenter-bootstrap，配置 PRODUCTCENTER_JDBC_*、固定 schema、部署标识与 JWT。Flyway 只加载目录与 Sequence。Admin 通过 /api/internal/v1/productcenter/management/catalog/save 创建草稿，用 publish 发布。最小条件示例见下方。

~~~json
{"kind":"CONDITION","code":"refund.enabled","version":1,"definition":{"key":"refund.enabled","type":"BOOLEAN","required":true,"defaultValue":"true","editableLayers":["SALES_PLAN","MERCHANT"]}}
~~~

[目录编译](ARCHITECTURE.md) · [签约和准入](../loadup-pay-merchantcenter/README.md#loadup-pay-merchantcenter-contract)

## 目录发布与签约

发布前核对条件、条件组、产品和销售方案引用的具体版本。MerchantCenter 在签约时取得冻结方案，保存商户最终条款。订单准入、合约版本和额度发布均由[商户中心](../loadup-pay-merchantcenter/README.md)管理。

| 工件 | 入口与用途 |
| --- | --- |
| `loadup-pay-productcenter-bootstrap` | [ProductApplication](loadup-pay-productcenter-bootstrap/src/main/java/io/github/loadup/productcenter/ProductApplication.java) 启动应用，本地端口 8085 |
| `loadup-pay-productcenter-adapter` | [ContractController](loadup-pay-productcenter-adapter/src/main/java/io/github/loadup/productcenter/adapter/web/ContractController.java) 目录管理接口 |
| `loadup-pay-productcenter-adapter` | [PlanController](loadup-pay-productcenter-adapter/src/main/java/io/github/loadup/productcenter/adapter/web/PlanController.java) 方案读取接口 |
| `loadup-pay-productcenter-app` | [CatalogService](loadup-pay-productcenter-app/src/main/java/io/github/loadup/productcenter/app/service/CatalogService.java) 保存与发布目录版本 |
| `loadup-pay-productcenter-domain` | [CatalogGateway](loadup-pay-productcenter-domain/src/main/java/io/github/loadup/productcenter/domain/gateway/CatalogGateway.java) 目录持久化契约 |
| `loadup-pay-productcenter-infrastructure` | [CatalogGatewayImpl](loadup-pay-productcenter-infrastructure/src/main/java/io/github/loadup/productcenter/infrastructure/repository/CatalogGatewayImpl.java) 读写目录版本 |
| `loadup-pay-productcenter-client` | [CatalogSaveCommand](loadup-pay-productcenter-client/src/main/java/io/github/loadup/productcenter/client/command/CatalogSaveCommand.java) 构造目录保存请求 |
