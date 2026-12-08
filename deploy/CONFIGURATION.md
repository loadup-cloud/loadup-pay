# 环境配置与版本化发布

配置源按 deploy/config/dev、test、prod 直接维护。文件格式和必需值见 [环境目录](config/README.md)，应用授权及 KeyStore 见 OAuth server 的数据库客户端管理说明。

| 资源 | 名称 | 内容与生效方式 |
| --- | --- | --- |
| 不可变 ConfigMap | `<app>-config-<CONFIG_VERSION>` | common.env 与应用 config.env，启动读取 |
| 不可变环境 Secret | `<app>-secret-<SECRET_VERSION>` | 密码、业务密钥、OAuth 应用凭证；启动读取 |
| 不可变文件 Secret | `admin-files-<SECRET_VERSION>` | Admin 操作员登录签名 PKCS12，仅挂载 Admin，内容参与 Secret 摘要 |
| 不可变文件 Secret | `oauth2-server-files-<SECRET_VERSION>` | 交易令牌签名 PKCS12，仅挂载 OAuth server，内容参与 Secret 摘要 |
| 不可变文件 Secret | `payment-files-<SECRET_VERSION>` | 安全输入加密 PKCS12，仅挂载 Payment，内容参与 Secret 摘要 |

调用方从 OAuth server 自动获取和续取 5 分钟服务令牌；接收方使用 JWKS 缓存公钥、本地验签，继续检查 issuer、audience、有效期、token_use 及权限。商户/用户委托保持原来的 Actor 流程。内部服务地址按目标应用名和统一 8080 端口约定，入站 audience 取 `spring.application.name`；环境目录不再维护 `*_BASE_URL` 和 `<APP>_JWT_AUDIENCE`，特殊地址在应用配置中覆盖。

## 退款与渠道回调授权

在 OAuth 注册库中按调用方登记以下权限。同一个目标注册还需保留该调用方在应用配置中声明的其他业务权限。

| 调用方 | audience | 权限 |
| --- | --- | --- |
| Acquire SERVICE | payment | `pay:payment:refund-execution`、`pay:payment:callback:receive` |
| Payment SERVICE | acquire | `pay:acquire:refund:execution-outcome` |
| Acquire SERVICE | realtime | `pay:realtime:projection:refund`、`pay:realtime:projection:refund-summary`、`pay:realtime:projection:refund-request` |
| Acquire SERVICE | limitcenter | `pay:limit:refund:restore` |
| 具有退款权限的商户 | acquire | `pay:acquire:refund:create` |
| 商户查询 | realtime | `pay:realtime:trade:read` |

Payment 的 `loadup.modules.payment.channel-callback.endpoints.<endpointRef>` 需要设置 `channel` 和已发布的 `binding-revision-id`。渠道通知地址指向网关的 `/api/acquire/channel-callbacks/<endpointRef>`，使用独立退款通知的渠道加上 `/refund`。如果环境配置覆盖 Acquire 的部署头排除列表，保留 `/api/acquire/channel-callbacks/**`。回调转发客户端使用 Acquire 的部署标识及 SERVICE 凭证。


## 发布

```bash
# dev 的 up.py oauth2-server/all 会自动准备缺失的 KeyStore 和应用凭证。
# 先用 deploy/sql/init-local-databases.sql 创建空数据库，再按 OAuth server 的客户端管理说明准备 RegisteredClient 记录。
APP_ENV=dev python3 scripts/configmap.py check all
APP_ENV=dev IMAGE_TAG=oauth-001 python3 scripts/up.py oauth2-server
APP_ENV=dev IMAGE_TAG=auth-002 python3 scripts/up.py all
# 仅创建新配置快照：
APP_ENV=dev python3 scripts/configmap.py create payment
```

