# Product Center 架构

ProductCenter 持有目录、合约和交易准入事实，负责向 LimitCenter 可靠发布初始额度策略。目录发布、签约和状态变更在本地事务中执行。暂停合约与新单准入使用同一合约锁。签约前通过独立 SERVICE 凭证查询 MerchantCenter 的安全商户资料。 [应用接入](README.md)

内部接口位于 `/api/internal/v1/`。管理接口接收 Admin 的 SERVICE JWT，并校验调用身份与操作 scope。商户准入使用 Acquire 转交的原商户凭证；数据库事务使用本地固定部署编号和 schema。 [身份与授权](../ARCHITECTURE.md#身份与业务结果)

## 目录、发布与准入

```mermaid
flowchart LR
    Catalog["已发布目录与产品版本"] --> Contract["编译并保存商户合约修订"]
    Contract --> Publish["可靠发布初始额度"]
    Publish --> Limit["LimitCenter 激活策略"]
    Limit --> Ready["记录额度就绪"]
    Ready --> Admission["订单准入"]
    Merchant["商户资格与授权事实"] --> Admission
    Admission --> Terms["冻结订单条款与摘要"]
```

## 合约编译与持久化

- 读取productcenter 自有数据源中的 product_merchant_contract 和 product_merchant_contract_revision。当前签约只产生不可变 revision
  1，本适配明确支持该形态，不臆造在线改版接口。
- 从 revision 中要求恰好一个包含 trade.amountModel 参数的收单条目，并复用 ContractRuntimeResolver
  判断签约使用条件；不任意挑选多条收单能力中的第一条。
- 可信条件事实沿用商业条件字段 merchant.code/type/industry/country，并提供 merchant.id/active/province/city，以及
  transaction.amountMinor/currency。未知事实由合约解析器拒绝或判为不确定，不从商户 JSON 补充。
- 编译严格读取 CONTRACT-SCHEMA 的标量类型和已知路径，未知字段/枚举或不支持的 LIFO、自动迟到收款退款等策略拒绝。固定
  CNY、总额、全额计费、FIFO顺序退款语义不可配置绕过。
- AcquiringTermsDTO 保留 routingProfileRef、returnTargetCode，LimitPolicyRefDTO 保留 parentPolicyRef。两类
  hash 保持区分：原 snapshotHash 来自本地合约快照，compiledTermsHash 绑定 compilerVersion、contractId/revision、原 hash、typed条款与来源。
- 对 capability 组和 methods 集合排序后，使用本地 ContractCodec 的递归 map 规范化计算 SHA-256。私有 mapper 的 untyped
  数值转换使用 BigDecimal/BigInteger，不经过 double。compiled_terms 以 TEXT 保存应用产生的原始
  JSON；读取时再次校验身份、版本、hash与Bean Validation。
- `product_order_admission` 保存完整意图和商户/授权事实版本。`product_contract_limit_publication` 由可靠发布工作流写入并供准入读取。Flyway 加载应用业务迁移以及 Framework 的 Task 和 Sequence 迁移。
- READ_COMMITTED 本地短事务；同一合约等待锁后重读原 admission；orderId 唯一键兜底跨范围竞争。显式禁止本地外层事务包裹
  merchantcenter 网络调用；准入资格查询通过 `HttpTemplate.withDeadline` 绑定 4s 总预算，早于 Acquire → ProductCenter 的 6s 外层预算，超时映射依赖不可用且保留 INIT 由调用方沿原身份恢复。商户经营状态是读取到的可信事实，不承诺与 merchantcenter 状态变更的跨库全局零窗口。

materialize-seconds 默认300，允许1..86400；它是平台创建意图恢复窗口，不是商户订单寿命或存量续付期限。订单等待、延期、费率等仍取合约，不使用该配置代替商业条款。

## 初始额度可靠发布

| POST JSON 路径                            | Command/Query              | 权限                             |
|-------------------------------------------|----------------------------|----------------------------------|
| `/api/productmng/limit-publications/publish` | LimitPolicyPublishCommand  | `pay:product:publish`            |
| `/api/productmng/limit-publications/detail`  | IdQuery，id为publicationId | `pay:product:publication:read`   |
| `/api/productmng/limit-publications/replay`  | LimitPolicyReplayCommand   | `pay:product:publication:replay` |

上表为 Admin BFF 路径。Admin 校验 UPMS 权限后，以 SERVICE 令牌调用 `/api/internal/v1/productcenter/management/limit-publications/{publish,detail,replay}`。中心校验 scope 以及 sub 和 service_id 的一致性。

publish要求payeeMerchantId、productScopeKey、expectedContractId、expectedRevision=1、expectedSnapshotHash。它锁本地合约行，核对预期不可变快照，拒绝停止或已到期合约；尚未到生效时间可预先准备额度，订单准入仍检查原生效时间。额度从该revision唯一收单条目的冻结配置生成，不接受HTTP提交任意阈值/规则或“已经激活”。完整收单标量配置先通过 CommercialPolicyParser 的闭集与商业约束验证，再由 LimitPolicyCompiler 只消费额度片段生成命令。

首批固定contractRevision=1、policyVersion=1，每个商户只有一个初始发布绑定；同policy也不能给另一合约重新绑定。limit.policyRef必须是该商户独占且稳定的策略ID，不同商户不能共用同一个ID。当前不提供改版、重签迁移、多产品共享发布或父级聚合的管理协议。八个DAY/WEEK/MONTH/LIFETIME ×
AMOUNT/PAYMENT_COUNT规则始终存在，未启用的规则enforcement=false、metering=true，阈值未配时为0。stable
ruleScope只绑定协议v1和payee（UTF-8长度分帧SHA-256），不含policyId/version或contractId，避免换策略引用重新生成商户终生计数范围。后续规则升级须沿用稳定身份并走独立显式版本协议。

本地READ_COMMITTED事务中一起保存INIT意图、框架Task事件并更新为PUBLISHING；Task只带publicationId，不带令牌或完整商业载荷。原命令重试校验源contract/revision/hash/merchant/scope，返回原发布和event，不重发新意图；合约锁等待后重查，数据库唯一键作为最终约束。唯一键/瞬时冲突整事务回滚后最多重试3次。初始占位INIT不会单独提交。

框架Task提交后领取，处理器验证type/schemaVersion/businessId及本地event绑定，读取并重新校验冻结的激活命令/规范化hash。限额HTTP调用在本地事务之外，使用独立服务身份；不是转发发布请求的操作者JWT。激活调用预算取当前任务剩余租约扣除 250ms 本地提交预留，缺失租约拒绝，剩余租约不足时不发起 HTTP 并以依赖不可用失败供任务退避重投；预算经 `HttpTemplate.withDeadline` 传递到具名 `limitcenter` 客户端，超时取消在途请求且不自动重试。只接受成功响应信封，且ACK的policyId/version/hash与原意图完全相同、激活时间有效，随后短事务CAS写ACTIVE。远端成功后、本地ACK提交前崩溃，可重投相同版本/hash获得原激活时刻；并发重复ACK幂等。ACK不更改本地合约经营状态，暂停/到期仍禁止新单。

本地state与deliveryStatus独立：state=PUBLISHING表示尚无可信ACK，即使Task已FAILED也不放行。detail返回队列状态及本轮次数，不暴露载荷/令牌。Task默认最多8次、5秒起指数退避、2分钟租约；失败后只有replay权限可带审核理由重放FAILED事件，沿用原ID/载荷并由框架记录操作者和原因。不会在详情查询中自动重试或伪造ACK。ACTIVE且投递完成前崩溃的重放跳过HTTP，直接让框架完成事件。

product_contract_limit_publication 保存来源字段、冻结载荷、Task 绑定、请求时刻和 publication_schema_version，并有每商户初始绑定及 Task 唯一约束。结构以本应用的 PostgreSQL 初始迁移为准。激活状态由对应的发布回执推进。

## 商业策略编译

`OrderPolicy` 和 `OrderAdmissionPolicy` 采用共享的 `ChannelPaymentWindow`。合约等待时长和 CLOSE 的指定初始期限均要求至少 65 秒。旧准入重放保留原判定。支付宝 15 天上限只限制单笔付款，订单本身仍可保持更长的收款期。

CommercialPolicyParser 位于 domain/policy，不依赖 Spring/Jakarta Validator 或公开 DTO。ValidatedCommercialPolicy 保留原 ResolvedConfiguration 和来源，包含订单、付款、费用、退款、通知、额度、渠道七类不可变片段。完整发布和新单准入都在原合约/资格/ACTIVE 检查位置调用统一解析，原幂等回放不进入新解析。

启用退款且只允许全额退款时，解析器按生效的成功付款次数上限识别分笔能力。未限次数或上限大于 1 时，调用共享的 `UnpaidOrderAction.collectionEndsBeforeRefundExpiry`，要求最长初始等待加累计延期严格短于退款窗口，且到期关单。相等时首笔可能已失效。比较采用减法避免时长求和溢出。不满足时抛出 `PRODUCT_UNSUPPORTED_POLICY`。

AcquiringTermsCompiler 只核对真实发布引用并投影条款，CommercialPolicyConverter 使用 runtime 的 MapStruct Spring 配置，原 Validator 保留为应用边界补充。LimitPolicyCompiler 只消费 LimitPolicy 与受信 tenant/payee，保留范围 ID、八组规则和 v1 哈希，不读其他片段或伪造激活。内部片段不写入公开快照；现有 client DTO、compilerVersion/schemaVersion、codec、存储与 acquire/payment 消费模型不变。
