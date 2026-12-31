# LoadUp Pay

面向商户和子商户的外部渠道收单平台。十个 Spring Boot 应用覆盖静态码与订单收银台、商户和产品管理、收单、付款及退款、交易查询和通用通知。运行基线为 Java 25、Spring Boot 4.2.0 与 PostgreSQL，应用间使用 Spring HTTP Service Clients。 [总体架构](ARCHITECTURE.md) · [根 POM](pom.xml)

**运维手册**　[发布与回退](deploy/README.md) · [Kubernetes 网关配置](deploy/gateway/README.md) · [数据库初始化与巡检](deploy/sql/README.md) · [表结构规范](deploy/sql/ARCHITECTURE.md)

## 应用导航

| 应用 | 职责 | 本地 HTTP 端口 | 文档 |
| --- | --- | --- | --- |
| Cashier | 静态码、订单收银台、钱包识别和拉起 | 8091 | [接入](loadup-pay-cashier/README.md) · [架构](loadup-pay-cashier/ARCHITECTURE.md) |
| Acquire | 订单、付款会话、DirectPay、退款业务主单与商户通知 | 8082 | [接入](loadup-pay-acquire/README.md) · [架构](loadup-pay-acquire/ARCHITECTURE.md) |
| Payment | 付款、渠道退款执行、渠道绑定、验签与查证 | 8081 | [接入](loadup-pay-payment/README.md) · [架构](loadup-pay-payment/ARCHITECTURE.md) |
| LimitCenter | 额度预占、执行许可、结算、释放与退款恢复 | 8084 | [接入](loadup-pay-limitcenter/README.md) · [架构](loadup-pay-limitcenter/ARCHITECTURE.md) |
| MerchantCenter | 商户主档、资格、关系、动作授权、签约、订单准入与额度发布 | 8083 | [接入](loadup-pay-merchantcenter/README.md) · [架构](loadup-pay-merchantcenter/ARCHITECTURE.md) |
| ProductCenter | 条件、产品目录、销售方案与方案编译 | 8085 | [接入](loadup-pay-productcenter/README.md) · [架构](loadup-pay-productcenter/ARCHITECTURE.md) |
| Realtime | 商户及管理端交易查询、投影与重投 | 8086 | [接入](loadup-pay-realtime/README.md) · [架构](loadup-pay-realtime/ARCHITECTURE.md) |
| Admin | 操作员控制台、UPMS、审计与管理代理 | 8080 | [接入](loadup-pay-admin/README.md) · [架构](loadup-pay-admin/ARCHITECTURE.md) |
| OAuth2 Server | 客户端管理、机器和商户令牌签发 | 8089 | [接入](loadup-pay-oauth2-server/README.md) · [架构](loadup-pay-oauth2-server/ARCHITECTURE.md) |
| NotificationCenter | Gotone 异步渠道投递与用户收件箱 | 8080 | [接入](loadup-pay-notificationcenter/README.md) · [架构](loadup-pay-notificationcenter/ARCHITECTURE.md) |

本地端口以各应用的 `local` profile 为准。Admin 和 NotificationCenter 沿用 8080，同时在本机启动时需分配不同端口。Kubernetes 中各应用统一监听 8080。

