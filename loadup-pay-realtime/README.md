# Realtime 交易投影

提供商户和管理端交易查询。订单、退款主单、退款分配和退款汇总来自 Acquire，付款来自 Payment。Realtime 使用独立业务库，按认证主体授权范围读取投影。 [版本与事务规则](ARCHITECTURE.md)

## 接入

启动模块为 `loadup-pay-realtime-bootstrap`；HTTP 默认 8080，local profile 为 8086。配置见 [application.yml](loadup-pay-realtime-bootstrap/src/main/resources/application.yml)。

- 设置 `REALTIME_JDBC_URL/USERNAME/PASSWORD`、`JWT_ISSUER_URI` 和 JWKS/公钥，入站 audience 为 realtime。
- `REALTIME_ACQUIRE_SERVICE_ID` 默认 acquire，`REALTIME_PAYMENT_SERVICE_ID` 默认 payment；生产方通过 OAuth2 SERVICE 凭证调用，不转发商户令牌。
- 设置 `DEPLOYMENT_CODE` 与 `DEPLOYMENT_DATABASE_SCHEMA`。Flyway 读取 Realtime 业务迁移和 Framework Sequence 迁移。 [发布流程](../deploy/README.md)

| POST 路径 | 身份与权限 |
|---|---|
| `/api/internal/v1/realtime/projections/order` | acquire；`pay:realtime:projection:order` |
| `/api/internal/v1/realtime/projections/payment` | payment；`pay:realtime:projection:payment` |
| `/api/internal/v1/realtime/projections/{refund,refund-summary,refund-request}` | Acquire SERVICE；分别使用 `pay:realtime:projection:refund`、`pay:realtime:projection:refund-summary`、`pay:realtime:projection:refund-request` |
| `/api/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}` | Web 形态查询；商户主体或 SERVICE 主体，`pay:realtime:trade:read`；入口 Gateway 不暴露 |
| `/api/internal/v1/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}` | 内部 SERVICE 查询（Admin）；`pay:realtime:trade:read` |

