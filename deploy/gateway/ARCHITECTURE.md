# Pay 入口边界

[发布手册](README.md) · [应用网络策略](../ARCHITECTURE.md#http-入站网络策略)

平台维护控制器、CRD 和共享 GatewayClass `loadup-envoy`。业务 Chart 在 loadup-pay 中为每个入口生成一个 Gateway、一个独立 EnvoyProxy 和一份 ClientTrafficPolicy。保持 mergeGateways 关闭。默认每套两个代理副本，本地各一个。

```mermaid
flowchart LR
    Browser[OrbStack 客户端] --> E[loadup-edge]
    E -->|TLSRoute cashier| C[loadup-pay-cashier] --> Cashier
    E -->|TCPRoute 80| C
    E -->|TLSRoute admin + PROXY v2| D[loadup-pay-admin] --> Admin
    E -->|TLSRoute api| A[loadup-pay-api] --> Acquire
    E -->|TLSRoute callback| B[loadup-pay-callback] --> Acquire
    Admin --> Realtime
    Admin --> NotificationCenter
    Acquire --> Payment
```

## OrbStack 端口共享

本地 [Edge Gateway](../platform/edge/templates/gateway.yaml) 使用 TLS Passthrough。四条 [TLSRoute](../platform/edge/templates/routes.yaml) 根据 SNI 将 443 流量送到对应的 ClusterIP Service，TLS 由各业务 Gateway 终止。TCPRoute 仅将 80 转到收银台，收银台 HTTPRoute 按 Host 返回 308。共享入口仍是本地故障点。默认环境直接使用四个业务入口。

Gateway 和路由只在 loadup-pay 内绑定。envoy-gateway-system 中两份 [ReferenceGrant](../platform/edge/templates/grants.yaml) 按来源路由类型和目标 Service 名称授权。TCPRoute 只能引用收银台 Service。四份 [NetworkPolicy](templates/policies/edge-ingress.yaml) 按同命名空间内的 Envoy 标签和 Gateway 归属选择 Edge Pod，只允许到业务代理 TCP 10443，另允许收银台 10080。Edge 没有应用服务的 8080 入站授权。集群必须执行 NetworkPolicy，调整控制器命名空间、标签或监听端口时同步更新这些规则。

共享 Service 使用 externalTrafficPolicy Local。仅 Admin TLSRoute 绑定 BackendTrafficPolicy 发送 PROXY v2，Admin ClientTrafficPolicy 强制接收，SecurityPolicy 按还原的来源地址执行默认拒绝。客户端提交的 X-Forwarded-For 不能授予管理访问权。变更代理时先确认入站隔离和协议配对，禁止开放可直接提交来源信息的代理端口。

## 路由归属

| 白名单文件 | 契约与限制 |
| --- | --- |
| [cashier](routes/cashier.yaml) | GET 页面及静态资源，POST 收款与会话 API。仅此入口允许 HTTP 跳转 |
| [admin](routes/admin.yaml) | 页面、身份与审计、交易管理和收件箱按方法和路径分组。整个 Gateway 强制 CIDR 默认拒绝，应用继续鉴权 |
| [api](routes/api.yaml) | 仅精确 POST。Acquire 负责 JWT、商户归属、权限、额度与幂等。通知仅 detail 和 page，不开放运维恢复和重投 |
| [callback](routes/callback.yaml) | 只接受 POST /api/acquire/channel-callbacks/{endpointRef} 及其 /refund 路径。保留原始报文与签名头，Acquire 负责 ACK、幂等和向 Payment 转发 |

两个 Acquire 入口独立扩缩容，仍共享应用线程、连接和数据库容量。NetworkPolicy 约束到 Service 后端 Pod 的 TCP 8080，路径边界由 HTTPRoute 和应用授权维护。内部服务继续使用集群 DNS。禁止直接发布内部 API、Actuator、Realtime、Payment 和 NotificationCenter。

## 变更和治理

新增接口时在对应文件写入方法与完整路径。固定路径精确匹配，花括号表示一个非空路径段，模板生成首尾锚定的正则。仅页面和静态目录使用 /** 前缀标记。每组最多 64 项，每条 rule 最多 16 项。新增分组需同步 values 和 schema。每个分组独立生成 HTTPRoute 与 BackendTrafficPolicy。

[入口参数](values.yaml) 分开配置副本、连接缓冲、接收和空闲超时。traffic 内每组配置请求与后端超时、请求体上限和每副本本地速率。默认页面 10s、管理 API 30s、交易与回调 15s。回调体上限 64Ki，商户与管理 API 为 1Mi。默认每路由每副本 100 请求/秒，扩容及拆分会改变总容量，不能当作商户配额或压测结论。

所有入口拒绝编码斜杠，在路由前清除 x-envoy-* 和 x-checkout-*。业务访问日志记录时间、路由、上游集群、状态、标志、字节和耗时。OrbStack 的 Admin 额外记录客户端和直连对端地址，用于核对来源。网关不配置自动重试，超时后由业务沿用原交易身份查证。
