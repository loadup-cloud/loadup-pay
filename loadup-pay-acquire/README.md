# Acquire 收单订单

管理订单、付款金额占用、收银台会话、退款业务单、可退余额、订单费用和商户通知。Payment 拥有渠道执行与结果凭据，MerchantCenter 负责准入。金额使用整数人民币分；存储、租户与认证基线见 [总体架构](../ARCHITECTURE.md)，事务与恢复规则见 [ARCHITECTURE](ARCHITECTURE.md)。

## 接入

启动模块为 `loadup-pay-acquire-bootstrap`，HTTP 默认 8080，`local` profile 为 8082。配置入口为 [application.yml](loadup-pay-acquire-bootstrap/src/main/resources/application.yml)。

| 配置 | 用途 |
|---|---|
| `ACQUIRE_JDBC_URL/USERNAME/PASSWORD` | 独立 PostgreSQL 数据库 |
| `JWT_ISSUER_URI` 及 JWKS/公钥配置 | 验证入站主体；audience 为 acquire |
| `SERVICE_AUTH_TOKEN_URI/CLIENT_SECRET` | OAuth2 出站服务凭证；注册及权限须与 oauth2-server 一致 |
| `ACQUIRE_CHECKOUT_PAGE_URL` | 与 cashier API 同源的公开 `/checkout` 地址 |
| `ACQUIRE_CHECKOUT_SECRET`、`ACQUIRE_CHECKOUT_ACTIVE_KEY_VERSION` | 会话 HMAC 密钥与版本；外部注入至少 32 个随机 UTF-8 字节，保留旧版本供重放 |
| `ACQUIRE_PAYMENT_RECOVERY_POLL_DELAY_SECONDS`、`ACQUIRE_ORDER_CLOSE_POLL_DELAY_SECONDS` | 付款恢复、关单续办间隔，默认 30 秒 |
| `ACQUIRE_TASK_*` | Task 批量、重试和租约参数；轮询使用 loadup.task.poll-interval |

