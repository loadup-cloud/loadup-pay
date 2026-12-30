# Pay Admin 架构

Pay Admin 是单模块可执行应用，Maven 工件 `loadup-pay-admin` 同时装配操作员 UPMS、审计能力和多个管理 BFF。`AdminApplication` 的默认组件扫描范围为 `io.github.loadup.admin`；其他 UPMS 模块通过 Boot 自动配置导入。Admin 不拥有商户、产品合约或 OAuth client 注册事实，亦不直接连接对应服务数据库。

## 边界与职责

| 责任 | Admin 提供 | 权威归属 |
| --- | --- | --- |
| 操作员身份 | UPMS 用户、登录和权限装配 | Admin 数据库与 UPMS |
| 商户管理 | `/api/merchantmng/**` BFF | merchantcenter |
| 产品与合约管理 | `/api/productmng/**`、`/api/merchantmng/product/**` BFF | productcenter |
| 交易投影查询 | `/api/trades/detail`、`/api/trades/{orders,payments,refunds,refund-requests/detail}` BFF | realtime |
| 操作员收件箱 | `/api/inbox/**` BFF | NotificationCenter |
| OAuth 客户端管理 | `/api/oauth/clients/**` BFF | oauth2-server |
| Admin 验证密钥 | `GET /oauth2/jwks` 公钥发布 | Admin KMS/JWKSource |

Admin 验证 UPMS 登录令牌和动作权限，随后向 OAuth server 获取目标受众的 Admin SERVICE 令牌。各管理服务验证服务令牌和动作 scope。Admin 审计记录 UPMS 用户 ID，各服务使用独立数据库。

`TradeQueryManagementController` 复用同一模式，以 `admin.default.realtime` 的 SERVICE 令牌通过集群内部接口 `/api/internal/v1/realtime/trades/**` 直接调用 realtime，不经过 Gateway，不绑定固定商户。内部接口以 `@InternalApi` 返回 `ServiceResult`，并要求 SERVICE 主体与 `pay:realtime:trade:read`。UPMS 角色授予 `pay:realtime:trade:read` 后，操作员可按可选 `payeeMerchantId` 过滤或跨商户查询交易投影；Realtime 按认证主体区分后端全局服务和商户范围。退款主单查询支持退款主单 ID 或商户退款号，未指定商户时需使用全局唯一的退款主单 ID。

`NotificationInboxController` 把操作员原始 `Authorization` 转发给集群内 NotificationCenter，不改为 SERVICE 令牌。收件箱按认证用户隔离，NotificationCenter 独立校验 Admin 签发的 issuer 与 audience，并从认证主体取得接收人；入口 Gateway 不再直接暴露 NotificationCenter。 [收件箱接口](../../loadup-modules/loadup-modules-inbox/ARCHITECTURE.md)

## UPMS 和数据库

POM 显式声明 `loadup-modules-upms-web`，由它传递 UPMS core 与登录签发适配。AdminApplication 限定自身包扫描，Boot imports 发现 UPMS persistence、app、web、authserver 自动配置。Admin 使用自有 JDBC 数据源；Flyway 显式加载 Admin、UPMS、Audit 与 Framework Sequence 迁移。应用不扫描 merchantcenter/productcenter 包，也不访问它们的表。

`UpmsAssemblyTest` 以 `ImportCandidates` 检查自动配置发现，并以 `ApplicationContextRunner` 组合 UPMS persistence/app/web/authserver 配置；夹具使用模拟 JDBC 与 Mapper，并关闭协议端点。该测试不等于真实登录或生产数据库迁移验收。

## KMS 与 JWT

Admin 通过本地 KMS，从独立的 `admin-files-<SECRET_VERSION>` 读取 `admin.p12`，使用本地 JWKSource 签发和验证 UPMS 登录令牌。Admin 的密钥和密码单独管理，OAuth server 使用自己的密钥。

## 页面和恢复运营

