# Pay 部署架构

十个 Spring Boot 应用各自部署，使用 Kubernetes Service DNS 和 TCP 8080 通信。除 Cashier 外，九个数据库应用各自绑定固定的部署编号、数据源和 schema；Cashier 无数据库、Redis 或 Flyway 配置。 [部署操作](README.md) · [应用与数据归属](../ARCHITECTURE.md#应用与事实归属)

生产应用使用独立运行账号，禁止启动时执行迁移。先按[数据库手册](sql/README.md#生产账号与初始化)完成分库授权及只读核验，再生成不可变快照。

## 配置快照与滚动发布

| 资源 | 版本化名称 | 内容 |
| --- | --- | --- |
| ConfigMap | `<app>-config-<CONFIG_VERSION>` | 环境公共配置与应用配置 |
| 环境 Secret | `<app>-secret-<SECRET_VERSION>` | 数据库密码、应用凭证和业务密钥 |
| 文件 Secret | `admin-files-<SECRET_VERSION>` | Admin 签名 KeyStore |
| 文件 Secret | `oauth2-server-files-<SECRET_VERSION>` | OAuth2 Server 签名 KeyStore |
| 文件 Secret | `payment-files-<SECRET_VERSION>` | Payment 安全输入 KeyStore |

配置和 Secret 分别按内容计算摘要。应用启动时读取指定的不可变快照，修改通过新版本滚动生效。同名且内容相同的快照可复用，同名内容冲突时拒绝覆盖。全量与单应用的配置摘要分别计算，回退时应取实际发布记录。各服务通过 OAuth2 Server 获取和续取短期令牌，资源端通过 JWKS 验签并检查目标受众与权限。 [环境配置](config/README.md)

dev 全量渲染输出 Namespace、十个应用的入站 NetworkPolicy、Cashier 出口 NetworkPolicy、十个 Deployment 和十个 Service，共 32 个资源；test/prod 另外生成十个 PodDisruptionBudget，共 42 个资源。普通单应用渲染输出 4 个，Cashier 输出 Namespace、入站和出口策略、Deployment 与 Service，共 5 个。渲染器检查所选应用的资源及入站或出口策略，先应用策略，再更新工作负载。发布失败可能已更新部分资源，回退前核对实际对象和归档清单。 [渲染器](../scripts/render_deploy.py) · [部署模板](pay.yml)

当前模板使用 HTTP 启动、就绪、存活探针，启动预算 360 秒，滚动进度期限 600 秒。Deployment 保留现有副本直到新 Pod 就绪（`maxUnavailable: 0`、`maxSurge: 1`）。终止时先等待 10 秒，再进入 Spring 的优雅停机，Pod 终止宽限为 100 秒。发布脚本等待上限为 660 秒。

## HTTP 入站网络策略

各 `<app>-http-ingress` 限定目标 Pod 的 TCP 8080。Cashier 另有出口策略，见下文；其他应用的 DNS、数据库、渠道和通知出站仍走各环境网络。下表为 `loadup-pay` 中应用间的允许来源。

| 提供方 | 允许的应用来源 |
| --- | --- |
| OAuth2 Server | 其他九个 Pay 应用 |
| Admin | NotificationCenter |
| Cashier | 通过下述 Gateway 代理访问 |
| MerchantCenter | OAuth2 Server、Acquire、Admin、Cashier |
| ProductCenter | MerchantCenter、Admin |
| LimitCenter | MerchantCenter、Payment、Acquire |
| Payment | Acquire、LimitCenter、Admin |
| Acquire | Payment、Cashier |
| Realtime | Acquire、Payment、Admin |
| NotificationCenter | Admin（收件箱代理）。新增内部调用方时须在 CALLERS 和清单中显式授权 |

OrbStack 的 loadup-edge 通过 TLSRoute / TCPRoute 访问四个业务代理，不能直接访问任何应用 8080。业务代理的入站策略位于 envoy-gateway-system，仅信任同命名空间的 Edge Pod。

Cashier 与 Admin 分别只接受 `envoy-gateway-system` 中归属于 `loadup-pay/loadup-pay-cashier` 与 `loadup-pay/loadup-pay-admin` 的入口代理，内部调用与采集授权另计；Acquire 接受 `loadup-pay/loadup-pay-callback` 的回调代理与 `loadup-pay/loadup-pay-api` 的商户 API 代理。Realtime、Payment 与 NotificationCenter 不接受入口代理。应用选择器同一条目中的 namespace 与 Pod 标签须同时匹配。变更 Gateway Namespace Mode、每 Gateway 的 EnvoyProxy、`mergeGateways` 或代理标签时，同步核对这些选择器。 [Gateway 架构](gateway/ARCHITECTURE.md)

## Cashier 出口网络策略

`cashier-egress` 对 Cashier Pod 启用 Egress 默认拒绝，只允许：

- 到 `kube-system` 的 UDP/TCP 53 DNS；
- 到 `loadup-pay` 中 Acquire、MerchantCenter、OAuth2 Server 的 TCP 8080；
- 到 `observability` 中带 `loadup.io/metrics-scraper=true` Pod 的 TCP 4318 OTLP HTTP；
- 到公网 IPv4 TCP 443，排除回环、私网、CGNAT、链路本地、保留及组播网段。

公网 443 用于服务端向微信 OAuth 换取 OpenID。NetworkPolicy 无法按域名限制目标，实际地址由应用配置固定为 `api.weixin.qq.com`；若要求只允许该域名，需另配具备域名过滤能力的出口并验证，当前策略只能按地址和端口过滤。Cashier 不直接访问 Payment、LimitCenter、数据库或 Redis。新增出站依赖时同步更新渲染器、清单和测试。

观测采集器须位于 `observability` 并带 `loadup.io/metrics-scraper=true`。监控和业务流量共用同一个 HTTP 端口，NetworkPolicy 按连接匹配，URL 与业务身份仍由 HTTP 路由及应用鉴权处理。应用工作负载关闭 ServiceAccount token 自动挂载。 [观测架构](observability/ARCHITECTURE.md)

隔离取决于集群 CNI 是否执行 NetworkPolicy。验收应覆盖合法来源、其他命名空间、缺少标签的 Pod、其他 Gateway、采集器和滚动期间连通性。多个 NetworkPolicy 的允许规则叠加，验收时同时核对集群现存策略。
