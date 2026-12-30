# Pay Gateway 架构

Envoy Gateway 终止 HTTPS 并按域名和路径转发到 Admin、NotificationCenter、Acquire、Realtime 和 Cashier。网关端口 80 对交易域名返回 308。应用继续校验 JWT、部署范围和业务权限。 [安装与配置](README.md) · [Gateway 与 TLS 定义](templates/gateway.yaml)

```mermaid
flowchart LR
    U["交易域名 HTTPS"] --> G["Envoy 交易监听器"]
    G --> C["Cashier 页面与会话 API"]
    G --> A["Acquire 收单与渠道回调"]
    G --> R["Realtime 商户查询"]
    G -.未设置管理域名时的指定路径.-> B["Admin"]
    M["独立管理域名 HTTPS"] --> P["管理路由与可选来源限制"]
    P --> B
    P --> N["NotificationCenter 收件箱"]
    A --> I["内部 Service DNS"]
    C --> I
```

Gateway 通过同命名空间的 Service 访问端口 8080。代理 Pod 位于 `envoy-gateway-system`，路由被接受后还需满足应用侧 NetworkPolicy。内部交易调用不经过公网监听器。

## 交易域名

| HTTP 入口 | 后端 | 缓存上限 | 请求/后端超时 |
| --- | --- | --- | --- |
| POST `/api/acquire` | Acquire | 1 MiB | 15s |
| POST `/api/cashier/order/summary`、`/api/cashier/payments/start`、`/api/cashier/payments/progress`、`/api/cashier/payments/recover` 精确匹配 | Cashier | 16 KiB | 15s |
| POST `/api/acquire/channel-callbacks` | Acquire | 64 KiB | 15s |
| POST `/api/realtime/trades` | Realtime | 1 MiB | 15s |
| GET `/collect`、`/cashier-config.json` 精确匹配 | Cashier | 1 KiB | 10s |
| POST `/api/collect/profile`、`/api/collect/checkout` 精确匹配 | Cashier | 4 KiB | 15s |
| GET `/checkout` 精确匹配 | Cashier | 1 KiB | 10s |
| GET `/assets` 前缀匹配 | Cashier | 1 KiB | 10s |

未配置独立管理域名时，同一个交易域名还转发指定的 Admin POST 路径，包括登录、商户、产品、交易查询、OAuth 客户端管理及 Payment 恢复任务。路径与边界以模板为准。 [交易域名路由](templates/routes.yaml)

## 管理域名

配置 `admin.hostname` 后，Admin 的页面、静态资源和 `/api` 默认转到 Admin Service。仅 `/api/inbox` 下五个明确列出的 POST 接口转到 NotificationCenter，由该服务校验 Admin 用户令牌。管理 API 请求及后端超时为 30 秒，页面和静态资源为 10 秒。配置 `admin.allowedCIDRs` 时生成允许指定网段的 SecurityPolicy。Admin 的操作员交易查询由 BFF 通过集群内部 Service DNS 直接调用 Realtime 内部接口，不经过 Gateway；交易域名的 `/api/realtime/trades` 只用于公开商户查询。 [管理域名路由](templates/admin.yaml) · [Admin 交易查询](../../loadup-pay-admin/README.md#交易查询)

## 流量治理

- 交易域名按显式路径及方法匹配。网关后端限定在同一命名空间，内部应用通过 Service DNS 直连，Actuator 通过集群内网访问。
- `BackendTrafficPolicy` 为匹配路由设置有界请求缓存和按代理副本计算的本地限流，默认 `requestsPerSecond=100`。限制在传输层以 413/429 返回。
- 路由移除 Envoy 重试、hedge 与超时控制头，并清除外部传入的 `X-Checkout-*` 内部头。配置保持原授权头、渠道验签头、追踪上下文与请求字节，业务重试由已有幂等和任务恢复流程执行。渠道回调经 Acquire 转发，成功 ACK 由 Payment 按渠道协议提供。
- 访问日志按模板记录静态路由名、状态、字节和耗时。应用业务审计在负责服务落库。

[网关配置默认值](values.yaml) · [HTTP 入站策略](../ARCHITECTURE.md#http-入站网络策略)
