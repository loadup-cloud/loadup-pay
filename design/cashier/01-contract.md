# 01 收银台合约与静态码选约

[设计索引](README.md) · [ProductCenter 当前架构](../../loadup-pay-productcenter/ARCHITECTURE.md)

## 1. 复用合约编译链

现有 ParameterDefinition 只支持 STRING、INTEGER、DECIMAL、BOOLEAN。参数来源按 PRODUCT、BUNDLE、SALES_PLAN、MERCHANT 分层，受 editableLayers 限制。CommercialPolicyParser 会拒绝未消费的键。沿用这套参数和来源追踪，禁止另塞一段不校验的 JSON 或复制一套支付渠道清单。

| 参数 | 类型与范围 | 来源及语义 |
|---|---|---|
| checkout.sessionSeconds | 现有整数 | 继续进入 OrderTermsDTO，沿用会话期限校验 |
| checkout.returnTargetCode | 现有字符串 | 只引用审核通过的回跳目标，不接受浏览器 URL |
| channel.{brand}.{mode}.{method}.enabled | 现有布尔 | 继续产生 ChannelCapabilityDTO，保留接入模式。缺失不授权 |
| channel.routingProfileRef | 现有字符串 | 继续给交易执行层，不能用于 UI 排序 |
| checkout.staticQr.enabled | 新增布尔，默认 false | 产品允许后才能在签约时启用。必须是静态值，不随交易金额变化 |
| checkout.option.{brand}.{method}.visible | 新增布尔，缺省 true | 只控制托管收银台。false 不影响商户直付，也不关闭渠道账户 |
| checkout.option.{brand}.{method}.priority | 新增整数 1..999，缺省 500 | 数值小的在前。并列按品牌枚举名、方式枚举名升序 |
| checkout.singleOptionAutoLaunch | 新增布尔，缺省 false | 仅在用户已确认金额且只有一个可执行选项时允许自动拉起 |
| checkout.themeCode | 新增字符串，缺省 DEFAULT | 受控主题枚举。首期 DEFAULT、COMPACT。不允许脚本、任意 HTML、CSS 或远程模板 |

新增项均属于合约。产品发布定义上限、可编辑层和默认值，销售方案与商户只能在授权范围内收窄。若上层禁止静态码或明确隐藏方式，下层不得重新打开。展示顺序和主题按可编辑层覆盖。签约页展示每个值的最终来源。首期不增加支付方式按 UA 自定义脚本、商户级 YAML、Cashier 开关表或另一套启用名单。

### 参数片段

以下为有效值示意，省略原合约必填的金额、费率、额度等字段，不能直接作为签约请求提交。

```json
{
  "checkout.staticQr.enabled": true,
  "channel.ALIPAY.DIRECT.H5.enabled": true,
  "channel.WECHAT.DIRECT.JSAPI.enabled": true,
  "channel.WECHAT.DIRECT.H5.enabled": true,
  "checkout.option.ALIPAY.H5.priority": 10,
  "checkout.option.WECHAT.H5.priority": 20,
  "checkout.singleOptionAutoLaunch": false,
  "checkout.themeCode": "DEFAULT"
}
```

同一渠道方式可能有多种接入模式。展示层按品牌和方式去重，不能让用户选直连或服务商。Payment 仍根据路由引用和实际绑定核验接入模式。只有 PAYMENT_CODE 的合约不构成托管扫码能力。

## 2. 商户和产品精确选约

### 2.1 先确定产品

唯一业务键是 **(merchantId, productId)**。merchantId 取收款商户，不能用服务商、父商户或操作员 ID 替代。productId 表示跨产品版本稳定的产品身份。一个商户可以同时签多个产品，一个产品可以被多个商户签约。

| 入口 | 商户 ID | 产品 ID |
|---|---|---|
| 标准静态码 /collect?merchantId=M1001 | 码中唯一参数 | 由标准静态码入口固定指向收款产品，例如 P_STATIC。所有商户共用该产品身份，各自签约 |
| 商户 API 创单 | 已授权的 payeeMerchantId | 由创单命令显式指定 productId，服务端检查该商户是否签约 |
| 已有 /checkout 链接、付款、续付、恢复 | 从原订单获取 | 从原订单读取，禁止再接受外部改写 |

P_STATIC 为示例，不是现有数据库值。静态码产品身份由产品目录初始化并与入口协议约定，同一部署使用一个标准值，无每商户映射。不要把现有沙箱 scope 名称当成产品 ID。如果后续同一商户需要多种静态码产品，同一个只有 merchantId 的 URL 无法区分它们，须另定义产品专属路径或显式产品参数。首期保持原扫码 URL，不增加第二个参数。

