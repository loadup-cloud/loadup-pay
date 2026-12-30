# 统一收银台设计与实施索引

代码已接入工作区，部署和端到端验收待完成。见 [接入手册](../../loadup-pay-cashier/README.md) 和 [验收清单](05-delivery.md)。返回 [Pay 架构](../../ARCHITECTURE.md)。

## 决策

**Cashier 独立发布，首期无数据库、无 Redis、无商户配置副本。** 它把付款人请求转换为受约束的交易操作，负责页面、客户端适配、OAuth、支付动作执行和结果展示。MerchantCenter 在合约内定义收银台行为，Acquire 用订单冻结条款授权付款。改一次合约即可确定业务规则，不需要再发布 Cashier 配置。

| 要解决的问题 | 决策及详细设计 |
|---|---|
| 如何用 merchantId + productId 精确选约并冻结版本 | [01 合约、静态码选约与 Admin](01-contract.md) |
| 去掉四张表后，状态放在哪里，怎样重放 | [02 无库设计与故障恢复](02-state.md) |
| 哪些接口迁移，如何隔离商户、服务和付款人 | [03 HTTP 契约、身份与时序](03-api.md) |
| 微信、支付宝和浏览器各展示什么，如何拉起 | [04 客户端决策与交互](04-interaction.md) |
| 具体改哪些代码，按什么顺序发布与验收 | [05 任务、发布与验收](05-delivery.md) |

## 新单取最新生效版，存量交易沿用创单版

按商户和产品定位合约后，仅首次创单准入读取最新已生效版本。合约变更只向后生效。已创建但尚未付款的订单同样受保护，不能等到首次付款时再选约。见 [版本与交易隔离规则](01-contract.md#交易隔离规则)。

## 四个不可变约束

1. 以 (merchantId, productId) 唯一确定合约，合约头记录当前启用版本。每次签订新版本独立插入，不覆盖历史内容。
2. 创单的版本选择点是 ProductCenter 在合约锁内作出并保存准入决定的时刻。Acquire 落单保存同一版本和编译条款，付款、续付、恢复及退款不得重新选约。
3. Cashier 只消费规则。产品版本、合约版本、合约状态代次和条款协议版本各有用途，互不替代。
4. Cashier 零表。ProductCenter 维护合约历史和生效指针，Acquire 与 Payment 保存 v2 付款意图。详见 [数据改造清单](02-state.md)。

## 业务边界

| 问题 | 权威来源 | Cashier 的使用方式 |
|---|---|---|
| 谁在收款，商户能否经营，谁有权代创单 | MerchantCenter 主档、关系与动作授权 | 读取公开品牌投影，交易授权由准入链核验 |
| 是否允许静态码、支付能力、显示顺序、交互偏好 | MerchantCenter 签约结果 | 创单前读有限预览，创单后只认订单条款 |
| 这个会话能否付这笔钱 | Acquire 会话、订单、占用、冻结条款 | 按原会话查询、发起和恢复 |
| 哪个渠道账户执行，支付是否最终成功 | Payment 绑定、渠道证据，经 Acquire 收敛 | 消费标准动作与订单结果，不签支付请求 |
| 当前客户端能执行哪种交互 | Cashier 的客户端适配代码 | 只能缩小候选集，不能授予交易权限 |

```mermaid
flowchart LR
    Browser[付款人] --> Gateway[交易域名]
    Gateway --> Cashier[Cashier 页面和交互]
    Cashier -->|静态码预览| Product[MerchantCenter]
    Cashier -->|公开品牌| Merchant[MerchantCenter]
    Cashier -->|创单、摘要、付款、恢复| Acquire[Acquire]
    Cashier -->|网页授权| OAuth[钱包授权端]
    Acquire -->|订单准入| Product
    Product -->|商户及授权事实| Merchant
    Acquire -->|付款执行| Payment[Payment]
    Payment --> Channel[渠道]
    Admin[Admin] -->|签约| Product
    Admin -->|商户主档| Merchant
```

商户 API 直连 Acquire 的路径保持原样。渠道通知仍走既有回调入口。Cashier 不接管关单、退款、额度、通知、账务和对账。已发出的付款即使在 Cashier 全部实例离线时也必须能够回调、查证和收敛。

## 选型与范围

首期以一个 Spring Boot 应用交付页面和同源 API。收银台页面源码独立工程化为 `loadup-pay-cashier-ui`，采用 React、Vite 和 TypeScript，构建产物随 Cashier Bootstrap JAR 发布，初期不单独部署前端容器。网关保留 /collect、/checkout 和 /api/cashier 原地址。收款码始终只编码 /collect?codeId=<随机编号>。标准静态码路径绑定固定产品 ID，按解析得到的商户 ID 和固定产品 ID 唯一定位合约头。同商户可签多个不同产品，每份合约可有多个独立版本，支持微信、支付宝、云闪付与浏览器。

代价是增加一个应用和付款路径的一跳 HTTP。收益是 MerchantCenter 退出公网，页面和 OAuth 可以单独发布，Acquire 无需因客户端样式调整重启。若独立运行预算尚未达标，可先在同一进程完成适配层分离，仍执行相同的合约和无库边界。

首期有三项前置核验。确认平台代创单身份能获得逐商户授权，确认存量快照的处理范围，确认目标环境具备对应钱包账号及回调域名。未满足的渠道保持关闭。
