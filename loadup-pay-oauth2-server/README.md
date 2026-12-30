# Pay OAuth2 Server

单模块授权应用，提供 `/oauth2/token` 和公钥 JWKS。资源端通过 issuer/audience 验证令牌。

| 能力 | 实现或配置 |
| --- | --- |
| 客户端认证 | 标准 client_credentials / client_secret_basic |
| 签名 | Framework OAuth core，经 KMS 操作 RSA 私钥 |
| 持久化 | RegisteredClientRepository、OAuth2AuthorizationService、OAuth2AuthorizationConsentService |
| 授权来源 | 数据库，启动不导入或覆盖注册 |
| 生命周期管理 | OAuthClientManager，按标准 RegisteredClient 授权字段创建或更新 |
| 业务身份 | SERVICE、MERCHANT_APP、MERCHANT |
| 租户 | OAuth 不携带或强制 tenant_id |

## 启动与配置

应用工件为 `loadup-pay-oauth2-server`，HTTP 默认 8080，`local` profile 为 8089。配置 `AUTHSERVER_JDBC_*`、部署编号和固定 schema、`JWT_ISSUER_URI`、`AUTHSERVER_SIGNING_KEY` 与签名 KeyStore。先准备 OAuth 数据库及客户端注册，再启动依赖服务。 [应用配置](src/main/resources/application.yml) · [本地配置](src/main/resources/application-local.yml) · [KeyStore 与发布配置](../deploy/config/README.md#oauth2-server-签名与客户端)

## 数据库和客户端登记

开启 `loadup.security.auth-server.enabled` 与 `loadup.security.oauth.persistence.enabled`。
应用加载框架 OAuth、审计迁移及 Framework 的 Sequence 建表迁移；审计主键所需的号段表由组件迁移创建，应用不再维护自己的迁移。
新数据库先显式创建调用方的客户端注册。

客户端管理通过 `OAuthClientManager`，以标准 `RegisteredClient` 作为授权字段模板。以下代码由受控的管理进程或管理适配器调用，**不要注册成应用启动回调或未经保护的 HTTP API**：

```java
// ids 是注入的 Database 组件 IdGenerator。
var client = RegisteredClient.withId(ids.generate())
        .clientId("acquire.default.payment")
        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
        .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
        .scope("internal")
        .clientSettings(ClientSettings.builder()
                .setting("loadup.oauth.enabled", true)
                .setting("loadup.oauth.audience", "payment")
                .setting("pay.service.identity", "acquire")
                .setting("pay.service.principal-type", "SERVICE")
                .build())
        .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofMinutes(5)).build())
        .build();
IssuedClientCredential issued = clientManager.create(client, expiresAt);
// Deliver issued.secret() once through an approved secret channel; never log or persist plaintext here.
```

创建模板不能带 client secret 或到期时间。服务端生成 32 随机字节并返回 URL-safe Base64 无填充的 43 字符 secret；数据库只存密码散列，返回对象的 `toString()` 已脱敏，明文仅随创建/轮换结果返回，后续查询不可获取。注册 ID 与 client ID 创建后固定。`clientManager.get(id)` 会返回不含 secret hash 的注册信息。授权更新用既有 ID 和 `RegisteredClient.from(existing)`；授权更新不会写回传入的凭证字段；停用调用 `clientManager.disable(id)`，设置到期调用 `setCredentialExpiry(id, expiresAt)`，立即轮换调用 `rotateCredential(id, expiresAt)`。停用后当前组件没有启用/重新启用操作。

OAuthClientPolicy 是应用扩展点；Pay 策略验证 Pay 专有身份与授权字段，不放进通用框架。管理写入在同一数据库事务内锁定对应客户端行，不存在启动全局锁。自动装配要求单一 DataSourceTransactionManager（含 JdbcTransactionManager）、同一 DataSource 上的 JDBC 操作及共享 Clock。标准 OAuth 表结构无需因管理 API 增加列。
服务调用方的 client ID、secret、scope、audience 必须与数据库配置一致。开发脚本只准备调用方凭证和签名材料，不再向授权服务注入各调用方密钥或授权目录。
下单凭证使用 `MERCHANT_APP` 或 `MERCHANT` 注册，主受众为 `acquire`。请求令牌时同时申请 `pay:product:admit` 与入口所需的 `pay:acquire:create`、`pay:acquire:checkout` 或专用静态码 `pay:acquire:static`。静态码入口使用独立预置的 `MERCHANT_APP` 客户端 `cashier-static`，令牌受众同样覆盖 `acquire`、`productcenter` 和 `merchantcenter`，商户主体和已授权权限原样保留；其他普通创单凭证不得获得 `pay:acquire:static`。其它令牌沿用单一受众。MerchantCenter 继续核验收款商户和建单授权。

禁用或凭证过期的客户端会从所有协议仓储查找中排除；每次签发还重新验证当前 enabled 状态、凭证版本、grant 和 scope。凭证轮换立即替换唯一有效 secret，没有宽限期，也没有 OpenBao KV 存取集成；KMS JWT 签名路径不变。修改授权、轮换或停用不能撤销已签发 JWT，它仍可验证至过期。

## Admin 客户端管理适配器

管理端点位于 `/api/internal/v1/oauth/clients/{registrationId}/{create|detail|authorization|disable|expiry|rotate}`。Admin 使用面向 OAuth server 的 SERVICE 令牌调用。

OAuth server 校验 `principal_type=SERVICE`、`sub=service_id=admin` 和对应的 `pay:admin:oauth:client:*` scope。成功变更与审计记录在同一事务提交。

管理操作不自动重试。创建或轮换的响应若丢失，调用方无法判断明文凭证是否已交付；先查详情，再显式轮换并安全交付新凭证。管理 Controller 位于内部路径并使用 `@InternalApi`，返回 HTTP 200 `ServiceResult`（业务拒绝也为 HTTP 200，系统失败 5xx，认证/授权失败 401/403），Java Facade 返回 DTO 并以 `CommonException` 表达业务失败；宿主通过 `loadup.webmvc.response-headers` 为 `/api/internal/v1/oauth/clients/**` 配置 `Cache-Control: no-store`，覆盖成功、异常和鉴权失败响应。轮换立即替换单一凭证，没有宽限窗口；既有 JWT 仍有效至过期。Admin BFF 的成功、失败和拒绝请求诊断为尽力记录，不取代 OAuth 数据库中成功变更的原子审计事件。

Admin 部署凭证通过 OAuth 服务库预置。管理入口拒绝创建 Admin 身份以及修改既有 Admin 注册。
本地部署验证（2026-12-15，OrbStack dev）：`/oauth2/token` 与 `/oauth2/jwks` 在不带 `X-Tenant-Code` 时均返回 200，商户令牌含 `MERCHANT_APP`、商户 ID 与目标受众，issuer 为集群内 HTTP 地址；外部 TLS 在 Gateway 终止，详见 [网关部署](../deploy/gateway/README.md)。
设计见 [ARCHITECTURE.md](ARCHITECTURE.md)。