现有目录 product_contract_catalog_version.id 指向具体版本。CatalogAssembler 通过目录项 productId 找版本，ResolvedContractItem 最终只留下 productCode、productVersion。实施时将该目录引用明确命名为 productVersionId，另携带稳定 productId 贯穿目录、组合、签约条目和交易。不能直接把版本行 ID 或 planVersionId 当成产品 ID。建议首次建产品时生成独立的 productId，后续目录版本继承同一 ID。productCode 用于业务识别，不能在调用方自行转换成 ID。

### 2.2 合约头与版本

- 以 (merchant_id, product_id) 唯一索引读取合约头。每份合约只归属一个收单产品，套餐中的辅助条目可以保留；若套餐含多个独立收单产品，签约阶段拆出对应产品合约，禁止运行时按条目顺序猜选。
- 同一对键的续签、变更追加新 revision。每个版本独立保存签约条目、产品版本、方案版本、配置来源、使用条件、生效区间及 snapshotHash。当前版本由合约头 activeRevision 指向，绝不能选 MAX(revision)。终止是终态；终止后重签如需新合约号须另定历史归属规则，首期拒绝自行复活。
- 示例中 M1 与 P_STATIC 对应 C10，当前 v3，待启用 v4。M1 与 P_API 对应 C11 v1，M2 与 P_STATIC 对应 C12 v2。M1 扫标准码只查 C10。未签 P_STATIC 时即便 C11 也支持支付宝，仍拒绝该笔静态码创单。
- 版本生效采用显式切换。达到 effectiveFrom、尚未到 effectiveTo、所需额度策略已就绪后，在合约行锁下校验 expectedGeneration、前任版本和目标版本归属，再切换指针并递增 generation。并发冲突重读，重复请求返回原结果。未来版本、草稿或发布失败不得提前生效。到期无可用版本时拒绝新单，不自动回退旧版。
- 签约快照中的有效期是允许使用的窗口，指针决定窗口内实际启用的唯一版本。对于旧版未设结束日期的替换，记录独立切换历史，不能改写旧快照结束时间。现有 MerchantContract 构造器拒绝重叠，ContractRuntimeResolver 按 effectiveAt 查找。改造后准入只向解析器提供已选定的单个不可变版本，再检查有效期、精确产品条目和真实交易条件。历史版本列表不得当作同时有效的集合传给旧解析器。

### 交易隔离规则

“最新”以该商户、该产品在首次创单准入事务中锁定并成功提交的最新已生效版本为准。预览、写入创单意图、首次付款和网络重试均不决定版本。版本启用只能向前推进，未启用的高版本不参与。当前版本不可用或条件不满足时拒绝新单，不向下搜索更宽松的版本。

| 时序 | 订单 A | 订单 B |
|---|---|---|
| v3 生效，A 创单未付 | 冻结 v3 | 尚未创建 |
| v4 生效，取消支付宝并调整费率 | A 首次打开收银台仍按 v3 展示、计费 | 此时创单冻结 v4，不再展示支付宝 |
| v5 生效，调整退款条件 | A 续付、退款仍按 v3 | B 首付、退款仍按 v4 |

- 合约切版、暂停、终止或到期本身不得触发旧订单关单、撤销会话、重计费用、释放占用或重写订单快照。订单自身到期、独立风控禁令、实际渠道不可用等按各自依据处理，不能借此改用新条款。
- 首付、分次支付、补签会话、延期、查单恢复、回调处理、退款与费用调整都从原订单及付款事实取数。禁止以当前合约开关或新版本条件重新准入。旧快照缺失或损坏时阻止依赖该快照的新操作并告警，保留已收到的渠道事实，不能用最新合约修补历史。
- 版本引用必须可追溯。变更合约时仍须保留存量订单依赖的版本化路由、额度策略和回跳目标。禁止在原引用下覆盖语义，避免旧订单间接受新配置影响。

### 2.3 何时固定版本

1. 预览按商户与产品查询可收款资格、主题等公开信息，不签发支付授权，不预留版本。无合约、暂停、终止、未生效、过期、入口关闭均不可创单。公开响应避免泄露商户未签产品清单。
2. Acquire 先用原调用方、商户订单号和请求摘要识别重放。新请求写入本地意图，包含稳定 productId。合约版本由服务端决定，不得由浏览器选择，也不得把重读到的“最新版本”加入重试摘要。
3. ProductCenter 先按 orderId 查原准入。首次准入在事务外查商户授权，事务内按双键锁头，再查原准入，取锁后可信时间，验证 NORMAL、当前版本及有效期、产品归属、静态码开关、真实金额条件、商户事实和额度引用。将决定、版本、哈希和编译条款一起持久化。服务端从入口身份确定是否为静态码，拒绝伪造普通创单绕过开关。
4. Acquire 核对准入与原始意图的一致性，将订单、合约快照、初始会话同事务提交。准入后即使发生版本切换，仍按原决定落单并遵守 materializeBefore。未准入的意图只固定产品，首次成功准入时才固定合约版本。
5. 用户在预览与提交之间遇到切版，实际订单以准入版本为准，确认页展示冻结结果。若展示条件变化，要求重新确认，不自动拉起。提交之后按原会话恢复，既有意图或订单不切换产品和合约。

