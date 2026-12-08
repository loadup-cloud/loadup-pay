# Realtime 交易投影

提供商户和管理端交易查询。订单、退款主单、退款分配和退款汇总来自 Acquire，付款来自 Payment。Realtime 使用独立业务库，按认证商户范围读取投影。 [版本与事务规则](ARCHITECTURE.md)

## 接入

启动模块为 `loadup-pay-realtime-bootstrap`；HTTP 默认 8080，local profile 为 8086。配置见 [application.yml](loadup-pay-realtime-bootstrap/src/main/resources/application.yml)。

- 设置 `REALTIME_JDBC_URL/USERNAME/PASSWORD`、`JWT_ISSUER_URI` 和 JWKS/公钥，入站 audience 为 realtime。
- `REALTIME_ACQUIRE_SERVICE_ID` 默认 acquire，`REALTIME_PAYMENT_SERVICE_ID` 默认 payment；生产方通过 OAuth2 SERVICE 凭证调用，不转发商户令牌。
- 默认 schema 与业务本地时间遵循 [总体架构](../ARCHITECTURE.md)，不启用动态多租户路由。

| POST 路径 | 身份与权限 |
|---|---|
| `/api/internal/v1/realtime/projections/order` | acquire；`pay:realtime:projection:order` |
| `/api/internal/v1/realtime/projections/payment` | payment；`pay:realtime:projection:payment` |
| `/api/internal/v1/realtime/projections/{refund,refund-summary,refund-request}` | Acquire SERVICE；分别使用 `pay:realtime:projection:refund`、`pay:realtime:projection:refund-summary`、`pay:realtime:projection:refund-request` |
| `/api/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}` | 有实际 merchant_id 的 JWT；`pay:realtime:trade:read` |

投影生产方必须匹配 SERVICE 的 sub 和 service_id。商户查询依据已验证的商户主体及数据范围授权。完整类型见 [HTTP 契约](loadup-pay-realtime-client/ARCHITECTURE.md)。

## 订单查询

订单详情 `/api/realtime/trades/detail` 返回 `order` 和独立的 `refundSummary`。付款与退款分配使用分页接口。缺订单返回 `NOT_FOUND`，缺退款汇总时该字段为 `null`。

## 退款查询

使用带有 `pay:realtime:trade:read` 和真实 `merchant_id` 的商户令牌调用 `POST /api/realtime/trades/refund-requests/detail`。请求的 `payeeMerchantId` 必须匹配令牌，`refundRequestId` 和 `merchantRefundNo` 二选一。

```json
{
  "payeeMerchantId": "merchant-example-001",
  "merchantRefundNo": "refund-example-001"
}
```

退款主单响应包含状态、申请金额、成功和失败金额、未知分配数及来源版本。需要查看各笔原付款分配时，调用 `/api/realtime/trades/refunds` 并传入 `refundRequestId`。订单累计已退、退款占用和净收以订单详情及其退款汇总为准。投影异步更新，刚受理的退款可能尚未可查。 [Admin 查询入口](../loadup-pay-admin/README.md#交易查询)

2026-12-08 支付宝沙箱已用主单 ID 和商户退款号查到同一笔 `SUCCEEDED` 退款，越商户范围被拒绝。订单仍为 `PAID`，原付及已退均为 100 分，退款预占和净收为 0 分。 [沙箱验收记录](../design/ACQUIRE_TRANSACTION_ENTRY_IMPLEMENTATION.md#8-支付宝沙箱验收记录)

流级重建、查询新鲜度证明、多商户操作员授权属于后续范围。持久化回滚与乱序测试见 [测试说明](loadup-pay-realtime-service/src/test/README.md)。

## 子模块入口

- 客户端契约的[接入](loadup-pay-realtime-client/README.md)与[设计](loadup-pay-realtime-client/ARCHITECTURE.md)。
- 服务实现的[接入](loadup-pay-realtime-service/README.md)与[设计](loadup-pay-realtime-service/ARCHITECTURE.md)。
- 启动装配的[接入](loadup-pay-realtime-bootstrap/README.md)与[设计](loadup-pay-realtime-bootstrap/ARCHITECTURE.md)。
