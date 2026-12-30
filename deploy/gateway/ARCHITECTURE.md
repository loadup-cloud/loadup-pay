# Pay 入口边界

[发布手册](README.md) · [应用网络策略](../ARCHITECTURE.md#http-入站网络策略)

平台维护控制器、CRD 和共享 GatewayClass `loadup-envoy`。业务 Chart 在 loadup-pay 中为每个入口生成一个 Gateway、一个独立 EnvoyProxy 和一份 ClientTrafficPolicy。保持 mergeGateways 关闭。默认每套两个代理副本，本地各一个。

```mermaid
flowchart LR
    Browser[收银台用户] --> C[loadup-pay-cashier] --> Cashier
    Operator[受信管理网络] --> D[loadup-pay-admin] --> Admin
    Merchant[商户 JWT] --> A[loadup-pay-api] --> Acquire
    Channel[渠道签名] --> B[loadup-pay-callback] --> Acquire
    Admin --> Realtime
    Admin --> NotificationCenter
    Acquire --> Payment
```

## OrbStack 端口共享

本地独有的 pay-local-sni 是 TCP 转发器。它将 80 转到收银台，将 443 按 SNI 转到四个稳定的 Service DNS 名称，不解密 TLS、不解析交易报文。四个 Gateway 独立终止 TLS。转发器是本地共享故障点，默认环境不生成。

Admin 链路使用 externalTrafficPolicy Local 与 PROXY v2 保留客户端 IP。envoy-gateway-system 中的 pay-local-admin-proxy 策略仅允许来自 loadup-pay 的转发器 Pod 到 Admin 代理 10443，防止其他 Pod 直接提供来源头。该规则依赖 CNI 执行 NetworkPolicy，切换控制器部署模式或容器端口时必须复核。生产环境不启用此本地选项。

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

所有入口拒绝编码斜杠，在路由前清除 x-envoy-* 和 x-checkout-*。日志只保留时间、路由、上游集群、状态、标志、字节和耗时。网关不配置自动重试，超时后由业务沿用原交易身份查证。