up.py 先为选定应用计算 cfg-<环境>-<摘要> / sec-<环境>-<摘要>，再创建或复用快照，最后构建和发布。构建通过 Maven 解析已准备的配套制品。全量发布先等待 OAuth server 就绪，再逐个发布业务应用。普通配置进入配置摘要；密码和 KeyStore 进入 Secret 摘要。相同内容可以复用，同名不同内容拒绝覆盖。单应用和 all 的计算范围不同，保存实际发布记录用于回退。

直接运行 deploy.py 或 render.py 时需要显式版本。render.py 可离线生成清单。deploy.py 检查集群就绪状态、配置引用及 immutable 属性，然后检查镜像并发布。全量清单为 28 个资源：Namespace、九组 NetworkPolicy/Deployment/HTTP Service；单应用为 4 个。

ConfigMap、环境 Secret、KeyStore 和 Spring Bean 默认滚动重启生效，不承诺热刷新。客户端 Secret 轮换需协调数据库客户端记录与调用方，新旧凭证并行使用窗口当前未实现；首次迁移也必须使用支持 OAuth 取令牌的新镜像。不要用新配置启动旧 release-001。

本轮未构建或部署；不能将源码配置视为运行环境已迁移。旧 JWKS、旧服务令牌 Secret 和发布记录应在所有旧消费者退出、验收通过且回退窗口结束后人工清理。

## 回退与删除

```bash
SKIP_BUILD=1 IMAGE_TAG=previous CONFIG_VERSION=cfg-previous SECRET_VERSION=sec-previous python3 scripts/deploy.py all
CONFIG_VERSION=cfg-unused SECRET_VERSION=sec-unused python3 scripts/configmap.py status payment
CONFIG_VERSION=cfg-unused SECRET_VERSION=sec-unused python3 scripts/configmap.py delete payment config
```

使用归档中的实际引用组合；回退不会撤销数据库迁移或已经发生的金融操作。OAuth 客户端由数据库管理，配置回退不会同步或覆盖数据库中的客户端。密钥回退必须保留仍在有效期内令牌对应的公钥。

删除默认仅 ConfigMap，secret/all 必须明确指定。工具检查 Pod、Deployment、历史 ReplicaSet、StatefulSet、DaemonSet、Job、CronJob 与 RELEASE_DIR 归档；有引用或读取失败就拒绝删除。OAuth server 和 Payment 的 secret 范围均包括各自版本的 KeyStore 文件 Secret。无强制绕过，不自动清理业务数据或存储卷；清理期间避免并发发布。

敏感输入只经 stdin 交给 kubectl，不输出 Secret 内容或服务端错误详情。环境目录不会自动切换 context；test/prod 要求明确 KUBE_CONTEXT，当前 namespace 固定 loadup-pay，镜像仍为本地 imagePullPolicy: Never。

## 健康、排空和验证

九个 Deployment 沿用 HTTP readiness/liveness、360 秒启动预算、600 秒进度期限和 660 秒等待上限；maxUnavailable=0、maxSurge=1，preStop 等待 10 秒，终止宽限 100 秒。业务应用与 OAuth server 均设置 Spring 每阶段停机等待 75 秒。应用不挂载 ServiceAccount token，不访问 Kubernetes 发现 API。

NetworkPolicy 在工作负载前应用；OAuth server 只允许声明的内部应用和监控命名空间访问，没有公开网关入口。Admin BFF 通过 `/api/oauth/clients/...` 提供管理接口并将操作转发到内部 `/api/internal/v1/oauth/clients/...`；Gateway 只路由到 Admin，不直连 OAuth server。参见 [网关说明](gateway/README.md) 和 [网络策略](NETWORK_POLICY.md)。

验收覆盖真实 PostgreSQL、KMS、跨进程 JWKS、权限失败、凭证/密钥轮换、多副本、排空、发布回退和金融业务请求。Pod 就绪不代表这些验收通过。

开发环境数据库池上限为 5、最小空闲为 1，为同一 PostgreSQL 上的九应用滚动更新预留连接；其他环境应按数据库容量单独规划。最近一次真实发布记录见 [本地环境](LOCAL_DEVELOPMENT.md)。
