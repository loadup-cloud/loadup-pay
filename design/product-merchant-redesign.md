# LoadUp Pay 产品、销售方案与商户合约重构设计

评审稿 · 面向产品运营、商户运营、研发与测试 · 按空库一次性替换。本文描述目标态，现状以[总体架构](../ARCHITECTURE.md)、[产品中心](../loadup-pay-productcenter/ARCHITECTURE.md)、[商户中心](../loadup-pay-merchantcenter/ARCHITECTURE.md)和[共享商业契约](../loadup-pay-contracts/ARCHITECTURE.md)为基线。

## 1. 设计结论

**条件 → 条件组 → 产品 → 销售方案 → 商户合约**。前两层定义可复用的配置项，后三层依次确定平台支持范围、方案可售范围和商户实际开通值。订单再从合约中冻结本次执行条款。

[打开 Admin 交互原型](admin-config-prototype.html) · 选择「从条件库开始」体验完整编排，或选择「3 个渠道 → 2 个 → 1 个」直接体验范围收窄。原型使用内存数据，审批、额度准备及持久化按本文的目标设计执行。

| 当前实现 | 目标归属 | 业务理由 |
|---|---|---|
| ProductCenter 的 product_contract_catalog_version | ProductCenter 管理条件库、条件组、产品和方案版本 | 条件跨产品复用，同一产品可派生不同销售方案 |
| product_merchant_contract、其 revision 与 product_contract_activation | MerchantCenter 合约头、修订、条件值、时间表和审批 | 每次签约固定一个方案版本，授权、暂停与准入在同库串行 |
| product_contract_limit_publication、product_order_admission | MerchantCenter 额度发布与准入 | 生效检查无需跨两库判断，订单重放不依赖在售目录 |
| merchant_profile、merchant_relationship、merchant_action_grant | 继续归 MerchantCenter | 签约不产生代操作授权，商户档案不复制 |
| Acquire、Payment、LimitCenter、Realtime | 分别持有交易、执行、额度、查询投影 | 商业配置不能直接修改资金或计数事实 |

采用现有一部署一租户、固定 schema。表与 API 去掉初稿的 tenant_id 路由，商户用内部 payeeMerchantId 定位，商户号仅供检索展示。废弃旧目录报文、绕过方案直接签产品的旧入口、旧表和旧调用路径，无双写、回填、历史解析分支。上线后产生的已签版本和交易证据必须保留。

## 2. 领域关系与执行边界

~~~mermaid
flowchart LR
  subgraph PC[ProductCenter]
    D[条件版本] -->|组合| G[条件组版本]
    G -->|引用并限定范围| P[产品版本]
    P -->|单一来源| V[销售方案版本]
  end
  subgraph MC[MerchantCenter]
    M[商户及动作授权] --> C[合约修订与审批]
    C --> S[签约快照与生效条件]
    S --> T[生效时间表]
    T --> A[订单准入与条款]
    M --> A
  end
  V -->|签约取证| C
  S -->|可靠发布| L[LimitCenter]
  L -->|策略回执| T
  Q[Acquire] -->|授权或按单恢复| A
  Q -->|冻结条款| E[Payment]
~~~

- 产品代码永久唯一，标识可签能力。产品版本固定能力处理器及版本、依赖、参数、适用场景、币种、资格谓词与平台约束。名称可改，代码语义改变须新建。产品版本独立于方案版本。
- 条件是有稳定代码的业务参数。定义类型、单位、候选值代码、基础边界、默认值、是否必填和执行映射。标签、排序、控件可以调整，不能用中文展示名做关联键。单选表示最终只能选一个，产品和方案仍可开放多个候选值。
- 条件组组织一组相关条件及其联动规则，例如支付渠道与选项、退款规则、交易限额。条件可复用于不同组，组可复用于不同产品。一个产品版本内同一条件代码只能出现一次，重复引用报出两条来源路径。条件组不承担定价、独立签约或生效职责。
- 产品由一个或多个条件组组成。静态码收款 STATIC_QR 是产品，是否支持退款和退款周期属于该产品的退款规则。产品可不启用可选组，支付渠道等执行器要求的条件必须存在。商户行业、资质等准入规则由产品定义，方案可追加限制，不能由商户自行填写通过。
- 一个销售方案版本只引用一个已发布产品版本。一个产品可派生多个方案。方案选择条件的可售子集、商户选择数量、默认值及可调整范围。签约只提交该版本中允许选择的值。适用条件若已固定，自动带入并只读展示。
- 同一商户、产品、场景、币种的履约区间不得重叠。渠道是该权益内的选择，不参与合约匹配键。商户新增渠道通过新修订承接，不能再签一份并行合约叠加权限。

