# Payment 恢复与运营规则

## 受理执行和交付边界

accept 提交付款、门禁、恢复任务与快照，由后台恢复任务发起渠道扣款。原恢复任务创建 attempt、在事务外获取额度许可，以 Y2 的唯一 ticket 进行首次提交，再由 Y3 应用可信观察。SUBMITTING 后的恢复沿原请求查询/关闭，超时不构成未收款证明。H5 交互动作本身不产生成功事实。

发起风控咨询前在原 attempt 持久化咨询标记，以 attempt ID 作为下游幂等键。远程决定返回后先保存决定，再准备额度。关单保留咨询标记与已知决定，风控结果投递用原键恢复仍未记录的决定。风控提供方须对同一咨询键的并发和重试返回同一决定与引用。

渠道成功时间保留原精度。整秒成功结果可以与微秒级受理时间处在同一秒，快照、资金证据与交易投影遵守同一规则。

付款终态、Acquire 落账、LimitCenter 结算、退款通知与 Realtime 投影各有独立完成条件。付款与退款业务事实由本地订阅配置分发。完整付款证据可用于支持该类型的终态消费，退款最新累计读取与旧冻结载荷查证继续按消费端规则处理。

## 从受理到结果交付

```mermaid
flowchart TD
    Accept["受理请求"] --> Save["提交付款、门禁、任务与快照"]
    Save --> Worker["原恢复任务建立 attempt"]
    Worker --> Permit["事务外取得额度许可"]
    Permit --> Check{"渠道复核和锁内时限检查通过"}
    Check -->|否，确认未提交| Reject["封禁付款并登记未收款证据"]
    Check -->|是| Ticket["持久化唯一首次提交权"]
    Ticket --> Ready{"本地提交准备"}
    Ready -->|明确拒绝，原票据仍有效且无已发布动作| Reject
    Ready -->|通过| Submit["在事务外请求渠道"]
    Reject --> Delivery
    Submit --> Observe{"是否取得可信观察"}
    Observe -->|未知| Retry["按原请求进行查询或关闭"]
    Retry --> Observe
    Observe -->|可信| Fact["事务内应用资金事实"]
    Fact --> Delivery["各目标独立交付与确认"]
```

提交前的本地拒绝由原提交者处理。微信和支付宝首次请求在读取凭证、编码或签名阶段明确失败时可登记未提交证据。微信 V3 只在发送前的签名回调中识别签名失败。请求发送后出现的同类错误仍须查证。额度许可后复核渠道参数，在付款锁内按渠道整秒精度再次检查截止时间。若已取得首次提交权，只有明确的 `ChannelSubmissionRejected` 才会触发再次锁定。核对付款、原尝试、执行轮次、冻结请求、SUBMITTING 状态和动作缺失后，封禁付款并在同一事务中更新尝试、付款、金融事件和快照。Acquire 和 LimitCenter 沿原有幂等路径释放金额和额度。无法确认、网络超时或进程中断后不重建提交票据。支付宝直连 H5 的签名链接只在本地生成，锁内确认从未发布动作且已不足 60 秒时直接关闭，已发布动作仍需渠道证据。

## 支付输入与历史数据

