# Pay Admin

Admin 是操作员控制台和后端代理（BFF），负责 UPMS 登录、权限与审计，并为商户、产品、合约、OAuth 客户端和操作员收件箱提供管理 API。它不直接访问 merchantcenter、productcenter、NotificationCenter 或 OAuth server 数据库，也不复制这些服务的业务数据或客户端注册。

## Admin 前端部署

Pay Admin 使用一个镜像提供页面和 API。发布脚本在并列的 `loadup-admin` 仓库安装锁定依赖并执行 `pnpm run build`，再通过 Maven 把 `dist/` 放入 Admin JAR。前端位于其他路径时设置 `ADMIN_FRONTEND_DIR`。同一镜像可用于不同环境，浏览器通过 `/admin-config.json` 取得服务器的 `DEPLOYMENT_CODE`。

从 Pay 仓库根目录执行发布。直接构建镜像时用 `scripts/build.py admin`。

```sh
APP_ENV=dev IMAGE_TAG=admin-console-dev-001 python3 scripts/up.py admin
```

首次发布先准备数据库、配置快照与 Admin 签名材料。开发库可从沙箱基础数据初始化账号、OAuth 注册和商户合约。 [配置发布](../deploy/README.md#发布) · [沙箱基础数据](../deploy/sql/sandbox/README.md)

管理站点使用独立 `loadup-pay-admin` Gateway 和 HTTPS 域名，默认 ClusterIP，必须配置可信 CIDR，页面及 `/api/` 同源。OrbStack 管理域名为 `admin.k8s.orb.local`，收银台使用 `cashier.k8s.orb.local`。Spring Boot 为 `/trades` 等页面路径返回前端页面，API 保留自身的业务响应契约。 [管理域名与本地证书](../deploy/gateway/README.md#orbstack-本地域名)

Pay 只开放匿名登录。发布脚本为前端设置 `VITE_LOADUP_PASSWORD_RESET=false`，隐藏找回密码入口并将重置页直达请求转回登录页。独立构建和本地联调时也需设置此变量。

修改前端时可通过 Vite 获取热更新。在一个终端转发 K8s 后端，在第二个终端从 `loadup-admin` 启动开发服务器。

```sh
kubectl --context orbstack -n loadup-pay port-forward svc/admin 18080:8080
```

```sh
LOADUP_API_TARGET=http://127.0.0.1:18080 VITE_LOADUP_TENANT_CODE=local \
  VITE_LOADUP_PASSWORD_RESET=false pnpm run dev --port 15173 --strictPort
```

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

创建和轮换响应只返回一次新的明文 client secret。Admin 通过 `loadup.webmvc.response-headers` 为 `/api/oauth/clients/**`、`/api/admin/payment/recovery/tasks/**`、`/api/trades/**`、`/api/auth/password-policy` 和 `/api/upms/user/sensitive` 配置 `Cache-Control: no-store`，Web Controller 直接返回 `SuccessResponse`/`PageResponse`，不手动设置响应头。下游内部服务 Client 返回 `ServiceResult`，BFF 仅按本地白名单映射业务拒绝；未知码、系统失败、协议/解码和传输失败统一映射为 `SYS_ERROR` 的 Web `FailureResponse`，不得将凭证写入日志、异常、审计记录或响应缓存。如果创建或轮换响应丢失，结果未知：先查询详情，再明确执行轮换并安全交付新密钥。轮换立即替换唯一有效 secret，不提供重叠窗口；既有 JWT 在各自到期前仍有效。

Admin 尽力记录成功、失败和拒绝的 MVC 请求轨迹。OAuth server 在自身数据库事务中原子提交成功的客户端变更及对应 AuditFacade 事件；审计内容排除凭证和含密钥的请求/响应载荷。此 BFF 不开放 OAuth server 的公开管理端点，也不访问其数据库。

## Merchant 与 Product 管理

Admin 代理 merchantcenter 和 productcenter 的管理服务。目标服务验证 OAuth issuer、目标受众、Admin 服务身份和动作 scope。

- `/api/merchantmng/**`：商户资料、关系和动作授权的管理接口。
- `/api/merchantmng/product/**`：目录详情及商户合约预览、签署、查询和状态管理。
- `/api/productmng/**`：目录版本、商户合约和额度策略发布管理。

Admin 不持有这些领域的权威数据；商户主档、商业合约和额度策略发布归 merchantcenter，产品目录归 productcenter。

## 交易查询

Admin 代理 realtime 的交易投影查询，下列路由均为 POST，所需权限为 `pay:realtime:trade:read`：

| Admin 路径 | 说明 |
| --- | --- |
| `/api/trades/orders` | 按商户订单号、状态和创建时间分页查询订单投影 |
| `/api/trades/payments` | 按订单号、状态和创建时间分页查询支付投影 |
| `/api/trades/refunds` | 按退款请求号、订单号、状态和创建时间分页查询退款投影 |
| `/api/trades/detail` | 按订单号读取订单投影和退款汇总 |
| `/api/trades/refund-requests/detail` | 按 `refundRequestId` 或 `merchantRefundNo` 二选一查询退款业务主单 |

订单、支付和退款列表保留 Realtime 的分页结果。查询请求的 `payeeMerchantId` 可选，用于缩小到指定商户；省略时由 Realtime 按调用主体授权范围查询。授权失败时返回 `REALTIME_QUERY_FORBIDDEN`。未指定商户的 SERVICE 查询只能按全局唯一的 `refundRequestId` 查询退款主单，按 `merchantRefundNo` 查询会返回参数错误。未知码、系统失败、协议/解码和传输失败统一映射为 `SYS_ERROR`。

Admin 不绑定固定商户，交易查询由 `MerchantTradeQueryHttpService` 通过集群内部接口 `/api/internal/v1/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}` 直接调用 realtime，不经过 Gateway；该内部接口只允许具备 `pay:realtime:trade:read` 的 SERVICE 主体。Admin 用 Service Auth 获取 `admin.default.realtime` 的 SERVICE 令牌，OAuth server 需预置该注册并授予 `pay:realtime:trade:read`。UPMS 角色是否具备 `pay:realtime:trade:read` 决定操作员能否使用交易查询；`/api/realtime/trades/**` 的 Web 查询接口虽不再由入口 Gateway 暴露，Realtime 仍把商户令牌限定到令牌 `merchant_id`，跨商户查询只对具备该权限的 SERVICE 主体开放。`V20261208000000__trade_query_permissions.sql` 声明菜单与动作权限。

## Payment 恢复运营

`POST /api/admin/payment/recovery/tasks/{failed,detail,retry}` 提供失败任务列表、详情与重排。Admin 校验 UPMS 用户权限并向 Payment 传递已认证操作员身份，Payment 核对原任务、业务状态和重试回执。 [任务类型与请求字段](../loadup-pay-payment/README.md#失败恢复任务)

## UPMS、签名密钥与启动配置

Admin 通过 `loadup-modules-upms-web` 引入 UPMS web、登录签发适配及其传递的 core 与默认持久化。`AdminApplication` 仅扫描 `io.github.loadup.admin`；UPMS 的 persistence、app、web、authserver 通过 Spring Boot 自动配置导入发现，不扩大包扫描或访问其他 Pay 领域表。UPMS 使用 Admin 自有数据库，迁移扫描范围包括 `db/migration/pay/common/admin`、`db/migration/modules/postgresql/upms` 和 `db/migration/modules/postgresql/audit`；Sequence 建表脚本由 Framework 组件迁移提供。

Admin 使用本地 KMS binder 装载 PKCS12 keystore：路径由 `ADMIN_KEYSTORE_LOCATION` 指定，默认 `file:/var/run/loadup/secrets/admin.p12`；密码从 `KMS_KEYSTORE_PASSWORD` 环境变量读取。JWT 签名密钥名称由 `ADMIN_SIGNING_KEY` 指定，默认 `admin-jwt`，版本为 1。密钥文件及密码应由部署 Secret 安全挂载和注入。应用自身 OAuth2 协议端点关闭；公开的 `GET /oauth2/jwks` 仅用于提供 Admin 的公钥。

HTTP 默认 8080。运行需设置 `ADMIN_JDBC_URL`、`ADMIN_JDBC_USERNAME`、`ADMIN_JDBC_PASSWORD`、`DEPLOYMENT_CODE`、`DEPLOYMENT_DATABASE_SCHEMA`，以及按部署设置 `JWT_ISSUER_URI`、`JWT_AUDIENCE` 和 keystore 配置。默认 issuer 为 `http://admin:8080`，audience 为 `admin`；`/api/auth/login` 是安全配置中的公开登录入口。虚拟线程默认关闭。 [应用配置](src/main/resources/application.yml) · [应用架构](ARCHITECTURE.md)

## 装配与验收状态

`UpmsAssemblyTest` 检查 UPMS 自动配置候选发现及 persistence/app/web/authserver 的组合 Bean 注册；测试夹具使用模拟 JDBC/Mapper，并关闭该夹具的协议端点。因此它只证明装配，不证明真实登录、生产安全链、数据库迁移或完整 Admin 启动通过。现有 AuthServer 登录/权限测试和 Admin Controller 测试仍在仓库中。本次文档整理未运行构建或测试。

组件边界、数据库所有权及应用间 HTTP 规则见 [Pay 总体架构](../ARCHITECTURE.md)；Admin BFF、UPMS 和密钥职责见 [Admin 架构](ARCHITECTURE.md)。

## 渠道商户账户与方案

在「收款管理」查询商户，打开「渠道账户与收款方案」。账户管理使用 merchant:binding:manage，方案发布使用 merchant:routing:publish，查询使用 merchant:read，分配使用 merchant:write。现有环境须登记新增 UPMS 权限、给角色授权并刷新登录，另按 application.yml 更新 admin.default.payment 的 OAuth scopes。前端和后端须同步发布。

管理 API 前缀为 `/api/merchantmng/collections`。accounts、references 传 payeeMerchantId 和可选 after，每次最多 50 项。publishAccount 复用 Payment 的类型化账户命令，suspendAccount、revokeAccount 使用绑定编码和 expectedVersion。publishProfile 传 payeeMerchantId、name、32 位小写十六进制 requestKey 和有序 rules。下面是一条方案发布请求。

```json
{"payeeMerchantId":"M1","name":"上海直营","requestKey":"0123456789abcdef0123456789abcdef","rules":[{"bindingCode":"WX_SH","channel":"WECHAT","accessMode":"DIRECT","method":"H5"}]}
```

先在 Payment 准备实际签名凭证、渠道参数与对应回调配置。账户发布只保存资源引用，不能证明渠道联网正常。

## 业务菜单

| 菜单 | 路由 | 操作 |
|---|---|---|
| 商户管理 | `/merchants` | 商户查询、创建、资料维护、停启、签约和合约版本管理 |
| 产品与销售方案 | `/products` | 产品信息、销售方案、条件组和条件库的维护与发布 |
| 收款管理 | `/collections` | 渠道商户账户、收款方案、门店分配与静态码 |

商户管理与收款管理默认分页展示商户。名称、简称、省份、城市支持部分匹配，商户 ID、编码、类型、行业、国家代码和状态精确匹配。多个条件同时生效。签约从已发布销售方案中选择，产品维护使用独立入口。

### 静态收银台建单授权

具备 `pay:customer:manage` 的管理员在「收款管理 → 门店配置」查看、开通或撤销商户级建单授权。开通后 `cashier-static` 可为该商户各门店创建订单，退款权限独立管理。撤销按授权版本校验，失败后先刷新状态。

### 交易查询范围

在「交易查询」选择商户后可选其门店，点击「筛选交易」后，订单、支付、退款共享范围。「清除范围」清空两项条件。候选列表需要 `merchant:read`，具备交易查询权限的用户也可以直接输入名称片段、完整编码或 ID。详情展示订单归属、收款方案及渠道账户版本 ID。
