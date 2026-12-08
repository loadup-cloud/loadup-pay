# LoadUp Pay 交易入口收口与退款域迁移实施方案

2026-12-08。Acquire 是唯一的公开交易受理入口，负责交易单据与资金意图。Payment 作为内部系统接受支付和退款指令，负责渠道执行与状态收敛。Realtime 提供商户端和管理后台的交易查询。退款由商户提交后直接执行，本期不设审批。接口、权限和路由一次切换，以 PostgreSQL 空 schema 为基线。

## 1. 能力归属

### 1.1 Acquire 收单域

| 能力 | 归属说明 |
| --- | --- |
| 收单生命周期 | 创单、主动关单、超时自动取消、订单状态推进，维护应收、已付和付款占用。请求关单时由 Payment 执行相关渠道关单 |
| 业务防重与幂等 | 按商户和商户订单号防重，校验金额等业务参数。退款按商户和商户退款号幂等 |
| 收银台和支付方式选择 | 根据商户配置、冻结产品条款及 App、H5、小程序等终端环境生成可用支付方式，接受买家对支付方式的选择 |
| 资金编排与组合支付 | 决定订单拆分、各付款分配的金额、优惠或积分抵扣、优惠券核销和混合支付顺序。外部渠道的资金指令交给 Payment |
| 售后与退款业务 | 校验原订单及商户归属、退款窗口、可退上限和原路退回规则。保存退款业务主单、业务子单和原付款分配，预占及结转退款余额 |
| 清结算与分账前置意图 | 按订单冻结分账规则、手续费承担方和相关商业快照，向后续清结算提供可信交易凭据 |

### 1.2 Payment 支付域

| 能力 | 归属说明 |
| --- | --- |
| 支付流水和渠道执行记录 | 生成支付流水 ID、付款尝试及唯一的渠道请求号。对退款指令保存独立的渠道执行记录及渠道退款号，管理每次渠道交互的状态 |
| 支付路由 | 在 Acquire 已选择的支付方式及合约允许的范围内选择底层通道，冻结渠道、商户绑定和凭据版本。费率、健康度、渠道限额属于底层路由决策。原路退款沿用原付款的冻结渠道 |
| 渠道协议 | 在现有渠道模块内管理厂商报文、参数映射、加签验签、加解密及错误语义转换 |
| 资金指令执行 | 复用 `ChannelPaymentFacade` 执行预下单、付款、关单及原路退款，使用已登记的原请求号查证和恢复 |
| 回调与主动查单 | 接收 Acquire 转交的原始渠道通知，完成验签、必要的主动查证、渠道执行状态更新及协议 ACK。使用现有 Task 与恢复机制处理超时、掉单和回调重投 |
| 渠道账单与渠道级对账 | 下载渠道账单，按原渠道流水与本地支付、退款执行记录核对交易状态和金额，留存证据和差异 |

Realtime 按商户范围展示订单、付款、退款业务主单、退款明细及累计已退金额。Admin 验证后台权限并代理交易查询及现有 Payment 恢复操作。渠道配置从内部运维接口调用。配置和恢复属于管理入口，收单和退款等商户交易统一进入 Acquire。

本期交付交易入口收口、退款业务单与渠道执行记录拆分、投递与查询切换。营销、积分和余额组合支付、智能路由扩展、新渠道接入、分账与清结算执行，以及渠道对账扩展，本次明确归属，作为后续实现范围。 [Acquire 架构](../loadup-pay-acquire/ARCHITECTURE.md) · [Payment 架构](../loadup-pay-payment/ARCHITECTURE.md) · [本地渠道契约](../loadup-pay-payment/loadup-pay-payment-channel/ARCHITECTURE.md)

## 2. 单据、标识和事实归属

| 数据 | 唯一权威来源 | 内容 |
| --- | --- | --- |
| 原收单订单和付款分配 | Acquire | `orderId`、商户订单号、应收和已付、付款占用、原合约及支付方式 |
| 付款流水与付款尝试 | Payment | `paymentId`、尝试 ID、渠道付款请求号、实收金额及渠道交易号、冻结绑定和付款证据 |
| 退款业务单及每笔退款分配 | Acquire | `refundRequestId`、商户退款号、原因、申请主体、退款金额和业务状态。每个 `refundAllocationId` 对应一笔原付款和已冻结的退款分配金额 |
| 渠道退款执行记录 | Payment | `refundExecutionId`、关联的 `refundAllocationId`、原付款与尝试、渠道退款请求号、已核验的渠道状态、金额和证据 |
| 可退额度与汇总 | Acquire | 每笔成功付款的实收、累计已退、退款预占和可退余额，以及订单级累计金额 |
| 商户和后台查询 | Realtime | 按来源及版本推进的业务查询投影 |

