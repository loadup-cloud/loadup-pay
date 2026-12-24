# Payment 内部执行模型接入

本工件为 Payment 应用层、领域层、基础设施与渠道适配器提供共用的执行类型。跨服务调用从 [Payment client](../loadup-pay-payment-client/README.md) 接入。

## Maven 依赖

版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。本工件随 Payment 装配，无需独立启动或配置。

```xml
<dependency>
    <groupId>io.github.loadup-cloud</groupId>
    <artifactId>loadup-pay-payment-execution</artifactId>
</dependency>
```

## 能力与入口

| 能力 | 入口 | 使用边界 |
| --- | --- | --- |
| 付款准备、首提与查证 | `PreparedChannelPayment`、`ChannelPaymentRecovery`、`ChannelPaymentTarget`、`ChannelPaymentSubmission` | 从原付款与 attempt 构造参数，通过 Payment 领域的 [`PaymentChannelGateway`](../loadup-pay-payment-domain/src/main/java/io/github/loadup/payment/domain/gateway/PaymentChannelGateway.java) 调用。恢复沿用原 attempt。支付宝查单使用 `ChannelPaymentTarget.forQuery` 传入原付款方式，关单同时传入冻结截止时间。 |
| 退款与渠道观察 | `PreparedChannelRefund`、`PaymentObservation`、`RefundObservation` | 保留原付款或退款关联、金额、观察来源和回执标识。 |
| 渠道身份、通知与账单 | `ChannelBindingRevision`、`ChannelNotificationInput`、`VerifiedChannelNotification`、`VerifiedChannelStatement` | 输入与已核验结果使用各自类型，实际核验由渠道适配器处理。 |
| 动作快照 | [`ChannelActionCodec`](src/main/java/io/github/loadup/payment/execution/codec/ChannelActionCodec.java) | 通过已装配的 codec 读写带类型和校验值的内部动作快照。 |

## 最小示例

从原 attempt 的身份、金额、支付方式、执行代数和有效期构造恢复参数，交由已装配的 Payment 渠道网关查证。实际用例对照
[`PaymentExecutionService`](../loadup-pay-payment-app/src/main/java/io/github/loadup/payment/app/service/PaymentExecutionService.java) 中的观察落库和冲突处理。

```java
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;

var recovery = new ChannelPaymentRecovery(
        savedIdentity, savedAmount, savedMethod, savedExecutionEpoch, savedPayableUntil);
var submission = paymentChannelGateway.recover(recovery);
```

[本模块架构](ARCHITECTURE.md) · [Payment 服务接入](../README.md)
