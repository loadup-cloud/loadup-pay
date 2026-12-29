# ProductCenter 架构

[接入](README.md) · [设计](../design/product-merchant-redesign.md)

目录按 kind、code、version 保存版本。CONDITION 定义标量参数，CONDITION_GROUP 引用条件版本，PRODUCT 引用组并设默认值，SALES_PLAN 只引用一个产品，PREDICATE 独立表达资格。发布时锁定引用并检查可售状态，拒绝同产品重复参数。渠道以品牌、接入模式和付款方式开关表示，数量按不同品牌计算。

## 商业策略编译

管理端按固定版本读取。MerchantCenter 以自身身份和 pay:product:plan:read 调用 plans/frozen，获得编译结果、产品身份、摘要及截止时间。产品中心不读取商户库。条款编译、历史快照与额度回执的运行边界见[商户合约](../loadup-pay-merchantcenter/loadup-pay-merchantcenter-contract/ARCHITECTURE.md)。
