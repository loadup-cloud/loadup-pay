# 按环境维护配置

通过 `APP_ENV` 选择 `dev`、`test` 或 `prod`，默认 `dev`。可用 `CONFIG_DIR` 指向独立配套目录。 [发布操作](../README.md)

```text
deploy/config/dev/
  common.env                    # issuer、JWKS、token endpoint 等普通配置
  oauth2-server/config.env
  oauth2-server/secret.env       # 数据库密码、KeyStore 密码，忽略提交
  oauth2-server/oauth2-server.p12 # 交易令牌签名密钥，仅挂载 OAuth server，忽略提交
  admin/admin.p12                  # 操作员登录签名密钥，仅挂载 Admin，忽略提交
  cashier/config.env
  cashier/secret.env             # 服务令牌和静态码专用创单密钥，可选微信 OAuth 凭证
  acquire/config.env
  acquire/secret.env             # 业务密钥、数据库密码、本应用 SERVICE_AUTH_CLIENT_SECRET
  ...                           # 其他应用配置
```

Admin 在各自 `config.env` 中配置 UPMS 登录令牌的 issuer 和 `JWT_AUDIENCE=admin`。业务服务使用 OAuth server 签发的目标受众令牌。OAuth 管理地址可通过 `OAUTH_MANAGEMENT_BASE_URL` 覆盖；内部 NotificationCenter 地址可通过 `NOTIFICATIONCENTER_BASE_URL` 覆盖。

环境文件使用字面 KEY=value，不加 shell 引号、不展开变量、不执行命令。应用 config.env 覆盖 common.env；普通参数和 secret.env 不得重名。

`common.env` 设置 `TZ=Asia/Shanghai` 并注入全部应用容器；JVM 默认时区、`BusinessTime` 与 JDBC 会话时区因此一致。部署必须保留该变量，不得让容器退回 UTC；个别环境确需其他本地时区时在该环境覆盖同名变量。

九个数据库应用各自配置对应的 JDBC 地址、用户名与密码。OAuth2 Server 使用 `AUTHSERVER_JDBC_*`，其余数据库应用以各自 `application.yml` 为准。Cashier 不配置数据库、Redis、Flyway 或 JDBC；`common.env` 中的存储键不会注入 Cashier，其 `config.env` 或 `secret.env` 出现这些键会被拒绝。共用 JWT_ISSUER_URI、JWT_JWK_SET_URI；入站 audience 取 `spring.application.name`，出站目标按应用名约定 `http://<app>:8080`，因此不再需要 `<APP>_JWT_AUDIENCE` 或 `*_BASE_URL`。特殊地址在应用配置中单独覆盖。服务令牌由 OAuth2 Server 按需签发。

## 服务调用凭证

admin、productcenter、limitcenter、payment、acquire、cashier 配置 `SERVICE_AUTH_CLIENT_SECRET`，并在 OAuth server 数据库预置对应 RegisteredClient。共用 `SERVICE_AUTH_TOKEN_URI`。test/prod 使用 HTTPS，dev 显式允许本地 HTTP。

在 OAuth server 为业务服务登记 `<caller>.default.<audience>`，令牌身份设为调用服务，audience 设为被调用服务。为每个注册授予对应应用 `loadup.security.service-auth.registrations.<audience>.scopes` 中列出的权限。

| 调用服务 | Audience | 配置 |
| --- | --- | --- |
| acquire | payment、realtime、limitcenter | [Acquire application.yml](../../loadup-pay-acquire/loadup-pay-acquire-bootstrap/src/main/resources/application.yml) |
| payment | acquire、limitcenter、realtime | [Payment application.yml](../../loadup-pay-payment/loadup-pay-payment-bootstrap/src/main/resources/application.yml) |
| limitcenter | payment | [LimitCenter application.yml](../../loadup-pay-limitcenter/loadup-pay-limitcenter-bootstrap/src/main/resources/application.yml) |
| productcenter | limitcenter、merchantcenter | [ProductCenter application.yml](../../loadup-pay-productcenter/loadup-pay-productcenter-bootstrap/src/main/resources/application.yml) |
| admin | merchantcenter、productcenter、payment、oauth2-server、realtime | [Admin application.yml](../../loadup-pay-admin/src/main/resources/application.yml) |
| cashier | acquire、merchantcenter、productcenter | [Cashier application.yml](../../loadup-pay-cashier/loadup-pay-cashier-bootstrap/src/main/resources/application.yml) |

