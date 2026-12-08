# Payment 内部渠道模块

Payment 基础设施通过统一 SPI 调用支付宝和微信 binder。Payment 持有付款和渠道退款执行状态、渠道路由与执行证据。
binder 持有厂商协议和凭证。跨服务调用通过 [Payment client](../loadup-pay-payment-client/README.md) 接入，共享支付值类型见
[Pay 支付契约](../../loadup-pay-contracts/loadup-pay-contracts-payment/README.md)，内部请求、观察与动作快照见
[Payment 执行模型](../loadup-pay-payment-execution/README.md)。

## 包与能力

| Java 包 | 职责 | 能力与限制 |
|---|---|---|
| `api` | 内部 Facade、Provider SPI 与厂商动作编解码 SPI | 不依赖 Spring、数据库或消费应用业务包 |
| `core` | Facade 实现、Provider 注册表、结果核验、动作 codec 注册表 | 重复 Provider/kind/type 明确失败 |
| `alipay` | 支付宝协议、验签、凭证及支付/退款/通知适配 | 服务商 H5 未支持；账单下载、解析与统一来源未完成 |
| `wechat` | 微信协议、验签、凭证及支付/退款/通知适配 | 付款码撤销补偿未完成；账单来源和消费应用接线待验收 |

Payment 基础设施依赖内部渠道 JAR，bootstrap 由此加载公共逻辑和两个渠道的自动配置。

```xml
<dependency>
  <groupId>io.github.loadup-cloud</groupId>
  <artifactId>loadup-pay-payment-channel</artifactId>
</dependency>
```

## Facade 操作

`ChannelPaymentFacade` 提供预检、支付提交/查询/恢复/关闭，以及退款能力检查、提交/查询/恢复。Facade 根据执行上下文中的不可变渠道和绑定身份
路由；支付和退款查询/恢复必须沿用原请求身份及金额。

- `validate` 只做本地能力与输入检查，不调用渠道，也不授权提交。
- `submit` 表示一次原始支付请求，结果将受理观察与可选的客户唤起动作分开表达。
- `query`、`recover`、`close` 针对原渠道、账户和支付身份；`recover` 不创建新支付。
- `canRefund` 是本地能力查询。退款提交/查询/恢复保留原退款身份和金额；仅在渠道幂等与核验条件满足时才允许恢复原请求。
- 网络调用必须位于消费应用数据库事务之外。

## 新增渠道

在渠道 JAR 内新增厂商包，实现 `ChannelProvider`，并为每种动作类型注册一个
`ChannelActionTypeCodec` Bean，通过厂商自动配置注册，并在同一份 `AutoConfiguration.imports` 登记。core 收集 Provider 和 codec，拒绝重复注册。

Provider 必须验证厂商响应，并保持原身份与金额。未注册或不支持的能力要明确失败；未知结果保持 UNKNOWN，不能换渠道、账户或请求身份来恢复。

## 交易约束与验收边界

- 消费应用先校验合约和商户绑定，并冻结 channel、method、binding revision 与账户作用域；调用方不能直接指定密钥或绑定版本。
- 查询、关闭、退款和恢复使用原绑定，不因当前商户路由变化而重定向在途交易。
- Provider 异常或网络超时不能视为未支付，也不能触发新身份重提；只允许在原请求和渠道幂等条件下恢复。
- 并发恢复预算（如消费应用配置）按渠道、按 JVM 生效，不是集群配额或请求速率限制。

2026-12-08 支付宝沙箱已验证直连 H5 ¥1.00 付款、经 Acquire 转发的签名回调和原路退款。补齐绑定后重放原签名通知，支付宝协议返回 `success`。退款签名查单确认 `REFUND_SUCCESS`，渠道实退 100 分。账单与其他渠道另列验收。 [沙箱验收记录](../../design/ACQUIRE_TRANSACTION_ENTRY_IMPLEMENTATION.md#8-支付宝沙箱验收记录)

渠道结构与协议边界见[架构文档](ARCHITECTURE.md)。
