# Pay 跨服务契约

服务专属请求、响应、查询和错误码由提供方的 `*-client` 拥有。共享报文随对应契约发布。消费方在自身模型中表达所需数据，
仅 infrastructure 的 HTTP 适配器依赖提供方 client，并通过 Spring 管理的 MapStruct `RemoteContractConverter` 转换。

| 位置 | 所有权 |
|---|---|
| `loadup-pay-payment/loadup-pay-payment-client` | 付款命令、查询、响应、错误码，以及付款接受时冻结的条款快照 |
| `loadup-pay-productcenter/loadup-pay-productcenter-client` | 产品目录及冻结方案读取 |
| `loadup-pay-merchantcenter/loadup-pay-merchantcenter-client` | 商户合约管理、订单准入、额度发布接口 |
| 各服务 `client.enums` | 需要对外暴露的状态和参数枚举；domain 可使用这些纯类型 |
| 消费方 `client.dto.<provider>` | 消费方公开接口自身需要的表示，不向上游暴露远端 Java 类型 |
| 消费方 `app.model.<provider>` | 应用端口、持久化快照、业务编排所需的本地模型 |
| [loadup-pay-contracts-commercial](#loadup-pay-contracts-commercial) | 商业合约引用、准入结果、冻结条款和额度策略 |
| [loadup-pay-contracts-payment](#loadup-pay-contracts-payment) | 付款输入、关单、父单围栏、退款执行、支付选择、付款交互及结果、限额结果和 CNY 金额约束 |
| [loadup-pay-contracts-events](#loadup-pay-contracts-events) | 按发布方组织的集成事件、投影回执和事件生命周期枚举 |

`loadup-pay-contracts-events` 在 `io.github.loadup.contracts.event.acquire` 和
`io.github.loadup.contracts.event.payment` 维护按发布方分组的事件、状态、财务证据及投递类型。

依赖规则：

- client 不依赖 domain、应用实现或其他 Pay 服务 client。
- app/domain 不导入其他 Pay 服务 client；消费方基础设施负责处理远端协议。
- 事件工件引用 `loadup-pay-contracts-payment` 中的支付类型与金额规则。渠道执行、凭据和协议归 Payment 内部。
- 使用同一个 reactor 发布版本；包名、类型和调用方按当前模型同步维护，不保留兼容别名或历史适配层。

本地模型与远端模型的字段可以独立演进；调整远端协议时，更新对应基础设施 Converter 以及请求/响应测试。
Converter 保留金额、时间、状态和摘要字段，不承担交易决策、重试或状态迁移。

事件契约区分目标无关业务事实与目标投递路由；原已冻结载荷保持读取与摘要语义，不把事件声明当认证或足够的资金证据。

付款消费端可以使用符合要求的完整付款证据。退款恢复仍可按业务要求读取最新累计结果。 [付款与退款事实](ARCHITECTURE.md#loadup-pay-contracts-events-实现)

## 按工件接入

### loadup-pay-contracts-commercial

提供产品、收单、付款和限额流程共用的商业合约引用、方案模型与规则、下单准入请求和结果、冻结条款和额度策略。版本由
[Pay BOM](../loadup-pay-bom/README.md) 管理，作为普通 JAR 使用，无需额外配置或独立启动。

```xml
<dependency>
    <groupId>io.github.loadup-cloud</groupId>
    <artifactId>loadup-pay-contracts-commercial</artifactId>
</dependency>
```

| 能力 | 使用入口 |
| --- | --- |
| 商业合约引用 | [`ContractReference`](loadup-pay-contracts-commercial/src/main/java/io/github/loadup/contracts/commercial/ContractReference.java) 关联合约 ID、修订、代数及两类摘要。 |
| 下单准入及冻结条款 | `OrderAdmissionDTO` 和 `AcquiringTermsDTO` 携带准入结果及条款快照。 |
| 额度策略 | `LimitPolicyActivateCommand` 和 `LimitPolicyActivationDTO` 表达策略激活请求和结果。 |

### loadup-pay-contracts-events

本工件提供 acquire/payment 发布的跨服务事实事件与公开生命周期枚举，不包含请求响应、领域聚合或服务实现。

- `event.acquire`：订单快照与订单状态。
- `event.payment`：付款/退款快照、结果、商户退款及订单退款汇总事件，以及付款/退款状态。
- 发布方与消费方依赖同一版本；消费端校验来源、事件身份、来源版本及金额约束，不能用到达顺序覆盖较新的事实。

请求响应归提供方 client，商业合约引用归 commercial；依赖及转换规则见 [契约架构](ARCHITECTURE.md)。事件消费与 receipt/投影更新的事务边界见各服务架构文档。

#### 事实与交付

BusinessEventTypes 定义付款终态/快照、退款结果/快照/进展、订单退款汇总和订单快照的 canonical 类型。BusinessFact 保持业务身份、原聚合版本、时间和不可变 data，不含目的地或 deliveryId；每目标调用 delivery 生成 EventEnvelope。producer 声明不是认证身份，消费方必须保留实际服务身份/权限、本地原绑定、证据和幂等门禁。

FrozenEventTypes 仅允许各 DTO/入口声明的原 v1 冻结标签，不改写旧 payload/header/digest；DTO 内保留的 REALTIME_TYPE/FEE_TYPE/TYPE 是旧交付标签，不用于新事实生产。不可将 deliveryId 当业务事实或资金凭证。

#### 自包含财务证据

PaymentFinancialEvidence 冻结原付款绑定、活动尝试、终态证据、版本、原金额及发起/成功时间、永久不收款围栏；RefundFinancialEvidence 引用完整原付款并补齐退款、累计、容量版本和退款时间。PaymentOutcomeEventDTO/RefundOutcomeEventDTO 与 proof 逐字段一致。

新生产使用 pay.payment.financial-outcome.v1 / pay.payment.refund-financial-outcome.v1（schema=1），必须有 proof。旧 canonical/限定目标类型仅接受原 null-proof 形态，旧 JSON 缺字段按 null 读取且 null 不序列化；新类型缺证据不得降级。业务身份不代替实际服务认证与权限。

### loadup-pay-contracts-payment

本模块提供收单、付款、产品、限额和查询投影等服务共同使用的支付值类型。服务间 HTTP 方法、请求和响应从提供方的 `*-client` 接入。

[`ChannelPaymentWindow`](loadup-pay-contracts-payment/src/main/java/io/github/loadup/contracts/payment/ChannelPaymentWindow.java) 统一合约等待、首次预占和渠道提交的时间约束。微信和支付宝按截止时间截断到秒后计算剩余时长，支付宝单笔付款最多 15 天。

#### 能力与入口

[`ChannelPaymentSubject`](loadup-pay-contracts-payment/src/main/java/io/github/loadup/contracts/payment/ChannelPaymentSubject.java) 生成和校验付款标题。支付宝将 `/`、`=`、`&` 换成对应全角字符。微信付款码先将 XML 编码器不支持的补充字符、U+FFFE 和 U+FFFF 替换为全角问号。所有微信标题超过 127 个 UTF-8 字节时去掉前导空白，按完整 Unicode 码点截断。

`PaymentOutcomeDTO.operationId` 对应原付款的额度操作号，`payeeMerchantId` 对应收款商户。`succeededAt` 仅在 `SUCCEEDED` 时必填，取自原始渠道交易凭据。

| 能力 | 接入类型 | 使用边界 |
| --- | --- | --- |
| 支付选项 | `PaymentBrand`、`PaymentMethod`、`AccessMode`、[`PaymentChoiceDTO`](loadup-pay-contracts-payment/src/main/java/io/github/loadup/contracts/payment/PaymentChoiceDTO.java) | 表达品牌、方式和接入模式。可用组合由服务结合产品条款和渠道能力判断。 |
| 付款交互与动作 | [`PaymentInteractionDTO`](loadup-pay-contracts-payment/src/main/java/io/github/loadup/contracts/payment/PaymentInteractionDTO.java)、[`PaymentActionDTO`](loadup-pay-contracts-payment/src/main/java/io/github/loadup/contracts/payment/PaymentActionDTO.java) | 表达付款码、渠道身份、H5 场景等输入及后续唤起动作。按接口要求使用具体子类型。 |
| 付款结果与回执 | `PaymentExecutionDTO`、`PaymentOutcomeDTO`、`PaymentSettlementFactsDTO`、`FeeRefundAckDTO` | 随提供方接口或事件使用，字段含义以对应接口或事件契约为准。 |
| 限额结果 | `LimitReservationDTO`、`LimitExecutionPermitDTO`、`LimitReleaseDTO`、`LimitRestoreDTO` | 消费预占、执行许可、释放和恢复结果。远程操作经 [LimitCenter client](../loadup-pay-limitcenter/README.md#loadup-pay-limitcenter-client)。 |
| CNY 金额 | [`PaymentAmounts`](loadup-pay-contracts-payment/src/main/java/io/github/loadup/contracts/payment/PaymentAmounts.java) | 从非负整数分构造并校验金额。付款等要求正金额的操作还会执行自身校验。 |

#### 最小示例

```java
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;

var choice = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI);
var amount = PaymentAmounts.cnyAmount(1250L, "CNY"); // 12.50 元
```

#### 银联直连动作

`{"channel":"UNIONPAY","method":"QR_CODE"}` 与 `{"channel":"UNIONPAY","method":"H5"}` 均传 NONE 交互。主扫返回 `DISPLAY_QR`，由收银台将 `data.qrCode` 原样编码。H5 返回 `FORM_POST`，仅向固定银联网关 `data.gateway` 提交 `data.fields` 中的 name/value 对。保留字符串原值和签名，禁止把交易参数附在 URL 上。动作过期后停止展示并查询原付款。
