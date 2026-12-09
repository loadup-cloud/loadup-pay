# 按环境维护配置

直接维护 dev、test、prod；APP_ENV 默认 dev。不使用模板生成或 init。

```text
deploy/config/dev/
  common.env                    # issuer、JWKS、token endpoint 等普通配置
  oauth2-server/config.env
  oauth2-server/secret.env       # 数据库密码、KeyStore 密码，忽略提交
  oauth2-server/oauth2-server.p12 # 交易令牌签名密钥，仅挂载 OAuth server，忽略提交
  admin/admin.p12                  # 操作员登录签名密钥，仅挂载 Admin，忽略提交
  acquire/config.env
  acquire/secret.env             # 业务密钥、数据库密码、本应用 SERVICE_AUTH_CLIENT_SECRET
  ...                           # 其他六个业务应用
```

Admin 在各自 `config.env` 中配置 UPMS 登录令牌的 issuer 和 `JWT_AUDIENCE=admin`。业务服务使用 OAuth server 签发的目标受众令牌。OAuth 管理地址可通过 `OAUTH_MANAGEMENT_BASE_URL` 覆盖。

环境文件使用字面 KEY=value，不加 shell 引号、不展开变量、不执行命令。应用 config.env 覆盖 common.env；普通参数和 secret.env 不得重名。

`common.env` 设置 `TZ=Asia/Shanghai` 并注入全部应用容器；JVM 默认时区、`BusinessTime` 与 JDBC 会话时区因此一致。部署必须保留该变量，不得让容器退回 UTC；个别环境确需其他本地时区时在该环境覆盖同名变量。

每个应用配置 `<APP>_JDBC_URL`、`<APP>_JDBC_USERNAME`、`<APP>_JDBC_PASSWORD`。共用 JWT_ISSUER_URI、JWT_JWK_SET_URI；入站 audience 取 `spring.application.name`，出站目标按应用名约定 `http://<app>:8080`，因此不再需要 `<APP>_JWT_AUDIENCE` 或 `*_BASE_URL`。特殊地址在应用配置中单独覆盖。新部署不再使用离线 JWT 文件或静态公钥目录。

admin、productcenter、limitcenter、payment、acquire 配置 `SERVICE_AUTH_CLIENT_SECRET`，并在 OAuth server 数据库预置对应 RegisteredClient。共用 `SERVICE_AUTH_TOKEN_URI`。test/prod 使用 HTTPS，dev 显式允许本地 HTTP。

在 OAuth server 为业务服务登记 `<caller>.default.<audience>`，令牌身份设为调用服务，audience 设为被调用服务。为每个注册授予对应应用 `loadup.security.service-auth.registrations.<audience>.scopes` 中列出的权限。升级原来仅授权 `internal` 的注册时，先同步这些 scope，再启动使用新配置的调用方。

| 调用服务 | Audience | 配置 |
| --- | --- | --- |
| acquire | payment、realtime | [Acquire application.yml](../../loadup-pay-acquire/loadup-pay-acquire-bootstrap/src/main/resources/application.yml) |
| payment | acquire、limitcenter、realtime | [Payment application.yml](../../loadup-pay-payment/loadup-pay-payment-bootstrap/src/main/resources/application.yml) |
| limitcenter | payment | [LimitCenter application.yml](../../loadup-pay-limitcenter/loadup-pay-limitcenter-bootstrap/src/main/resources/application.yml) |
| productcenter | limitcenter、merchantcenter | [ProductCenter application.yml](../../loadup-pay-productcenter/loadup-pay-productcenter-bootstrap/src/main/resources/application.yml) |
| admin | merchantcenter、productcenter、payment、oauth2-server、realtime | [Admin application.yml](../../loadup-pay-admin/src/main/resources/application.yml) |

Admin 使用 UPMS 角色权限检查 `oauth:client:create|read|authorize|disable|expire|rotate`。到 OAuth server 的内部调用使用 `admin.default.oauth2-server`。OAuth server 校验服务身份、目标受众和管理 scope。创建或轮换响应丢失时先查询详情，再显式轮换。

在首个 Admin 实例启动前，通过现有 OAuth 服务库登记流程预置以下 client_credentials 注册。以上注册均使用 `CLIENT_SECRET_BASIC`，令牌身份配置为 `pay.service.identity=admin` 和 `pay.service.principal-type=SERVICE`。将 Admin 的 `SERVICE_AUTH_CLIENT_SECRET` 以密码散列形式登记到下列记录，scope 列表与 [Admin application.yml](../../loadup-pay-admin/src/main/resources/application.yml) 的 registrations 一致。

