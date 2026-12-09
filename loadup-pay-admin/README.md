# Pay Admin

Admin 是操作员控制台和后端代理（BFF），负责 UPMS 登录、权限与审计，并为商户、产品、合约和 OAuth 客户端管理提供管理 API。它不直接访问 merchantcenter、productcenter 或 OAuth server 数据库，也不复制这些服务的业务数据或客户端注册。

## Admin 前端部署

Pay Admin 使用一个镜像提供页面和 API。发布脚本在并列的 `loadup-admin` 仓库安装锁定依赖并执行 `pnpm run build`，再通过 Maven 把 `dist/` 放入 Admin JAR。前端位于其他路径时设置 `ADMIN_FRONTEND_DIR`。同一镜像可用于不同环境，浏览器通过 `/admin-config.json` 取得服务器的 `DEPLOYMENT_CODE`。

从 `loadup-pay` 根目录构建。OrbStack 的 Admin 部署直接使用本地镜像。

```sh
APP_ENV=dev IMAGE_TAG=admin-console-20261209-1 python3 scripts/build.py admin
kubectl --context orbstack -n loadup-pay set image deployment/admin \
  admin=loadup-pay/admin:admin-console-20261209-1
kubectl --context orbstack -n loadup-pay rollout status deployment/admin
```