投影生产方必须匹配 SERVICE 的 sub 和 service_id。查询依据已验证的主体：商户令牌强制限定到令牌 `merchant_id`；具备权限的 SERVICE 令牌可全局查询，并用可选 `payeeMerchantId` 缩小范围。完整类型见 [HTTP 契约](ARCHITECTURE.md#loadup-pay-realtime-client-实现)。

`/api/realtime/trades/**` 使用 Web `SuccessResponse`/`PageResponse`/`FailureResponse`，入口 Gateway 不暴露该路径；`/api/internal/v1/realtime/trades/**` 使用 `@InternalApi` 的 `ServiceResult<DTO>` 或 `ServiceResult<PageDTO<...>>`，只允许 SERVICE 主体，且不经过 Gateway。下文订单和退款查询示例沿用 Web 路径，内部接口的查询参数与 DTO 语义相同。

## 订单查询

订单详情 `/api/realtime/trades/detail` 返回 `order` 和独立的 `refundSummary`。付款与退款分配使用分页接口。缺订单返回 `NOT_FOUND`，缺退款汇总时该字段为 `null`。

## 退款查询

使用带有 `pay:realtime:trade:read` 的令牌调用 `POST /api/realtime/trades/refund-requests/detail`。`payeeMerchantId` 为可选过滤：商户令牌始终限定到其 `merchant_id`，请求不匹配时拒绝；SERVICE 令牌省略后按全局查询。`refundRequestId` 和 `merchantRefundNo` 二选一；未指定商户的 SERVICE 查询按 `merchantRefundNo` 定位可能跨商户歧义，必须传 `payeeMerchantId` 或改用全局唯一的 `refundRequestId`。

```json
{
  "payeeMerchantId": "merchant-example-001",
  "merchantRefundNo": "refund-example-001"
}
```

退款主单响应包含状态、申请金额、成功和失败金额、未知分配数及来源版本。需要查看各笔原付款分配时，调用 `/api/realtime/trades/refunds` 并传入 `refundRequestId`。订单累计已退、退款占用和净收以订单详情及其退款汇总为准。投影异步更新，刚受理的退款可能尚未可查。 [Admin 查询入口](../loadup-pay-admin/README.md#交易查询)

流级重建、查询新鲜度证明及更细粒度角色范围授权属于后续范围。持久化回滚与乱序测试见 [测试说明](loadup-pay-realtime-service/src/test/README.md)。

## 子模块入口

- 客户端契约的[接入](#loadup-pay-realtime-client)与[设计](ARCHITECTURE.md#loadup-pay-realtime-client-实现)。
- 服务实现的[接入](#loadup-pay-realtime-service)与[设计](ARCHITECTURE.md#loadup-pay-realtime-service-实现)。
- 启动装配的[接入](#loadup-pay-realtime-bootstrap)与[设计](ARCHITECTURE.md#loadup-pay-realtime-bootstrap-实现)。

订单金额状态改用 amountStatus。UNAVAILABLE 表示未取得退款汇总，OUT_OF_SYNC 表示退款金额领先已付金额，CONSISTENT 表示当前快照金额可相容。状态不代表已完成对账。

## 按商户和门店查询

订单、支付、退款分页支持 `payeeMerchantId` 和 `storeId` 精确匹配。`merchantKeyword`、`storeKeyword` 按名称包含或编码、ID 精确匹配，各条件取交集。商户调用仍限定在当前认证商户。示例请求体为 `{"merchantKeyword":"M001","storeKeyword":"S001","page":1,"size":20}`。

返回的 `location` 包含商户和门店编码、名称、门店 ID、收款方案引用及该订单已投影的渠道账户版本 ID 列表。订单投影尚未到达时，子记录的归属信息可能暂缺。

## 按工件接入

### loadup-pay-realtime-bootstrap

Maven 坐标：`io.github.loadup-cloud:loadup-pay-realtime-bootstrap:0.0.1-SNAPSHOT`。

可执行入口为 `io.github.loadup.realtime.RealtimeApplication`。默认 HTTP 端口为 8080；`local` profile 使用 8086。主配置为 `src/main/resources/application.yml`，本地配置为 `application-local.yml`。

启动需提供 `REALTIME_JDBC_URL`、`REALTIME_JDBC_USERNAME`、`REALTIME_JDBC_PASSWORD`、`JWT_ISSUER_URI`、`JWT_JWK_SET_URI`、`DEPLOYMENT_CODE` 和 `DEPLOYMENT_DATABASE_SCHEMA`。入站 audience 默认取应用名 `realtime`。Flyway 仅扫描 `db/migration/pay/postgresql/realtime`。`REALTIME_ACQUIRE_SERVICE_ID` 和 `REALTIME_PAYMENT_SERVICE_ID` 默认分别为 `acquire`、`payment`，用于限制投影生产方身份。

内部投影 POST 接口：`/api/internal/v1/realtime/projections/{order,payment,refund,refund-summary,refund-request}`；订单由 Acquire 投影，支付由 Payment 投影，退款子单/汇总/主单由 Acquire 投影。内部交易查询 POST 接口：`/api/internal/v1/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}`，仅允许具备 `pay:realtime:trade:read` 的 SERVICE 主体。Web 形态读接口：`/api/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}`，入口 Gateway 不暴露。投影方使用服务凭证，不转发商户令牌；查询依据真实认证主体，商户令牌限定到自身 merchant_id，具备权限的 SERVICE 令牌可全局查询并按可选商户过滤。此读模型不提供资金裁定或可付余额。

运行和 HTTP 边界见 [bootstrap 架构](ARCHITECTURE.md#loadup-pay-realtime-bootstrap-实现)、[Realtime 服务架构](ARCHITECTURE.md#loadup-pay-realtime-service-实现)及[Pay 总体架构](../ARCHITECTURE.md)。

### loadup-pay-realtime-client

Maven 坐标：`io.github.loadup-cloud:loadup-pay-realtime-client:0.0.1-SNAPSHOT`。

本模块定义 Realtime 投影接收和交易查询所需的 Facade、DTO、查询对象、结果码、`RealtimeHttpService` 与 `MerchantTradeQueryHttpService`。acquire/payment 投影生产方依赖本模块提交完整事件信封；查询调用方依赖本模块请求交易读模型。调用方需配置 Realtime 服务地址和目标 audience 对应的服务令牌；商户主体被限定到自身 merchant_id，具备权限的 SERVICE 主体可全局查询并用可选 payeeMerchantId 过滤。

投影 API 为 POST `/api/internal/v1/realtime/projections/{order,payment,refund,refund-summary,refund-request}`；退款子单、汇总和退款主单由 Acquire 提交投影，支付投影由 Payment 提交。Web 形态交易查询为 POST `/api/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}`，入口 Gateway 不暴露；Admin 等内部调用使用 `MerchantTradeQueryHttpService` 定义的 POST `/api/internal/v1/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}`。内部投影和内部交易查询接口均通过 `@InternalApi` 返回 `ServiceResult`（交易查询分页为 `ServiceResult<PageDTO<...>>`），业务失败为 HTTP 200 `ServiceResult`，系统失败 5xx，认证/授权失败 401/403；内部交易查询仅允许具备 `pay:realtime:trade:read` 的 SERVICE 主体。Java Facade 返回 DTO 并以 `CommonException` 表达业务失败。业务事实和来源版本定义见 `loadup-pay-contracts-events`。

客户端请求、响应与 ACK 约束见[HTTP 契约架构](ARCHITECTURE.md#loadup-pay-realtime-client-实现)、[Realtime 服务架构](ARCHITECTURE.md)和[Pay 总体架构](../ARCHITECTURE.md)。

### loadup-pay-realtime-service

Maven 坐标：`io.github.loadup-cloud:loadup-pay-realtime-service:0.0.1-SNAPSHOT`。

本模块是 Realtime 的可复用业务 JAR，提供订单、付款、退款及退款汇总投影的版本校验、写入和交易读模型查询。它包含 domain、app、infrastructure 包，不是独立可执行服务；HTTP 入口由 `loadup-pay-realtime-bootstrap` 提供，跨模块契约由 `loadup-pay-realtime-client` 提供。

投影与接收回执使用本服务 PostgreSQL 数据源并在本地事务内提交。Flyway 迁移位于 `src/main/resources/db/migration/pay/postgresql/realtime`，由 bootstrap 启动配置扫描。集成时需为 bootstrap 配置 `REALTIME_JDBC_URL/USERNAME/PASSWORD`、schema、部署标识和 JWT 资源服务器参数。

服务职责、版本和事务规则见 [Realtime 服务架构](ARCHITECTURE.md#loadup-pay-realtime-service-实现)、[bootstrap 架构](ARCHITECTURE.md#loadup-pay-realtime-bootstrap-实现)及[Pay 总体架构](../ARCHITECTURE.md)。

#### 持久化集成测试

`ProjectionPersistenceIT` 使用 `@TestifyTest` 和 PostgreSQL Testcontainers。测试用 `FixtureSession.assertNow()` 按键校验业务产生的行。定向运行时在 Pay 仓库根目录通过 Failsafe 指定 `-Dit.test`。
