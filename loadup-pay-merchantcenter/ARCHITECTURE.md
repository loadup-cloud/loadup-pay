# Merchant Center 架构

MerchantCenter 持有商户主档、经营状态、关系及逐项动作授权。内部接口分别提供管理、商户摘要和资格核验。[商户合约包](#商户合约实现) 在本地读取商户事实，签约时调用 ProductCenter。 [接入与配置](README.md)

## 身份与资格

Admin 在 UPMS 校验操作员权限，使用面向 MerchantCenter 的 SERVICE JWT 发起管理请求。MerchantCenter 的 `JwtCustomerActorProvider` 检查 `sub=service_id=admin` 与 `pay:admin:customer:manage`。商户资格从原委托 JWT 读取主体和商户身份，再结合本地关系、动作授权及有效时间判断。持久化边界由本地部署配置和数据库 schema 决定。

## 数据与事务

- `merchant_profile`、`merchant_relationship`、`merchant_action_grant` 及其迁移均归 merchantcenter。GlobalUnique、ID 与序列分配复用 Framework 组件；Sequence 表由 Framework 迁移创建。
- 关系与授权的表、索引和约束随应用迁移管理。 [授权迁移](loadup-pay-merchantcenter-service/src/main/resources/db/migration/pay/postgresql/merchantcenter/V20261021160000__create_customer_authorization.sql)
- 创建、授权、撤销、资格判断均使用主库 READ_COMMITTED 事务。以收款商户主档行锁串行化该商户的授权变更和资格判断；撤销另校验原资源版本。数据库唯一索引作为最终约束。
- 撤销保留原ID和版本历史。PostgreSQL 部分唯一索引限制每个业务键最多存在一个 INIT 或 ACTIVE
  记录。撤销后可用新ID和新幂等键重新授予；到期记录仍需显式撤销。旧关系绑定的授权不会自动改绑到新关系。
- 有效窗口是左闭右开；授权与关系同时满足才可代操作。入参按业务 Clock 的本地时区转换，拒绝超过微秒精度的有效时间，避免 timestamp(6) without time zone
  截断改变边界。
- requestKey 按租户、操作版本、主体类型和主体ID隔离。执行器保存参数 SHA-256 与首次响应快照；同键同参返回首次快照，同键异参报
  幂等冲突结果码（以 client.error 枚举为准）。租户同时进入哈希键，回放再次核对租户精确一致。获取商户行锁后再次检查，处理并发重试。
- GlobalUnique claim 与业务写入使用同一数据源、同一事务；失败一起回滚。重复请求返回首次结果，即使资源后来被撤销，下一次资格判断仍读取最新状态。幂等记录不设置TTL，不删除或复用幂等键。
- 关系与授权使用 参数化 Spring JDBC 读写；当前单租户部署使用配置的默认 schema，表内不保存租户列；不提供运行时跨租户路由，显式维护时间、状态和版本。MapStruct
  使用框架共享配置。

## 商户品牌

主档持有 logoUrl。受限品牌接口只返回名称与 HTTPS 图片地址。页面和钱包交互由 [Cashier](../loadup-pay-cashier/ARCHITECTURE.md) 处理。

## 门店与收款方案

merchant_store 归商户。merchant_collection_assignment 按商户、产品、作用域类型及作用域 ID 唯一，同时保存随机 codeId。商户默认和门店覆盖可以共用同一不可变 RoutingProfile。Admin 通过 Payment 查询归属和有序规则，只把渠道、接入模式、支付方式的集合与方案引用写入 MerchantCenter。浏览器无权提交该集合。合约中可省略 channel.routingProfileRef。

配置写入和首次准入都先锁商户产品合约，再校验门店归属及营业状态。门店未指定时继承商户默认，再继承签约默认。显式停用、无可用引用或能力交集为空则拒绝。首次准入冻结 storeId、最终 profileRef 和能力交集。Payment 按原方案有序规则锁定同商户的有效绑定。付款尝试冻结渠道身份。退款沿用原成功付款和渠道绑定版本，不读取现行门店设置。

## 从签约到创单

```mermaid
sequenceDiagram
    participant M as MerchantCenter
    participant P as ProductCenter
    participant L as LimitCenter
    participant A as Acquire
    M->>P: 在签约事务外读取冻结方案
    P-->>M: 产品身份、方案、摘要和截止时间
    M->>M: 核验并写入合约版本和最终条款
    opt 管理端发起额度准备
        M->>L: Task 按发布身份激活策略
        L-->>M: 激活回执
    end
    A->>M: 原商户身份和订单标识
    alt 已受理的相同请求
        M-->>A: 重放原结果
    else 首次准入
        M->>M: 核验授权、合约、门店和所需额度回执
        M-->>A: 返回冻结条款或拒绝原因
    end
```

签约时依赖目录服务，创单时读取本地合约。准入调用超时后，Acquire 保留创单意图并按原订单恢复，详见[收单事务](../loadup-pay-acquire/ARCHITECTURE.md)。

## 合约切换和交易版本

| 时点 | 权威记录 | 下游处理 |
| --- | --- | --- |
| 维护销售方案 | ProductCenter 的发布版本 | 签约引用明确版本，已签约商户不会随目录编辑自动变更 |
| 签约与切版 | MerchantCenter 合约头与修订 | 签约固定最终值，门店分配只能收窄能力，代操作仍需独立授权 |
| 创单与重放 | MerchantCenter 准入记录、Acquire 订单快照 | 首次创单核验生效版本，已受理请求按原身份重放 |
| 付款、退款与查询 | Payment 执行凭据、Acquire 金额和退款分配、Realtime 投影 | 售后沿用原交易证据，目录切换不修改已付金额或额度计数 |

核对切版时，先保存一笔旧单的合约编号、修订和摘要。切换后分别重放原请求并创建新订单，检查旧单摘要稳定、新单使用新版本。额度请求丢失回执时按原发布身份恢复，不能手工把本地状态改为已激活。审批会签和预排期仍属于未接入能力。

## 工件边界与实现

### loadup-pay-merchantcenter-bootstrap 实现

本模块是可执行边界：`MerchantcenterApplication` 启动 Spring Boot，适配器暴露经过认证的 HTTP 入口，并装配可复用的 [Merchant Center Service](#loadup-pay-merchantcenter-service-实现) 与 [Client 契约](#loadup-pay-merchantcenter-client-实现)。应用扫描限制在 Merchant Center 包；Service 通过 Boot auto-configuration imports 被发现，不把 Pay 其他领域包加入扫描范围。

#### HTTP 入口

- `MerchantController` 提供商户管理命令与查询。
- `MerchantAuthorizationController` 管理关系和动作授权。
- `MerchantProfileController` 提供供受信服务查询的安全商户摘要。
- `MerchantEligibilityController` 执行商户交易资格校验。

业务 API 使用 JSON 请求和标准成功/失败响应。部署配置要求资源服务器验证 JWT 的签名、issuer、audience 与权限。操作者身份从认证上下文派生；部署标识与 schema 来自本地配置，不信任请求体或任意租户 header。该服务只开放内部 API，不提供公网商户管理界面。

#### 启动与持久化装配

`application.yml` 读取 `MERCHANTCENTER_JDBC_*`，启用 Flyway 并将扫描范围限定到 `classpath:db/migration/pay/postgresql/merchantcenter`，JWT audience 默认为 `spring.application.name`（`merchantcenter`）。`application-local.yml` 配置本地 PostgreSQL 和 8083 端口；默认端口为 8080。就绪探针包含数据库健康状态。

管理 BFF 转发的原操作者令牌仍需由本应用独立验证；issuer/audience 信任关系未通过联调前，不能仅凭 BFF 路由存在认定管理流程可用。更多业务数据与事务边界见[服务架构](#loadup-pay-merchantcenter-service-实现)及[Pay 总体架构](../ARCHITECTURE.md)。

### loadup-pay-merchantcenter-client 实现

client 持有 Facade、Command/Query/DTO、结果码和标准声明式接口 `client.http.CustomerHttpService`，不包含 Protobuf、Dubbo 存根或 Wire mapper。

`POST /api/internal/v1/merchantcenter/eligibility/authorize` 接收 MerchantActionAuthorizeCommand，内部 Controller 使用 `@InternalApi` 返回 `ServiceResult<MerchantEligibilityDTO>`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403。`CustomerHttpService` 返回 `ServiceResult<MerchantEligibilityDTO>`，消费方 infrastructure 通过 `ServiceInvoker` 和 `RemoteErrorMapper` 白名单解包；不能将认证、系统、传输或解码失败解释为无资格。

merchantcenter bootstrap 中 的 MerchantEligibilityController 调用 MerchantEligibilityFacade；主体来自 Resource Server 校验后的 JWT，部署租户来自本地 DatabaseTenant。
调用方通过 MerchantCenter client 注册标准接口，按服务配置 base-url，逐次传入符合 merchantcenter audience 的 bearer。

所有资格事实校验、事务边界与授权语义保留，见 [业务架构](ARCHITECTURE.md) 和 [总体架构](../ARCHITECTURE.md)。

`CustomerHttpService` 是当前代码中保留的 Java 类型名，所属应用为 merchantcenter；它不表示存在独立 customer 服务。

### loadup-pay-merchantcenter-service 实现

本模块把 Merchant Center 的 domain、app 与 infrastructure 放在同一发布单元中，保持包级依赖边界。可复用 Java 契约由 [client](#loadup-pay-merchantcenter-client-实现) 定义，HTTP 与安全装配由 [bootstrap](#loadup-pay-merchantcenter-bootstrap-实现) 负责。

#### 领域与应用

- `domain.model` 定义 `Merchant`、`MerchantRelationship`、`MerchantActionGrant`、状态和商户事实；领域对象表达商户资料、关系及授权状态。
- `app.service` 执行商户创建、更新、查询、状态变更、关系与授权命令；`CustomerService` 汇总资格校验，`MerchantIdentity` 负责资格判断所需身份事实。
- `app.security` 提供经过适配器认证的调用主体抽象。请求中的操作者字段不能替代 Resource Server 验证所得身份。

#### 持久化与事务

`infrastructure.repository` 实现领域 Gateway，`dataobject`、`mapper`、`converter` 负责数据库记录和领域模型映射。商户主档、关系、动作授权及其 Flyway 迁移归本服务所有；迁移位于 `src/main/resources/db/migration/pay/postgresql/merchantcenter`。GlobalUnique 与 ID/序列分配使用共享组件。

创建、授权、撤销和资格判断在同一数据库执行短事务；按商户主档行锁串行化授权变更与资格判断，数据库唯一约束兜底并发。资格检查同时核对有效商户关系及相应动作授权。撤销保留资源身份与版本历史，不能把授权自动迁移到新关系。

#### 商户合约实现

`merchantcenter-client` 的 `client.contract` 提供签约、准入和额度发布接口。合约聚合、签约、运行期解析、准入、持久化及发布任务由 service 内的 `io.github.loadup.merchantcenter.contract` 包持有。商户事实提供接口和持久化读写接口只在合约包内使用。生产代码只通过 `PlanHttpService` 访问产品目录。三个联合装配与持久化测试通过 test scope 加载 `productcenter-service`，该实现不会进入商户应用运行时。

管理请求在事务外向 ProductCenter 取得有效期最长 60 秒的方案包并核对摘要。新签和追加版本在本地检查产品身份、商户状态、有效期、选择数量及策略，写入合约和条款。重复请求先查签约回执。准入在本地事务中核验动作授权，锁定合约头并检查额度 ACK，已受理订单按原身份重放。

额度准备仍由管理端显式发起。Task 调用 LimitCenter，失败按原发布身份恢复。审批会签、预排期及独立许可台账尚未接入。方案模型与校验规则归 `contracts-commercial`，合约映射器由商户中心维护。

分配方案时，Admin 在写入前向 Payment 校验已发布的方案版本。MerchantCenter 保存能力集合，准入事务不访问 Payment。按合约头、门店顺序加锁，先检查停用，再收窄签约能力并冻结门店与路由。静态码预览不生成准入，首次创单重新校验。

#### 系统边界

商户合约与准入数据归 MerchantCenter，产品目录归 ProductCenter。合约包通过本地 client 的 Facade 读取商户主档和授权事实。Merchant Center 通过受控接口提供商户摘要和资格结果；调用凭证、HTTP 路由及服务间信任配置属于应用装配，详见 [bootstrap 架构](#loadup-pay-merchantcenter-bootstrap-实现)。整体数据与身份边界见[Pay 总体架构](../ARCHITECTURE.md)。
