# LoadUp Pay

面向商户和子商户的外部渠道收单平台。当前 reactor 包含九个应用；支付宝和微信渠道协议由
Payment 的内部渠道适配器提供。项目采用 Java 25、Spring Boot 4.1.2、LoadUp Framework
0.0.1-SNAPSHOT、Spring HTTP Service Clients；Pay 自身版本为 0.0.1-SNAPSHOT。

## 模块导航

| 模块 | 职责 |
|---|---|
| [merchantcenter](loadup-pay-merchantcenter/README.md) | 商户主档、资格、关系与授权核心 |
| [productcenter](loadup-pay-productcenter/README.md) | 产品、合约、下单准入、规则发布核心 |
| [notificationcenter](loadup-pay-notificationcenter/README.md) | 通用通知中心；当前组装站内信，可靠渠道投递按设计分阶段实施 |
| [admin](loadup-pay-admin/README.md) | UPMS 登录、RBAC、审计、商户/产品/OAuth 客户端管理及交易查询代理 |
| [oauth2-server](loadup-pay-oauth2-server/README.md) | 机器/商户应用凭证和令牌签发 |
| [acquire](loadup-pay-acquire/README.md) | 交易入口、订单、Checkout/DirectPay、退款业务主单、可退余额与商户通知 |
| [payment](loadup-pay-payment/README.md) | 内部付款与渠道退款执行、渠道绑定、验签、查证及结果回传 |
| [limitcenter](loadup-pay-limitcenter/README.md) | 限额预占、执行门禁、确认、释放及退款额度恢复 |
| [realtime](loadup-pay-realtime/README.md) | 商户和管理端的交易查询、投影与重放 |
| [contracts](loadup-pay-contracts/README.md) | 商业合约引用、共享支付值类型和跨服务事件 |
| [bom](loadup-pay-bom/README.md) | Pay 及配套 Framework、Modules 的依赖版本 |

Payment 基础设施通过一个内部 JAR 调用支付宝和微信。JAR 内按包组织渠道接口、策略分派和厂商协议。
跨服务共用的支付类型见 [共享支付契约](loadup-pay-contracts/loadup-pay-contracts-payment/README.md)，Payment 内部类型见
[执行模型](loadup-pay-payment/loadup-pay-payment-execution/README.md)，厂商协议接入见 [渠道模块](loadup-pay-payment/loadup-pay-payment-channel/README.md)。

通知体系设计及实施状态见 [Notification Center](loadup-pay-notificationcenter/ARCHITECTURE.md)。

架构、HTTP 与数据库约束见 [ARCHITECTURE](ARCHITECTURE.md)，脚本用法见 [scripts](scripts/README.md)，监控部署见 [deploy](deploy/README.md)。

