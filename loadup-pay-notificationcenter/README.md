# NotificationCenter 通知中心

NotificationCenter 组合 LoadUp Modules 的 Gotone 和 Inbox。Gotone 按已发布的服务编码受理异步通知，Inbox 提供收件箱查询和状态更新。 [架构](ARCHITECTURE.md)

## 接入

启动模块为 `loadup-pay-notificationcenter`，HTTP 默认 8080。入口 Gateway 不直接连接本应用；Admin 的同源 BFF 将操作员收件箱请求转发到集群私有 Service，默认仅允许 Admin 和指标采集器入站，新增 Gotone 调用方须先显式授权网络来源。 [应用配置](src/main/resources/application.yml) · [环境配置](../deploy/config/README.md)

1. 准备 PostgreSQL，设置 `NOTIFICATIONCENTER_JDBC_URL`、`NOTIFICATIONCENTER_JDBC_USERNAME`、`NOTIFICATIONCENTER_JDBC_PASSWORD`、`DEPLOYMENT_CODE` 和 `DEPLOYMENT_DATABASE_SCHEMA`。Flyway 创建本应用及 Gotone、Inbox 所用表。
2. 设置 `JWT_ISSUER_URI` 和 `JWT_JWK_SET_URI`，为内部调用方签发 audience 为 `notificationcenter` 的凭证，按用途授予 scope。
3. 管理员配置渠道账号、模板和目标路由并发布服务编码。邮件使用宿主引入的 SMTP 实现，外部渠道需准备对应供应商配置和凭证。 [Gotone 配置与请求示例](../../loadup-modules/loadup-modules-gotone/README.md)

| 入口 | 身份与用途 |
| --- | --- |
| POST `/api/internal/v1/gotone/submit` | SERVICE JWT，`gotone:submit`。按服务编码和请求键受理。 |
| GET `/api/internal/v1/gotone/requests/{id}` | SERVICE JWT，`gotone:status`。查询调用服务自己的请求。 |
| `/api/gotone/**` | `ROLE_SUPER_ADMIN`。配置、发布、查证和运营处理。 |
| POST `/api/inbox/{list,unread-count,read,read-all,archive}` | 经 Admin BFF 转发的已认证用户，仅访问自己的收件箱。 |

部署可从 Pay 根目录运行 `APP_ENV=dev IMAGE_TAG=pay-dev-001 python3 scripts/up.py notificationcenter`。通过 `/actuator/health/readiness` 检查应用，使用站内信检查受理、投递和收件箱更新。外部渠道按实际供应商配置分别验证。 [部署流程](../deploy/README.md) · [指标采集](../deploy/observability/README.md)

站内信使用后台用户令牌，校验 ADMIN_INBOX_ISSUER（默认 http://admin:8080）、其 /oauth2/jwks 和 ADMIN_INBOX_AUDIENCE（默认 admin）。用户标识只取自认证上下文。