### 2.1 静态码配置走查

| 条件组 | 条件 | 产品支持 | 方案允许 | 合约固化 |
|---|---|---|---|---|
| 支付渠道与选项 | 支付渠道 | 微信支付、支付宝、云闪付 | 微信支付、支付宝，选 1 至 2 个 | 微信支付 |
| 支付渠道与选项 | 微信付款方式 | 零钱、储蓄卡、信用卡 | 零钱、储蓄卡 | 零钱 |
| 支付渠道与选项 | 支付宝付款方式 | 余额、银行卡、花呗 | 余额、银行卡、花呗 | 未选支付宝，省略 |
| 支付渠道与选项 | 云闪付卡类型 | 借记卡、贷记卡 | 未开放云闪付，省略 | 省略 |
| 退款规则 | 是否支持退款 | 支持、不支持 | 支持、不支持 | 支持 |
| 退款规则 | 退款周期 | 1–90 天 | 1–30 天 | 7 天 |
| 交易限额 | 单笔限额 | 1–50,000 元 | 1–10,000 元 | 5,000 元 |

另一个方案可以保留全部三个渠道，同时限定商户选 1 至 2 个。可售集合和选择数量独立配置。表中渠道与付款方式用于说明配置逻辑，实际发布需核对渠道适配器能否强制执行这些限制。

### 2.2 条件联动和逐层校验

1. 条件库定义候选全集。组内用稳定代码声明启用条件，例如 payment.channels 包含 WECHAT_PAY 时启用 wechat.fundingSources，refund.enabled 为 true 时启用 refund.windowDays。仅允许白名单比较、包含和逻辑组合。组版本发布前校验引用、类型和循环依赖，父子条件一起复用。
2. 产品确定支持范围 P，方案范围 S 必须为 P 的子集。多选值去重后校验集合包含及数量，方案最小数不得降低，最大数不得超过产品上限和方案候选数，最小数不能超过最大数。数值区间及步长同样不得扩大。金额由界面元精确换算为分，天数为正整数。
3. 产品和方案按父条件的**可能取值**展示子项。允许支持和不支持退款时仍需配置周期范围。签约按**实际取值**计算生效条件。关闭退款后清除周期，取消某渠道后清除该渠道专属选项。重新开启时重做选择或采用明确的合法默认值。
4. 后端按依赖顺序重算可用项。对未知代码、重复提交、非生效子项、缺少必填值、超范围、数量不符和非法默认值一律拒绝，返回条件路径和允许范围。调整上级范围时标记失效选择，重新预览并确认后才能发布或签约。
5. 下列为上表示例的合约执行值片段。签约来源包另存，运行时不得把其中未选择的候选值当成已授予权益。

~~~json
{
  "productCode": "STATIC_QR",
  "productVersion": 3,
  "planCode": "OFFLINE",
  "planVersion": 1,
  "conditions": {
    "payment.channels": ["WECHAT_PAY"],
    "wechat.fundingSources": ["BALANCE"],
    "refund.enabled": true,
    "refund.windowDays": 7,
    "trade.singleLimitMinor": 500000
  }
}
~~~

## 3. 配置模型与编译

### 3.1 费率等可议价条件的附加约束

渠道、付款方式、退款开关等适用第 2 节的严格子集规则。以下特批只适用于显式标记可议价的数值条件，特别授权范围也须在方案发布时确定。

产品维护受限 JSON Schema 子集与独立 UI 描述。支持整数、布尔、枚举、受限字符串、定长上限的列表与固定字段对象。支持 required、上下界、步长、枚举集合、条件必填。禁止任意脚本、远程引用、任意表达式及未声明字段。控件白名单与显示条件只影响展示。服务端限制字节数、深度、元素数，并拒绝重复键。缺省按合约填写、方案默认、产品默认顺序解析，显式 null 非法。最终必填项缺失即拒绝。