同一 Admin 进程提供已打包的 SPA 与后端 API。页面入口由 `AdminUiController` 转发给前端，`/admin-config.json` 发布部署编号。普通 Web 业务 Controller 直接返回 `SuccessResponse`/`PageResponse`；下游内部服务 Client 返回 `ServiceResult`，BFF 经 `ManagementResponses` 白名单映射业务拒绝，未知码、系统失败、协议/解码与传输失败统一转为 `SYS_ERROR` 的 Web `FailureResponse`，交易查询内部接口同样返回 `ServiceResult` 和 `PageDTO`，由 BFF 转为 Web `SuccessResponse`/`PageResponse`。敏感管理 API 和模块路径的 `Cache-Control: no-store` 由宿主 `loadup.webmvc.response-headers` 统一配置，覆盖成功、异常和鉴权失败响应，特殊 HTML 页面仍由 Controller 控制响应头。业务请求由 UPMS 权限控制。Payment 恢复运营通过 BFF 传递动作 scope 与已认证操作员身份，由 Payment 保存业务重试及审计。 [页面部署](README.md#admin-前端部署) · [恢复运营](README.md#payment-恢复运营)

## BFF 调用序列

下图对应 `OAuthClientManagementController`、`MerchantManagementController`、`ProductManagementController`、`ProductCenterManagementController`、`ManagementHttpConfiguration` 和各自的远端管理 API：

```mermaid
sequenceDiagram
    actor Operator as 操作员
    participant Admin as Pay Admin
    participant KMS as Admin KMS / JWKSource
    participant Center as merchantcenter 或 productcenter
    participant OAuth as oauth2-server

    Operator->>Admin: 登录
    Admin->>KMS: 获取签名能力
    KMS-->>Admin: 本地签名 JWK
    Admin-->>Operator: 操作员 JWT
    Operator->>Admin: 管理请求 + Bearer JWT
    Admin->>Admin: 验证 UPMS 登录 JWT 和动作权限
    Admin->>OAuth: client_credentials，申请目标 Center 的服务令牌
    Admin->>Center: 管理请求与目标服务令牌
    Center->>Center: 独立验证身份、audience 和权限
    Center-->>Admin: 管理结果
    Admin-->>Operator: 规范化响应
    Operator->>Admin: OAuth 客户端管理请求 + Bearer JWT
    Admin->>OAuth: client_credentials，申请 OAuth 管理服务令牌
    Admin->>OAuth: 内部管理请求与服务令牌
    OAuth->>OAuth: 验证服务令牌及动作 scope
    OAuth-->>Admin: 管理结果
    Admin-->>Operator: 规范化响应
```

创建和轮换 OAuth 凭证使用无缓存响应。结果不确定时先查询详情，再由具备权限的用户发起轮换。部署凭证配置见 [README](README.md)。

2026-12-16 在本地 OrbStack `loadup-pay` 经 Gateway `https://admin.k8s.orb.local`（解析到 Gateway 地址并校验本地 CA）实测：页面与 `/api` 可达；未携带令牌调用 `POST /api/trades/orders` 返回业务码 `UNAUTHENTICATED`；以沙箱管理员登录 `/api/auth/login` 获取 UPMS 令牌后同一请求返回 `SUCCESS` 及 Realtime 交易投影分页数据，验证了 Admin 登录令牌、动作权限、Service Auth 与当时经 Gateway 调用 Realtime 的 BFF 链路。当前交易查询已改为 Admin 经内部 Service 接口直接调用 Realtime，上线前需重新验收该链路。该验证为单节点本地 dev 环境，不代表多节点、连接峰值或生产证书与通知配置已验证。

总体服务所有权、HTTP 客户端约束和验收定义见 [Pay 总体架构](../ARCHITECTURE.md)。

Admin 通过 MerchantCenter 校验发布目标商户，通过 Payment 管理账户生命周期和发布方案。账户身份及凭证引用只写入 Payment，查询仅返回编码、渠道、模式、方式、版本、优先级和状态。方案发布使用名称和请求键生成固定引用，同一请求重放保持一致。已发布引用下拉列表按商户隔离，分配时仍服务端核对归属并获取实际规则。

UPMS 菜单权限 menu:merchants、menu:products、menu:collections 分别控制 /merchants、/products、/collections。客户端菜单和直接访问均按路径校验授权。操作权限由 BFF 逐接口检查。已有环境需要替换旧菜单、给角色重新分配菜单和操作权限，再重新登录。签约管理读取销售方案需 contract:catalog:read，门店配置读取产品合约需 contract:merchant:read。
