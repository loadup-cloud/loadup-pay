# LoadUp Pay Contracts Commercial

提供产品、收单、付款和限额流程共用的商业合约引用、下单准入结果、冻结条款和额度策略。版本由
[Pay BOM](../../loadup-pay-bom/README.md) 管理，作为普通 JAR 使用，无需额外配置或独立启动。

```xml
<dependency>
    <groupId>io.github.loadup-cloud</groupId>
    <artifactId>loadup-pay-contracts-commercial</artifactId>
</dependency>
```

| 能力 | 使用入口 |
| --- | --- |
| 商业合约引用 | [`ContractReference`](src/main/java/io/github/loadup/contracts/commercial/ContractReference.java) 关联合约 ID、修订、代数及两类摘要。 |
| 下单准入及冻结条款 | `OrderAdmissionDTO` 和 `AcquiringTermsDTO` 携带准入结果及条款快照。 |
| 额度策略 | `LimitPolicyActivateCommand` 和 `LimitPolicyActivationDTO` 表达策略激活请求和结果。 |

[本模块架构](ARCHITECTURE.md) · [Pay 契约导航](../README.md)