上游使用的 `outTradeNo` 映射为 Acquire 的商户订单号。支付宝 `out_trade_no` 等渠道字段由 Payment 用自己的渠道付款请求号填写。Acquire 独立生成退款业务号和退款分配 ID，Payment 以分配 ID 做执行幂等，生成并持久化自己的渠道退款请求号。支付宝 `out_request_no` 等字段使用该渠道退款请求号。

以已付 ¥1.00 并全额退款的订单为例，Acquire 原订单仍记录 `PAID` 和原始已付 ¥1.00。退款业务单为 `SUCCEEDED`，累计已退 ¥1.00，退款预占与可退余额均为 ¥0.00。Payment 保存原付款成功事实及原路退款执行成功凭据。

## 3. 接口和权限

所有公开交易接口沿用现有 POST JSON 和统一响应结构，渠道通知按各自协议收发。以下为目标路径和新增权限。

| 用途 | 目标路径 | 权限与处理 |
| --- | --- | --- |
| 商户下单、付款及关单 | 现有 `/api/acquire/orders/**`、`/api/acquire/payments/**` | 验证商户、订单归属及对应交易权限 |
| 收银台 | 现有 `/api/cashier/**` 和 `/checkout` | 使用原订单绑定的收银台会话能力 |
| 商户发起退款 | `POST /api/acquire/refunds/create` | 具有 `pay:acquire:refund:create` 的商户身份 |
| 内部渠道退款执行受理 | `POST /api/internal/v1/payment/refund-executions/accept` | Acquire 的 SERVICE JWT，核验 audience、sub、service_id 和 `pay:payment:refund-execution` |
| 内部渠道退款结果读取 | `POST /api/internal/v1/payment/refund-executions/detail` | 仅向受信 Acquire 服务提供绑定退款分配的执行结果，使用同一执行能力权限 |
| 内部退款执行结果投递 | `POST /api/internal/v1/acquire/events/refund-execution` | Payment 的 SERVICE JWT 和 `pay:acquire:refund:execution-outcome`，按原分配及源事件版本落账 |
| 公网付款、退款回调 | `POST /api/acquire/channel-callbacks/{endpointRef}` 及 `/{endpointRef}/refund` | Gateway 路由到 Acquire。Acquire 原样转交 Payment 的固定内部回调接口 |
| 商户退款查询 | `POST /api/realtime/trades/refund-requests/detail`，子单用现有 `/api/realtime/trades/refunds` | 复用商户交易查询权限，按认证身份确定商户范围 |
| 后台查询与渠道配置 | Admin `/api/trades/**`，新增 `/api/trades/refund-requests/detail`。退款渠道执行恢复复用 Admin 的 Payment 恢复代理 | 复用 UPMS 数据权限及操作员审计。以来源域的持久任务恢复业务指令和渠道结果投递 |

公开退款请求字段为 `orderId`、`merchantRefundNo`、正整数人民币分 `amountMinor`、`reasonCode`。商户和申请人从认证上下文取得。受理响应返回 `refundRequestId`、`orderId`、`merchantRefundNo`、`currency`、`amountMinor`、`state`、`succeededMinor`、`failedMinor`、`unknownCount` 和 `sourceVersion`。相同商户退款号与相同业务参数重试时返回原退款申请的最新状态，参数变化返回幂等冲突。

内部执行命令至少包含 `refundAllocationId`、`refundRequestId`、`orderId`、`paymentId`、`payeeMerchantId`、`amountMinor` 和 `currency`。Payment 复核可信服务身份、原成功付款与收款方、币种和固定金额。渠道身份、原交易号、绑定和凭据由 Payment 从冻结记录取得。结果事件包含原指令标识、执行 ID、执行版本、金额、证据 ID 和已查证状态。退款上限和累计退款统一由 Acquire 管理。

## 4. 退款事务与状态收敛

