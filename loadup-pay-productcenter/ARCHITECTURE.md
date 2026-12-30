# ProductCenter 架构

[接入](README.md) · [签约与订单准入](../loadup-pay-merchantcenter/ARCHITECTURE.md#从签约到创单)

目录按 kind、code、version 保存版本。CONDITION 定义标量参数，CONDITION_GROUP 引用条件版本，PRODUCT 引用组并设默认值，SALES_PLAN 只引用一个产品，PREDICATE 独立表达资格。发布时锁定引用并检查可售状态，拒绝同产品重复参数。渠道以品牌、接入模式和付款方式开关表示，数量按不同品牌计算。

## Maven 边界

`productcenter-client` 提供目录管理与冻结方案读取接口。`productcenter-service` 在同一个普通 JAR 中保留 adapter、app、domain 与 infrastructure 包。bootstrap 显式装配目录组件。方案编译和签约共享 `contracts-commercial` 中的类型、校验与摘要算法。目录侧不依赖商户实现。

## 商业策略编译

管理端按固定版本读取。MerchantCenter 以自身身份和 pay:product:plan:read 调用 plans/frozen，获得编译结果、产品身份、摘要及截止时间。产品中心不读取商户库。条款编译、历史快照与额度回执的运行边界见[商户合约](../loadup-pay-merchantcenter/ARCHITECTURE.md#商户合约实现)。

## 版本引用与运行边界

```mermaid
flowchart LR
    C["条件版本"] --> G["条件组版本"]
    G --> P["产品版本"]
    P --> S["销售方案版本"]
    S --> F["编译冻结方案"]
    F --> M["MerchantCenter 签约"]
    M --> A["按生效合约准入"]
```

箭头表示下游使用上游版本。管理请求由 adapter 进入 CatalogService，应用层通过 CatalogGateway 访问目录库。签约方使用冻结方案的摘要和有效期校验输入，后续目录变更不会重写已签合约。商户侧事务与额度准备见[合约实现](../loadup-pay-merchantcenter/ARCHITECTURE.md#商户合约实现)。

## 从产品范围到商户实际开通值

例如某产品定义支付宝、微信和银联三个品牌。销售方案只提供支付宝与微信，商户签约时只选择微信。即使终端支持银联，收银台也不能据此增加银联选项。微信下同时开通多个付款方式时，品牌数仍为一。该例用于说明范围收窄，实际可选项还受方案版本、商户资格和渠道配置约束。

排查“目录已发布但收银台不可用”时，依次核对方案引用的产品版本、商户生效修订、门店分配和订单冻结快照，再检查[收银台环境过滤](../loadup-pay-cashier/ARCHITECTURE.md#从扫码到付款恢复)。重新发布目录不会改变旧单。
