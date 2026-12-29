# Pay 共享支付契约接入

本模块提供收单、付款、产品、限额和查询投影等服务共同使用的支付值类型。服务间 HTTP 方法、请求和响应从提供方的 `*-client` 接入。

[`ChannelPaymentWindow`](src/main/java/io/github/loadup/contracts/payment/ChannelPaymentWindow.java) 统一合约等待、首次预占和渠道提交的时间约束。微信和支付宝按截止时间截断到秒后计算剩余时长，支付宝单笔付款最多 15 天。

## Maven 依赖

版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。本工件作为普通 JAR 使用，无需额外配置或启动服务。

```xml
<dependency>
    <groupId>io.github.loadup-cloud</groupId>
    <artifactId>loadup-pay-contracts-payment</artifactId>
</dependency>
```

## 能力与入口

[`ChannelPaymentSubject`](src/main/java/io/github/loadup/contracts/payment/ChannelPaymentSubject.java) 生成和校验付款标题。支付宝将 `/`、`=`、`&` 换成对应全角字符。微信付款码先将 XML 编码器不支持的补充字符、U+FFFE 和 U+FFFF 替换为全角问号。所有微信标题超过 127 个 UTF-8 字节时去掉前导空白，按完整 Unicode 码点截断。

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

## 银联直连动作

`{"channel":"UNIONPAY","method":"QR_CODE"}` 与 `{"channel":"UNIONPAY","method":"H5"}` 均传 NONE 交互。主扫返回 `DISPLAY_QR`，由收银台将 `data.qrCode` 原样编码。H5 返回 `FORM_POST`，仅向固定银联网关 `data.gateway` 提交 `data.fields` 中的 name/value 对。保留字符串原值和签名，禁止把交易参数附在 URL 上。动作过期后停止展示并查询原付款。