| 层级 | 例，收款费率 | 校验 |
|---|---|---|
| 产品平台硬范围 P | 10–300 bp | 1 bp = 0.01%，整数，负值或越界直接拒绝 |
| 方案普通范围 S | 25–60 bp，默认 38 | S ⊆ P，默认值属于 S |
| 方案特别授权范围 E | 20–70 bp | S ⊆ E ⊆ P，缺省 E=S，产品须允许特批 |
| 合约最终值 x | 38、22、15 | 38 正常，22 需特批，15 拒绝，即使平台允许 |

每个字段另设 FIXED、SELECT、NEGOTIABLE。固定值只能继承，普通选择仅在 S 内，议价才允许进入 E 的额外部分。分别记录正常选择和越界特批。技术约束、币种、依赖、商户资格、路由白名单、授权和安全开关永不特批。跨字段组合最终再校验，不能证明集合包含关系时拒绝发布。范围变化仅影响新版本，紧急禁用走商户侧运行控制。

~~~json
{
  "productCode": "STATIC_QR",
  "productVersion": 3,
  "handler": "ACQUIRING_V1",
  "option": {
    "path": "fee.rateBp", "type": "integer", "minimum": 10,
    "maximum": 300, "multipleOf": 1, "required": true,
    "allowException": true, "widget": "percent"
  },
  "planField": {
    "mode": "NEGOTIABLE", "normal": [25, 60],
    "exception": [20, 70], "default": 38
  }
}
~~~

以上为编辑器联合视图。产品和方案分别保存自己的部分。运营能自行新增展示元数据、调整已支持参数与组合。新增影响资金、授权或渠道行为的字段，必须先注册类型、单位、校验器、编译映射和执行器版本。未消费的执行字段阻断发布。展示元数据不能进入执行命名空间。

### 3.2 商业语义与执行能力

| 配置域 | 首期编译约束 |
|---|---|
| 订单与付款 | CNY 分、正整数、固定总额，付款窗口和 CLOSE 初始期限按现有最短 65 秒校验，订单期与渠道单次付款期分离 |
| 费用 | 显式定义计费基数、收费方、触发点、舍入、最低最高费用和退费方式。沿用现有可执行计费口径，禁止通过不同单位隐式转换 |
| 退款 | refund.enabled 的签约值决定是否开放，窗口、次数、全额限制、FIFO 与原付款分配一致。分笔且仅全额退款时须到期关单，最长初始等待加累计延期严格小于退款窗口 |
| 额度 | 区分单次准入上限和商户累计额度。前者本地判断，后者由 LimitCenter 执行，不得以换约清空计数 |
| 渠道与通知 | 只选登记的 routingProfileRef、returnTargetCode 等引用。冻结策略标识和语义版本，凭证独立轮换，引用失效拒绝执行，禁止静默切换默认渠道 |

阶梯费率作为扩展模型，按单笔金额分档，左闭右开、从零连续至无穷，每档选中后按全额计费。逐档校验上下限与审批差异。月累计、累进分段需另建计量协议。首期未具备执行和对账支持的阶梯、分账、代扣、多币种只能留在草稿，后台明确显示缺失能力。

### 3.3 同一编译规则贯穿三次冻结

抽取无 Spring、无远程调用的商业规则库，独立于两个应用 client，复用 CommercialPolicyParser 的七类策略校验。ProductCenter 发布时校验模板和默认组合，MerchantCenter 签约时编译全部最终值，新单时仅绑定可信交易事实并生成 AcquiringTerms。随包声明 schemaVersion、compilerVersion、所需执行能力，消费者不支持则拒绝。历史快照按记录版本解码，停用编译版本前核对仍有效和可恢复的引用。

1. planDigest 覆盖方案代码版本、产品版本、条件组与条件版本、联动规则和选择数量、条件、默认值与范围。发布包自包含，销售状态、审计时间和 UI 排序不参与商业摘要。
2. snapshotHash 即初稿的 rule_digest，覆盖合约 ID、修订、商户、约定期限、planDigest、最终规则、特批依据及编译版本。保存完整来源包或本地不可变副本。提前终止单独记事件，不改签约原文。
3. compiledTermsHash 覆盖该订单最终执行条款。沿用 ContractReference(contractId, revision, generation, snapshotHash, compiledTermsHash)。generation 记录准入时的生效代次，不能替代修订号。

