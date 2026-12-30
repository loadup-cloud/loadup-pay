# Merchant Center

商户主档、经营状态、关系、逐项动作授权和安全商户摘要的权威服务。档案、关系和授权在本应用数据库中管理，签约、合约状态和门店收款分配均由 MerchantCenter 管理。 [应用架构](ARCHITECTURE.md)

Admin BFF 根据 UPMS 用户权限受理管理命令，再通过目标受众的 SERVICE 令牌调用中心。交易资格核验使用原商户委托。中心按入口核对身份、权限和固定部署标识。

## 入口

- 内部管理：`/api/internal/v1/merchantcenter/management/**`。
- 商户摘要：`/api/internal/v1/merchantcenter/profiles/detail`；交易资格：`/api/internal/v1/merchantcenter/eligibility/authorize`。
- 品牌接口 `/api/internal/v1/merchantcenter/brands/detail` 仅供 Cashier 读取有效商户的公开名称与 Logo。简称为空时返回名称。部署和二维码见 [收银台](../loadup-pay-cashier/README.md)。

## 构建与发布

启动模块为 `loadup-pay-merchantcenter-bootstrap`，默认端口 8080，`local` profile 为 8083。设置 `MERCHANTCENTER_JDBC_*`、`DEPLOYMENT_CODE`、`DEPLOYMENT_DATABASE_SCHEMA`、`JWT_ISSUER_URI` 和 `JWT_JWK_SET_URI`。Flyway 读取 MerchantCenter 业务迁移及 Framework 的 Task 和 Sequence 迁移。 [应用配置](loadup-pay-merchantcenter-bootstrap/src/main/resources/application.yml) · [本地配置](loadup-pay-merchantcenter-bootstrap/src/main/resources/application-local.yml)

从 Pay 根目录发布可运行 `APP_ENV=dev IMAGE_TAG=pay-dev-001 python3 scripts/up.py merchantcenter`。发布后分别验证管理调用、商户委托及收款商户资格。 [发布流程](../deploy/README.md)

## 子模块入口

