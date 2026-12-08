# Acquire 收单订单

管理订单、付款金额占用、收银台会话、退款业务单、可退余额、订单费用和商户通知。Payment 拥有渠道执行与结果凭据，ProductCenter 负责准入。金额使用整数人民币分；存储、租户与认证基线见 [总体架构](../ARCHITECTURE.md)，事务与恢复规则见 [ARCHITECTURE](ARCHITECTURE.md)。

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

HTTP 客户端按 productcenter/payment/realtime 命名，默认 `http://<app>:8080`，local profile 覆盖 localhost 端口。业务表、组件快照及任务使用本应用数据源；业务迁移只选择 `db/migration/pay/postgresql/acquire`，Task 和 Sequence 表由 Framework 组件迁移创建。部署流程及脚本限制见 [路线图](../ROADMAP.md) 和 [配置与发布](../deploy/CONFIGURATION.md)。

## API 与身份

AcquireActor 仅表达本地部署范围、稳定主体摘要和权限。委托 productcenter 的原 JWT 由 infrastructure 的 DelegatedCredentialResolver 逐请求从当前已认证上下文解析，不保存到 Actor，不缓存或回退为 SERVICE 凭证。主体、商户绑定、权限与幂等规则不变；本地缺身份/凭证仍拒绝，远端认证失败仍按依赖故障处理。实现和未运行的回归清单见[阶段 1A](https://github.com/loadup-cloud/loadup-pay/blob/8716553a732dca1fda5e60f65ba822658b85d9e1/design/PHASE1A_IMPLEMENTATION.md)。

以下均为 POST JSON；业务响应使用 SuccessResponse/FailureResponse，分页使用 PageResponse。完整 Command/Query/DTO 以 client 契约为准。

| 路径 | 权限或用途 |
|---|---|
| `/api/acquire/orders/{create,detail,close,extend}` | `pay:acquire:create/read/close/extend` |
| `/api/acquire/checkout/create` | `pay:acquire:checkout`；创单并签发首次会话 |
| `/api/acquire/session/create` | `pay:acquire:session`；为可续付原订单签发会话 |
| `/api/acquire/session/{detail,revoke,revocations}` | `pay:acquire:session:read/revoke`；原签发主体管理 |
| `/api/acquire/payments/{start,refresh,recover}` | `pay:acquire:payment:start/refresh/recover` |
| `/api/acquire/payments/direct-pay` | create/read/payment:start/payment:recover 的组合权限 |
| `/api/acquire/payments/direct-pay/recover` | `pay:acquire:direct-pay:recover` 及 create/read/payment:recover |
| `/api/cashier/order/summary`、`/api/cashier/payments/{start,progress,recover}` | 对应订单会话 capability，不接受商户身份替代 |
| `/api/acquire/notifications/{detail,page}` | `pay:acquire:notification:read`，当前实际 merchant_id |
| `/api/acquire/notifications/{wake,wakes}` | 配置的运维 SERVICE，具有 `pay:acquire:notification:manage` |
| `/api/acquire/operations/recovery/tasks/{detail,retry}` | `pay:acquire:recovery:read/retry`，配置的运维 SERVICE |

商户入口接受 MERCHANT_APP 和 MERCHANT，均须携带商户归属。MERCHANT 的 sub 必须等于 merchant_id。订单继续绑定原调用主体，部署标识由本地配置提供。

创单准入使用原 JWT 委托 ProductCenter，再由其委托 MerchantCenter。令牌须包含相关 audience 和权限。调用 Payment、Realtime 和 LimitCenter 使用 SERVICE 凭证。内部 `/api/internal/v1/acquire/events/` 接收付款与渠道退款执行结果，并验证 Payment 服务身份。

## 退款接入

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

把支付宝 `notify_url` 配到公网 `/api/acquire/channel-callbacks/{endpointRef}`。支持独立退款通知的渠道使用同一路径加 `/refund`。Acquire 转发原始通知并回传渠道 ACK，后续由 Payment 的结果投递更新订单或退款单。 [回调配置与权限](../deploy/CONFIGURATION.md#退款与渠道回调授权)

## 托管收银台与通知

- 启用 `acquire-cashier` profile，并以 `ACQUIRE_CASHIER_H5_CHANNELS` 开通已验证的 H5 渠道；choices 与原冻结合约相交，默认目录为空。
- 页面与 cashier API 同源，不开放 CORS；须配置可信代理还原实际客户端 IP。JSAPI 动作桥接模块可复用，托管后端的渠道身份/OAuth 尚未接通。
- 商户异步通知按 `loadup.modules.acquire.merchant-notifications` 配置已审核 targets、signing-identities、KMS 版本及命名 HTTP 客户端；不能由订单提供任意 URL。签名、ACK、重试及人工唤醒约束见架构文档。

## 能力限制与待验收

跨主体订单访问、跨设备会话恢复、超原窗口强行补发和无证据释放未知付款占用均受限。首次输入准备在途、地址变化恢复、目标引用发布前验证、紧急吊销与迁移和历史密钥保留仍需完善。

2026-12-08 支付宝沙箱 ¥1.00 订单经有效渠道回调变为 `PAID`，同单全额退款后业务主单为 `SUCCEEDED`，已退 100 分，预占与可退余额均为 0 分。退款原请求重放、同号改金额拒绝、超额拒绝和无效签名拒绝均已验证。 [沙箱验收记录](../design/ACQUIRE_TRANSACTION_ENTRY_IMPLEMENTATION.md#8-支付宝沙箱验收记录)

并发多笔部分退款、其他渠道和商户通知签收仍需分别运行验收。 [持久化测试说明](loadup-pay-acquire-infrastructure/src/test/README.md) · [部署验收](../deploy/ACCEPTANCE.md)

## 子模块入口

| 工件职责 | 接入 | 设计 |
| --- | --- | --- |
| 客户端契约 | [README](loadup-pay-acquire-client/README.md) | [ARCHITECTURE](loadup-pay-acquire-client/ARCHITECTURE.md) |
| 启动装配 | [README](loadup-pay-acquire-bootstrap/README.md) | [ARCHITECTURE](loadup-pay-acquire-bootstrap/ARCHITECTURE.md) |
| Web 适配 | [README](loadup-pay-acquire-adapter/README.md) | [ARCHITECTURE](loadup-pay-acquire-adapter/ARCHITECTURE.md) |
| 应用编排 | [README](loadup-pay-acquire-app/README.md) | [ARCHITECTURE](loadup-pay-acquire-app/ARCHITECTURE.md) |
| 领域模型 | [README](loadup-pay-acquire-domain/README.md) | [ARCHITECTURE](loadup-pay-acquire-domain/ARCHITECTURE.md) |
| 基础设施 | [README](loadup-pay-acquire-infrastructure/README.md) | [ARCHITECTURE](loadup-pay-acquire-infrastructure/ARCHITECTURE.md) |