Admin 使用 UPMS 角色权限检查 `oauth:client:create|read|authorize|disable|expire|rotate`。到 OAuth server 的内部调用使用 `admin.default.oauth2-server`。OAuth server 校验服务身份、目标受众和管理 scope。创建或轮换响应丢失时先查询详情，再显式轮换。

在首个 Admin 实例启动前，通过现有 OAuth 服务库登记流程预置以下 client_credentials 注册。以上注册均使用 `CLIENT_SECRET_BASIC`，令牌身份配置为 `pay.service.identity=admin` 和 `pay.service.principal-type=SERVICE`。将 Admin 的 `SERVICE_AUTH_CLIENT_SECRET` 以密码散列形式登记到下列记录，scope 列表与 [Admin application.yml](../../loadup-pay-admin/src/main/resources/application.yml) 的 registrations 一致。

| Client ID | Audience |
| --- | --- |
| `admin.default.merchantcenter` | merchantcenter |
| `admin.default.productcenter` | productcenter |
| `admin.default.oauth2-server` | oauth2-server |
| `admin.default.payment` | payment，保留 recovery 权限，另授予 `pay:admin:payment:binding:` 下的 read、publish、suspend、revoke 及 `pay:admin:payment:routing:` 下的 read、publish，逐项按 Admin application.yml 登记 |
| `admin.default.realtime` | realtime |

Admin 通过 `admin.default.realtime` 的 SERVICE 令牌查询交易投影，scope `pay:realtime:trade:read` 由 Admin application.yml 的 registrations 声明。Realtime 对商户主体限定 merchant_id，对具备权限的 SERVICE 主体允许跨商户查询和可选 `payeeMerchantId` 过滤；Admin 不绑定固定商户。UPMS 角色需授予 `pay:realtime:trade:read` 才能访问 Admin 的交易查询接口。

Admin 通过集群 Service DNS 直接调用 realtime 内部接口 `/api/internal/v1/realtime/trades/**`，不经过 Gateway。`loadup.http.clients.realtime` 使用命名客户端默认地址 `http://realtime:8080`，无需配置网关地址或信任证书；入口 Gateway 不暴露 realtime。

Admin 的 `/api/inbox/**` 同源 BFF 把操作员原始令牌转发到集群内 NotificationCenter，不使用 Admin SERVICE 令牌，因此无需登记 `admin.default.notificationcenter`。NotificationCenter 独立校验 Admin issuer、audience 与操作员身份；入口 Gateway 不再直接转发 NotificationCenter。

LIMITCENTER_PERMIT_SECRET、PAYMENT_INPUT_FINGERPRINT_KEY 继续保留原值，至少 32 个 UTF-8 字节。Payment 安全输入还需要独立的加密密钥库，见下节。

## Admin 签名密钥

在目标环境的 `admin/` 准备独立 PKCS12 `admin.p12`，默认签名别名为 `admin-jwt`。将密码保存为 Admin `secret.env` 的 `ADMIN_KEYSTORE_PASSWORD`。文件放入版本化的 `admin-files` Secret 并只读挂载。dev 的 `up.py admin` 和 `up.py all` 可准备缺失的 Admin KeyStore，test/prod 需自行准备独立签名材料。

## OAuth2 Server 签名与客户端

在目标环境的 `oauth2-server/` 放置 `oauth2-server.p12`，包含 `AUTHSERVER_SIGNING_KEY` 指定的 RSA alias。在同目录的 `secret.env` 提供 `AUTHSERVER_JDBC_PASSWORD` 与 `KMS_KEYSTORE_PASSWORD`。发布工具仅将签名文件挂载到 OAuth2 Server。dev 的 `up.py oauth2-server` 和 `up.py all` 会准备缺失的 KeyStore 与调用方配置，保留现有凭证。

各调用方的 `SERVICE_AUTH_CLIENT_SECRET` 须与数据库中对应的 RegisteredClient 匹配。发布之前完成客户端注册，应用启动只读取数据库配置。静态码入口的独立 `MERCHANT_APP` 客户端 `cashier-static` 使用 Cashier `secret.env` 中的 `CASHIER_STATIC_CLIENT_SECRET`，令牌只申请 `pay:acquire:static pay:product:admit`，受众覆盖 `acquire`、`productcenter` 和 `merchantcenter`。 [OAuth2 Server](../../loadup-pay-oauth2-server/README.md) · [开发沙箱初始化](../sql/sandbox/README.md)

## Cashier 专用配置

