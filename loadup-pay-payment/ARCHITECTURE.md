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
应用层和领域层使用 [Payment 内部执行模型](#loadup-pay-payment-execution-实现) 与 Payment 自己的 Gateway。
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

付款结果查询和金融事件共用收款时间校验。Payment 在原付款锁内读取成功尝试和渠道交易凭据，核对身份、金额和终态证据 ID。凭据缺失或不一致时拒绝返回成功结果。 [内部执行契约](#loadup-pay-payment-client-实现) · [Acquire 退款账务](../loadup-pay-acquire/ARCHITECTURE.md#退款业务与余额)

微信退款查单 CLOSED 在等待通知期间独立保存经校验的受理时间。历史缺失记录可通过原退款恢复任务再次查单补齐，记录仍保持 UNKNOWN，直到关闭双证据齐全。已阻断的对账采集需用新的请求键重新采集。

内部 merchant-routing 接口复用渠道绑定和路由发布服务。Admin 服务令牌按 binding 的 read、publish、suspend、revoke 及 routing 的 read、publish 分别授权。账户列表按商户及绑定编码关联当前版本，只投影路由元数据。发布按有序规则锁定并检查同商户的有效绑定，新版本不会改写历史方案。

## 工件边界与实现

### loadup-pay-payment-adapter 实现

[`PaymentController`](loadup-pay-payment-adapter/src/main/java/io/github/loadup/payment/adapter/web/PaymentController.java)、[`PaymentChannelCallbackController`](loadup-pay-payment-adapter/src/main/java/io/github/loadup/payment/adapter/web/PaymentChannelCallbackController.java) 将 HTTP 请求、可信身份和成功或失败报文映射到应用契约。内部指令与渠道回调各走所属安全链。普通 Web 管理控制器返回 `SuccessResponse`/`PageResponse`，内部付款、capture、退款执行和恢复运维控制器使用 `@InternalApi` 返回 `ServiceResult`；由宿主配置通用响应头，控制器负责将输入交给 Facade，回调按渠道协议返回。Java Facade 返回 DTO，业务失败抛 `CommonException`。 业务状态与本地事务由应用服务维护。

[本层接入](README.md#loadup-pay-payment-adapter) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-payment-app 实现

[`PaymentAcceptanceService`](loadup-pay-payment-app/src/main/java/io/github/loadup/payment/app/service/PaymentAcceptanceService.java)、[`PaymentExecutionService`](loadup-pay-payment-app/src/main/java/io/github/loadup/payment/app/service/PaymentExecutionService.java) 组合领域规则和 Gateway。受理时持久化付款、门禁与恢复任务。后续分支获取额度许可、提交渠道并应用可信观察。未知结果沿原请求恢复。 HTTP 报文与具体 JDBC 适配分别由外层模块处理。

[本层接入](README.md#loadup-pay-payment-app) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-payment-bootstrap 实现

可执行应用将领域与应用层、Web Controller、运行时持久化和框架组件组合成一个进程。[`PaymentApplication`](loadup-pay-payment-bootstrap/src/main/java/io/github/loadup/payment/PaymentApplication.java) 是启动边界，数据库和服务配置从本模块 [application.yml](loadup-pay-payment-bootstrap/src/main/resources/application.yml) 注入。

Flyway 从 `classpath:db/migration/pay/postgresql/payment` 加载服务自己的迁移，与运行连接共用固定 schema。按业务启用渠道 profile，配置渠道身份材料与依赖方地址。服务使用自身数据库 schema 中的业务表，Task 和 Sequence 建表脚本由 Framework 组件迁移提供。

[本层接入](README.md#loadup-pay-payment-bootstrap) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-payment-channel 实现

支付渠道位于 Payment 的 `loadup-pay-payment-channel`，采用 Mode B（多 Provider 共存）。SPI 定义适配器接口，core 维护不可变注册表，
厂商 binder 处理协议。消费应用（当前为 Payment）维护支付状态和业务约束；统一入口为 `ChannelPaymentFacade`，由上游选择的
channel 和原冻结绑定决定策略。

契约按支付收单语义建模。`ChannelPaymentIdentity` 的 payment/attempt、`PreparedChannelPayment` 的 executionEpoch、
支付宝、微信和银联账户身份和动作类型均属于支付收单语义，新增厂商需要同时扩展 API 表示契约。

#### 包与依赖

Payment infrastructure 依赖 `loadup-pay-payment-channel`。单个 JAR 按职责分为四个包。

| 包 | 职责 |
|---|---|
| `api` | 内部 Facade、Provider SPI 与厂商动作编解码 SPI |
| `core` | Facade 实现、不可变策略注册表、结果核验与恢复并发控制 |
| `alipay` | 支付宝协议、签名验签、凭证及支付、退款和通知适配 |
| `unionpay` | 银联全渠道直连，按绑定修订选择 KMS 签名密钥和固定验签证书 |
| `wechat` | 微信协议、签名验签、凭证及支付、退款、通知和账单适配 |

`core` 和厂商适配器各自依赖 `api`。Payment domain/app 通过自己的执行端口使用 `loadup-pay-payment-execution`。
Acquire 等调用模块依赖业务接口和共享契约。Payment 选择并冻结商户绑定，渠道内的注册表按原渠道分派。

```mermaid
flowchart LR
    P[Payment 选路与绑定冻结] --> G[PaymentChannelGateway]
    G --> F[ChannelPaymentFacade]
    F --> R[Provider 注册表]
    R --> A[支付宝适配器]
    R --> W[微信适配器]
    R --> U[银联直连适配器]
    A --> T[LoadUp HTTP / KMS]
    W --> T
```

#### 设计模式

- **Facade**：`ChannelPaymentFacade` 统一预检、提交、查单、恢复、关单和退款；回调使用独立的 `ChannelNotificationFacade`。
- **Strategy**：每个渠道实现 `ChannelProvider`，通过 `channel()` 声明所属渠道。同一策略处理直连/服务商及商户/子商户差异。
- **Registry**：Spring 收集策略，由 `ChannelStrategyRegistry` 构造不可变 Channel→Provider 映射，支付和通知 Facade
  共用注册规则；相同渠道重复注册即失败。缺少策略或能力时明确拒绝，没有默认渠道或跨账户回退。注册后的映射不随原集合变更。
- **Adapter**：`PaymentChannelGatewayImpl` 只把支付领域调用桥接到 Facade；插件内部的适配器负责厂商报文和协议语义。

##### 动作快照 SPI

`ChannelActionCodec` 是对消费应用的统一门面；core 的 `RegistryChannelActionCodec` 只做注册表分发，不引用任何厂商动作类型。
各 binder 为每个动作实现 `ChannelActionTypeCodec` 并注册为 Bean：

```text
ChannelActionCodec (core registry)
  -> kind / actionType unique
  -> payload size, SHA-256, unknown kind
  -> ChannelActionTypeCodec (binder)
       -> strict JSON + record validation
```

重复 `kind`、重复 `actionType`、未注册 kind 或 codec 返回 null/错误类型都在启动或解码时明确失败。新增厂商只新增 API 表示契约、
binder codec 与 AutoConfiguration，不修改 core 的 switch 或工厂。

##### 自动配置顺序

同一个 `AutoConfiguration.imports` 登记公共逻辑、支付宝、微信和银联四个自动配置。厂商自动配置按各自的 `enabled` 属性注册
Provider 与 `ChannelActionTypeCodec` Bean。core 通过 `ObjectProvider` 收集策略，`ChannelRecoveryConcurrency` 通过构造器依赖
`ResilienceRegistries`。

##### 上游参数与统一调用

例如上游传入 `choice={"channel":"WECHAT","method":"H5"}`，payment 用商户合约与路由规则选定并冻结微信收款绑定，
基础设施调用 `ChannelPaymentFacade.submit(context, request)`，core 从注册表取得 `WechatChannelProvider`。
上游改为 `ALIPAY` 时走支付宝策略，payment 不增加 `if/switch` 厂商执行分支。`method` 是同一渠道内的产品选择，
由对应插件检查支持情况；不支持时明确拒绝。策略集合的注入顺序不决定渠道，选定策略异常也不触发另一渠道提交。

消费应用中账户 DTO、JSAPI 唤起参数及 Facade DTO 属于公开表示契约；它们不能包含厂商 HTTP 调用、签名、
凭证读取或选路执行。包边界测试约束适配器只通过内部 SPI 接入渠道公共逻辑。已有交易的查询、关闭、退款沿原冻结身份调用相同 Facade，
后续上游参数或路由配置变化不改变其原渠道。

账户身份通过多态提供 `channel()`、`accessMode()`、`collectingAccountId()`。支付宝以 sellerId、微信直连以 merchantId、微信服务商以
subMerchantId 表示实际收款主体。payment 根据统一接口计算账户作用域摘要，不按厂商类型分支计算；切换应用或凭证版本不能改变同一实际收款主体的资金唯一性范围。

#### 路由与交易约束

1. 上游指定 `PaymentChoiceDTO(channel, method)`；payment 根据已准入合约的 `routingProfileRef` 获取有序 `bindingCode`
   /接入模式规则，选择商户绑定，冻结 channel、binding revision、账户作用域和支付方式。调用方不能直接指定密钥或绑定版本。
2. 基础设施使用可信租户加载原 revision，构造 `ChannelExecutionContext`；请求不能提供任意渠道 URL 或密钥路径。
3. Facade 按请求原身份的 channel 选择策略，并核验租户、原绑定和账户作用域。付款预检/提交还核验支付方式能力。
4. 插件解析原绑定并处理协议，返回统一观察与可选唤起动作；Facade 核验结果属于原身份和原金额。
5. payment 在本地事务中落状态、证据、动作与 Task。真实渠道调用在本地事务外进行；未知结果保留未知，不能因网络超时换渠道重扣。

渠道绑定发布不维护支付宝/微信白名单，也不把发布成功当成插件可用的证明。类型化账户身份校验 channel 与 accessMode 一致；实际支付预检由
Facade 查找已注册 Provider，并由渠道策略判断支付方式、接入模式及参数。停用或未装配插件时明确拒绝执行。新增渠道的表示契约仍需同步，但无需修改
payment 绑定服务中的厂商条件。

查单、恢复、关单和退款始终使用原渠道和原账户版本。当前商户路由的变更不能重定向在途交易。渠道回调先验签再查证，通过同一结果收敛流程落库。

#### 扩展方式与当前边界

新增渠道时增加厂商包、对应类型化契约和 Provider 自动配置，并在渠道 JAR 的装配清单登记。新渠道不需要修改 Facade
的路由分支。涉及新的公开账户或动作结构时，同步更新 API/客户端 DTO/Facade 和白名单快照编码；这些属于表示契约，不承担支付选路或厂商协议执行。

bootstrap 随 Payment 基础设施加载渠道 JAR。付款、退款和回调均通过 Facade 调用策略。各厂商包负责 HTTP operation、
凭证解析、签名验签和原生 ACK。

通用回调 Controller 不维护厂商签名头白名单，只采集原始 body 和有界、多值 HTTP headers。上限为 64 个头名称、每个名称 8 个值、单值
2048 字符、全部值 16384 字符，body 上限为 65536 字节；超限拒绝，不截断签名字段。ChannelNotificationInput
统一大小写并保留重复值，插件选择自己的协议头并拒绝不允许的重复签名。HTTP headers 始终是不可信输入，不能提供租户、渠道、商户或密钥路由；endpointRef
对应的服务端配置和原交易冻结绑定决定这些身份。原始 headers/body 在诊断输出中隐藏。

支付宝已有付款码/JSAPI、查询、关闭、退款和回调策略源码；直连 H5 源码已补，服务商 H5 待补。微信已条件注册直连/服务商
JSAPI/H5、查询/关闭及普通退款 Provider，支付通知已有原字节验签/解密与 Y3 接线，退款通知也已接独立退款结果流程；V2
付款码已接入首提、查单、撤销及资金冲突登记，异常退回需人工核对。H5 的场景映射、固定 operation 与官方跳转 URL 校验属于微信插件；payment
只传类型化输入和保存统一动作。银联插件实现直连主扫和手机网页支付。当前支持范围与待验收项见各 binder 接入文档。

加密通知的定位阶段需要可信原绑定：Notification Facade 的 identify (context,input) 先获得服务端 endpointRef
固定的上下文；微信在验签/解密后提取订单号，支付宝继续解析自身 form。定位结果只用于寻找原 attempt，后续仍需 target
精确核验及原渠道查询。通知 ACK 携带协议 HTTP 状态，payment Controller 不改写失败为 200。

退款通知在同一 Facade/Provider 中使用类型化 identifyRefund/verifyRefund，不把支付 target 与退款 target 混用。微信协议复用签名/解密后按
refund 资源校验；退款 App 服务只查原计划、验原身份、查原渠道退款并调用既有退款结果事务。原回调控制器复用采集逻辑并增加独立退款路径，不添加业务厂商路由。

#### 恢复舱壁边界

统一 Facade 对恢复、查询和关闭执行 ChannelRecoveryConcurrency，使用 LoadUp ResilienceRegistries 中的标准 Bulkhead。
每个 Channel 一个固定命名实例，付款/退款相关恢复入口共享，不按 businessId/tenant 创建实例。原路由鉴权和绑定检查先执行，满额不能泄露或覆盖其错误。
持有名额的范围是 Provider 操作，finally 释放；没有重试、自动降级或跨渠道 fallback 装饰。
首提 submit/submitRefund 及本地预检不装饰，避免在已持久化的一次提交权后新增拒绝点。前移首提并发准入需另有覆盖 Y2 的设计和验证。
渠道 JAR 引入 Resilience4j 支持。默认装配拒绝缺少 registry 或非零等待配置。
当前只提供单 JVM 恢复并发上限；集群配额、首提准入与 QPS 不在此能力范围，吞吐及公平性需实测。

#### 只读账单来源策略

ChannelStatementFacade/Provider 使用独立 Registry，复用原 ChannelExecutionContext
和不可变账户作用域，不把账单读取作为付款/退款动作。渠道插件拥有申请/下载/验签/校验和，core 复核 scope/摘要；payment
解析原历史绑定并提供受权服务契约。下载不跨本地数据库事务，结果不认定批次完成。当前微信 strategy 返回有界私有原件和来源凭证；File/Transfer
封存与首次有效提交属于 reconciliation，相关接线需运行验收，不复用 MANUAL_UPLOAD
冒充官方来源。详见 [官方来源设计](#loadup-pay-payment-channel-实现)。

支付宝提供独立后端账单 grant 申请及私有原始响应凭证，下载/解析/StatementProvider 尚未实现；不会把 grant 当成
ChannelStatement 结果。现有微信 receipt 的官方 SHA1 字段不能为支付宝伪造，后续须连同
RPC/来源表显式扩展完整性模型。见 [支付宝来源边界](#loadup-pay-payment-channel-实现)。

#### 基础契约归属

`loadup-pay-contracts-payment` 提供 PaymentBrand、AccessMode、PaymentMethod 和 PaymentAmounts。
API、core、binder 与共享词汇的消费方按需直接依赖它，不再从 commons-dto 引入支付词汇。
渠道装配测试覆盖支付宝和微信同时注册。真实渠道的协议与资金链路以部署验收结果为准。

#### 支付宝生产关单

关单前通过同步回调提交已验签的待付款证据，失败即中止发送。关单报错时重新查询原交易，保留原支付方式。
关单路径对 `TRADE_CLOSED` 区分是否带付款时间，对生产直连 H5 到期的 `ACQ.TRADE_NOT_EXIST` 单独标识。
这些查询仍为 `UNKNOWN`，触发 [Payment 异常核对](README.md#支付宝生产关单核对)。普通查单不发起关单或异常处置。
沙箱专用的查无交易规则不适用于生产。

#### 微信付款码

V2 首次提交只认验签通过且原商户身份匹配的同步响应。按[付款码支付错误码](https://pay.wechatpay.cn/doc/v2/merchant/4011937125)分流。
`USERPAYING` 等待确认，`ORDERPAID` 立即查原单，系统异常、重复单号和未知错误继续查证。
只有 `AUTHCODEEXPIRE`、`AUTH_CODE_ERROR`、`AUTH_CODE_INVALID`、`NOTENOUGH`、`NOTSUPORTCARD` 可作为明确拒绝。
响应不得携带扣款迹象，返回的原单号、金额和币种必须匹配。缺少原单号时，本地策略还要求同次调用紧接着取得原单签名查证
`404 ORDER_NOT_EXIST`，保存双响应组合摘要。恢复查单不能单独生成拒绝证据。

V3 使用独立的 [直连撤销](https://pay.wechatpay.cn/doc/v3/merchant/4012382161) 和
[服务商撤销](https://pay.wechatpay.cn/doc/v3/partner/4012382181) 操作，复用原账户、绑定版本和商户订单号，禁止重发付款码。
仅已启用撤销的绑定可提交新扣款。撤销回执校验商户、原单号及返回的应用标识。撤销可能涉及资金退回，处理规则见
[Payment 架构](#微信付款码恢复)。

#### 微信退款终态查证

微信退款 `CLOSED` 查单保留已校验的 `refund_id`，供 Payment 与验签通知比对。关闭结果不产生成功时间或成功交易认领，
只读核验接口也不将该编号作为成功交易号返回。通知与查单的处理规则见 [Payment 架构](ARCHITECTURE.md)。

#### 微信关单回执丢失

Payment 在联网前提交 `CLOSING`，保存原 attempt 和执行版本。若关单响应丢失，或收到响应后证据未能提交，恢复任务沿用原绑定、商户、商户单号、金额及付款方式查单。普通查单和付款恢复仍将 `CLOSED` 视为未知。

仅关单路径允许重新请求确认。查单须验签并核对原账户、单号和金额。原方式须为绑定支持的 JSAPI 或 H5，返回的交易类型如有值须分别为 JSAPI 或 MWEB。查到 `CLOSED` 且无渠道交易号、成功时间或非零实付金额时，按原直连或服务商身份再关单一次。只有验签通过的空体 204 才能与本次查单摘要组合成 `wechat-reconfirmed-close-v1` 证据。已提交的证据按原执行版本重放，无须再联网。

非 204 后再查一次，成功或已退款按原收款成功处理。重复关单能否取得 204 取决于渠道响应。单独的已关闭错误、查无订单、验签失败和超时均不释放占用。

#### 支付宝成功查单的币种校验

回调查单、后台恢复、关单复查和只读查证都取原付款尝试的支付方式。直连绑定支持 H5 且原付款为 H5 时，`TRADE_SUCCESS` 和 `TRADE_FINISHED` 可省略 `trans_currency`，同一绑定还开通 JSAPI 或付款码不影响判断。其他成功查单必须明确返回 CNY。所有路径都拒绝显式非 CNY，继续核对原商户单号、金额、交易号和付款成功时间。

该规则仅用于识别已付款。沙箱查无交易的未收款证据仍限直连 H5 专用绑定及原 H5 付款。

#### 支付宝沙箱 H5 到期关单

直连 H5 只生成签名链接。买家未打开链接时，渠道可能没有创建交易。Payment 从原付款意图读取不可延期的支付截止时间，按原渠道请求号续查。只有 H5 网关和服务端 API 都指向官方沙箱、绑定仅支持直连 H5、原截止时间已过至少 60 秒时，才启用以下沙箱判定。

1. 查单、关单、再次查单都须通过验签并返回 `40004 / ACQ.TRADE_NOT_EXIST`。两次查询都须回显原商户单号。关单错误允许省略单号，若返回则必须一致。响应不得含渠道交易号、交易状态或支付时间。
2. 将原截止时间、请求号、关单请求摘要和三次响应摘要合并为 `sandbox-h5-expired:` 证据，沿用 Payment 本地关单证据、付款结果、Acquire 占用释放和 LimitCenter 结算流程。末次查到已付款时按成功处理。
3. 单次查无交易、系统异常、超时或证据冲突均不足以释放。60 秒是本地沙箱容错参数，支付宝未承诺该时间后查无交易即为终态。生产环境仍须取得原交易待付款及渠道关单成功的证据。

Acquire 是否关闭订单由原订单的合约快照决定。新沙箱种子使用 `CLOSE`，存量 `KEEP_PENDING` 订单可在子付款释放后继续保留订单状态。

#### 银联直连的交易证据

Payment 在首次出网前把上海时间的 14 位 txnTime、产品标识 H/Q/R 和随机后缀固化到 32 位订单号中。H 表示网页、Q 表示主扫、R 表示退货。退货使用独立订单号和原付款 queryId，reqReserved 携带原付款渠道单号。恢复只查询原交易。

主扫请求经后台接口取得验签后的 qrCode，按受理回执保存。H5 的签名表单按 LOCAL_SIGNED 保存。两种动作都受原付款截止时间约束，提交动作不确认收款。ACP 按键排序，以 UTF-8 原文的 SHA-256 十六进制摘要调用 KMS RSA-SHA256。回包用绑定配置中的银联证书验签，报文携带的证书不能替换信任来源。

通知仅用于定位并触发查询。查单核对原商户、单号、发送时间、类型、金额、币种和流水号，仅在 respCode 和 origRespCode 都为 00 时确认成功。traceTime 使用原交易年份并处理跨年。退货同步受理须继续查询。失败、超时及无法核实的回应保留未知状态。关单入口只查原单，消费撤销可能退回已付款项，不能用于释放未付款占用。H5 在本地签名后、动作提交前中断时，沿原单重建未发布的表单。关单时若在付款锁内确认表单从未发布，可按本地证据收尾。已发布的动作到期后，验签查单返回 34 且无流水和原交易应答码时，按尝试登记冲突并进入有限重试与人工核对。此时不释放占用。尚无银联账单适配。

### loadup-pay-payment-client 实现

payment-client 持有 Facade、Command/Query/DTO、结果码和标准 HTTP Service 接口；提供端由 MVC Controller 调用既有 app Facade，
消费端在 acquire/limitcenter/reconciliation 的 infrastructure 注册代理，显式逐次传递 SERVICE bearer。完整 JWT 和业务权限继续校验。

| 标准接口 | `/api/internal/v1/payment/` 路径 | 数据 |
| --- | --- | --- |
| PaymentHttpService | operations 下的付款操作 | 复用原 Command/Query/DTO，返回 `ServiceResult<T>` |
| RefundExecutionHttpService | refund-executions/accept、refund-executions/detail | Acquire SERVICE，`pay:payment:refund-execution`。受理固定的 `RefundExecutionCommand`，详情通过 `IdQuery.id` 传入退款分配 ID，两者均返回 `ChannelRefundExecutionDTO` |
| PaymentCaptureHttpService | captures/create、retry、detail、lines | 返回 `ServiceResult<T>`；lines 返回 `ServiceResult<PageDTO<PaymentLedgerLineDTO>>`，业务拒绝为 HTTP 200 失败 |
| PaymentStatementHttpService | statements/download | PaymentStatementDTO，JSON Base64 原文/证据，16 MiB 原文与 32 KiB 证据保持原上限 |
| PaymentVerificationHttpService | verifications/verify | 只读观察，Money 和原查询绑定；不是执行许可或收款证明 |

内部 Controller 使用 `@InternalApi` 返回 `ServiceResult`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403；Java Facade 返回 DTO 并抛 `CommonException`。Service Client 返回 `ServiceResult`，消费方 infrastructure 通过 `ServiceInvoker` 和 `RemoteErrorMapper` 白名单解包业务拒绝，认证、系统、传输或解码失败分别处理。
普通调用使用框架默认超时；statement download 保留独立 60s/32 MiB 有界组，复用同一个 payment 目标（按应用名约定）。
客户端不自动重试，未知结果按原工作流恢复；超时或未知结果保持占用与恢复语义，不变成普通业务拒绝，异常不保留令牌或原报文。

PaymentCaptureContracts 保留旧 Wire 验证的状态/字段存在性、金额/计数、scope、时间与分页/序号约束；
PaymentEvidenceContracts 与 DTO 构造器保留 statement 字节哈希和 verification 状态/证据约束。
敏感 interaction 使用现有显式 subtype 白名单，DiagnosticHidden 只控制诊断输出，不抹除实际内部请求内容。

Acquire 和 Realtime 使用 contracts-events 的事件 DTO 与 EventEnvelope。付款受理、付款终态、目标持久 ACK 和商户送达各有独立完成条件。 [付款与退款执行](#从受理到结果交付)

退款执行结果回传 Acquire 的 `/api/internal/v1/acquire/events/refund-execution`。商户在 Acquire 发起退款，在 Realtime 查询结果。 [Acquire 结果契约](../loadup-pay-acquire/ARCHITECTURE.md#loadup-pay-acquire-client-实现)

[客户端接入](README.md#loadup-pay-payment-client)

### loadup-pay-payment-domain 实现

[`PaymentOrder`](loadup-pay-payment-domain/src/main/java/io/github/loadup/payment/domain/model/PaymentOrder.java)、[`PaymentExecutionGate`](loadup-pay-payment-domain/src/main/java/io/github/loadup/payment/domain/model/PaymentExecutionGate.java) 维护核心领域状态。付款单、尝试、执行门禁和退款容量表达资金执行规则。受理和可信终态由各自业务状态表达。 数据库访问由 Gateway 端口隔离，HTTP 和 JDBC 实现位于外层。

[本层接入](README.md#loadup-pay-payment-domain) · [服务整体设计](ARCHITECTURE.md)

### loadup-pay-payment-execution 实现

#### 职责与依赖

本工件约束 Payment 内部的渠道请求、观察、绑定快照、回调结果、账单结果和动作快照。它依赖 [共享支付契约](../loadup-pay-contracts/ARCHITECTURE.md#loadup-pay-contracts-payment-实现) 及 Framework 的 `commons-dto`、`commons-json`、`commons-error`。

Payment 领域定义 Gateway，应用层编排本地事务与渠道调用。基础设施把 Gateway 接到 [渠道适配器](#loadup-pay-payment-channel-实现)，后者负责厂商协议、验签、解密和账户核验。动作 codec 的接口在本工件，渠道模块提供实现，Payment 基础设施负责持久化动作快照。付款和退款状态、凭据装配、恢复任务及事务由 [Payment 服务](ARCHITECTURE.md) 管理。

#### 首提、恢复与证据

[`ChannelSubmissionRejected`](loadup-pay-payment-execution/src/main/java/io/github/loadup/payment/execution/error/ChannelSubmissionRejected.java) 仅表示首次提交在调用支付网络前已明确拒绝。渠道适配器只能在本地准备或参数校验阶段产生该异常，禁止包装网络调用、响应解析和查证异常。

- [`ChannelPaymentIdentity`](loadup-pay-payment-execution/src/main/java/io/github/loadup/payment/execution/model/ChannelPaymentIdentity.java) 关联付款、attempt、品牌、原绑定修订、账户作用域和渠道请求号。后续查证沿用这些标识及原金额，路由更新适用于后续新交易。
- [`PreparedChannelPayment`](loadup-pay-payment-execution/src/main/java/io/github/loadup/payment/execution/model/PreparedChannelPayment.java) 携带原 attempt 元数据及准备输入引用，首提资格由 Payment 执行门禁决定。[`ChannelPaymentRecovery`](loadup-pay-payment-execution/src/main/java/io/github/loadup/payment/execution/model/ChannelPaymentRecovery.java) 只携带查证需要的元数据。付款恢复走查询语义，退款恢复可在核验及渠道幂等条件满足时以原身份重试同一笔退款。
- [`ChannelPaymentSubmission`](loadup-pay-payment-execution/src/main/java/io/github/loadup/payment/execution/model/ChannelPaymentSubmission.java) 分开表达渠道观察和用户唤起动作。支付宝 H5 本地签出的动作可暂时没有渠道观察。应用层据此保留后续查证路径。
- [`PaymentObservation`](loadup-pay-payment-execution/src/main/java/io/github/loadup/payment/execution/model/PaymentObservation.java) 记录金额、来源、回执键和摘要，成功类观察还要求渠道交易号和成功时间。超时、查无记录或未验真的响应保留未知语义，解除占用所需的证据由业务层判定。
- 渠道网络 I/O 由 Payment 编排在本地事务之外。验证后的观察交回 Payment 处理状态与证据入库，回调应答遵循渠道协议及本地提交边界。

[本模块接入](README.md#loadup-pay-payment-execution) · [Payment 执行与恢复设计](ARCHITECTURE.md)

### loadup-pay-payment-infrastructure 实现

[`PaymentPersistenceConfiguration`](loadup-pay-payment-infrastructure/src/main/java/io/github/loadup/payment/infrastructure/config/PaymentPersistenceConfiguration.java)、[`PaymentLimitHttpClient`](loadup-pay-payment-infrastructure/src/main/java/io/github/loadup/payment/infrastructure/client/PaymentLimitHttpClient.java) 属于基础设施边界。装配付款与退款持久化、渠道和风控适配。对 Acquire、LimitCenter 和 Realtime 的 HTTP 调用按命名客户端隔离。 本地持久化遵循固定 schema 和 Spring 事务，网络交互遵循应用层定义的接口及失败语义。

[本层接入](README.md#loadup-pay-payment-infrastructure) · [服务整体设计](ARCHITECTURE.md)

#### 集成测试的数据边界

本模块使用测试数据库初始化及用例间重置管理数据。Testify 即时断言使用所在事务读取业务行，并将异常直接交给测试方法。行键仅用于查询，数据库重置继续负责清理。