## 3. 编译、冻结与版本

- ProductCenter 增加 CheckoutPolicy，接入 ValidatedCommercialPolicy、CommercialPolicyParser、CommercialPolicyConverter 和 AcquiringTermsCompiler。按现有枚举生成合法路径，拒绝拼错键、非法类型、越界、未签约的显式选项、静态码开启但没有托管方式的组合。金额条件导致当次无可用方式时在准入阶段拒绝新静态码订单。
- 在 loadup-pay-contracts-commercial 的 AcquiringTermsDTO 中增加 CheckoutTermsDTO，包含 staticQrEnabled、themeCode、singleOptionAutoLaunch 和规范排序的 optionRules。已有会话时长、回跳、capabilities、routingProfileRef 只保留原位置。新字段不进入限额策略哈希。订单摘要只返回展现必需字段及已获授权的有序选项。
- 将新增条款和来源纳入 compiledTermsHash。规则按 brand、method 排序后计算摘要，展示时才按优先级排列。重复键拒绝。保留 snapshotHash 与 compiledTermsHash 的不同语义。Acquire 原样保存准入快照，每次新付款使用订单冻结条款。重新排序或换主题只影响新单。渠道紧急停用可即时收窄执行能力。
- 当前 CompiledTermsCodecImpl、OrderCreationService、OrderCreationCodecImpl 和 PaymentAcceptanceService 均存在版本 1 判断。目标 compilerVersion 与收单 terms.schemaVersion 联动升级为 2，单独核对数据库 CHECK、样例与沙箱种子。不能全局替换事件、密文、额度等其他协议版本。
- 开发期基线按工作区约定直接替换契约并同步消费者。当前实现只读取 revision 1，必须先实现版本追加、发布就绪和指针切换，再开放 Admin 变更入口。空环境通过新版目录和签约流程生成合约。已有活动订单的环境须先完成存量调查，若需要跨版本续付，须明确保留范围并按原版本验证旧快照和摘要。未经确认不得清库、篡改旧摘要或将缺失字段补成已开通。

## 4. Admin 交付

在产品参数定义、销售方案和商户签约详情增加“收银台”分组。分组显示静态码开关、可用渠道、托管可见性、优先级、主题和单选行为。禁止设置超出上层授权的值。预览微信、支付宝、普通浏览器的过滤结果并解释被隐藏原因。预览不签发支付会话。

标准静态码产品签约成功且入口有效后，从部署的交易域名和商户 ID 生成链接及二维码。二维码图片可随时重新生成，无须图片记录。商户主档页仍负责名称、简称和 Logo。合约详情仅引用品牌预览。操作员只能通过既有 Admin 权限和 ProductCenter 签约审计变更业务配置。


## 5. 合约管理动作草案

沿用 Admin → ProductCenter 管理链。以下动作不经 Cashier。公开操作命令只传一次主键，不允许提交完整合约头覆盖服务端状态。

| 动作 | 必要输入 | 结果与拒绝条件 |
|---|---|---|
| 首签 | merchantId、productId、planVersionId、允许覆盖的参数、requestKey | 新建合约头和独立版本 1，双键冲突返回已签约，禁止隐式续签 |
| 追加版本 | contractId、baseRevision、expectedGeneration、方案版本、参数差异、有效期、requestKey | 校验基线后解析完整快照，锁内分配版本号并保存。不同请求并发使用过期代次时拒绝 |
| 启用指定版本 | contractId、targetRevision、expectedActiveRevision、expectedGeneration、requestKey | 首次启用时前任为空。目标必须已签署且满足发布、时效及产品条件；禁止把历史版本直接重新设为当前 |
| 查当前版本 | merchantId、productId | 返回合约 ID、当前版本、代次、状态及生效窗口。无有效版本不降级查询历史 |
| 查版本历史和差异 | contractId 与分页参数；对比时指定两个 revision | 按版本倒序，返回签署与启用记录、参数来源及变动。不同合约间不能混用版本号 |

首次签约、追加、启用与状态变更均有独立的幂等动作标识。追加版本即更新合约头 generation 以串行化管理写入，但不修改 activeRevision。待发布和生效是两个不同事实。generation 不能用作版本号，也不能仅因 generation 变化就判定旧订单失效。