| Client ID | Audience |
| --- | --- |
| `admin.default.merchantcenter` | merchantcenter |
| `admin.default.productcenter` | productcenter |
| `admin.default.oauth2-server` | oauth2-server |
| `admin.default.payment` | payment |

realtime 交易查询要求商户身份，因此不用 `admin.default.realtime`，而是预置商户应用注册 `trade-query.default.realtime`：`pay.service.principal-type=MERCHANT_APP`、`pay.service.merchant-id` 等于 Admin 的 `REALTIME_MERCHANT_ID`、scope 为 `pay:realtime:trade:read`。Admin 的 `registrations.realtime.service-id` 固定为 `trade-query`。

Admin 不直连 realtime，而是以 `PAY_GATEWAY_BASE_URL`（默认 `https://cashier.k8s.orb.local`）经 Gateway 的 `/api/realtime/trades` 调用。OrbStack 的 dev 配置使用 `https://cashier.k8s.orb.local`。将收银台的网关证书保存为 `deploy/config/dev/admin/gateway-ca.crt`，`configmap.py create admin` 会把它放入 `admin-files` Secret，`SPRING_APPLICATION_JSON` 的 `loadup-gateway` trust bundle 从该文件读取证书。集群 DNS 需把收银台域名指向网关地址。test/prod 使用公共证书和环境 DNS，不需要该文件。

LIMITCENTER_PERMIT_SECRET、PAYMENT_INPUT_FINGERPRINT_KEY 继续保留原值，至少 32 个 UTF-8 字节。Payment 安全输入还需要独立的加密密钥库，见下节。

dev 的 `up.py admin` 准备缺失的 Admin PKCS12，`up.py oauth2-server` 准备 OAuth PKCS12 和调用方凭证，`up.py all` 准备两者。需先在 OAuth server 数据库中创建对应客户端记录。test/prod 手动准备独立签名材料。

在目标环境的 `admin/` 生成独立的 PKCS12，文件名为 `admin.p12`，默认签名别名为 `admin-jwt`。将独立密码保存为 Admin `secret.env` 的 `ADMIN_KEYSTORE_PASSWORD`。配置工具将文件保存为 `admin-files-<SECRET_VERSION>` 并只读挂载。首次切换密钥后，已有 Admin 登录令牌需重新登录获取。

```bash
# 先准备 OAuth server 数据库并预置 RegisteredClient 客户端记录，并完成 framework 的本地构建安装。
APP_ENV=dev python3 scripts/configmap.py check all
APP_ENV=dev IMAGE_TAG=oauth-001 python3 scripts/up.py oauth2-server
APP_ENV=dev IMAGE_TAG=auth-002 python3 scripts/up.py all
```

配置工具按内容计算 immutable 快照版本；配置换版通过滚动重启生效，ConfigMap 不自动刷新 Bean。test/prod 集群操作还需显式指定 KUBE_CONTEXT；namespace 固定 loadup-pay，当前镜像流程仍面向 OrbStack 本地镜像，不自动推送远程镜像。

每套部署必须在 `config.env` 显式提供 `DEPLOYMENT_CODE` 与 `DEPLOYMENT_DATABASE_SCHEMA`；应用配置不提供默认值，缺失时启动失败。业务表不含 tenant_id，隔离由固定 schema 和数据库权限保证。旧 ignored JWT 文件和已运行旧资源没有自动删除，须在完成迁移验收后退役。

## Payment 安全输入密钥库

在目标环境的 `payment/` 放置 `payment-input.p12`，并在同目录的 `secret.env` 配置 `KMS_KEYSTORE_PASSWORD`。默认使用 PKCS12 中名为 `payment-input` 的 AES-256 密钥，可通过 `PAYMENT_INPUT_ENCRYPTION_KEY` 指定既定别名。为每个环境使用独立密钥材料，保留现有密钥库以解密仍有效的安全输入。

初始化新环境时，在受控终端设置 `KMS_KEYSTORE_PASSWORD` 环境变量，再创建密钥。将路径中的 `dev` 替换为实际目标环境。

```bash
keytool -genseckey -alias payment-input -keyalg AES -keysize 256 \
  -storetype PKCS12 -keystore deploy/config/dev/payment/payment-input.p12 \
  -storepass:env KMS_KEYSTORE_PASSWORD -keypass:env KMS_KEYSTORE_PASSWORD
```

发布工具将文件放入独立的不可变 Secret `payment-files-<SECRET_VERSION>` 并只读挂载。Payment 启动时执行一次合成数据的加解密验证。直接运行 JAR 时可通过 `PAYMENT_KMS_KEYSTORE_LOCATION` 指向本地文件，并提供相同的密码环境变量。
