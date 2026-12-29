# ProductCenter

启动 loadup-pay-productcenter-bootstrap，配置 PRODUCTCENTER_JDBC_*、固定 schema、部署标识与 JWT。Flyway 只加载目录与 Sequence。Admin 通过 /api/internal/v1/productcenter/management/catalog/save 创建草稿，用 publish 发布。最小条件示例见下方。

~~~json
{"kind":"CONDITION","code":"refund.enabled","version":1,"definition":{"key":"refund.enabled","type":"BOOLEAN","required":true,"defaultValue":"true","editableLayers":["SALES_PLAN","MERCHANT"]}}
~~~

[目录编译](ARCHITECTURE.md) · [签约和准入](../loadup-pay-merchantcenter/loadup-pay-merchantcenter-contract/README.md)

| 工件职责 | 接入 | 设计 |
| --- | --- | --- |
| 客户端契约 | [README](loadup-pay-productcenter-client/README.md) | [ARCHITECTURE](loadup-pay-productcenter-client/ARCHITECTURE.md) |
| 启动装配 | [README](loadup-pay-productcenter-bootstrap/README.md) | [ARCHITECTURE](loadup-pay-productcenter-bootstrap/ARCHITECTURE.md) |
| Web 适配 | [README](loadup-pay-productcenter-adapter/README.md) | [ARCHITECTURE](loadup-pay-productcenter-adapter/ARCHITECTURE.md) |
| 应用编排 | [README](loadup-pay-productcenter-app/README.md) | [ARCHITECTURE](loadup-pay-productcenter-app/ARCHITECTURE.md) |
| 领域模型 | [README](loadup-pay-productcenter-domain/README.md) | [ARCHITECTURE](loadup-pay-productcenter-domain/ARCHITECTURE.md) |
| 基础设施 | [README](loadup-pay-productcenter-infrastructure/README.md) | [ARCHITECTURE](loadup-pay-productcenter-infrastructure/ARCHITECTURE.md) |

## 收单合约版本

Admin 使用 /api/merchantmng/product/merchant-contracts 下的 sign、append、history、activate。创建版本提交 contractId、expectedGeneration、baseRevision 和完整 terms。生效操作提交 expectedActiveRevision、targetRevision、requestKey 与合约编号及预期代次。未启用版本不参与新订单。收银台条款和产品编号见 [接入说明](../loadup-pay-cashier/README.md)。