payment_input 到期后仍用于幂等与关闭核对。仅当付款有终态证据或未受理且已封禁并持有关单证明，独立维护批次才可清除密文。redacted_at 非空时密文必须为空，此后即使时钟回拨也视作过期，禁止绑定、解密与重新生成输入。保留摘要和绑定记录。执行方式见[维护手册](../deploy/sql/README.md#过期支付输入)。

UnknownRecoveryReaderImpl 按 first_unknown_at、id 分页，付款和退款分别以未决状态作为部分索引条件。PaymentCaptureReaderImpl 以渠道和账户范围选择成功窗口与最早未决提交。索引只改变访问路径，原有无收款证明和退款受理证据判断不变。参见[执行计划采集](../deploy/sql/README.md#执行计划与索引)。

## 当前业务轮询

付款与退款使用同一个纯领域 RecoveryPollingPolicy，配置由 payment-app 的 RecoveryPollingConfiguration 注入。
只有正常执行后仍未终结的分支计算新 dueAt，游标更新与 native successor 仍在原本地事务一起提交。
轮询策略不得改变状态机、锁序、原请求身份、Y2 提交权、金额或占用。

Acquire 按 FIFO 预占并发送退款分配。Payment 按分配 ID 受理一笔渠道执行并生成固定渠道退款号。每笔执行有独立游标、Task、退避和失败重试。执行记录及首个任务同事务提交。

微信退款首提及原号恢复提交保留微信退款号和同步成功信号。同步成功仍需查单确认，期间禁止按关闭结转。收到退款号后，后续恢复只查原单。
微信退款先在执行行锁下保存已验签通知，提交后查原单，结果入账时重新加同一把锁。恢复任务读取到通知或待确认的关闭证据后只查单，
不再走查无记录时重新提交的路径。通知按状态去重，待确认的关闭查询单独留存，后续同一响应仍可在关闭通知到达后生效。

| 微信退款证据 | 非终态执行的处理 |
| --- | --- |
| 成功查单，退款号一致且无关闭通知或隔离记录 | 按原流程唯一认领并结转成功 |
| 关闭查单和已验签关闭通知的退款号一致，且无冲突 | 结转失败，Acquire 据此释放占用 |
| 关闭查单缺少关闭通知 | 转 UNKNOWN 并保留占用。若有成功通知则记录冲突，允许后续同号成功查单收敛 |
| 终态通知相互矛盾、关闭通知与成功查单冲突、退款号不一致 | 留存冲突，暂停自动结转，人工核对 |

已结转的终态不会被迟到的相反证据覆盖。通知本身不能触发退款成功或释放余额。

年龄分别取付款 initiatedAt / 渠道退款执行 createdAt 到本次锚点，不因 native attempts、generation 或重启重置。
这是原业务存续年龄；首次 UNKNOWN 时间、占用年龄指标仍需另外实现，不能把它们混为一谈。
锚点使用 now 与 previousDueAt 的较晚者，避免时钟回拨把任务排回旧截止之前。

| 参数（loadup.modules.payment.recovery-polling） | 默认 | 范围           |
|-------------------------------------------------|------|----------------|
| initial-delay-seconds                           | 30   | 1..86400       |
| maximum-delay-seconds                           | 1800 | initial..86400 |
| backoff-every-seconds                           | 900  | 1..604800      |
| jitter-percent                                  | 20   | 0..50          |

年龄每增加 backoff-every，名义等待翻倍，在 maximum 饱和；先检查上限再乘倍，不以溢出回到短间隔。
偏移由租户、任务类型、原业务 ID 与当前 generation 确定；相同输入稳定，不消耗额外状态或更换金融幂等键。
窗口为 [max (initial, nominal-spread), min (maximum, nominal+spread)]，spread=nominal*jitter/100，整数秒。
默认新业务 30..36 秒；饱和后 1440..1800 秒。策略只约束该业务的下一次正常唤醒，不声称提供全渠道并发/总请求速率上限。

长期饱和且持续返回未知时，理论正常后继生成量由间隔约束到每笔每天约 48..60 次量级；这只是 86400/间隔 的推算，不是实测存储增长或渠道请求量。
每次推进可包含不止一次外部协议操作，native 失败重试/运营重试另计；并发限制与保留策略不能省略。

配置修改只影响之后登记的后继，不重写既有 executeAt。
所有时间沿用系统本地时区，数据库业务时间为 timestamp(6) without time zone；不更改机器时区或绝对协议时间。

## 恢复任务租约复核边界

付款与退款恢复 handler 在入口重新读取任务最新快照，通过 `RecoveryTaskProtocol.requireClaim` 复核身份、状态、attempts、nextExecuteAt 与 leaseUntil；快照缺失报 SNAPSHOT_INVALID，租约失效或已被接管报 INVALID_STATE 并原样抛出。

两次本地写事务均按业务行 -> 游标 -> 当前代与任务快照复核 -> 队列行加锁的顺序执行：先锁业务行和游标，确认游标仍为当前代（过代直接返回 SKIPPED）且任务快照复核通过，再调用 Framework `TaskLeaseGuard.lock()` 锁队列行，核验原 claim token 与数据库时间下的租约。终态分支、游标更新与后继登记都在该持锁事务内完成，失败整体回滚；guard 加锁或复核失败不视为成功 ACK，不写游标、不提交后继，异常原样传出。

队列锁只覆盖上述短本地写事务，不跨渠道调用持锁；两次事务之间的 `execution.progress` 在事务和队列锁外执行，并以权威任务剩余租约扣除 250ms 本地提交预留作为调用预算，框架也不会自动续租。原生 ACK 另行校验 claim token；应用层复核不替代该保护，金融幂等仍由领域保障。`PaymentResultPersistenceIT` 覆盖付款过期重领、旧令牌和迟到结果。`RefundRecoveryHandlerPersistenceIT` 使用 PostgreSQL 和渠道桩验证退款丢响应或结果事务回滚后，接管者沿原退款号查证且不重复提交。

### 本地部署演练记录（2026-12-15）

环境为 OrbStack `orbstack` / `loadup-pay`，Pay `52a98d1c`，应用镜像 `a02-drill-20261215-1`，本地回环支付宝模拟器；通过网关 `cashier.k8s.orb.local` 以 CA 校验创建订单、付款、退款并投递签名回调。

- **F07 旧进程重启恢复（人工运营重试）**：订单 `...00005`、退款请求 `...00032`、分配 `...00033`、Payment `payment_refund_order ...10011`，渠道退款号 `55e4100e2554e79682049cd82481a389`。模拟器丢弃首次退款响应后终止 Payment Pod；新 Pod 沿原退款号先进入 UNKNOWN，不重复提交渠道。自动恢复因本地模拟器当时未实现 `alipay.trade.fastpay.refund.query` 耗尽尝试，补齐模拟器后通过 Payment 运营重试接口（`requestKey=f07drillca04aaa9bdfb19ff`）完成查证，状态 UNKNOWN→SUCCEEDED，模拟器退款提交计数为 1，Acquire/Realtime 终态一致。LimitCenter 回执为 `NO_ACTION`（本地 `alipay-sandbox-limits` 策略为 `NO_RESTORE`），未验证实际额度归还；遗留一条 F07 前序 `pay.payment.collection.progress` FAILED 任务 `...00014.1`。
- **F08 多 Pod 接管（租约到期）**：临时将 Acquire 扩到 2 副本并以 `ACQUIRE_TASK_LEASE=PT3S` 发布，持有 `payment_refund_order` 表级 `ExclusiveLock` 使 `pay.acquire.refund.dispatch.v1` 的 Payment 受理调用阻塞。订单 `...30002`、退款请求 `...40012`、分配 `...40013`、任务 `...40021`；首副本领取 attempt=1/lease 至 `17:19:01.927`，租约到期后第二副本 `17:19:02.383` 领取 attempt=2，两副本均阻塞。`17:19:02.542` 释放锁后，旧领取的完成被 claim token 围栏拒绝（旧 Pod 指标 `outcome="lease_lost"` 计 1），新领取完成并删除任务；最终退款请求 SUCCEEDED/100，Payment `payment_refund_order ...20091` 唯一、模拟器退款提交计数 1、Realtime 投影版本 3，LimitCenter 回执 `NO_ACTION`（`NO_RESTORE`）。演练后恢复 Acquire 1 副本、`livenessProbe.failureThreshold=3` 并移除临时租约覆盖。
- **前一轮多 Pod 重试接管（对照）**：订单 `...20007`、退款请求 `...20015`、分配 `...20016`；第一副本的 Payment 调用在表锁上触发 8s 读超时失败并退避重投，第二副本接管成功。该轮验证了失败重调度与单次副作用，但未覆盖租约到期旧确认竞争，故不计为 F08 租约到期场景。

未覆盖：同一集群多节点/节点故障与排空、自动渠道恢复（不依赖运营重试）、LimitCenter `RESTORE` 策略的实际额度归还、OS 级暂停/冻结旧 JVM 进程后恢复（本轮以表锁阻塞 HTTP 调用让旧 handler 跨过租约到期，确认旧领取完成被拒，未验证进程冻结）、完整 F01–F09 与生产告警通知链路。本地 NotificationCenter 因既有 schema 漂移处于 CrashLoopBackOff，本次未清库，商户通知链路未验证。

### 本地部署演练记录（2026-12-16）

环境为 OrbStack `orbstack` / `loadup-pay`，部署镜像 `a02-drill-20261215-1`，使用预置 `MERCHANT_APP` 客户端 `alipay-sandbox` 经服务端口转发调用 Acquire `/api/acquire/checkout/create`，未创建真实支付。

- **F01 同键并发与改金额冲突**：商户订单号 `f01-1797394042528122000`，5 个并发同内容请求均返回 `SUCCESS`，订单 `20261216010000000000000000000037`、会话 `20261216010000000000000000000040`、金额 100、状态 `INIT` 完全一致；随后同键将金额改为 101 返回 `ACQUIRE_IDEMPOTENCY_CONFLICT`。只读 SQL 核对 `acquire_order_create_intent`、`acquire_order`、`acquire_checkout_session` 均仅 1 行。该轮未发起付款，未验证付款许可或额度占用。
- **F02 渠道受理后丢弃响应**：商户订单号 `F02-20261216121214-e2db`，订单 `20261216010000000000000000000070`、付款 `20261216010000000000000000000079`、渠道请求号 `0328272878ca47d79a82da46434136a6`；通过收银台启动 ALIPAY H5，模拟器标记收款后对该请求号的 `alipay.trade.query` 持续丢弃响应。只读 SQL 核对 `payment_order=PROCESSING`、`payment_attempt=SUBMITTING`、Acquire 分配 `HELD/100`、LimitCenter 预留 `EXECUTING/100` 且各窗口 `held=100`；模拟器 `paid` 仅 1 条、查询计数 1 且响应已丢弃。放行后沿同一渠道请求号查证成功，`payment_order` 与 attempt 均为 `SUCCEEDED`、分配 `CONSUMED/100`、预留 `CONFIRMED/100`、窗口 `held=0` 且 `used` 增加 100；`payment_action` 与 `payment_attempt` 各 1 条，模拟器 `paid` 仍为 1 条、查询计数 2。该轮为本地 H5 模拟，未做真实扣款、多节点或进程故障；其余 F04–F06、F09 待演练。
- **F03 渠道成功后终止进程再接管**：临时将 Payment 部署的 `PAYMENT_TASK_LEASE` 覆盖为 `PT3S`；商户订单号 `F03-20261216122003-c282`，订单 `...00160`、付款 `...00169`、attempt `...0030018`、渠道请求号 `60d7a7e07738481f8e902993fc9f4b3b`。持有 `payment_channel_receipt` 表级 `AccessExclusiveLock`，模拟器标记收款并观察到 `alipay.trade.query` 计数 1 后，Payment worker 会话阻塞在该表的 `Lock:relation` 查询上（`payment_order=PROCESSING`、attempt `SUBMITTING`、分配 `HELD/100`、预留 `EXECUTING/100` 且窗口 `held=100`，action/attempt 各 1，任务 `RUNNING|1|5`）。强制删除 Payment Pod 并终止旧阻塞数据库会话以回滚旧事务，保持表锁直到旧会话消失；随后任务先变为 `PENDING|1|5`（`TransactionSystemException`），新 Pod 以 `RUNNING|2|5` 接管并沿同一渠道请求号再次查询，模拟器查询计数变为 2、`paid` 仍为 1。放开表锁后最终 `payment_order` 与 attempt 均为 `SUCCEEDED`、分配 `CONSUMED/100`、预留 `CONFIRMED/100`、窗口 `held=0` 且 `used +100`，action/attempt 各 1、回执 1 条，任务完成后删除；演练后移除临时租约覆盖并完成 Deployment rollout。该轮为本地单节点 H5 模拟，未做真实扣款、多节点或网络故障；其余 F04–F06、F09 与多节点环境仍待演练。
- **F04 额度许可提交后中断链路**：临时将 Payment 部署的 `PAYMENT_TASK_LEASE` 覆盖为 `PT3S`。场景 A 使用商户订单号 `F04A-20261216124221-61df`，订单 `...00494`、付款 `...00503`、attempt `...110020`、额度操作 `...110015`、预留 `...000216`、许可摘要 `c8501568...c616533f`；在初始 attempt 提交后持有 `payment_input` 行锁，使 worker 在 LimitCenter 预留与 grant 提交后、最终绑定提交前阻塞。终止前 SQL 核对 `payment_order=PROCESSING`、attempt `INIT/executionEpoch=0`、input `INIT`、分配 `HELD/100`，预留 `EXECUTING/executionEpoch=1` 且仅 1 条同摘要 grant、各窗口 `held=100/1`，action 与渠道回执为 0。强制删除 Payment Pod 并终止旧阻塞数据库会话，保持行锁直到旧 Pod 消失；新 Pod 接管并释放锁后沿原 attempt 进入渠道提交，渠道请求号 `7e6fab2a29e9423dbccf63d57586e6a3`。模拟器标记收款后持续丢弃 `alipay.trade.query` 响应，核对结果未知时 `payment_order=PROCESSING`、attempt `SUBMITTING/epoch=1` 且许可摘要不变、input `BOUND`、action 1、渠道回执 0、预留仍 `EXECUTING` 且无结算回执、窗口仍 `held=100/1`、任务 `PENDING|1|5|HttpCallException`，未释放或重复消耗额度；放行查询后最终 `payment_order`/attempt 均 `SUCCEEDED`、分配 `CONSUMED/100`、预留 `CONFIRMED/epoch=1` 且仍为同一 1 条 grant、1 条 `CONFIRM` 回执、窗口 `held=0` 且 `used +100/+1`，action/attempt/渠道回执各 1，模拟器 `paid=1`、查询 2 次。场景 B 使用商户订单号 `F04B-20261216124242-dea8`，订单 `...00514`、付款 `...00523`、attempt `...120019`、额度操作 `...120014`、预留 `...000228`、许可摘要 `83286ceb...503179e9`、应付截止 `12:44:02 +08`；同样在许可提交后持有 `payment_input` 行锁并终止旧 Pod/数据库会话，同时将 Payment 缩容到 0 副本。截止时间前后核对均保持 `payment_order=PROCESSING`、预留 `EXECUTING/epoch=1` 同一 grant、无结算回执、窗口 `held=100/1`，未知期间不释放。释放行锁并恢复 1 副本后，由明确未收款证据 `...130001` 完成关闭与释放：最终 `payment_order=CLOSED`、attempt `CLOSED/epoch=0` 同证据、input `INIT`、分配 `RELEASED/100`、预留 `RELEASED/epoch=1` 且仍为同一 1 条 grant、门禁 `FENCED` 同证据、仅 1 条 `RELEASE` 回执且无 `CONFIRM`、窗口 `used` 不变且 `held=0`，action 与渠道回执为 0。演练后移除临时部署环境覆盖并完成 rollout，恢复 ConfigMap 默认配置。该轮为本地单节点 H5 模拟，未做真实扣款、多节点、节点故障或进程冻结；其余 F05、F06、F09 与多节点环境仍待演练。
- **F05 Acquire 回执提交后丢失 ACK**：商户订单号 `F05-20261216124859-4c38`，订单 `...00554`、付款 `...00563`、渠道请求号 `338f93055364462ca28932ab679416da`、任务 `...140038`、delivery `...140037`、业务事件 `...140035`。先对 `loadup_acquire.acquire_payment_event_receipt` 持有表级 `AccessExclusiveLock` 并让 Payment 任务处于 `RUNNING|1|5`，再对 `loadup_payment.loadup_task` 行持有 `FOR UPDATE` 行锁；释放 Acquire 表锁使回执提交并返回 ACK 后，Payment worker 阻塞在任务完成行锁（`Lock:transactionid`）。此时 SQL 核对 Acquire 订单 `PAID|100|0|1|0|2`、分配 `CONSUMED/100`、outcome `SUCCEEDED`、回执 1 条（摘要 `8a423224...df7d`），计数 `1|1|1`；Payment `payment_order` 与 attempt 均 `SUCCEEDED`，action/attempt/回执各 1。同一事件重投返回 200 且 ACK 与原回执一致（`orderVersion=2`、`accepted=true`），状态与计数不变；将事件顶层与 `financialEvidence` 的 `amountMinor` 改为 101 后以同 deliveryId 重投返回 `ACQUIRE_IDEMPOTENCY_CONFLICT` 且状态不变。强制删除旧 Payment Pod 并终止旧阻塞数据库会话，释放任务行锁后新 Pod 接管，任务由 `PENDING|1|5|TransactionSystemException` 重投同一事件并完成删除；最终 Acquire 与 Payment 状态、计数保持 `1|1|1`，再次重投仍返回同一 ACK。演练后恢复 Payment 单副本默认配置。该轮为本地单节点 H5 模拟，未做真实扣款、多节点或网络故障；其余 F06、F09 与多节点环境仍待演练。
- **F06 Realtime 暂停后倒序重复投递**：商户订单号 `F06-20261216125205-1210`，订单 `...00594`、付款 `...00603`、渠道请求号 `3f50a050d60248859845e3258d0a6ea6`。先缩容并强删 Realtime Pod，等待旧进程退出后完成付款；核对 Payment 订单 `SUCCEEDED`（成功 attempt 与终态证据均为 `...150030`/`...150035`，版本 2）、Acquire 订单 `PAID|100|1` 且分配 `CONSUMED/100`，此时 Realtime 无该付款投影行。再缩容 Payment 到 0，捕获 3 条 `pay.payment.snapshot.realtime.v1` 待投递任务（版本 0 `INIT` task `...150029`、版本 1 `PROCESSING` task `...150033`、版本 2 `SUCCEEDED` task `...150044`，均 `PENDING|2|5|CommonException`）。恢复 Realtime 后手动按版本 2、版本 1 顺序投递原始载荷：版本 2 返回 `APPLIED`/`projectedVersion=2`，版本 1 返回 `STALE`/`projectedVersion=2`；重复投递两条均原样返回各自 ACK，投影行保持 `SUCCEEDED/sourceVersion=2/contentHash=3b398299...bdd4c8` 不变。恢复前回执各 1 条（版本 2 `APPLIED`、版本 1 `STALE`），恢复 Payment 后任务投递版本 0 也返回 `STALE`，最终投影仍为版本 2 且 3 条回执各 1 条。以商户 `MERCHANT_APP` 令牌调用 Realtime 商户查询得到该付款 `SUCCEEDED/sourceVersion=2/100 CNY/ALIPAY/DIRECT`。该轮为本地单节点 H5 模拟，未做真实扣款、多节点或网络故障；其余多节点环境仍待演练。
- **F09 下游持续不可用至重试耗尽后恢复**：商户订单号 `F09-20261216131420-237c`，订单 `...00698`、付款 `...00707`、渠道请求号 `b8808689c5a04aae904e3102188934dd`。部署镜像 `a02-f09-20261216-2` 并临时启用恢复库存采样（间隔 5s）；通过收银台启动本地 ALIPAY H5 后，模拟器标记收款并对该请求号持续丢弃 `alipay.trade.query` 响应。连续 5 次查询失败（退避重试耗尽）后，任务 `...00160070`（bizId `...00707.1`）进入 `FAILED|5|5|HttpCallException`；期间 Payment 订单 `PROCESSING`、attempt `SUBMITTING/epoch=1`、action 1、渠道回执 0，Acquire 订单 `PENDING`、分配 `HELD/100`、回执/outcome/分配计数 `0|0|1`，LimitCenter 预留 `EXECUTING/100`，Realtime 投影 `PROCESSING/sourceVersion=1`，模拟器 `paid=1`、查询 5 次均被丢弃。运维管理令牌调用 `POST /api/payment/operations/recovery/tasks/failed` 列出该任务（`generation=1`、`businessCurrent=true`、`retryable=true`），`/detail` 返回同任务；以过期 `expectedAttempts=4` 调用 `/retry` 返回 `PAYMENT_VERSION_CONFLICT` 且不写回执。清除响应丢弃后，以操作人 `f09-operator-8e2ab2`、`requestKey=f09-retry-2e212b14f6e5baa3` 重试原任务，返回 `RETRIED` 并生成 1 条审计回执 `...00160072`，同请求重复调用返回同一回执。随后沿同一渠道请求号查证成功：Payment 订单与 attempt 均 `SUCCEEDED`（成功 attempt/终态证据 `...00160066`/`...00160073`，版本 2，action/attempt/渠道回执各 1），Acquire 订单 `PAID|100`、分配 `CONSUMED/100`、outcome `SUCCEEDED`、计数 `1|1|1`，LimitCenter 预留 `CONFIRMED/100`，Realtime 投影 `SUCCEEDED/sourceVersion=2/contentHash=5dce45c3...`，模拟器 `paid=1`、查询 6 次、查询响应丢弃 5 次。采样后 Payment actuator 与 Prometheus 均可查 `loadup_payment_recovery_inventory_failed_count` 与 `failed_oldest_age_seconds` 的 `collection` 序列（采集值含此前遗留 FAILED 任务）；`LoadUpPaymentRecoveryTaskFailed` 规则与用例经 promtool 校验；当时本地栈未加载规则与 Alertmanager，通知送达见下一条 A01 演练。演练后移除临时采样覆盖并完成部署 rollout。
- **A01 恢复告警实际送达与采样中断**：在 OrbStack 本地栈通过隔离 Helm overlay 临时加载 Prometheus 规则、Alertmanager 与集群内测试 webhook 接收器，Payment 临时阈值 30s/45s/600s。用模拟器关闭未付款交易使付款 `...00784`（订单 `...00775`，渠道请求号 `dd29f7c8914a4a41ac30dfca2177ce97`）进入 `UNKNOWN`，`LoadUpPaymentUnknownNeedsReview` firing 通知于 `2026-12-16T05:27:18Z` 送达（`startsAt 05:27:08.072Z`）；随后模拟渠道标记已付并经恢复查询转为 `SUCCEEDED`（版本 3，action/attempt/渠道回执计数 1/1/2），`endsAt 05:28:38.072Z`，resolved 通知于 `05:32:18Z` 送达（延迟来自 Alertmanager 默认 `group_interval`）。保留采样开启并暂停扫描调度使 `initialized=0`，`LoadUpPaymentRecoveryInventoryUnavailable` firing 于 `05:38:18Z` 送达（`startsAt 05:38:08.072Z`）；恢复调度后采样新鲜并初始化完成，`endsAt 05:39:38.072Z`，resolved 于 `05:43:18Z` 送达；中断前后业务快照（订单状态、版本、尝试、动作及回执计数）一致。届时既有遗留 `FAILED` 任务也实际送达了 `LoadUpPaymentRecoveryTaskFailed`（collection/delivery 各 4）。随后以隔离 overlay 临时启用 Alertmanager 与集群内 webhook 接收器，在 Payment 2 副本 5 秒采样下收到带 `cluster="local"` 的 `LoadUpPaymentRecoveryTaskFailed` collection/delivery 首次 firing 通知各 1 条，未按副本重复；演练后恢复默认 Prometheus release、删除接收器并恢复 Payment 单副本与默认关闭采样。未验证生产 Alertmanager/外部通知网络或真实资金渠道。

## 失败重试与资金事实

- 传输/依赖失败继续由原 native 任务 attempts/lease/retry-delay/max-attempts 管理；不是一次新的业务付款/退款。
- 正常查询但结果不确定，保留原状态及占用，提交当前业务 generation 的唯一后继。
- FAILED 表示任务处理失败，不等于付款未收款或退款未发生；运营重试原任务仍须复核原身份/attempts/nextExecuteAt，并与审计同事务。
- 终态依原付款/退款权威证据完成游标；退避策略不能调用 submit、创建 attempt、解封门禁、释放额度或改写金融终态。

付款资金投递使用 `FINANCIAL_DELIVERY`，发往 Realtime 的付款快照使用 `PROJECTION_DELIVERY`。退款执行状态向 Acquire 投递时也归入 `FINANCIAL_DELIVERY`，使用原始 ChannelRefundExecutionDTO 和执行 ID、版本组成的业务键。新受理微信 H5 时必须提供已准备的场景输入引用，历史受理按原摘要回放。
两类投递均以原生任务 ID 查看和重试。Payment 按类别锁定原任务并校验观察值，重排原任务与审计回执同事务提交。
Realtime 重放使用原始载荷和 delivery ID，接收端按来源版本及投递回执处理重复和过时事件。付款快照、结果投递、渠道退款结果投递及额度结算确认/释放的 outbox 调用预算均取剩余任务租约扣除 250ms 本地提交预留；剩余租约不足时不发起 HTTP，任务按依赖不可用退避重投。付款与退款恢复的进度查证、对账采集的渠道源读取以及风控结果的查证与确认同样受剩余任务租约预算约束，其中对账采集再取政策读取超时上限，风控查证与确认共享一个总截止时间。

运营详情使用只读快照，retry 重新加锁校验；这不授予绕过预检或人工注入成功事实的能力。
不提供手工资金记账、查询结果伪造或无证据释放入口。

## 渠道恢复并发

统一 ChannelPaymentFacade 在原路由/租户/绑定/能力检查后，以标准 Bulkhead 保护
query/recover/close/queryRefund/recoverRefund。
`loadup-pay-payment-channel` 引入 LoadUp ResilienceRegistries。Payment 基础设施调用渠道 SPI，
bootstrap 随基础设施加载同一个 JAR 中的公共策略、支付宝和微信自动配置。
应用层和领域层使用 [Payment 内部执行模型](loadup-pay-payment-execution/ARCHITECTURE.md) 与 Payment 自己的 Gateway。
每个 Channel 共用一个 payment-channel-recovery-<channel> 实例，部署配置默认各 16、等待 0ms；非零等待在装配时拒绝。
使用原生许可/释放，满额在 Provider 前抛 CHANNEL_RECOVERY_BUSY，finally 归还名额，不创建线程池或任何新的金融请求。

该限制覆盖单次 Provider 恢复操作，其中可能有多步外部 IO；不是逐 HTTP 请求 QPS 限制。只有同 JVM 的调用共享；多个副本的预算不能当作一个集群配额。
传输或依赖故障走原任务重试，退款执行可以进入 UNKNOWN。Acquire 保留该分配的退款预占，直至收到明确终态。
Core binder 提供原生 Bulkhead 指标绑定源码，尚无运行观测，不能当作 UNKNOWN 金额/年龄等业务指标已完成。

首提 submit/submitRefund 不纳入该恢复预算，避免在 Y2 已赢得且落库后再抛并发拒绝而消耗唯一票据。
首次提交限流必须在其持久化边界前管理名额；不能用通用 Retry 重建票据。validate/canRefund 仍是本地预检。

## 恢复执行指标

RecoveryExecutionMetrics 使用共享 MeterRegistry，不建立私有 SimpleMeterRegistry/backend；没有共享 registry 时业务照常执行。
实际付款/退款任务 handler 外层记录：

| 名称                              | 类型与标签                                                             | 口径                                                              |
|-----------------------------------|------------------------------------------------------------------------|-------------------------------------------------------------------|
| loadup.payment.recovery.execution | Timer，kind=payment/refund，outcome=continued/completed/skipped/failed | 每次 handler 调用一次，耗时包括校验、本地事务、外部推进与后继提交 |
| loadup.payment.recovery.inflight  | Gauge，kind=payment/refund                                             | 当前进程正在执行的 handler 数量                                   |

业务恢复服务返回已提交的 RecoveryHandlingOutcome：继续、推进后完成或无需推进/失去当前代。
标签结果来自固定枚举；异常记 failed 并原样抛出给 native 重试。计数在事务外层，不对每次本地写重试单独加数。
预检发现已有终态或旧代记 skipped，虽可顺便完成游标；这不是资金失败或成功计数。
服务执行结束不等于原生 ACK 成功；原生 lease_lost 等仍由框架自己的 dispatcher 观测。

类型与结果只形成 8 个 Timer 和 2 个 Gauge 身份，不使用任何租户、业务/任务 ID、账户、金额、generation、URL 或异常文本标签。
指标写入的常规 RuntimeException 不覆盖原业务异常，诊断只含固定 kind/outcome 与异常类型；不据指标改写资金或重试。
这些指标是调用流量、耗时及本进程在途量，不是 UNKNOWN 库存、最老年龄、真实 held 金额、FAILED 任务存量或 Task 新鲜度的替代品。

## 存量观测与升级查证

库存分为 UNKNOWN 付款、UNKNOWN 和 PROCESSING 子退款和待查证的 CLOSING 付款。进入 CLOSING 保留首次未知时间，此前没有 UNKNOWN 记录时从关单开始计时。运营列表返回当前状态，指标以 `payment_closing` 标识关单库存。金额为名义金额。采样由后台定期执行，不在 Prometheus scrape 时查库。当前适配通过参数化 Spring JDBC 聚合；退款按首次提交时间、付款按首次未知或关单时间判断 REVIEW/URGENT，缺失、过期或未初始化库存不能伪装为零。

采样同时统计 `FAILED` 的付款恢复、退款恢复及结果/投影交付任务，分别映射固定类别 `COLLECTION`、`REFUND`、`DELIVERY`，导出 `loadup.payment.recovery.inventory.failed.count` 与 `failed.oldest.age`（最老 `updated_at` 年龄）。FAILED 只表示原生任务技术重试耗尽，不等于付款未收款或退款发生；告警只提供只读 FAILED 列表、原任务详情与审计重试入口，不自动改单、释放额度或伪造资金结论。

配置入口为 `loadup.modules.payment.recovery-inventory` 与 `recovery-escalation`，默认库存采样关闭，启用时必须限定可信租户。只读查证和原 FAILED 任务重试不允许人工注入成功事实。详见 [模块接入](README.md) 与 [观测栈](../deploy/observability/README.md)。

## 微信付款码恢复

付款码不生成客户端唤起动作。以原执行的 `submissionStartedAt` 为起点，前 30 秒只查原单。等待期后在下一次恢复中封闭本次付款并查单。
显式关单或提前到期也不得在等待期内撤销。该时间是本地策略，任务调度和渠道响应时间会影响实际处理时间。

首次提交返回成功、已付款或收到已验签的成功通知时，先在原付款锁下保存信号，再查原单取得规范的成功时间。
查单超时不丢弃信号。已有成功信号时不得再发起撤销或释放占用，查单成功须与已知交易号一致。

1. 已确认收款时按原成功流程入账。需要撤销时，先在付款锁下复核执行轮次、绑定、金额、门禁及 `CLOSING`，独立提交 `WECHAT_REVERSE_INTENT`。
2. 事务外发起 V3 撤销。执行者在付款锁内领取发送资格，首次及重发之间至少间隔 30 秒。旧执行者超时后仍可能在途，重试始终使用同一商户订单号。验签及原商户单号核对成功后独立保存 `WECHAT_REVERSE_ACK`。回执持久化后即使查单失败，重启也只复查原单。
3. 撤销回执与复查的无收款迹象 `CLOSED` 共同构成未收款证据，沿用原关单证据和结果事务。单次查无订单、普通关单、单独的撤销回执均不能释放。
4. 如成功先入账，后来的撤销意图校验失败。如撤销意图先提交，收到成功证据则保留冲突，不自动确认收款或释放。
   `REVOKED` 携带交易号和成功时间时单独登记 `CLOSED_WITH_FUNDS_RETURNED` 回执及补偿异常，不生成新的退款额度。
   资金信息不全时保留核对记录。资金冲突需人工对账，不自动发起第二笔退款。

未决结果走原任务有限重试与[人工核对](README.md#微信付款码接入与撤销)。

## 到期查无交易的恢复边界

支付宝付款码、JSAPI 和生产 H5、微信 H5 和 JSAPI 在关单查证时，原付款截止时间已到且渠道明确返回查无交易，适配器将该观察标记为 `PaymentCloseReview`。
Payment 保留 UNKNOWN 和资金占用，提交冲突回执与异常记录。执行层随后抛出 OUTCOME_UNKNOWN，当前任务按原代次有限重试，耗尽后由运维核对并重驱原任务。
普通查询、到期前动作丢失和微信付款码撤销流程不触发此升级。重驱查到成功仍按原交易入账。

## 微信 H5 与 JSAPI 动作恢复

收银台和付款恢复任务共用动作校验，核对原交易身份、金额、执行轮次、支付方式及付款截止时间。以持久化的动作到期时间为准，
H5 最长 5 分钟，JSAPI 最长 2 小时。动作仍有效时只查原单。首次提交与动作落库之间允许 60 秒等待时间，
从原尝试的 `submissionStartedAt` 计算，轮询和进程重启均不重新计时。微信付款码不适用此规则。

恢复任务发现动作已过期或等待期结束后仍缺失时，在付款锁内封闭本次付款门禁并进入 `CLOSING`，防止迟到的响应重新发布动作。
事务提交后由 `PaymentCloseService` 按原绑定、支付方式和请求号查证。已付款按成功入账，待付款尝试关单，
已关闭但缺少回执时沿用关单确认恢复流程。只有明确未收款证据才能触发释放，动作失效本身不产生资金结论。
恢复任务不会重新提交预支付，也不会提前关闭父订单。

## 支付宝 H5 动作与关闭

支付宝直连 H5 在 Payment 内签名生成 URL。URL 只有在动作记录提交后才可返回给买家。执行已标记开始但动作缺失时，在原截止时间内用原尝试重建，保留首条已提交的动作。关单在付款锁和门禁内确认动作从未发布后，可以使用本地未收款证据收尾。已发布动作仍要求原渠道证据。

## 支付宝关单证据与异常恢复

支付宝适配器取得已验签的 `WAIT_BUYER_PAY` 后，同步调用 Payment 的关单前检查。Payment 在独立短事务中按原锁序复核
`CLOSING`、付款门禁、活跃尝试、金额、渠道身份及执行轮次。以尝试、轮次、支付方式和原截止时间标识关单意图，
在 `payment_channel_receipt` 保留首条待付款证据。相同事实可重试，交易号变化记录异常，检查未提交成功不得发送关单。

已保存关单确认时优先重放。若确认丢失，原交易仍待付可再次关单，查到成功则按已收款结转。
查到已关闭或生产直连 H5 到期查无交易时，按尝试和原因去重保存冲突回执及异常，提交后抛出 `OUTCOME_UNKNOWN`，
由原 Task 有限重试，避免持续生成新代次。此时付款仍为 `CLOSING`，不发布未收款终态。后续有效成功证据仍可入账。
[操作与原因码](README.md#支付宝生产关单核对)

## 关单 ACK 独立保存

PaymentCloseService 已接原执行/恢复流程：只有已验证的 NO_COLLECTION/CLOSE_RESPONSE 才保存不可变的原 attempt 关单确认，独立提交后再交
Y3。Y3 失败后的原任务优先应用旧确认，避免把随后模糊的 CLOSED 当成新证据；没有收到或没有保存成功 ACK
时仍不制造未收款结论。独立表、MapStruct、原账户/epoch
约束保持；真实关闭回复丢失、确认写前崩溃和数据库独立提交需运行验收。

## 待验收

其他渠道回调、并发回滚、原任务租约交错、密钥轮换、生产告警通知接收及多副本告警聚合仍需独立场景验证。 [持久化测试说明](https://github.com/loadup-cloud/loadup-pay/blob/main/loadup-pay-payment/loadup-pay-payment-infrastructure/src/test/README.md)

## 渠道退款执行与结果投递

`payment_refund_order` 保存渠道退款执行 ID、Acquire 退款分配 ID、原付款绑定、固定渠道退款号、执行状态及证据。执行受理按 `refundAllocationId` 幂等。Payment 从原付款成功记录取得渠道账号、绑定与交易标识，原路执行退款。持久化首提标记后才发起渠道请求，恢复继续使用原渠道退款号。支付宝签名查单确认金额与 `REFUND_SUCCESS` 后固化终态。

渠道通知由 Acquire 转发至 Payment 内部地址。Payment 按已发布的端点与绑定验签和查证，持久化结果后返回渠道原生 ACK。渠道退款状态变更和 `pay.payment.refund.execution.acquire.v1` 投递任务在同一事务提交。Acquire 收到结果后推进退款业务单、更新余额和费用并发布退款投影。

付款结果和付款快照仍由 `PaymentEvents` 登记投递。

付款结果查询和金融事件共用收款时间校验。Payment 在原付款锁内读取成功尝试和渠道交易凭据，核对身份、金额和终态证据 ID。凭据缺失或不一致时拒绝返回成功结果。 [内部执行契约](loadup-pay-payment-client/ARCHITECTURE.md) · [Acquire 退款账务](../loadup-pay-acquire/ARCHITECTURE.md#退款业务与余额)

微信退款查单 CLOSED 在等待通知期间独立保存经校验的受理时间。历史缺失记录可通过原退款恢复任务再次查单补齐，记录仍保持 UNKNOWN，直到关闭双证据齐全。已阻断的对账采集需用新的请求键重新采集。

内部 merchant-routing 接口复用渠道绑定和路由发布服务。Admin 服务令牌按 binding 的 read、publish、suspend、revoke 及 routing 的 read、publish 分别授权。账户列表按商户及绑定编码关联当前版本，只投影路由元数据。发布按有序规则锁定并检查同商户的有效绑定，新版本不会改写历史方案。