统一规范化 UTF-8、对象键按固定字典序、无空白、整数十进制、时间统一 UTC 微秒、集合按业务键排序、顺序敏感数组保持原序，摘要字段自身排除，SHA-256 小写十六进制。保留规范化原文和跨服务固定样例。额度继续用独立 LimitPolicyHash v1。摘要用于一致性核验，调用身份另行认证。

## 4. 发布、签约与切换

### 4.1 目录与销售窗口

条件、条件组、产品和方案各自独立版本化，逐层固定已发布版本 ID，禁止动态跟随最新版。四类版本均走 DRAFT → REVIEW → PUBLISHED → ARCHIVED。驳回或撤回回到草稿并保留审批记录。提交时固定内容摘要，审核人与提交人分离，发布按状态、行版本、审核摘要条件更新。发布后内容只读，调价复制新版本。方案发布复核产品可售、依赖闭包、资格交集、默认组合和执行器。产品停售阻止依赖它的新签，方案归档阻止续签和新签，均不改已签权益。允许多个版本同时在售，签约必须指定具体版本。销售窗口约束签约许可发放时间，履约期限另行约定。

### 4.2 从报价到签约

1. BD 选择商户和方案版本。MerchantCenter 在事务外拉取冻结包，核验摘要，结合本地商户类型、行业、地区、经营状态及必要资质做预检。缺少可信事实时拒绝，不能信任浏览器传入的资格。预览逐字段显示来源、差异、审批路径、额度冲突和预计生效时间，不占用权益。
2. 提交时重新计算，按方案版本与条件代码提交选择，服务端重算生效条件、校验渠道及子项并冻结申请摘要、期望前任修订、起止时间和明细。DRAFT → REVIEW → APPROVED 或 REJECTED/WITHDRAWN。修改后重走审批。普通签约由商户运营复核，费率例外加财务，限额例外加风控，两者同时出现须会签。审批记录绑定申请摘要、操作人、意见与时间。申请人不得自审。审批属于平台内部确认，外部电子签署如有要求须另加凭证门槛。
3. 最终确认用申请 ID 和摘要向 ProductCenter 申请短期签约许可。提供方在本地事务中按固定顺序锁相关产品和方案状态，复核可售期、版本与摘要，保存唯一许可及绝对到期时间。许可绑定申请、商户、版本与摘要，重试返回同一结果。只读预览无法解决并发下架，故增加此写入。下架提交后不再发新许可，已发许可在短窗口内有效，建议上限 60 秒且不晚于销售截止。过期未落约须重新取证，新尝试用新许可序号。许可不等于签约成功。
4. MerchantCenter 在本地事务锁商户和申请，重验身份、审批、资格、期限、许可时效及摘要，检查申请尚未签约。原子写入合约修订、快照、生效条件值、渠道投影、审计、额度意图与 Task，申请置 SIGNED。超时先按申请查询，重复确认返回原修订。签约失败不留下半份合约。未使用许可自然过期。两中心均不持锁调用对方。

### 4.3 运行状态与时间表

签约事实、额度准备、经营状态、时间区间分开保存。签后初始 PENDING_LIMIT，可信 ACK 后 READY，排期成功后 SCHEDULED。ACTIVE 由排期覆盖当前时刻、经营开启、额度就绪、资格通过共同判定。暂停保留排期，恢复重新校验，终止不可逆。到期按时间推导，不依赖扫描任务准点运行。

- 有效区间统一 [from,to)，开放结束视作正无穷。业务时间采用带偏移入参、最多微秒，按业务 Clock 与数据库一致时区落库。锁后取判定时间，拒绝追溯生效。
- 续签、升版和改价均新建修订。替换须指明原修订和 generation。锁商户主档、按 ID 排序锁合约头，再锁排期。复查期望版本和产品、场景、币种的排期冲突，重叠条件为已有开始早于新结束且新开始早于已有结束。所有排期写共享商户锁，空结果也能串行。失败整笔回滚。
- 新版就绪后才在一个事务中将原排期截至 T，并插入新版排期，递增 generation、写切换审计。签约约定期限不变。新旧渠道集合随修订整体切换。T 时刻归新版。首期只允许一个待切换后继，取消时同锁核验无后续冲突，最多恢复至原约定终点，不能复活已终止合约。
- T 前未就绪不截旧排期。错过约定生效点转人工重排并重新确认时间，原约到期后无有效权益则拒绝。暂停作用于整份合约含后继，终止截断当前并取消未来排期。迟到 ACK 只能更新准备事实。
- 平台紧急停用由 MerchantCenter 单独维护产品禁用记录，配独立权限和审计。冲突操作与新准入按能力代码有序锁定预建控制行，准入取共享锁，禁用取排他锁，再锁商户。缺控制行拒绝。仅拦新准入，已受理交易的紧急处置走交易域独立流程。

