# Pay OAuth2 Server 架构

单一可执行 JAR，不再拆分 bootstrap。应用只负责 Pay 身份/claims 策略、服务专用协议链和部署配置。
框架 oauth-server-core 提供 KMS 签发与标准 JDBC 客户端、授权及同意存储。

数据库是客户端配置的权威来源；应用启动不读取 catalogJson、不同步目录、不覆盖注册，也不执行启动期注册锁。
管理方通过 OAuthClientManager 管理标准 RegisteredClient 字段：创建、授权更新、停用、设置 secret 到期时间和立即轮换凭证。Pay 的 OAuthClientPolicy 校验 Pay 专有身份/授权字段；策略不进入通用框架。
创建输入不能包含 secret 或 secret expiry。管理器生成 32 字节随机值并返回 43 字符 URL-safe Base64 secret，数据库只存 PasswordEncoder 散列；IssuedClientCredential 的 toString 脱敏，应用必须只通过审批的秘密通道交付明文。注册 ID/client ID 不可修改。更新授权保留凭证，轮换立即替换单一 secret，禁用状态不会被轮换清除；没有旧新凭证并行窗口，也未集成 OpenBao KV。
client settings 的通用键为 loadup.oauth.enabled、loadup.oauth.audience；Pay 扩展为 pay.service.identity、pay.service.principal-type、pay.service.merchant-id。
已有数据通过应用自身 Flyway 迁移移除租户设置并迁移通用设置键，保留 client ID、密钥散列、scope 与有效期。

LifecycleRegisteredClientRepository 在所有标准协议查找中过滤 disabled/expired 注册。OAuthClientTokenValidator 在每次签发时重新读取当前记录，检查当前启用状态、凭证、grant 和授权 scope。管理写入通过事务锁定目标行；自动装配要求单一 DataSourceTransactionManager（含 JdbcTransactionManager）、同一 DataSource 的 JDBC 操作和框架共享 Clock。管理器不增加 schema 列。主体支持 SERVICE、MERCHANT_APP、MERCHANT。
身份及 audience 来自当前服务端授权，不来自令牌请求参数。令牌不写 tenant_id，资源端不据此选择租户；Pay 内部存储使用部署固定的 `loadup.database.schema`。

服务专用协议链保持无用户登录、OIDC 或管理 HTTP 端点；其他路径只开放基础健康探针。任何嵌入式管理入口或运维进程必须自行认证并授权调用者。
JWT 本地验签不查询授权数据库；停用、权限更新或凭证轮换不能撤销既有 JWT，令牌仍有效至过期。原有 5 分钟令牌有效期需由客户端 TokenSettings 继续显式配置。

## Admin 管理面

Admin BFF 从 UPMS 用户的角色获取管理权限，并使用 `admin.default.oauth2-server` 的 SERVICE 令牌调用内部管理端点。OAuth server 校验自身 issuer、`oauth2-server` 受众、Admin 服务身份和动作 scope。

OAuth server 使用本地签名 JWKSource 验证发给自身的服务令牌。部署凭证在服务库预置，生命周期管理入口禁止创建或变更 Admin 引导客户端。

成功的数据变更与 OAuth 数据库中的 AuditFacade 事件在同一 TransactionTemplate 事务中完成。Admin MVC 侧成功、失败和拒绝轨迹为尽力记录。凭证 secret 不得出现在任一审计载荷。管理 Controller 使用 `@InternalApi` 返回 `ServiceResult`（成功与业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403），Java Facade 返回 DTO 并以 `CommonException` 表达业务失败；`Cache-Control: no-store` 由宿主 `loadup.webmvc.response-headers` 的 `/api/internal/v1/oauth/clients/**` 规则提供，覆盖异常和鉴权失败响应；管理操作不自动重试，如果响应丢失，结果未知，通过详情查询判断状态并由操作员显式轮换恢复。单 secret 轮换无宽限窗口，已签发 JWT 仍有效到过期。

Admin 通过只读 GET `/oauth2/jwks` 发布本地签名公钥，以便 OAuth server 验证管理令牌。网络策略只允许 admin 与 oauth2-server 这两个方向的内部访问边，不增加 OAuth server 公网入口。

创建时尚无可锁定的行，因此在 PostgreSQL 事务内分别锁定 client ID 与注册 ID（按固定顺序的标识级 advisory lock），防止标准仓储 upsert 覆盖并发创建；唯一索引继续作为最终约束。修改已有记录使用行锁。这些锁只覆盖单次管理操作，不存在启动目录同步或全局注册锁。

## 运行入口

OAuth2 Server 通过内网提供令牌签发、JWKS 和 Admin 客户端管理接口。集群 Service 监听 TCP 8080，Gateway 未声明该服务的公开路由。发布时将数据库注册与签名 KeyStore 配齐，并确认资源端信任对应 issuer/JWKS。 [配置与启动](README.md#启动与配置) · [部署入站策略](../deploy/ARCHITECTURE.md#http-入站网络策略)
