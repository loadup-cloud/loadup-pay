# 商户合约运行模块

[返回商户中心](../README.md) · [架构](ARCHITECTURE.md)

工件为 io.github.loadup-cloud:loadup-pay-merchantcenter-contract，由 MerchantCenter Bootstrap 加载。配置静态码产品 ID、Task Worker、ProductCenter 和 LimitCenter 服务身份。签约读取冻结方案，订单准入读取本地商户、门店、方案分配和合约。配置示例见[门店收款](../README.md#多门店收款)。

管理员通过 /api/internal/v1/merchantcenter/management/merchant-contracts/preview 预览，确认后向同前缀的 sign 提交相同结构。示例中的 ID 需替换为已发布方案、对应产品和商户。

~~~json
{"merchantId":"M1","productId":"P1","planVersionId":"V1","requestKey":"request-1","values":{"refund.enabled":"false"}}
~~~

额度发布时，`limit.policyRef` 表示销售方案中的策略模板引用。首次发布按商户和模板引用生成策略 ID，订单准入按同一规则校验。已按原引用发布的商户保留原绑定和计数器。