### 4.4 额度准备

迁移 LimitPolicyCompiler、发布记录、Task、详情和失败重放至 MerchantCenter。按 payee 维持稳定 ruleScope 和 policyVersion=1，包括关闭强制限制时的计量。签约预检及最终写入均比较商户级策略。相同策略 ID、版本、摘要已 ACTIVE 可复用，发布中则关联相同意图等待。不同策略直接拒绝并提示冲突字段，禁止用不同产品或修订绕过。各产品的单笔上限可在准入时进一步收窄。

Task 只携带 publicationId。事务外以 MerchantCenter 服务身份调用，剩余租约扣除本地提交预算，校验 ACK 的 ID、版本、摘要和激活时间，按领取令牌和状态条件写入。未知结果按原身份恢复，不创建新策略。任务耗尽仍不放行，授权人员带理由重放。独立记录投递状态与业务状态。

若要支持累计额度调升或调降，须先扩展 LimitCenter 的版本协议，明确新旧生效点、保留原占用与计数、旧订单释放指向、降额后超限拒绝新增及幂等回执。该协议完成前 Admin 禁用此类换约，不能仅修改方案 JSON。

## 5. 订单与售后

1. Acquire 从已认证请求构造订单身份、payeeMerchantId、productCode、sceneCode、currency、amountMinor、requestedDueAt 和 requestDigest。入口与场景需与真实调用动作匹配。禁止由外部直接指定合约、费率、商户事实或路由。
2. MerchantCenter 验证委托身份和资源归属。相同订单已有准入时核对主体、收款方及请求摘要，同参返回原证据，异参冲突。恢复读取不重新授予下单权。新单按控制行、商户、合约顺序锁定，锁后重查幂等、关系和逐项动作授权、商户状态、时间表、依赖、额度回执及可信交易条件。零命中拒绝，多命中告警并拒绝。
3. 本地同事务写准入、条款原文、摘要、合约引用和判定时间。Acquire 遇到超时按原订单身份查详情，未知不得换身份再次受理。Cashier 的静态码预览调用同一判断逻辑的只读入口，不落准入、不保留价格，提交时重新判断。
4. Acquire 固化原引用和条款，Payment 只接收执行需要的本地表示。订单条款保留签约渠道及其付款方式白名单。Cashier 展示和 Payment 执行均取白名单与当前可用能力的交集，Payment 独立校验，空交集拒绝支付。渠道无法限制付款方式时不得发布对应限制。退款按原付款、原退款授权条款和实际剩余可退额校验，仍检查当前操作身份与动作权限。续约、暂停或下架不能改写原交易。通知、费用、对账与投影使用原证据，缺证据进入恢复，禁止套用最新方案。
5. 保持 0 ≤ paid + reserved ≤ amount。UNKNOWN 保留占用，PAID/CLOSED 不重开，退款不改累计已付。退款额度、通知、费用、投影各自确认。乱序旧事件不能覆盖新事实。

**走查示例**　商户 M 签 OFFLINE v1，产品为 STATIC_QR/CNY，开启退款，费率由 38 bp 特批至 22 bp。v2 默认 45 bp 发布后 M 仍为 22 bp。M 重新签署 v2，未继承旧特批，额度相同复用。切换点前后各一笔 10,000 分订单，假设按全额计费且无保底封顶，费用分别为 22 和 45 分。旧单在切换后恢复仍返回 22 bp，退款也按原退款条款判断。新签只给 15 bp 在提交前即失败。

## 6. PostgreSQL 逻辑表与约束

