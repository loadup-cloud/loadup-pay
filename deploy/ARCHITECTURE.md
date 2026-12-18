# Pay 部署架构

九个 Spring Boot 应用各自部署，使用 Kubernetes Service DNS 和 TCP 8080 通信。每个应用绑定固定的部署编号、数据源和 schema。 [部署操作](README.md) · [应用与数据归属](../ARCHITECTURE.md#应用与事实归属)

生产应用使用独立运行账号，禁止启动时执行迁移。先按[数据库手册](sql/README.md#生产账号与初始化)完成分库授权及只读核验，再生成不可变快照。

## 配置快照与滚动发布

| 资源 | 版本化名称 | 内容 |
| --- | --- | --- |
| ConfigMap | `<app>-config-<CONFIG_VERSION>` | 环境公共配置与应用配置 |
| 环境 Secret | `<app>-secret-<SECRET_VERSION>` | 数据库密码、应用凭证和业务密钥 |
| 文件 Secret | `admin-files-<SECRET_VERSION>` | Admin 签名 KeyStore，可选网关信任材料 |
| 文件 Secret | `oauth2-server-files-<SECRET_VERSION>` | OAuth2 Server 签名 KeyStore |
| 文件 Secret | `payment-files-<SECRET_VERSION>` | Payment 安全输入 KeyStore |

配置和 Secret 分别按内容计算摘要。应用启动时读取指定的不可变快照，修改通过新版本滚动生效。同名且内容相同的快照可复用，同名内容冲突时拒绝覆盖。全量与单应用的配置摘要分别计算，回退时应取实际发布记录。各服务通过 OAuth2 Server 获取和续取短期令牌，资源端通过 JWKS 验签并检查目标受众与权限。 [环境配置](config/README.md)

全量渲染输出 Namespace 和九组 NetworkPolicy、Deployment、Service，共 28 个资源。单应用渲染输出 4 个。渲染器检查所选应用的资源及入站策略，先应用策略，再更新工作负载。发布失败可能已更新部分资源，回退前核对实际对象和归档清单。 [渲染器](../scripts/render_deploy.py) · [部署模板](pay.yml)

当前模板使用 HTTP 启动、就绪、存活探针，启动预算 360 秒，滚动进度期限 600 秒。Deployment 保留现有副本直到新 Pod 就绪（`maxUnavailable: 0`、`maxSurge: 1`）。终止时先等待 10 秒，再进入 Spring 的优雅停机，Pod 终止宽限为 100 秒。发布脚本等待上限为 660 秒。

## HTTP 入站网络策略

各 `<app>-http-ingress` 限定目标 Pod 的 TCP 8080。策略只声明入站，DNS、数据库、渠道和通知出站仍走各环境网络。下表为 `loadup-pay` 中应用间的允许来源。

| 提供方 | 允许的应用来源 |
| --- | --- |
| OAuth2 Server | 其他八个 Pay 应用 |
| Admin | 通过下述 Gateway 代理访问 |
| MerchantCenter | OAuth2 Server、ProductCenter、Admin |
| ProductCenter | Acquire、Admin |
| LimitCenter | ProductCenter、Payment、Acquire |
| Payment | Acquire、LimitCenter、Admin |
| Acquire | Payment |
| Realtime | Acquire、Payment |
| NotificationCenter | `loadup-pay` 命名空间内的 Pod |

Admin、Acquire、Realtime 另外接受 `envoy-gateway-system` 中归属于 `loadup-pay/loadup-pay` Gateway 的 Envoy 代理。应用选择器同一条目中的 namespace 与 Pod 标签须同时匹配。变更 Gateway Namespace Mode、`mergeGateways` 或代理标签时，同步核对这些选择器。 [Gateway 架构](gateway/ARCHITECTURE.md)

观测采集器须位于 `observability` 并带 `loadup.io/metrics-scraper=true`。监控和业务流量共用同一个 HTTP 端口，NetworkPolicy 按连接匹配，URL 与业务身份仍由 HTTP 路由及应用鉴权处理。应用工作负载关闭 ServiceAccount token 自动挂载。 [观测架构](observability/ARCHITECTURE.md)

隔离取决于集群 CNI 是否执行 NetworkPolicy。验收应覆盖合法来源、其他命名空间、缺少标签的 Pod、其他 Gateway、采集器和滚动期间连通性。多个 NetworkPolicy 的允许规则叠加，验收时同时核对集群现存策略。