共享值类型和跨服务事件见 [Contracts](loadup-pay-contracts/README.md)，依赖版本见 [Pay BOM](loadup-pay-bom/README.md)，支付宝、微信和银联云闪付协议见 [Payment Channel](loadup-pay-payment/README.md#loadup-pay-payment-channel)。Cashier 页面源码独立在 [收银台前端](loadup-pay-cashier/loadup-pay-cashier-ui/README.md)，使用 React、Vite 和 TypeScript，构建产物打包进 Cashier Bootstrap JAR。

## 快速开始

运行 `python3 scripts/check_module_boundaries.py` 可离线检查 Maven 依赖、BOM 和 Java 分层，规则见[契约架构](loadup-pay-contracts/ARCHITECTURE.md)。

1. 准备 Java 25、Maven Daemon 与匹配的 Framework、Modules、Testify 制品。
2. 为除 Cashier 外的九个数据库应用创建空 PostgreSQL 数据库，指定 JDBC 配置和固定 schema；Cashier 无数据库和 Redis。开发和测试环境首次启动由 Flyway 初始化。生产先由独立账号完成迁移和运行权限核验。 [部署 SQL](deploy/sql/README.md)
3. 按应用 README 配置 JWT、出站服务凭证与所需渠道、KMS 或存储参数。OAuth2 Server 的客户端注册先由运维流程或开发沙箱种子准备。 [环境配置](deploy/config/README.md) · [支付宝沙箱](deploy/sql/sandbox/README.md)
4. 按模块 README 启动单个应用，或使用发布脚本部署到 Kubernetes。需要编译时使用 `clean`，清理生成代码和旧迁移资源。 [应用部署](deploy/README.md) · [脚本](scripts/README.md)

收银台、管理端、直连 API 和渠道回调四套独立网关的路由与 TLS见 [Gateway](deploy/gateway/README.md)，指标、日志、链路和看板见 [观测栈](deploy/observability/README.md)。

## CI 与 Framework 制品

Pay CI 通过 [构建准备步骤](.github/actions/setup-build/action.yml) 安装 Java 25，并生成 Maven 用户设置。Maven 从
`https://maven.pkg.github.com/loadup-cloud/loadup-packages` 下载 BOM 及对应制品。

- Pay parent 导入与自身 `${project.version}` 一致的 `loadup-pay-bom`。
- Pay BOM 导入 `loadup-framework-bom` 和 `loadup-modules-bom`，分别由 BOM 内的 `loadup.framework.version`、
  `loadup.modules.version` 指定配套版本。
- Testify 仅供内部测试使用。Pay parent 通过 `loadup.testify.version` 管理其版本，实际依赖保持 `test` scope。

当前均为 `0.0.1-SNAPSHOT`。Framework、Modules 的配套版本与 Pay 自身版本分别维护；消费方只需导入 Pay BOM，即可获得运行时版本组合。
Pay 子模块引用 UPMS、通知、文件和 Transfer 的 JAR 时省略 version。BOM 分工与导入示例见 [Pay BOM](loadup-pay-bom/README.md)。

本地先安装相应 BOM 和 JAR，再重新加载 Pay Maven 项目；CI 则需先发布相应版本，再运行 Pay CI。BOM 必须和所属仓库的 JAR
一起安装或发布，只有 JAR 而没有 BOM 无法完成版本解析。Modules 自身测试还使用 Testify，完整仓库安装顺序为
framework → testify → modules → pay；各独立 BOM 可以单独安装而不编译 Java。修改 BOM 导入关系后，先安装或发布更新后的 BOM，避免本地仓库继续使用旧 SNAPSHOT 模型。

Formatting、Build and Test 和 [Maven 依赖提交](.github/workflows/dependency-submission.yml) 复用组织级
`OSSRH_USERNAME` 和 `OSSRH_TOKEN`。令牌需要 `read:packages` 和 `loadup-cloud/loadup-packages` 访问权。来自 fork 的 PR
无法使用组织凭据，需由有凭据的可信分支运行 Maven 检查。Maven 用 `-U` 刷新 SNAPSHOT，普通 release 依赖优先从 Maven Central 下载。

依赖提交在 `main` 的 POM 或依赖提交配置变更时运行，也可手动触发。工作流将解析到的依赖版本提交到 GitHub 依赖图。

CI 使用已发布的 Framework、Modules 和 Testify 制品执行格式检查、构建、依赖检查和 Java 测试。
独立 Pay BOM 只显式声明 Maven Deploy 插件，通过原生属性 `spotless.skip=true`、`enforcer.skip=true` 跳过自身质量检查；业务模块继续检查。
CI 格式检查使用 Spotless 完整插件坐标，版本读取根 POM 的 `spotless-plugin.version`，避免独立 BOM 缺少插件声明时短前缀解析失败。
本地使用同一制品库时，在 `~/.m2/settings.xml` 中配置 ID 为 `github` 的仓库和同 ID 的认证条目，启用 SNAPSHOT 后用 `mvnd -U` 刷新。

## 手动质量与维护工具

根 POM 对齐 Framework 的 Spotless、Enforcer、JaCoCo 和 Versions 配置及版本。
这些插件没有生命周期执行绑定，正常 `compile`、`test`、`verify`、`install` 不会自动触发这些工具。以下命令在 Pay 根目录手动执行；可以添加 `-pl <模块路径>` 缩小范围。

| 用途 | 命令 |
|---|---|
| 检查 / 修复格式 | `mvnd spotless:check` / `mvnd spotless:apply` |
| 检查 / 更新 Java 许可证头 | `./spotless.sh check` / `./spotless.sh apply` |
| 安装提交前自动格式化 | `./spotless.sh install` |
| 检查依赖禁用规则 | `mvnd enforcer:enforce` |
| 检查可更新依赖 / 插件 | `mvnd versions:display-dependency-updates` / `mvnd versions:display-plugin-updates` |

pre-commit hook 会格式化已暂存的 Java 文件和 POM，并重新暂存格式化结果。
同一文件有未暂存改动时，hook 会中止提交，请先处理这些改动再重试。
使用 `git commit -- <文件>` 时，若 hook 修改了格式，按提示重试提交。

SpotBugs 需要编译产物，例如 `mvnd -pl loadup-pay-payment/loadup-pay-payment-infrastructure -am clean compile spotbugs:check`。
JaCoCo 不会自动注入测试代理；需要覆盖率时显式执行，例如
`mvnd -pl loadup-pay-payment/loadup-pay-payment-app -am clean jacoco:prepare-agent test jacoco:report`。

## HTTP 调用默认配置

Service Client 以目标应用名命名，默认地址为 `http://<目标应用名>:8080`，K8s 普通 Service DNS 直接适用；本地 profile 只覆盖
`base-url` 为 localhost 端口。超时、连接池、请求/响应大小和私有地址策略使用框架默认值，无需为每个目标重复配置。只有地址或参数
不同于约定的客户端（例如外部商户地址）才在应用配置中单独声明。

调用身份统一使用框架默认值，无需为每个目标服务重复配置：

| 参数 | 默认值 |
|---|---|
| service-id | 当前 `spring.application.name` |
| audience | 目标服务名，例如 `limitcenter` |
| client-id | `<service-id>.default.<audience>` |

需要统一覆盖时仅配置一次：

```yaml
loadup:
  http:
    client:
      audience: internal
```

单个调用有例外时，在原有应用配置路径覆盖对应字段即可，例如 `loadup.modules.payment.limitcenter.audience`；未覆盖的字段继续继承公共默认值。优先级为：调用专用配置 > `loadup.http.client` > 框架约定。service-auth 注册项只需声明 `scopes`，身份字段按上表推导；业务资源服务的入站 audience 取 `spring.application.name`。Admin 的 UPMS audience 由自己的 JWT 配置指定。出站目标 audience 可通过模块配置分别覆盖。服务令牌由独立 AuthServer 按调用方、目标服务及权限签发；共享 OAuth 客户端负责缓存和续取，资源端继续验签与授权。见 [OAuth2 Server](loadup-pay-oauth2-server/README.md)。

## Database 编译期处理器

持久化入口使用 Spring Data JDBC 或业务 SQL。普通 Spring Data JDBC 聚合 CRUD 复用 Framework 自动审计；交易手写 SQL、条件更新和业务时间字段显式维护。MapStruct 处理器版本通过 Framework BOM 管理。

## 组件日志

应用共用 `classpath:logging/loadup-logback-spring.xml`，本机默认目录 `./logs/<应用名>`，Pod 内使用 `/var/log/loadup`。组件、摘要、链路和故障查询见[日志排查](deploy/observability/README.md#排查-pay-调用)。