下列为目标表，省略通用 id、created_at、updated_at。业务主键用 IdGenerator，独立 row_version 做乐观锁。无跨表外键，事务内校验归属和影响行数。遵循 Pay 基线，规范化 JSON 用 TEXT，检索、金额、状态、时间与版本单列。核心事实禁止运行账号删除，冻结内容表仅授权插入和读取，可变状态分表或限制更新列。

| ProductCenter 表 | 核心字段及唯一性 |
|---|---|
| product_catalog | product_code 唯一，name、domain、kind、sale_status |
| product_version | 唯一(product_id,version)，handler、handler_version、schema_digest、status、eligibility |
| condition_definition、condition_version | condition_code 唯一；唯一(condition_id,version)，value_type、unit、options、constraints、ui、execution_key、status |
| condition_group、condition_group_version | group_code 唯一；唯一(group_id,version)，name、status、digest |
| condition_group_member | 唯一(group_version_id,condition_code)，condition_version_id、enabled_when、required、sort |
| product_version_group | 唯一(product_version_id,group_code)，group_version_id、sort |
| product_condition | 唯一(product_version_id,condition_code)，member_id、allowed_values、min_select、max_select、bounds、default_value、exception_allowed |
| sales_plan、sales_plan_version | plan_code 唯一，product_id；唯一(plan_id,version)，product_version_id、status、sale_from/to、plan_digest、frozen_payload |
| sales_plan_condition | 唯一(plan_version_id,condition_code)，product_condition_id、mode、allowed_values、min_select、max_select、bounds、default_value、exception_bounds |
| sales_sign_permit | 唯一(application_id,attempt_no)，merchant_id、application_hash、plan_digest、expires_at，许可 ID 唯一 |


| MerchantCenter 表 | 核心字段及唯一性 |
|---|---|
| merchant_contract_application | 申请号唯一，merchant_id、plan_code/version、plan_digest、proposal、proposal_hash、状态、前任引用 |
| merchant_contract | contract_no 唯一，merchant_id、operating_status、generation |
| merchant_contract_revision | 唯一(contract_id,revision)，application_id、permit_id 分别唯一，product_code/version、scene_code、currency，plan_code/version、约定起止、准备状态、publication_id |
| merchant_contract_condition | 唯一(revision_id,condition_code)，group_code、condition_version、value_type、final_value、value_source。多选为规范化数组，仅写入生效条件 |
| merchant_contract_channel | 唯一(revision_id,channel_code)，funding_sources、routing_profile_ref。由签约条件生成的执行投影，不单独编辑 |
| merchant_contract_override | 唯一(application_id,condition_code)，原值、申请值、S/E、原因、审批链引用 |
| merchant_contract_snapshot | revision_id 唯一，plan_digest、snapshot_hash、schema_version、compiler_version、payload |
| merchant_entitlement_window | merchant_id、product_code、scene_code、currency、revision_id、valid_from/to、状态、generation。按商户、产品、场景、币种、开始时间建索引，未取消同起点唯一 |
| merchant_capability_control | product_code 唯一，blocked、reason、row_version |
| merchant_limit_publication | 唯一(payee_id,policy_version)，policy_id/hash、payload、task_id 唯一、状态、ack_at |
| merchant_order_admission | order_id 唯一，actor、payee_id、request_digest、revision_id、合约引用、条款、admitted_at，按修订建反查索引 |

两库各自维护审批记录、状态变更审计和命令幂等回执，复用现有 GlobalUnique 与框架 Task。审批唯一键含对象、提交轮次、审批节点和审批人。命令键按主体、动作、requestKey 隔离，记录参数摘要及首次结果。所有状态枚举、正版本、非负金额、结束晚于开始用 CHECK。巡检孤儿条件引用、跨商户引用、区间重叠、快照摘要和 ACK 一致性。条件值与渠道表是快照的同事务投影，差异时阻断并从原快照核对修复。

## 7. Admin 与内部契约

前端从 loadup-admin/src/views/contracts/index.tsx 拆分以下页面。Admin BFF 分别调用两中心，无跨库写入。共享动态表单渲染器只接收服务端允许字段，保存后以服务端重新计算的差异为准。