1. **付款确认建立退款额度。** Payment 发布可信成功付款事实。Acquire 在更新付款分配和原订单已付额的同一个事务里，按付款 ID 创建一次可退额度，初始额度等于该笔实收。重放成功事件时按付款证据和版本确认同一记录。若支付已成功但 Acquire 尚未落账，退款入口返回可重试的未就绪结果。
2. **Acquire 受理并预占。** 按固定锁顺序核对原订单、原合约、退款期限、部分退款政策及每笔成功付款的可退余额。每笔付款的余额等于成功实收减累计已退和退款预占。在一个事务里保存退款主单及业务分配、预占余额，并登记向 Payment 提交指令和投递初始查询快照的任务。
3. **Payment 幂等登记执行。** Acquire 在事务外按原分配 ID 投递。Payment 按分配 ID 唯一登记执行记录和任务，同一请求返回原执行记录，参数冲突拒绝。执行记录保存原付款渠道和冻结绑定，生成固定渠道退款请求号。由 Payment 的持久化任务在事务外发起退款。
4. **Payment 查证渠道结果。** 处理中或未知时保留原执行身份，用同一渠道退款号回查或按原渠道幂等规则恢复。可验证的成功或明确未退款证据写入执行记录，并在同一事务登记向 Acquire 投递结果的任务。
5. **Acquire 应用结果。** 验证来源、分配、证据、金额和币种，按执行版本及投递回执幂等处理。成功时将本笔预占结转为累计已退，持久证据表明明确未退或未执行时释放预占，未知时继续占用。主单根据各退款分配结果推进至 `SUCCEEDED`、`PARTIAL_SUCCEEDED` 或 `FAILED`。同事务登记 Realtime 快照、额度恢复、费用调整与商户通知任务。
6. **分别恢复交接与资金执行。** 通信超时后 Acquire 重投同一分配或读取原执行记录。Payment 按原渠道退款号恢复资金执行。结果投递故障通过原任务重投，Acquire 凭已保存的执行 ID、来源版本与证据避免重复结转金额。

具体渠道适配器继续依据厂商协议核实退款结果。例如，支付宝以原交易号和同一 `out_request_no` 主动查证，并核对已验签响应中的 `REFUND_SUCCESS` 和退款金额。 [Acquire 退款受理](../loadup-pay-acquire/loadup-pay-acquire-app/src/main/java/io/github/loadup/acquire/app/service/RefundBusinessService.java) · [支付宝退款适配](../loadup-pay-payment/loadup-pay-payment-channel/src/main/java/io/github/loadup/payment/channel/alipay/AlipayRefundAdapter.java)

```mermaid
sequenceDiagram
    participant M as 商户
    participant A as Acquire
    participant P as Payment
    participant C as 支付宝沙箱
    participant R as Realtime
    P->>A: 投递可信付款成功事实
    Note over A: 确认已付款并建立可退额度
    M->>A: 提交退款申请
    Note over A: 保存业务单及分配并预占余额
    A-->>M: 返回退款业务单 ID
    A->>P: 投递固定退款分配
    Note over P: 幂等登记退款执行和渠道退款号
    P->>C: 执行原路退款并查询结果
    C-->>P: 返回可验签的退款结果
    P->>A: 投递已确认的执行结果
    Note over A: 推进业务状态并结转余额
    A->>R: 投递退款业务和汇总快照
    M->>R: 查询退款结果
```

## 5. 回调、网关与下游切换

### 5.1 回调与公网路由

Gateway 将付款及退款回调统一指向 Acquire 的单独 POST 路由，沿用当前 64 KiB 请求上限和 15 秒网关时限。Acquire 保留原始请求体、媒体类型及验签需要的多值头，通过 `pay:payment:callback:receive` 访问固定的 Payment 内部端点。租户上下文从可信部署配置或可信入口取得。

Payment 根据 `endpointRef`、原交易标识及冻结绑定完成验签和必要的主动查证，提交渠道执行结果后生成原生 ACK。Acquire 回传 HTTP 状态、媒体类型和协议正文。后台投递继续把已提交的结果送到 Acquire 财务事务。通道调用超时或内部不可用时，回调返回渠道允许的失败或可重试响应。

同步更新支付宝 H5 的 `notify_url` 与其他渠道对应通知地址。删除公网直达 Payment 的 HTTPRoute 及旧退款 API。Payment 保持内部 Service，NetworkPolicy 允许声明的内部调用和监控入站。Admin 提供现有 Payment 恢复代理，渠道配置仅开放受信内部运维访问。普通商户交易请求进入 Acquire，交易查询进入 Realtime 或 Admin 的查询代理。 [当前网关模板](../deploy/gateway/templates/routes.yaml) · [网络策略](../deploy/NETWORK_POLICY.md)