HTTP 客户端按 merchantcenter、payment、realtime、limitcenter 和 payment-callback 命名，默认 `http://<app>:8080`，local profile 覆盖 localhost 端口；各具名客户端超时和连接池受 [HTTP 静态预算](../ARCHITECTURE.md#http-静态预算) 校验。业务表、组件快照及任务使用本应用数据源；业务迁移只选择 `db/migration/pay/postgresql/acquire`，Task 和 Sequence 表由 Framework 组件迁移创建。[部署流程](../deploy/README.md)

## API 与身份

AcquireActor 仅表达本地部署范围、稳定主体摘要和权限。委托 merchantcenter 的原 JWT 由 infrastructure 的 DelegatedCredentialResolver 逐请求从当前已认证上下文解析，不保存到 Actor，不缓存或回退为 SERVICE 凭证。本地缺身份或凭证时拒绝请求，远端认证失败按依赖故障处理。 [身份与同步委托](ARCHITECTURE.md#身份与同步委托)

以下均为 POST JSON；普通 Web 业务响应使用 SuccessResponse/FailureResponse，分页使用 PageResponse。内部事件、退款执行结果和恢复运维 Controller 使用 `@InternalApi` 并返回 `ServiceResult`；普通 Web 业务 Controller 直接返回业务响应，不返回 `ResponseEntity`，Java Facade 返回 DTO 并以 `CommonException` 表达业务失败。收银台和敏感 Acquire API 的 `Cache-Control: no-store`（收银台另含 `Referrer-Policy: no-referrer`）由宿主 `loadup.webmvc.response-headers` 按实际路径配置，覆盖成功、异常和鉴权失败响应；渠道回调和托管收银台页面保留对协议响应的控制。完整 Command/Query/DTO 以 client 契约为准。

本仓库入口 Gateway 使用独立回调域名只开放 POST `/api/acquire/channel-callbacks/{endpointRef}` 及其 `/refund` 路径，并使用独立商户 API 域名开放订单、付款、退款、订单关闭、会话撤销和通知查询的明确 POST 接口。商户直连 API 不经过 Cashier；运营恢复、内部 Service、通知运维唤醒接口和渠道回调不在商户 API 域名暴露。收银台通过内部 Service 接口访问。

| 路径 | 权限或用途 |
|---|---|
| `/api/acquire/orders/{create,detail,close,extend}` | `pay:acquire:create/read/close/extend` |
| `/api/acquire/checkout/create` | `pay:acquire:checkout`；创单并签发首次会话 |
| `/api/acquire/session/create` | `pay:acquire:session`；为可续付原订单签发会话 |
| `/api/acquire/session/{detail,revoke,revocations}` | `pay:acquire:session:read/revoke`；原签发主体管理 |
| `/api/acquire/payments/{start,refresh,recover}` | `pay:acquire:payment:start/refresh/recover` |
| `/api/acquire/payments/direct-pay` | create/read/payment:start/payment:recover 的组合权限 |
| `/api/acquire/payments/direct-pay/recover` | `pay:acquire:direct-pay:recover` 及 create/read/payment:recover |
| `/api/internal/v1/acquire/cashier/order/summary`、`/api/internal/v1/acquire/cashier/payments/{start,progress,recover}` | Cashier 服务身份和对应订单会话 |
| `/api/acquire/notifications/{detail,page}` | `pay:acquire:notification:read`，当前实际 merchant_id |
| `/api/acquire/notifications/{wake,wakes,redeliver}` | 配置的运维 SERVICE，具有 `pay:acquire:notification:manage` |
| `/api/acquire/operations/recovery/tasks/{detail,retry}` | `pay:acquire:recovery:read/retry`，配置的运维 SERVICE |

商户入口接受 MERCHANT_APP 和 MERCHANT，均须携带商户归属。MERCHANT 的 sub 必须等于 merchant_id。订单继续绑定原调用主体，部署标识由本地配置提供。

创单准入使用原 JWT 委托 MerchantCenter。令牌须包含相关 audience 和权限。调用 Payment、Realtime 和 LimitCenter 使用 SERVICE 凭证。内部 `/api/internal/v1/acquire/events/` 接收付款与渠道退款执行结果，并验证 Payment 服务身份。

## 分笔付款

创单时，订单总额必须能按冻结的单笔上下限和付款次数付清。DirectPay 还会检查指定首笔及其余款。无法付清时返回 `ACQUIRE_ORDER_NOT_PAYABLE`，同一商户订单号重放原拒绝结果。

例如订单 100 元，最多付两笔，每笔上限 60 元。首笔付 39 元会留下 61 元，系统在预占前返回 `ACQUIRE_AMOUNT_EXCEEDED`。首笔付 40 元后，最后一笔必须付 60 元。在途付款占用金额和次数，确认未收款并释放后可重新使用。

只有条款允许、没有在途付款且本次付清全部未收金额时，尾款才可低于单笔下限。例如订单 100 元、单笔最低 30 元，99 元在途时，收银台显示可支付 0 元。确认收款后可支付 1 元尾款。若确认未收款并释放占用，可支付金额恢复为 100 元，单付 1 元仍会被拒绝。

`CLOSE` 订单的付款截止时间为预占时的订单截止时间。`KEEP_PENDING` 订单到期后仍可续付，每笔新付款从首次预占起按创单时冻结的 `order.waitSeconds` 计时。支付宝单笔期限最多 15 天。重放同一 `actionKey` 不延长付款期限，也不改变订单截止时间。

新付款预占时至少还需 65 秒。剩余时间不足时返回 `ACQUIRE_ORDER_NOT_PAYABLE`，不占用金额或次数。CLOSE 订单在这段时间内不再提供新的收银台付款选项，原条款允许时仍可在订单到期前申请延期。存量 KEEP_PENDING 订单若冻结的等待时长不足 65 秒，不能靠换动作键延长原条款。

收到 `ACQUIRE_PAYMENT_EXPIRED` 后，使用原 `actionKey` 恢复付款，核对结果与可付余额。过期本身不会释放金额或次数。确认原付款未收款且订单仍可付时，使用新的 `actionKey` 续付。

只支持全额退款的分笔订单须符合退款窗口约束，即退款窗口须覆盖最长收款期。存量订单的冻结条款不满足约束时，新增分笔付款返回 `ACQUIRE_ORDER_NOT_PAYABLE`，包括已有实收后的尾款。尚未收款且没有在途占用时仍可按原限额一次付清。已收款的订单应尽快核对关单和退款资格，已过期的付款不会自动恢复可退额度。

## 退款接入

先升级 Payment，再升级 Acquire。主动查单返回的原始收款成功时间决定退款顺序及窗口。旧版成功响应缺少金融证据时，Acquire 拒绝按查询时间入账。

新退款申请按订单已确认的成功付款核对额度。缺少付款额度时返回 `ACQUIRE_DEPENDENCY_UNAVAILABLE`，不预占、不派发。用[关联巡检](../deploy/sql/checks/acquire.sql)定位缺失的付款 ID，重新刷新原付款进度。已存在分配历史但缺少额度的付款须先对账，系统拒绝重建未使用的余额。补齐后沿用原商户退款号和原参数重试。

退款主单、每笔分配和订单汇总独立投递到 Realtime。查询可能短暂看到不同版本，投影延迟时应检查对应的任务积压和失败记录，避免重新发起退款。升级已有环境前，先停止旧版写入，确认旧版 `pay.acquire.refund.project.v1` 任务已处理完毕（包括失败任务），再切换到新版。新版仅消费拆分后的投影任务。详见 [退款任务说明](ARCHITECTURE.md)。

仅允许全额退款（`refund.partialAllowed=false`）时，订单须已付清（`PAID`）或已关闭（`CLOSED`），且在途付款金额和笔数均为零。否则新申请返回 `ACQUIRE_REFUND_REQUIRES_FINAL_ORDER`，不会预占退款额度或占用商户退款号。需要停止收款时，由有权限的调用方申请关单，等待终态后重新查询实收金额。退款不会自动关单或延长原退款窗口。

例如订单 100 元，已收 40 元，另有 60 元在途。若最终关闭且实收仍为 40 元，普通全退申请应填 4000 分。若在途付款成功并付清，则应填 10000 分。补偿申请仍按原失败金额提交。允许部分退款的订单沿用原有规则。

商户使用具备 `pay:acquire:refund:create` 的令牌调用 `POST /api/acquire/refunds/create`。Acquire 从认证身份取得收款商户，按商户和 `merchantRefundNo` 幂等受理。原参数重试返回同一退款主单，改金额或其他业务参数会返回幂等冲突。

```json
{
  "orderId": "order-example-001",
  "merchantRefundNo": "refund-example-001",
  "amountMinor": 100,
  "reasonCode": "RETURN"
}
```

`amountMinor` 为人民币分。受理响应含 `refundRequestId`、业务状态和已退金额，提交后可按退款主单 ID 或商户退款号查询最终结果。 [Realtime 查询说明](../loadup-pay-realtime/README.md#退款查询)

同一申请的分配逐笔执行。前一笔结果未知时，请等待渠道确认，避免另发申请。主单进入 `PARTIAL_SUCCEEDED` 或 `FAILED` 后，可用新的 `merchantRefundNo`、原订单号和 `compensatesRequestId`（上次的 `refundRequestId`）发起补偿，金额须等于上次的 `failedMinor`。例如全额 10000 分已退 4000 分，补偿金额为 6000 分。每张申请最多关联一张直接补偿单，若补偿再次失败，引用最新补偿单。普通退款省略该字段。

把支付宝 `notify_url` 配到独立回调域名的公网 `/api/acquire/channel-callbacks/{endpointRef}`。支持独立退款通知的渠道使用同一路径加 `/refund`。Acquire 通过具名 `payment-callback` 客户端转发原始通知并回传渠道 ACK，传输超时或断连返回 502 而不制造成功 ACK；后续由 Payment 的结果投递更新订单或退款单。 [回调配置与权限](../deploy/config/README.md#退款与渠道回调授权)

## 托管收银台与通知

会话管理详情按查询时刻返回状态。达到 `expiresAt` 时，未终结会话显示为 `EXPIRED`，已完成或取消的会话保留原状态。撤销标记独立返回，查询不写库，版本号不变。

- 钱包 UA、网页授权和 H5 拉起由 [Cashier](../loadup-pay-cashier/README.md) 处理，Acquire 根据原订单快照校验付款。
- 内部接口要求 Cashier 服务身份以及单独的原付款会话凭证。
- 页面与 cashier API 同源，不开放 CORS；须配置可信代理还原实际客户端 IP。客户端 UA 仅作兼容性筛选，不能授予支付权限。
- 商户异步通知按 `loadup.modules.acquire.merchant-notifications` 配置已审核 targets、signing-identities、KMS 版本及命名 HTTP 客户端；不能由订单提供任意 URL。签名、ACK、重试及人工唤醒约束见架构文档。
- 商户通知列表只读取投递元数据，保留原有筛选、分页和排序。详情、投递和重试仍读取完整记录。列表与详情的响应均不包含通知正文。
- 人工唤醒超时后请使用相同身份和原请求参数重试。发送许可登记前若租约不足，Task 会按技术重试策略处理，不消耗商户通知次数。技术重试耗尽时需检查失败任务和剩余投递窗口。

### 补发已耗尽的商户通知

先完成所有 Acquire 实例升级，再用运维 SERVICE 调用 `/api/acquire/notifications/page` 或 `detail` 核对商户、事件、投递状态和 `rowVersion`。六类商户通知均支持在 `EXHAUSTED` 后审计补发。已过期但仍处于 INIT 或 PENDING 的记录先执行 `wake`，重新查询状态和版本。商户可能已收到原通知，请先核对签收情况、目标配置和按 `eventId` 去重的能力。

对每条确认需要补发的记录，向 `POST /api/acquire/notifications/redeliver` 提交如下请求，示例值须换成实际投递 ID、当前版本和独立操作键。

```json
{
  "id": "delivery-001",
  "requestKey": "refund-repair-001",
  "expectedVersion": 6,
  "reason": "已核对商户未签收，补发退款终态通知"
}
```

`REGISTERED` 表示新任务已登记。回执保留补发前的次数与版本。超时重试使用原身份、原键和原参数，与 `wake` 分开用键。通过 `wakes` 查看审计记录，通过 `detail` 确认最终状态为 `ACKED`。补发沿用事件 ID、正文和原策略，只重开一次有次数及期限限制的投递窗口，不重新执行退款。

## 能力限制与待验收

跨主体订单访问、跨设备会话恢复、超原窗口强行补发和无证据释放未知付款占用均受限。首次输入准备在途、地址变化恢复、目标引用发布前验证、紧急吊销与迁移和历史密钥保留仍需完善。

并发多笔部分退款、其他渠道和商户通知签收仍需分别运行验收。 [持久化测试说明](loadup-pay-acquire-infrastructure/src/test/README.md) · [发布验证](../deploy/README.md#发布验证)

## 退款任务恢复

收到 `LoadUpAcquireRefundTaskFailed` 后，在 Acquire 库只读查询原任务。以下示例使用默认表前缀。

```sql
SELECT id, task_type, biz_id, attempts, next_execute_at
FROM loadup_task
WHERE status = 'FAILED' AND task_type IN (
    'pay.acquire.refund.dispatch.v1', 'pay.acquire.refund.limit.v1',
    'pay.acquire.refund.project.request.v1', 'pay.acquire.refund.project.allocation.v1',
    'pay.acquire.refund.project.summary.v1')
ORDER BY updated_at, id;
```

| 任务 | kind | 重试前查证 |
|---|---|---|
| dispatch | REFUND_DISPATCH | Payment 可用，前序子单已完成。若回调已使原分配终结，重排仅确认原任务，不再请求 Payment |
| limit | REFUND_LIMIT_RESTORE | 原付款额度确认已完成，LimitCenter 可用 |
| project 下的三类快照 | REFUND_PROJECTION | Realtime 已恢复，保留原投递 ID 和版本 |

由授权运维服务 POST `/api/acquire/operations/recovery/tasks/detail`，传入表中 kind、`subjectId=id` 和 `generation=0`。仅当返回 `retryable=true` 时调用同路径下的 `retry`，保留上述参数，用详情的 nativeTaskId、attempts、nextExecuteAt 填写 expectedTaskId、expectedAttempts、expectedNextExecuteAt，提供 requestKey 和查证原因 reason。响应丢失时复用相同参数和请求键。RETRIED 只确认重排，须继续核对业务结果。

Payment 已取得退款结果但未送达 Acquire 时，按 [Payment 失败恢复任务](../loadup-pay-payment/README.md#失败恢复任务) 重试 FINANCIAL_DELIVERY。不要重新创建退款。

## 订单快照重投

已有数据库先由迁移账号执行 V20261226000001，生产运行账号不执行 DDL。
在 Acquire 任务表按 task_type 为 `pay.acquire.snapshot.realtime.v1`、status 为 FAILED 查询原生任务 ID。
使用退款恢复相同的 detail 和 retry 入口，kind 传 ORDER_PROJECTION，subjectId 传原生任务 ID，generation 固定为 0。
核对订单、商户、源版本和原投递 ID。重试保留原始载荷。核对 Realtime 返回的版本至少达到该次源版本。

旧版成功通知缺少资金凭证时，Acquire 在事务外读取 Payment outcome，要求真实收款时间、原操作号和终态证据匹配。
重试沿用原事件和投递 ID，无需重新发起付款。

收银台不提供默认签名密钥。部署前在各环境独立配置 `ACQUIRE_CHECKOUT_SECRET`，缺失时配置检查及启动失败。轮换时保留尚有有效会话的旧版本。首次收款与版本 0 的零退款汇总投递同事务登记。

每个环境都需显式设置 ACQUIRE_CHECKOUT_PAGE_URL，使用对应网关的 HTTPS /checkout 地址。dev 发布校验对照本地 Gateway hostname，test 和 prod 需先创建 loadup-pay-cashier-pages HTTPRoute，deploy.py 在发布前核对快照中的地址与路由主机。

商户通知使用每实例两个专用线程，同一商户在每实例最多一个在途发送。许可登记前检查路由、客户端与签名组件。同商户忙时在原窗口内延后 1 秒登记新任务，不消耗投递次数。配置故障由原任务技术重试，耗尽后在窗口内用 wake 恢复。旧接口 redeliver-refund 已替换为 redeliver，调用方与服务同步升级。

创单、托管收银台与直付可传 `storeId`。字段进入幂等摘要，订单查询从准入快照返回原门店。静态码从 Cashier 获取服务端解析的收款商户和门店。退款通过原订单、付款分配及成功付款定位原渠道，门店停用不触发重新选路。参见[多门店收款](../loadup-pay-merchantcenter/README.md#多门店收款)。

## 交易归属

新建订单从准入条款冻结商户名称和编码、门店 ID、名称和编码以及收款方案版本。未指定门店时门店列为空。退款申请从原订单继承，查询以原订单的归属为准。

## 按工件接入

[adapter](#loadup-pay-acquire-adapter) · [app](#loadup-pay-acquire-app) · [bootstrap](#loadup-pay-acquire-bootstrap) · [client](#loadup-pay-acquire-client) · [domain](#loadup-pay-acquire-domain) · [infrastructure](#loadup-pay-acquire-infrastructure)

### loadup-pay-acquire-adapter

商户接口使用 /api/acquire。CashierPaymentController 与 CashierSummaryController 在 /api/internal/v1/acquire/cashier 接收受信服务请求，静态创单使用独立授权。

### loadup-pay-acquire-app

查阅 [`OrderCreationService`](loadup-pay-acquire-app/src/main/java/io/github/loadup/acquire/app/service/OrderCreationService.java)、[`PaymentInitiationService`](loadup-pay-acquire-app/src/main/java/io/github/loadup/acquire/app/service/PaymentInitiationService.java) 对应的业务接口。

商户通知由 Task 调度器调用 `MerchantNotificationService.handle(task, guard)`，必须传入当前领取的租约校验器。人工唤醒通过 `MerchantNotificationOperationsService.wake` 执行，重试时沿用原请求键、版本和原因。

### loadup-pay-acquire-bootstrap

以 `local` profile 运行 [`AcquireApplication`](loadup-pay-acquire-bootstrap/src/main/java/io/github/loadup/acquire/AcquireApplication.java)，本地端口为 `8082`。本地参数见 [application-local.yml](loadup-pay-acquire-bootstrap/src/main/resources/application-local.yml)。部署时按 [application.yml](loadup-pay-acquire-bootstrap/src/main/resources/application.yml) 提供 `ACQUIRE_JDBC_URL`、数据库用户名和密码、部署代码与固定 schema。需对齐 merchantcenter、payment 和 realtime 目标。签发与校验托管收银台会话所需的密钥由宿主提供。

打包或部署时按 [服务接入说明](README.md) 选择依赖和 profile，环境发布流程见 [配置与发布](../deploy/README.md)。

#### Task 调度容量

本地 Worker 启动立即扫描。默认活跃间隔 2 秒、空闲间隔 5 秒，每种类型每轮最多连续处理 3 批，每批默认 100 条。分别通过 `ACQUIRE_TASK_POLL_INTERVAL`、`ACQUIRE_TASK_IDLE_POLL_INTERVAL`、`ACQUIRE_TASK_MAX_BATCHES_PER_POLL` 和 `ACQUIRE_TASK_BATCH_SIZE` 调整。缩短间隔会增加空轮询数据库访问，扩容时同时观察任务积压和连接池等待。

`ACQUIRE_TASK_WORKER_THREADS` 控制共享池大小，默认 4。`pay.acquire.order.deadline`、`pay.acquire.order.close.progress`、`pay.acquire.payment.intent.progress` 各使用 1 个专用线程。默认配置下每实例最多使用 7 个投递线程。按副本数评估数据库连接和下游并发预算，各池仍共享这些资源。

### loadup-pay-acquire-client

通过 [`AcquireOrderCreationFacade`](loadup-pay-acquire-client/src/main/java/io/github/loadup/acquire/client/facade/AcquireOrderCreationFacade.java)、[`AcquireHttpService`](loadup-pay-acquire-client/src/main/java/io/github/loadup/acquire/client/http/AcquireHttpService.java) 查阅本地 Facade 或声明式 HTTP 契约。Payment 回传渠道退款结果使用 [RefundExecutionOutcomeHttpService](loadup-pay-acquire-client/src/main/java/io/github/loadup/acquire/client/http/RefundExecutionOutcomeHttpService.java)。跨服务调用方在自己的基础设施中注册 HTTP 代理，为声明的目标提供基础地址和对应认证。服务路径与权限见 [服务接入说明](README.md)。

本地调用 `MerchantNotificationQueryFacade.page`、`MerchantNotificationOperationsFacade.wakes` 和 `CheckoutSessionManagementFacade.revocations` 时，请在事务外发起。每次调用在同一数据库快照中读取总数和当前页，跨页请求仍可能看到新提交的变化。

`MerchantNotificationOperationsFacade.wake` 仅恢复原窗口内的任务。运维补发已耗尽的商户通知使用 `redeliver`，参数沿用 `MerchantNotificationWakeCommand`。详见[补发条件和示例](#补发已耗尽的商户通知)。

### loadup-pay-acquire-domain

先从 [`AcquireOrder`](loadup-pay-acquire-domain/src/main/java/io/github/loadup/acquire/domain/model/AcquireOrder.java)、[`OrderPaymentAllocation`](loadup-pay-acquire-domain/src/main/java/io/github/loadup/acquire/domain/model/OrderPaymentAllocation.java) 确认业务约束，再在应用层编排操作。在基础设施层实现需要的 Gateway，使用项目已有的持久化和远端适配。

### loadup-pay-acquire-infrastructure

由启动模块组装 [`AcquirePersistenceConfiguration`](loadup-pay-acquire-infrastructure/src/main/java/io/github/loadup/acquire/infrastructure/config/AcquirePersistenceConfiguration.java)、[`OrderAdmissionHttpClient`](loadup-pay-acquire-infrastructure/src/main/java/io/github/loadup/acquire/infrastructure/client/OrderAdmissionHttpClient.java) 等适配器。按 [服务配置](README.md) 启用该应用的 Flyway 目录，设置固定 schema，并为外部调用配置地址和身份。

#### 持久化集成测试

`AcquiringFinancialPersistenceIT` 使用 `@TestifyTest` 和 PostgreSQL Testcontainers。测试用 `FixtureSession.assertNow()` 按键校验业务产生的行。定向运行时在 Pay 仓库根目录通过 Failsafe 指定 `-Dit.test`。