- 客户端契约的[接入](#loadup-pay-merchantcenter-client)与[设计](ARCHITECTURE.md#loadup-pay-merchantcenter-client-实现)。
- 服务实现的[接入](#loadup-pay-merchantcenter-service)与[设计](ARCHITECTURE.md#loadup-pay-merchantcenter-service-实现)。
- 启动装配的[接入](#loadup-pay-merchantcenter-bootstrap)与[设计](ARCHITECTURE.md#loadup-pay-merchantcenter-bootstrap-实现)。

- [签约、额度发布与订单准入](#商户合约接入)

## 多门店收款

1. 同一收款商户按产品签约一次。在 Admin 的「渠道账户与收款方案」维护账户、选择支付方式并发布方案。门店分配时直接按方案名称和版本选择。渠道凭证和绑定版本只在 Payment 管理。
2. Admin 的「收款管理 → 门店配置 → 门店收款」按产品设置商户默认方案。新增门店后可选择继承、指定方案或停用。门店编码在商户内唯一，门店状态对全部产品生效。停用商户默认只影响使用默认方案的订单。
3. 在静态码产品下首次保存门店配置后，点「静态码」。只需沿用默认方案的门店也要保存一次继承配置才能领码。切换方案沿用原码。独立收款主体须另建商户和合约。
4. API 创单、托管收银台和直付的可选字段 `storeId` 使用门店 ID。商户订单号仍须在整个商户内唯一。退款按原订单发起，无须传门店或路由。

管理接口前缀为 `/api/merchantmng/collections`。用 `settings` 查门店和当前产品的配置，`store` 新增或停启门店，`rules` 查看渠道顺序，`assign` 按版本保存。示例请求如下。

```json
{"scope":{"merchantId":"M1","productId":"P1"},"storeId":"S1","mode":"PROFILE","profileRef":"shanghai-v2","rowVersion":0}
```

首次写入传 0。变更前读取当前 rowVersion。收到冲突或响应丢失先刷新。INHERIT 和 DISABLED 不传 profileRef。

## 商户筛选

Admin 使用 `POST /api/merchantmng/merchants/page` 组合筛选。示例 `{"name":"上海","type":"ENTERPRISE","country":"CN","status":"ACTIVE","page":1,"size":20}`。merchantId、merchantCode、type、industry、country 和 status 精确匹配，name、shortName、province 和 city 使用字面子串匹配。空条件忽略，记录数和当前页使用相同过滤条件。

门店准入同时冻结所属商户和门店的编码、名称。管理端可用 `POST /api/merchantmng/collections/stores` 传入商户 `id` 获取门店候选，包含已停用门店，以便查询历史交易。

## 按工件接入

### loadup-pay-merchantcenter-bootstrap

Maven 坐标：`io.github.loadup-cloud:loadup-pay-merchantcenter-bootstrap:0.0.1-SNAPSHOT`。

可执行应用入口为 `io.github.loadup.merchantcenter.MerchantcenterApplication`。默认 HTTP 端口为 8080；`local` profile 使用 8083。主要配置位于 `src/main/resources/application.yml`，本地覆盖位于 `application-local.yml`。

启动前需提供 PostgreSQL 的 `MERCHANTCENTER_JDBC_URL`、`MERCHANTCENTER_JDBC_USERNAME`、`MERCHANTCENTER_JDBC_PASSWORD`，JWT 验证配置 `JWT_ISSUER_URI`、`JWT_JWK_SET_URI`，以及 `DEPLOYMENT_CODE` 和 `DEPLOYMENT_DATABASE_SCHEMA`。资源服务器 audience 使用应用名 `merchantcenter`。Flyway 仅扫描 `db/migration/pay/postgresql/merchantcenter`。

应用提供的接口均为 POST JSON：商户管理 `/api/internal/v1/merchantcenter/management/merchants/{create,update,page,detail,status}`、关系和授权管理 `/api/internal/v1/merchantcenter/management/{relationships,grants}/{create,revoke}`、商户摘要 `/api/internal/v1/merchantcenter/profiles/detail`、资格校验 `/api/internal/v1/merchantcenter/eligibility/authorize`。管理和内部接口需按对应权限认证；此应用不提供浏览器管理页面。管理 BFF 的真实 issuer/audience 联调仍需运行验收。

服务职责见 [Merchant Center 架构](ARCHITECTURE.md)和[bootstrap 架构](ARCHITECTURE.md#loadup-pay-merchantcenter-bootstrap-实现)。

### loadup-pay-merchantcenter-client

Maven 坐标：`io.github.loadup-cloud:loadup-pay-merchantcenter-client:0.0.1-SNAPSHOT`。

本模块为 Merchant Center 提供可供应用层调用的 Facade、命令、查询、DTO、结果码和 HTTP Service 契约。需要商户主档、关系、动作授权或资格校验的调用方依赖本模块；运行时 HTTP 代理由调用方应用装配，需配置 Merchant Center 服务地址，并使用 audience 为 `merchantcenter`、权限符合目标端点要求的访问令牌。

管理契约定义在 `MerchantManagementHttpService`，资格校验定义在 `CustomerHttpService`，安全商户摘要查询定义在 `MerchantProfileHttpService`。`CustomerHttpService` 是保留的 Java 类型名，不代表独立 customer 服务。

请求响应与安全约束见 [客户端契约架构](ARCHITECTURE.md#loadup-pay-merchantcenter-client-实现)、[Merchant Center 服务架构](ARCHITECTURE.md)和[Pay 总体架构](../ARCHITECTURE.md)。

### loadup-pay-merchantcenter-service

Maven 坐标：`io.github.loadup-cloud:loadup-pay-merchantcenter-service:0.0.1-SNAPSHOT`。

本模块是可复用的 Merchant Center 业务 JAR，包含 domain、app、infrastructure 包，不是独立可执行应用。它提供商户主档、经营状态、关系、逐项动作授权、资格判断和安全商户事实查询；持久化使用本服务商户数据库。调用方通过 `loadup-pay-merchantcenter-client` 中的 Facade 使用服务。

迁移资源位于 `src/main/resources/db/migration/pay/postgresql/merchantcenter`，由 bootstrap 配置的 Flyway 扫描。运行 HTTP 服务请依赖 `loadup-pay-merchantcenter-bootstrap` 并配置 PostgreSQL、部署 schema 与 JWT 资源服务器；本模块本身不启动 HTTP 端口。

职责和事务边界见 [服务架构](ARCHITECTURE.md#loadup-pay-merchantcenter-service-实现)、[Merchant Center 总体架构](ARCHITECTURE.md)及[Pay 总体架构](../ARCHITECTURE.md)。

#### 商户合约接入

调用方引入 `io.github.loadup-cloud:loadup-pay-merchantcenter-client`，管理接口使用 `ContractManagementHttpService`，订单准入使用 `OrderAdmissionHttpService`。合约实现位于 service 的 `io.github.loadup.merchantcenter.contract` 包，由 bootstrap 加载。配置静态码产品 ID、Task Worker、ProductCenter 和 LimitCenter 服务身份。签约读取冻结方案，订单准入读取本地商户、门店、方案分配和合约。配置示例见[门店收款](#多门店收款)。

管理员通过 /api/internal/v1/merchantcenter/management/merchant-contracts/preview 预览，确认后向同前缀的 sign 提交相同结构。示例中的 ID 需替换为已发布方案、对应产品和商户。

~~~json
{"merchantId":"M1","productId":"P1","planVersionId":"V1","requestKey":"request-1","values":{"refund.enabled":"false"}}
~~~

额度发布时，`limit.policyRef` 表示销售方案中的策略模板引用。首次发布按商户和模板引用生成策略 ID，订单准入按同一规则校验。已按原引用发布的商户保留原绑定和计数器。