| 页面 | 核心动作与反馈 |
|---|---|
| 条件库 | 新建单选、多选、整数等条件，编辑候选值、单位、控件与执行映射，查看被引用版本 |
| 条件组 | 组合条件、编排展示顺序、设置父子联动，预览开启和关闭两条分支 |
| 产品配置 | 选择条件组版本，勾选支持渠道及各自选项，限定退款、限额等范围，校验并发布 |
| 销售方案 | 选择一个产品版本，逐项收窄范围，设置可选数量、默认报价和议价权限，预览、复核、发布 |
| 商户签约 | 选择商户及已发布方案，逐项确认渠道、付款方式、退款和限额，展示三层差异、例外理由和排期冲突 |
| 审批中心 | 展示提交时摘要、前后值及影响范围，按权限审批或驳回，内容变更使原审批失效 |
| 合约详情 | 时间轴、生效条件、原始报价与签约差异、额度准备与重放、暂停、恢复、终止、续签及升版 |

建议内部 POST 前缀 /api/internal/v1/{center}，下表为资源及动作。写命令携带 requestKey，修改另带 expectedRowVersion 或 expectedGeneration。详情与分页按工作区契约封装。

| 提供方及相对路径 | 输入与返回 |
|---|---|
| productcenter/management/{conditions,condition-groups,products,plans} | save/page/detail，版本资源另有 submit/review/publish/archive，返回版本、状态与摘要 |
| productcenter/plans/frozen | planCode + version → 含产品、条件组、联动、范围及数量的冻结包、planDigest、当前可售判断 |
| productcenter/plans/permit | applicationId、attemptNo、merchantId、proposalHash、方案版本及摘要 → permitId、expiresAt、绑定字段 |
| merchantcenter/management/contract-applications | preview/submit 携带 planCode、version、planDigest、merchantId 和 conditions，review/confirm/detail 按申请定位 → 差异、审批要求、申请或修订引用 |
| merchantcenter/management/contracts | page/detail/history/schedule/cancel-schedule/pause/resume/terminate，续签与升版走新申请 |
| merchantcenter/management/limit-publications | detail/replay，签后自动准备，重放沿用原意图 |
| merchantcenter/checkout/preview | 静态码入口信息 → 可用性与可公开条款 |
| merchantcenter/admissions | authorize/detail → OrderAdmissionDTO，详情按订单身份读取 |

管理端区分编辑、审核、签约、会签、经营控制、紧急禁用和重放权限。Admin 校验 UPMS 权限，服务端检查 audience、服务主体和 scope，审批另核验可信操作员委托，不能仅靠 DTO 中的用户名。Acquire 保留原商户委托，后台恢复另限受信服务及原资源。内部 API 不公开，禁止记录凭证和完整商业载荷。

内部使用 @InternalApi 与 ServiceResult，拒绝码建议 PRODUCT_PLAN_UNAVAILABLE、PRODUCT_RANGE_INVALID、MERCHANT_APPROVAL_REQUIRED、MERCHANT_WINDOW_CONFLICT、MERCHANT_LIMIT_NOT_READY、MERCHANT_REQUEST_CONFLICT。业务拒绝、认证失败、系统故障和未知结果分开处理。BFF 映射稳定码及字段路径，分页保留 pageInfo。HTTP 在事务外执行，具名客户端受上游剩余预算限制，关闭自动重试。发布和下架事件按版本及状态序号幂等刷新列表缓存，丢失时重新拉取。缓存不参与最终签约和交易判定。

## 8. 实施顺序与验收

各批次可独立评审，在新环境整体验收后一次切换。无兼容期。