### 5.2 数据与事件切换

| 模块 | 目标改动 |
| --- | --- |
| Acquire | 在 PostgreSQL 初始迁移中落地 `refund_request`、`refund_allocation_plan`、`payment_refund_capacity` 和 `order_refund_summary`。在业务分配记录执行 ID、版本与终态证据，用固定任务业务键关联付款事实 |
| Payment | 复用现有退款渠道执行、查证和证据逻辑，将 `refund_order` 表限定为渠道退款执行记录，以退款分配 ID 唯一关联 Acquire，保留对应回执、资金证据及恢复任务。清理退款业务主单、可退余额和累计汇总的旧表及应用逻辑 |
| Realtime | 新增退款业务主单投影 `trade_refund_request_projection`，退款分配及汇总随主单由 Acquire 发布，付款投影继续由 Payment 发布。按投影类型验证来源服务。较旧版本不得覆盖更新版本，同版本根据内容摘要判定重放或冲突 |
| LimitCenter | 由 Acquire 发布已应用的退款结果触发额度恢复。以 Acquire 提供的已应用退款证据恢复额度，将其与原付款确认记录核对。沿用原额度规则、退款证据关联与幂等回执 |
| Admin | 交易查询通过 Realtime，Admin 按配置商户及 UPMS 权限过滤。Pay 运维任务重排使用现有服务操作接口，退款业务投递走 Acquire 的 Task 重试 |
| 渠道账单及取证 | Payment 从支付与退款执行记录构建渠道核对依据，Acquire 提供退款业务事实和已退金额给订单级取证调用方。使用渠道执行 ID、退款分配 ID 和原付款 ID 关联两侧证据 |

Realtime 可按 `refundRequestId` 或 `merchantRefundNo` 查询主单，退款分配继续按退款请求 ID 分页。退款投影可能晚于受理响应，商户页面可先展示受理响应，再按原请求号查询。订单和子退款的查询记录由同一来源按已有投影机制可靠投递。 [Realtime 查询契约](../loadup-pay-realtime/loadup-pay-realtime-client/ARCHITECTURE.md) · [当前额度恢复服务](../loadup-pay-limitcenter/loadup-pay-limitcenter-app/src/main/java/io/github/loadup/limitcenter/app/service/LimitRefundService.java)

## 6. 实施顺序

| 顺序 | 工作 | 完成条件 |
| --- | --- | --- |
| 1 | 拆分退款业务及执行契约 | 定义业务单、分配和执行记录的标识及字段。完成 Acquire 到 Payment 的执行命令和 Payment 到 Acquire 的结果契约。确定独立的路由、JWT scope 和事件来源 |
| 2 | 建立两侧持久化与事务 | Acquire 基于成功付款事实建立可退额度，完成退款受理、预占及业务结果应用。Payment 接入执行去重、渠道提交、查证、落证和任务恢复 |
| 3 | 切换读模型和其他消费者 | 迁移 Realtime 的退款数据来源，补主单详情接口。切换费用、通知、额度恢复、业务取证和后台查询或恢复调用方 |
| 4 | 收口公开与内部网络入口 | 开放 Acquire 退款接口和回调入口，关闭 Payment 的公网路由及旧商户退款权限，同步 OAuth 注册、渠道通知地址和网络策略 |
| 5 | 空库切换与沙箱验收 | 同步修改受影响的应用初始迁移及权限种子，从空 schema 初始化。生成部署 SQL 并通过校验，部署完整目标版本后新建测试订单 |

更新适用的迁移快照和校验锁。部署 SQL 使用 `python3 scripts/export_deploy_sql.py` 生成，再以 `--check` 校验。验收失败时保留现场，查询有未明结果的原渠道交易和退款请求号后修复。 [部署 SQL](../deploy/sql/README.md) · [配置与发布](../deploy/CONFIGURATION.md)

## 7. 验收标准