`cashier/config.env` 必填 `DEPLOYMENT_CODE`、HTTPS 源 `CASHIER_PUBLIC_ORIGIN`（无路径、查询或凭据，拒绝示例域名）和 `STATIC_QR_PRODUCT_ID`；后者须与 Acquire、MerchantCenter 配置一致。`JWT_ISSUER_URI`、`JWT_JWK_SET_URI` 来自 `common.env`，Cashier 作为资源服务启用 JWKS 验签，拒绝旧公钥文件配置。

`cashier/secret.env` 必填 `SERVICE_AUTH_CLIENT_SECRET`（服务令牌）和 `CASHIER_STATIC_CLIENT_SECRET`（`cashier-static` 创单）；服务令牌获取地址使用 `common.env` 的 `SERVICE_AUTH_TOKEN_URI`。不要把凭证放入 `config.env`。启用微信 JSAPI 时，同时提供 `CASHIER_WECHAT_OAUTH_APP_ID`（`config.env`）与 `CASHIER_WECHAT_OAUTH_SECRET`（`secret.env`），两者须同时存在或同时留空。

Cashier 不接受任何数据库、Flyway、JDBC 或 Redis 配置。`configmap.py check cashier` 会过滤继承自 `common.env` 的存储键，并拒绝 Cashier 自有配置文件中的同类键。

每套部署为各应用显式提供 `DEPLOYMENT_CODE`；九个数据库应用同时提供 `DEPLOYMENT_DATABASE_SCHEMA` 并使用匹配的数据库角色，Cashier 不配置数据库 schema 或角色。运行角色仅授予业务所需权限，核心事实表不授予 DELETE，归档另定保留策略。快照生效、轮转与回退见 [部署架构](../ARCHITECTURE.md#配置快照与滚动发布)。

## Payment 安全输入密钥库

在目标环境的 `payment/` 放置 `payment-input.p12`，并在同目录的 `secret.env` 配置 `KMS_KEYSTORE_PASSWORD`。默认使用 PKCS12 中名为 `payment-input` 的 AES-256 密钥，可通过 `PAYMENT_INPUT_ENCRYPTION_KEY` 指定既定别名。为每个环境使用独立密钥材料，保留现有密钥库以解密仍有效的安全输入。

初始化新环境时，在受控终端设置 `KMS_KEYSTORE_PASSWORD` 环境变量，再创建密钥。将路径中的 `dev` 替换为实际目标环境。

```bash
keytool -genseckey -alias payment-input -keyalg AES -keysize 256 \
  -storetype PKCS12 -keystore deploy/config/dev/payment/payment-input.p12 \
  -storepass:env KMS_KEYSTORE_PASSWORD -keypass:env KMS_KEYSTORE_PASSWORD
```

发布工具将文件放入独立的不可变 Secret `payment-files-<SECRET_VERSION>` 并只读挂载。Payment 启动时执行一次合成数据的加解密验证。直接运行 JAR 时可通过 `PAYMENT_KMS_KEYSTORE_LOCATION` 指向本地文件，并提供相同的密码环境变量。

## 退款与渠道回调授权

在 OAuth 注册库中按调用方登记以下权限。同一个目标注册还需保留该调用方在应用配置中声明的其他业务权限。

| 调用方 | audience | 权限 |
| --- | --- | --- |
| Acquire SERVICE | payment | `pay:payment:refund-execution`、`pay:payment:callback:receive` |
| Payment SERVICE | acquire | `pay:acquire:refund:execution-outcome` |
| Acquire SERVICE | realtime | `pay:realtime:projection:refund`、`pay:realtime:projection:refund-summary`、`pay:realtime:projection:refund-request` |
| Acquire SERVICE | limitcenter | `pay:limit:refund:restore` |
| 具有退款权限的商户 | acquire | `pay:acquire:refund:create` |
| 商户与 Admin SERVICE 查询 | realtime | `pay:realtime:trade:read` |

Payment 的 `loadup.modules.payment.channel-callback.endpoints.<endpointRef>` 需要设置 `channel` 和已发布的 `binding-revision-id`。渠道通知地址指向独立回调域名 `callback.hostname` 的 `/api/acquire/channel-callbacks/<endpointRef>`，使用独立退款通知的渠道加上 `/refund`；不要使用交易域名。商户直连 API 使用独立 `api.hostname` 的订单、付款、退款、关闭、会话撤销和通知查询 POST 接口，不经过 Cashier。如果环境配置覆盖 Acquire 的部署头排除列表，保留 `/api/acquire/channel-callbacks/**`。回调转发客户端使用 Acquire 的部署标识及 SERVICE 凭证。
