# Pay 共享支付契约接入

本模块提供收单、付款、产品、限额和查询投影等服务共同使用的支付值类型。服务间 HTTP 方法、请求和响应从提供方的 `*-client` 接入。

## Maven 依赖

版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。本工件作为普通 JAR 使用，无需额外配置或启动服务。

```xml
<dependency>
    <groupId>io.github.loadup-cloud</groupId>
    <artifactId>loadup-pay-contracts-payment</artifactId>
</dependency>
```

## 能力与入口

`PaymentOutcomeDTO.operationId` 对应原付款的额度操作号，`payeeMerchantId` 对应收款商户。`succeededAt` 仅在 `SUCCEEDED` 时必填，取自原始渠道交易凭据。

| 能力 | 接入类型 | 使用边界 |
| --- | --- | --- |
| 支付选项 | `PaymentBrand`、`PaymentMethod`、`AccessMode`、[`PaymentChoiceDTO`](src/main/java/io/github/loadup/contracts/payment/PaymentChoiceDTO.java) | 表达品牌、方式和接入模式。可用组合由服务结合产品条款和渠道能力判断。 |
| 付款交互与动作 | [`PaymentInteractionDTO`](src/main/java/io/github/loadup/contracts/payment/PaymentInteractionDTO.java)、[`PaymentActionDTO`](src/main/java/io/github/loadup/contracts/payment/PaymentActionDTO.java) | 表达付款码、渠道身份、H5 场景等输入及后续唤起动作。按接口要求使用具体子类型。 |
| 付款结果与回执 | `PaymentExecutionDTO`、`PaymentOutcomeDTO`、`PaymentSettlementFactsDTO`、`FeeRefundAckDTO` | 随提供方接口或事件使用，字段含义以对应接口或事件契约为准。 |
| 限额结果 | `LimitReservationDTO`、`LimitExecutionPermitDTO`、`LimitReleaseDTO`、`LimitRestoreDTO` | 消费预占、执行许可、释放和恢复结果。远程操作经 [LimitCenter client](../../loadup-pay-limitcenter/loadup-pay-limitcenter-client/README.md)。 |
| CNY 金额 | [`PaymentAmounts`](src/main/java/io/github/loadup/contracts/payment/PaymentAmounts.java) | 从非负整数分构造并校验金额。付款等要求正金额的操作还会执行自身校验。 |

## 最小示例

```java
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;

var choice = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI);
var amount = PaymentAmounts.cnyAmount(1250L, "CNY"); // 12.50 元
```

[本模块架构](ARCHITECTURE.md) · [Pay 契约导航](../README.md)