每次发布使用新镜像标签。首次发布或配置变更按 [配置发布](../deploy/CONFIGURATION.md#发布) 准备数据库、ConfigMap 和 Secret。清库后从 [沙箱基础数据](../deploy/sql/sandbox/README.md) 初始化 Admin 账号、OAuth 和商户合约。

管理站点使用独立 HTTPS 域名，页面及 `/api/` 同源。OrbStack 管理域名为 `admin.k8s.orb.local`，收银台使用 `cashier.k8s.orb.local`。Spring Boot 为 `/trades` 等页面路径返回前端页面，API 继续使用其 HTTP 和业务错误约定。 [管理域名与本地证书](../deploy/gateway/README.md#orbstack-本地域名)

修改前端时可通过 Vite 获取热更新。在一个终端转发 K8s 后端，在第二个终端从 `loadup-admin` 启动开发服务器。

```sh
kubectl --context orbstack -n loadup-pay port-forward svc/admin 18080:8080
```

```sh
LOADUP_API_TARGET=http://127.0.0.1:18080 VITE_LOADUP_TENANT_CODE=local \
  pnpm run dev --port 15173 --strictPort
```

2026-12-09 已部署合并镜像 `admin-console-20261209-1`。通过管理域名的 HTTPS 验证了登录、直接请求 `/trades`、页面静态资源和订单详情。沙箱订单 `20261209010000000000000000010002` 返回 `PAID`、已付 100 分。浏览器使用 OrbStack 自动签发的本地 HTTPS 证书。

## OAuth 客户端管理

下列路由均为 POST：

| Admin 路径 | OAuth server 内部路径 | 所需权限 |
| --- | --- | --- |
| `/api/oauth/clients/{registrationId}/create` | `/api/internal/v1/oauth/clients/{registrationId}/create` | `oauth:client:create` |
| `/api/oauth/clients/{registrationId}/detail` | `/api/internal/v1/oauth/clients/{registrationId}/detail` | `oauth:client:read` |
| `/api/oauth/clients/{registrationId}/authorization` | `/api/internal/v1/oauth/clients/{registrationId}/authorization` | `oauth:client:authorize` |
| `/api/oauth/clients/{registrationId}/disable` | `/api/internal/v1/oauth/clients/{registrationId}/disable` | `oauth:client:disable` |
| `/api/oauth/clients/{registrationId}/expiry` | `/api/internal/v1/oauth/clients/{registrationId}/expiry` | `oauth:client:expire` |
| `/api/oauth/clients/{registrationId}/rotate` | `/api/internal/v1/oauth/clients/{registrationId}/rotate` | `oauth:client:rotate` |

管理接口由 UPMS 用户登录，按角色授予的动作权限校验。`V20261114120000__oauth_client_permissions.sql` 声明商户、产品、额度策略和 OAuth 客户端管理权限。通过 UPMS 将所需权限分配给角色。

Admin 通过 Framework Service Auth 为各目标获取 SERVICE 令牌。Admin 审计记录 UPMS 用户 ID，下游记录已认证服务身份。凭证准备见 [部署配置](../deploy/config/README.md)。

创建和轮换响应只返回一次新的明文 client secret，并设置 `Cache-Control: no-store`。不得将凭证写入日志、异常、审计记录或响应缓存。如果创建或轮换响应丢失，结果未知：先查询详情，再明确执行轮换并安全交付新密钥。轮换立即替换唯一有效 secret，不提供重叠窗口；既有 JWT 在各自到期前仍有效。

Admin 尽力记录成功、失败和拒绝的 MVC 请求轨迹。OAuth server 在自身数据库事务中原子提交成功的客户端变更及对应 AuditFacade 事件；审计内容排除凭证和含密钥的请求/响应载荷。此 BFF 不开放 OAuth server 的公开管理端点，也不访问其数据库。

## Merchant 与 Product 管理

Admin 代理 merchantcenter 和 productcenter 的管理服务。目标服务验证 OAuth issuer、目标受众、Admin 服务身份和动作 scope。

- `/api/merchantmng/**`：商户资料、关系和动作授权的管理接口。
- `/api/merchantmng/product/**`：目录详情及商户合约预览、签署、查询和状态管理。
- `/api/productmng/**`：目录版本、商户合约和额度策略发布管理。

Admin 不持有这些领域的权威数据；商户数据归 merchantcenter，产品目录、商业合约和额度策略发布归 productcenter。

## 交易查询

Admin 代理 realtime 的交易投影查询，下列路由均为 POST，所需权限为 `pay:realtime:trade:read`：

| Admin 路径 | 说明 |
| --- | --- |
| `/api/trades/orders` | 按商户订单号、状态和创建时间分页查询订单投影 |
| `/api/trades/payments` | 按订单号、状态和创建时间分页查询支付投影 |
| `/api/trades/refunds` | 按退款请求号、订单号、状态和创建时间分页查询退款投影 |
| `/api/trades/detail` | 按订单号读取订单投影和退款汇总 |
| `/api/trades/refund-requests/detail` | 按 `refundRequestId` 或 `merchantRefundNo` 二选一查询退款业务主单 |

查询范围由服务端配置 `loadup.admin.trade.merchant-id`（环境变量 `REALTIME_MERCHANT_ID`）固定，Admin 覆盖请求中的收款商户，不接受客户端自报商户身份。Admin 不直连 realtime，而是通过 Gateway 的 `/api/realtime/trades`（`PAY_GATEWAY_BASE_URL`）访问，并用 Service Auth 获取令牌：注册 `realtime` 的 `service-id` 为 `trade-query`，令牌身份为 MERCHANT_APP，商户为同一配置值；OAuth 客户端 `trade-query.default.realtime` 需在 OAuth server 预置。`V20261208000000__trade_query_permissions.sql` 声明菜单与动作权限。

2026-12-09 清库后，通过本地前端代理完成 Admin 登录和订单详情查询，返回支付宝沙箱新订单 `PAID`、已付 100 分。 [清库验收记录](../deploy/sql/sandbox/README.md#2026-12-09-验收)

## UPMS、签名密钥与启动配置

Admin 直接依赖 UPMS infrastructure、web 和 authserver 装配。`AdminApplication` 仅扫描 `io.github.loadup.admin`；UPMS 的 persistence、app、web、authserver 通过 Spring Boot 自动配置导入发现，不扩大包扫描或访问其他 Pay 领域表。UPMS 使用 Admin 自有数据库，迁移扫描范围包括 `db/migration/pay/common/admin`、`db/migration/modules/postgresql/upms` 和 `db/migration/modules/postgresql/audit`；Sequence 建表脚本由 Framework 组件迁移提供。

Admin 使用本地 KMS binder 装载 PKCS12 keystore：路径由 `ADMIN_KEYSTORE_LOCATION` 指定，默认 `file:/var/run/loadup/secrets/admin.p12`；密码从 `KMS_KEYSTORE_PASSWORD` 环境变量读取。JWT 签名密钥名称由 `ADMIN_SIGNING_KEY` 指定，默认 `admin-jwt`，版本为 1。密钥文件及密码应由部署 Secret 安全挂载和注入。应用自身 OAuth2 协议端点关闭；公开的 `GET /oauth2/jwks` 仅用于提供 Admin 的公钥。

主配置位于 `src/main/resources/application.yml`。运行需设置 `ADMIN_JDBC_URL`、`ADMIN_JDBC_USERNAME`、`ADMIN_JDBC_PASSWORD`、`DEPLOYMENT_CODE`、`DEPLOYMENT_DATABASE_SCHEMA`，以及按部署设置 `JWT_ISSUER_URI`、`JWT_AUDIENCE` 和 keystore 配置。默认 issuer 为 `http://admin:8080`，audience 为 `admin`；`/api/auth/login` 是安全配置中的公开登录入口。虚拟线程默认关闭，管理端点不会因本地配置自动开放。

## 装配与验收状态

`UpmsAssemblyTest` 检查 UPMS 自动配置候选发现及 persistence/app/web/authserver 的组合 Bean 注册；测试夹具使用模拟 JDBC/Mapper，并关闭该夹具的协议端点。因此它只证明装配，不证明真实登录、生产安全链、数据库迁移或完整 Admin 启动通过。现有 AuthServer 登录/权限测试和 Admin Controller 测试仍在仓库中。本次文档整理未运行构建或测试。

组件边界、数据库所有权及应用间 HTTP 规则见 [Pay 总体架构](../ARCHITECTURE.md)；Admin BFF、UPMS 和密钥职责见 [Admin 架构](ARCHITECTURE.md)。