1. **确定契约与样例**。盘点 CommercialPolicyParser、ContractRuntimeResolver、AcquiringTermsCompiler、LimitPolicyCompiler 的现有路径，产出字段到执行器映射和固定摘要样例。拆出规则库，更新 BOM、client、契约测试和错误码。禁止 client 互相传递依赖，消费侧在 infrastructure 用 RemoteContractConverter 映射。
2. **交付可售目录**。替换 ProductCenter 目录 DDL 和 Controller，完成条件组装、范围校验、发布、许可、审批及事件。准备可发布的启用退款的静态码标准方案与拒绝样例。
3. **交付合约与额度**。MerchantCenter 按 client/service/bootstrap 分层实现申请、审批、时间表、快照、任务和准入。同步 LimitCenter 激活调用身份、授权、策略来源检查与测试。原 productcenter → merchantcenter 资格查询改本地调用，新增 merchantcenter → productcenter 仅用于签约。
4. **切换消费者**。替换 Acquire 的 ProductHttpService、OrderAdmissionHttpClient、ProductHttpConfiguration 和映射，Cashier 的 CollectionCheckout，Admin 的 ProductManagementController、ProductCenterManagementController、ManagementHttpConfiguration 与前端页面。核对 Payment、费用、退款、Realtime 的引用及证据。移除旧 runtime/resolve、合约、额度、准入、预览端点及相关凭证、依赖、测试夹具。
5. **重建基线**。直接替换两应用 PostgreSQL 初始迁移、Flyway locations、整库 SQL、部署快照、校验锁、lifecycle.json、权限与巡检脚本。更新 OAuth audience/scope、网络策略、客户端超时、Task 注册、监控、README、ARCHITECTURE 与站点。执行 scripts/check_schema_conventions.py 及 scripts/export_deploy_sql.py --check，在 PostgreSQL 空 schema 验证初始化、运行权限和索引。
6. **上线门槛**。新环境先初始化控制行、条件、条件组、产品、方案和商户，再签约并确认额度 ACK，执行下表。未放量前失败可整体撤回镜像与空库基线。产生真实新单后禁止回切不识别新证据的旧应用，停止新增受理，保留恢复与退款通道，按新模型前向修复。

| 验收组 | 操作与预期证据 |
|---|---|
| 目录隔离 | 两个产品引用同一条件组，升级组版本不改变原产品、方案和合约摘要。同产品重复条件、缺失父项、环、执行器不支持均阻断发布 |
| 渠道与数量 | 产品三选、方案开放两个、合约选一个，核对第 2.2 节快照及渠道投影。另测开放三个最多选两个，选零个、三个或伪造未开放选项均拒绝 |
| 联动与执行 | 关闭退款后周期不落库，伪造周期被拒。取消支付宝后其子项消失。签约只选微信零钱时不得展示或执行支付宝、微信信用卡，渠道不可用时不得扩大授权 |
| 参数与审批 | 25、60 正常，22 仅会签通过后可签，15 和负数拒绝。篡改隐藏字段、无权审批、自审、旧摘要重放均失败 |
| 并发下架 | 许可先提交则仅在有效期内可用，下架先提交则取证失败。网络超时同键恢复，无重复修订 |
| 签约原子性 | 注入快照、明细、任务写入失败，全事务回滚。同商户并发签重叠产品权益仅一份排期成功，不同产品可并存 |
| 额度故障 | 远端成功本地丢 ACK 后重放得到原结果。错误摘要、过期执行者、任务耗尽不放行。换约不重置商户计数 |
| 生效边界 | T 前一微秒取旧，T 取新。并发暂停和准入可按锁顺序解释。错过 T、取消后继、暂停后迟到 ACK 均不越权 |
| 订单恢复 | 下架后新签失败，原合约可用。关闭 ProductCenter 后已有合约仍能创单。相同订单恢复原摘要，异参及跨商户读取拒绝 |
| 售后与账务 | 执行 22/45 分样例，旧单退款、分笔、UNKNOWN、重复回调、乱序投影分别检查占用、费用、退款分配和独立 ACK |
| 运维与权限 | 新库从零启动，旧 API 和调用身份不能访问，内部路由未公开。压测热点商户锁等待、准入 p95/p99、任务积压与失败恢复，符合原调用预算 |

监控按中心、动作、稳定结果码聚合，记录签约许可过期率、待额度时长、排期冲突、准入延迟、旧单恢复率和摘要异常。多重命中、摘要不符、跨商户关联立即告警。用申请号、合约修订、订单号和 publicationId 在受控审计中关联，避免作为指标标签。

## 9. 评审需确认的业务取舍

- 每份方案对应一个产品版本，条件组共同生效。若需调整已签渠道或退款条件，走新合约修订并保留原交易证据。
- 默认允许产品明确授权的特批，方案可将 E 收紧到 S。示例费率、审批角色与许可时长为建议参数，正式配置需业务确认。
- 首期沿用已有支付执行能力及商户累计额度协议。若首发要求阶梯计费、实际代扣或动态累计调额，应将相应执行、清结算和恢复协议纳入同一上线门槛。
