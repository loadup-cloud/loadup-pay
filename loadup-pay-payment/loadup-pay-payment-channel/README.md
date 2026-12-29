# Payment 内部渠道模块

Payment 基础设施通过统一 SPI 调用支付宝、微信和银联云闪付 binder。Payment 持有付款和渠道退款执行状态、渠道路由与执行证据。
binder 持有厂商协议和凭证。跨服务调用通过 [Payment client](../loadup-pay-payment-client/README.md) 接入，共享支付值类型见
[Pay 支付契约](../../loadup-pay-contracts/loadup-pay-contracts-payment/README.md)，内部请求、观察与动作快照见
[Payment 执行模型](../loadup-pay-payment-execution/README.md)。

## 包与能力

| Java 包 | 职责 | 能力与限制 |
|---|---|---|
| `api` | 内部 Facade、Provider SPI 与厂商动作编解码 SPI | 不依赖 Spring、数据库或消费应用业务包 |
| `core` | Facade 实现、Provider 注册表、结果核验、动作 codec 注册表 | 重复 Provider/kind/type 明确失败 |
| `alipay` | 支付宝协议、验签、凭证及支付/退款/通知适配 | 服务商 H5 未支持；账单下载、解析与统一来源未完成 |
| `unionpay` | 银联直连 ACP 5.1 | 主扫、H5、查单、退货和回调查证，未接入对账和主动关单 |
| `wechat` | 微信协议、验签、凭证及支付/退款/通知适配 | [付款码撤销按绑定启用](../README.md#微信付款码接入与撤销)，资金退回需人工核对，账单接线待验收 |

Payment 基础设施依赖内部渠道 JAR，bootstrap 由此加载公共逻辑和三个渠道的自动配置。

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

本地支付宝沙箱可按种子配置创建 H5 订单，并用渠道异步通知、原生 ACK 和签名退款查单验证链路。 [沙箱接入](../../deploy/sql/sandbox/README.md)

渠道结构与协议边界见[架构文档](ARCHITECTURE.md)。

## 银联云闪付直连

使用 [银联二维码支付产品规范](https://open.unionpay.com/upload/download/二维码支付产品接口规范2.3.pdf) 的申请二维码流程和 [银联手机网页支付规范](https://open.unionpay.com/upload/download/手机网页支付产品接口规范V2.0.pdf) 的前台消费流程。上线前按商户实际开通的产品版本核对。只支持直连人民币账户。

1. Payment 开启 `payment-unionpay` profile。默认连接测试网关，正式环境需要显式设置 `PAYMENT_UNIONPAY_BASE_URL=https://gateway.95516.com`，同时切换商户、密钥及验签证书。使用最新初始脚本初始化空库。已有库需先处理绑定能力、动作来源、付款方式约束与 Flyway 校验值。
2. 在 Payment 发布绑定，设置 `channel=UNIONPAY`、`accessMode=DIRECT`、`identity={"type":"UNIONPAY_V1","merId":"777290000000000"}`、`capabilities=["QR_CODE","H5"]`、`credentialReference=acp-demo` 和 `credentialVersion=v1`。记录返回的绑定修订 ID。仅签约一种产品时仅发布该能力。
3. 按修订 ID 提供受信配置。以下均为演示值。商户证书十进制序列号与 KMS 对应私钥须匹配。只挂载可信来源确认过的银联签名叶证书，证书轮换前安排新旧交易验签切换。前台返回地址由商户提供，须支持银联表单 POST，展示结果前查询原付款。

```yaml
loadup:
  modules:
    payment:
      channel-callback:
        endpoints:
          acp-demo:
            channel: UNIONPAY
            binding-revision-id: "100001"
  payment:
    channel:
      unionpay:
        accounts:
          "100001":
            mer-id: "777290000000000"
            reference: acp-demo
            version: v1
            signing-key-name: acp-demo
            signing-key-version: 1
            cert-id: "123456789"
            verification-certificate: /run/secrets/unionpay/acp-sign.cer
            back-url: https://pay.example.org/api/acquire/channel-callbacks/acp-demo
            front-url: https://merchant.example.org/payment/return
```

4. 在路由配置中为同一商户绑定分别发布 `UNIONPAY/DIRECT/QR_CODE`、`UNIONPAY/DIRECT/H5` 规则。产品和生效合约通过 `channel.routingProfileRef` 引用该配置，并按需启用 `channel.UNIONPAY.DIRECT.QR_CODE.enabled` 和 `channel.UNIONPAY.DIRECT.H5.enabled`。托管展示可用 `checkout.option.UNIONPAY.QR_CODE.priority`、`checkout.option.UNIONPAY.H5.visible` 控制。历史订单保留原合约快照。
5. 确保公网可 POST 到上述 back-url 及其 `/refund` 子路径。先用测试商户核验主扫、H5、拒绝伪造通知、重复回调、原单查询、部分退款及超时恢复。没有验签通过的终态时保留占用并安排核对。当前未做银联联调，禁止据此认定已具备上线条件。