| 场景 | 通过条件 |
| --- | --- |
| 空库与访问隔离 | PostgreSQL 空 schema 可初始化。商户通过 Acquire 办理交易。通过 Realtime 或 Admin 查询。旧 `/api/payment/**` 公网路径失效，Payment 仅接受授权内部调用 |
| 真实付款与额度建立 | 用支付宝沙箱新订单付款。Acquire 入口收到真实回调并取得 Payment 的原生 `success` ACK。Payment 留有验签后的生效记录，Acquire 订单自动 `PAID`，同事务建立 ¥1.00 可退额度。成功事实重投后额度一致 |
| 真实全额退款 | 从 Acquire 对该订单发起 ¥1.00 退款。核对业务单、业务分配、Payment 渠道执行记录和支付宝 `out_request_no`。Payment 验签查单记录 `REFUND_SUCCESS`、¥1.00，Acquire 自动更新为 `SUCCEEDED`，累计已退 ¥1.00、预占和可退额均为 ¥0.00 |
| 幂等、并发与恢复 | 同商户同退款号重试返回同一业务单，同分配指令重投使用同一渠道退款号。并发申请总额受 Acquire 可退额度约束。渠道超时保留占用，从原执行恢复后仅应用一次结果 |
| 下游读与费用 | Realtime 与 Admin 的业务单、明细和退款汇总与 Acquire 一致。权限及串户检查通过。费用、通知和额度恢复重复投递保持幂等 |
| 回调安全 | 付款与退款回调按支持的渠道验证原始报文转发、无效签名拒绝、重复 ACK 和业务去重。支付宝退款终态用签名主动查单验收 |

记录目标版本、订单 ID、退款请求和分配 ID、渠道执行与退款请求号、Evidence ID、各阶段状态和金额。按实际结果记录验收，构建遵循仓库定向 `mvnd clean` 约定。 [部署验收清单](../deploy/ACCEPTANCE.md)


## 8. 支付宝沙箱验收记录

2026-12-08（Asia/Shanghai）。在 OrbStack 的独立 PostgreSQL 数据库与当前代码镜像上验证。Acquire、Payment 和 Realtime 的初始化 SQL 在 PostgreSQL 空 schema 执行通过，部署 SQL 通过生成一致性检查。当时的双库（PostgreSQL/MySQL）脚本与 18 份导出记录已随 Pay 固定 PostgreSQL 失效。153 个定向单元测试通过。

| 项目 | 结果 |
| --- | --- |
| Acquire 订单 | `20261208010000000000000000000002` 下单 ¥1.00，最终 `PAID`，原始已付 ¥1.00 |
| Payment 付款 | `20261208010000000000000000000011`。支付宝沙箱交易号 `2026120822001490370509967454`，浏览器显示已支付 ¥1.00 |
| 付款异步通知 | 首次真实回调因沙箱实例未绑定回调端点返回 400。补齐绑定后，原始签名通知经 Acquire 入口重放，Payment 验签与查证并记录 `CALLBACK / APPLIED`，回传 `HTTP 200 success`。Acquire 随后自动更新为 `PAID` |
| Acquire 退款主单 | `20261208010000000000000000020016`（商户退款号 `REFUND-BOUNDARY-FULL-01`），业务分配 `20261208010000000000000000020017`，最终 `SUCCEEDED`，成功 ¥1.00，失败 ¥0.00 |
| Payment 渠道退款执行 | `20261208010000000000000000040011`，支付宝退款请求号 `721aded97f875daf5d729334cad13b41`。已验签主动查单返回 `REFUND_SUCCESS`，实退 ¥1.00，渠道退款时间 21:54:21。Payment 的 `QUERY_RESPONSE / APPLIED` 证据 ID 为 `20261208010000000000000000040018` |
| Acquire 余额与 Realtime 查询 | 已退 ¥1.00，预占与可退均 ¥0.00，原单 `PAID`，净收 ¥0.00。Realtime 按退款主单 ID 或商户退款号查到同一结果，越商户范围查询被拒绝 |
| 幂等与入口 | 相同请求返回原退款主单。相同商户退款号改金额被拒绝，另一个退款号超出可退余额也被拒绝。支付网关上的旧 Payment 退款路由及 Payment 内部执行路由均返回 404，无效签名收到支付宝协议的 `failure` |
| 额度恢复投递 | 修正 Acquire 出站服务身份后，重排同一额度恢复任务，LimitCenter 验证累计退款 100 分。沙箱冻结策略返回 `NO_ACTION`，额度恢复量为 0 |
 
本次查询运行验收使用商户端 Realtime 权限。Admin 查询代理随代码更新，后台登录流程、并发多笔部分退款及其他支付渠道仍需单独运行验收。