支付宝沙箱 ¥1.00 下单、付款、异步回调和全额退款的验证结果见 [沙箱验收记录](design/ACQUIRE_TRANSACTION_ENTRY_IMPLEMENTATION.md#8-支付宝沙箱验收记录)。

后续工作及验收按 [Roadmap](ROADMAP.md) 执行：K8s Service DNS、HTTP Service Clients、版本化配置及 Gateway API / Envoy Gateway 为目标默认；当前实现与迁移验收状态分别记录。

## 本地准备

跨服务请求响应由提供方 client 拥有，消费方基础设施负责转换为本地模型；公共事件包只包含事件和事件状态。
模块位置与依赖约束见 [Pay 契约说明](loadup-pay-contracts/README.md)。

1. 准备 Java 25、Maven Daemon，以及 LoadUp Framework 对应版本的制品。
2. 为各应用准备独立的 PostgreSQL schema。Admin 持有自己的 UPMS 和审计数据，通过 BFF 调用两个 center。配置对应的 JDBC 地址、账号和密码，由 Flyway 初始化空库。
3. 按各应用的 `application.yml` 配置 JWT issuer/audience/JWK、本地部署租户、OAuth 客户端凭证及所用渠道/KMS/存储参数。内部与业务入口均为 HTTP，默认 8080；本地 profile 按核心服务配置独立端口及出站基础地址。
4. 按各应用 README 配置启动入口。编译必须使用 `clean`，避免旧生成代码或已删除迁移留在构建产物中。数据库初始化、启动和真实渠道验收由开发者执行。

当前迁移由各服务的初始迁移及实际依赖组件的迁移共同组成。开发期以空库初始化为基准。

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

## 本地数据库配置

payment、acquire、merchantcenter、productcenter、limitcenter、realtime 的 bootstrap，以及单模块 oauth2-server 提供 `application-local.yml`。启用 `local` profile 后，HTTP 端口为 payment 8081、acquire 8082、merchantcenter 8083、limitcenter 8084、productcenter 8085、realtime 8086，oauth2-server 为 8089。当前内部通信使用 HTTP；旧 RPC 端口已移除。

admin、notificationcenter 使用各自 `src/main/resources/application.yml` 和环境目录配置。admin、notificationcenter、oauth2-server 都是单模块可执行应用。

本地数据库与端口以各应用配置为准。[本地 PostgreSQL 建库脚本](deploy/sql/init-local-databases.sql) 创建各应用的空数据库，应用启动时由 Flyway 创建 schema 和业务表。各应用的 PostgreSQL 初始化脚本见 [部署 SQL](deploy/sql/README.md)。

本地配置默认连接 PostgreSQL，可用应用的 `*_JDBC_URL`、`*_JDBC_USERNAME` 和 `*_JDBC_PASSWORD` 环境变量覆盖。Pay 只支持 PostgreSQL，各应用显式选择 `classpath:db/migration/pay/postgresql/<app>` 及所需组件、模块的 PostgreSQL 迁移目录；Task 和 Sequence 的建表脚本由 Framework 组件提供，通过 Flyway placeholder 绑定默认前缀 `loadup_`。
开发期结构调整直接更新对应的初始迁移。启用 local profile 后，JWT、服务令牌、渠道及存储配置按各服务要求提供。

## 实现与验证边界

仓库已有应用编排、HTTP 适配、持久化、渠道调用、可靠事件与恢复任务源码。源码存在和历史测试记录不代表当前数据库基线已完成业务环境验收。

各模块 README 记录接入方式与能力限制；协议以 client.http 标准接口/DTO、配置以 bootstrap 资源、数据结构以当前迁移文件为准。本次文档整理没有执行构建、测试、数据库迁移、部署或真实金融调用。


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
Checkstyle 和 SpotBugs 使用仓库内 `config/quality/` 下与 Framework 同步的规则文件。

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

单个调用有例外时，在原有应用配置路径覆盖对应字段即可，例如 `loadup.modules.payment.limitcenter.audience`；未覆盖的字段继续继承公共默认值。优先级为：调用专用配置 > `loadup.http.client` > 框架约定。service-auth 注册项只需声明 `scopes`，身份字段按上表推导；入站 HTTP audience 使用各服务的 `spring.application.name`，不再需要 `<SERVICE>_JWT_AUDIENCE`。出站目标 audience 可通过模块配置分别覆盖。服务令牌由独立 AuthServer 按调用方、目标服务及权限签发；共享 OAuth 客户端负责缓存和续取，资源端继续验签与授权。见 [OAuth2 Server](loadup-pay-oauth2-server/README.md)。

K8s 发布显式绑定 CONFIG_VERSION/SECRET_VERSION，admin 与 oauth2-server 分别使用各自签名 KeyStore。资源准备、预览、排空和回退见 [配置与发布](deploy/CONFIGURATION.md)。

平台入口配置见 [Gateway API / Envoy Gateway](deploy/gateway/README.md)，HTTP 入站选择器见 [网络策略](deploy/NETWORK_POLICY.md)。

线程模型使用显式 virtual-threads 候选 profile，默认平台线程；正确性、A/B 容量及全部应用收口见 [最终验收](deploy/ACCEPTANCE.md)。

## Database 编译期处理器

持久化入口使用 Spring Data JDBC 或业务 SQL。MapStruct 处理器版本通过 Framework BOM 管理。
