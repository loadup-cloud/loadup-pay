# Realtime 架构

接口与配置见 [README](README.md)。本模块只拥有读模型，不反向修改源交易或资金事实。

## 来源与投递

| 来源服务 | 投影 |
| --- | --- |
| Acquire | 订单、退款业务主单、退款分配和订单退款汇总 |
| Payment | 付款 |

Acquire 在对应业务事务内登记完整快照，Payment 在付款生命周期的状态写入事务内登记付款快照。订单来源版本从 0 开始。

各来源使用独立 delivery/businessEvent/aggregate/sourceVersion，通过 Task 重放原持久负载；不按发送时刻重取源数据。原始 createdAt/updatedAt 和渠道成功时间保留各自语义，不以消费者时钟裁剪或伪造先后顺序。

## 版本与事务不变量

- 五类投影分别按生产方与聚合维护来源版本。身份、币种、原金额和创建时间不可变，终态不被 INIT 或未知状态重开。
- 高版本以 CAS 推进；同版本同内容幂等，低版本返回 STALE ACK，同版本不同内容或不合法金额/身份/状态拒绝覆盖。
- 完整强类型 payload、索引列及规范哈希必须一致；读取重新校验，snapshotAt 不进入源内容哈希。单消息上限 1 MiB。
- 投影变更和 realtime_trade_projection_receipt 同事务；原 delivery 重放返回首次语义 ACK，不依赖来源在线。回滚不得留下孤立 receipt 或半个投影。
- 退款主单的 refund_request_id 全局唯一：写入按 refund_request_id 加行锁，复用读取完整性校验与来源兼容检查；同一 ID 换商户的新 delivery 拒绝为 SOURCE_CONFLICT。首次插入由 uk_realtime_trade_refund_request_projection_refund_request_id 兜底；命中第二唯一索引 uk_realtime_trade_refund_request_projection_merchant_refund_no（payee_merchant_id, merchant_refund_no）时，在同一 READ_COMMITTED 事务内按商户退款号复查：被不同主单 ID 占用则拒绝为 SOURCE_CONFLICT，不写新行或 receipt；同 ID 或不可见走既有本地写竞争重试。另一商户复用相同商户退款号不受影响，按 payee_merchant_id 隔离。
- 付款/退款可先于订单落库，不因缺父投影阻塞接收，也不拼造订单总额。读模型按认证主体限定范围：MERCHANT/MERCHANT_APP 强制使用令牌 merchant_id，请求可选 payeeMerchantId 时必须一致；具备 `pay:realtime:trade:read` 的 SERVICE 主体可全局读取，并用可选 payeeMerchantId 缩小范围。退款主单的 merchantRefundNo 仅在商户内唯一，全局 SERVICE 查询未指定商户时必须使用全局唯一的 refundRequestId。查询范围来自认证主体和权限，不信任客户端自报商户身份，在本地默认 schema 运行。

四类交易投影按上游的 AcquireOrderState、PaymentState、RefundState 和 RefundRequestSnapshotDTO.STATES 限定状态。source_version 从零开始，回执 projected_version 不得小于收到的 source_version。上游扩展枚举时同步调整投影 DDL 和消费端契约，部署前用架构检查核对集合。

## 金额与查询

订单原始已付金额取 Acquire 订单快照。订单退款汇总携带累计已退与预占，按独立版本推进，累计已退单调递增。净收为原始已付减累计已退。申请详情在调用主体授权范围内读 `realtime_trade_refund_request_projection`，逐笔分配按退款主单 ID 分页。

缺汇总时 refunded/net/refundSourceVersion 为 null。不同来源暂不同步、退款额领先订单 paid 时保留两者版本、实际净额（可为负）和 amountStatus=OUT_OF_SYNC；不裁零，不改变原金额或提供 availableToPay。

查询使用本地只读一致快照，时间范围左闭右开、业务创建时间和稳定 ID 倒序；通用分页约束见 [commons-dto](../../loadup-framework/loadup-commons/loadup-commons-dto/README.md)。不锁主交易库。

## 能力限制与待验收

流级重建、查询新鲜度证明及更细粒度角色范围授权属于后续范围。进程重启投递、不同版本的乱序与原始 delivery 重放、退款主单全局身份与商户退款号冲突、并发和回滚验证参见 [持久化测试说明](loadup-pay-realtime-service/src/test/README.md)；这些用例尚未实际构建或执行。

## 门店归属

订单快照提供归属，支付快照提供渠道账户版本 ID。五张交易投影表以商户和订单 ID 关联。首次写入按订单持有 PostgreSQL 事务级咨询锁，订单先到时后续子记录继承归属，订单后到时补齐先到的子记录。归属列独立于事件原文和摘要。分页在 SQL 中按归属列过滤，在同一读快照内批量读取当前页的订单归属及账户版本。

## 工件边界与实现

### loadup-pay-realtime-bootstrap 实现

`RealtimeApplication` 是 Spring Boot 启动入口。本模块依赖 [Realtime Service](#loadup-pay-realtime-service-实现) 执行业务，并通过 [Realtime Client](#loadup-pay-realtime-client-实现) 的请求与响应类型暴露 HTTP API；同时依赖 acquire/payment client 复用来源快照 DTO。

#### HTTP 与安全

- `TradeProjectionController` 接收五类投影快照，并委托 `TradeProjectionFacade`。
- `TradeQueryInternalController` 提供 `@InternalApi` 内部交易查询，返回 `ServiceResult<DTO>` 或 `ServiceResult<PageDTO<...>>`，仅允许具备 `pay:realtime:trade:read` 的 SERVICE 主体。
- `MerchantTradeQueryController` 提供公开 Web 订单详情及订单、付款、退款分页查询。
- Resource Server 校验 JWT 签名、issuer、audience 和有效期。投影服务身份按真实认证主体校验，不能仅信任事件 envelope 的 producer 标签；交易查询依据认证主体授权：商户令牌限定到 merchant_id，具备读取权限的 SERVICE 令牌可全局查询并用可选商户过滤。内部查询 Controller 额外校验 SERVICE 主体，不通过 Gateway 暴露。

内部投影请求体上限由配置设为 32 MiB，投影消息 DTO 自身另有大小和字段校验。公开业务接口返回 Web 标准响应，内部接口返回 `ServiceResult`；Actuator 对外仅暴露 health、prometheus。

#### 启动、数据库和迁移

`application.yml` 读取 `REALTIME_JDBC_*`、JWT 和部署配置，启用 Flyway，位置固定为 `classpath:db/migration/pay/postgresql/realtime`。入站 audience 为 `realtime`；来源服务 ID 默认 `acquire` 和 `payment`。`application-local.yml` 指向本地 `loadup_realtime` 数据库并设置 8086 端口；默认端口为 8080。虚拟线程默认关闭。

本地回执和投影使用同一事务，确保 ACK 与读模型变更一起提交。此服务不查询或修改交易源数据库。数据版本与回执不变量见[服务架构](#loadup-pay-realtime-service-实现)，运行验收要求见[Pay 总体架构](../ARCHITECTURE.md)。

### loadup-pay-realtime-client 实现

client.http.RealtimeHttpService 定义 POST /api/internal/v1/realtime/projections/{order,payment,refund,refund-summary,refund-request}，
接收源服务的 `EventEnvelope<具体快照 DTO>`，内部投影 Controller 使用 `@InternalApi` 返回 `ServiceResult<ProjectionAckDTO>`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403。Acquire 发送订单、退款分配、退款主单和退款汇总，Payment 发送付款。
复用源服务 Java DTO，不复制消息；原 proto、Wire mapper 和 Dubbo 自动装配已删除。

TradeProjectionController 委托既有 TradeProjectionFacade；Resource Server 完整 JWT 验证后，业务层继续检查 SERVICE、租户、producer/aggregate/version。
producer 不是认证身份。显式来源版本 0 合法，缺失/null 版本拒绝，嵌套 DTO 继续验证。
APPLIED、DUPLICATE、STALE 的 ACK 与 source/projected version、accepted 不改写；原 receipt/投影在本地事务中提交。

acquire/payment 的 infrastructure 注册标准代理，目标按应用名约定 http://realtime:8080，逐次获取服务凭证，在事务外发送原完整快照。
交易查询由 `MerchantTradeQueryHttpService` 定义，内部路径为 POST `/api/internal/v1/realtime/trades/{detail,orders,payments,refunds,refund-requests/detail}`。分页方法返回 `ServiceResult<PageDTO<...>>`，详情方法返回 `ServiceResult<DTO>`；服务端使用 `@InternalApi`，业务拒绝为 HTTP 200 `ServiceResult`，系统失败 5xx，认证/授权失败 401/403，并额外要求 SERVICE 主体与 `pay:realtime:trade:read`。`TradeRefundRequestDetailQuery` 的 `payeeMerchantId` 是可选过滤，并要求唯一的退款查询键（`refundRequestId` 或 `merchantRefundNo`）；未指定商户的 SERVICE 全局查询只能按 `refundRequestId` 定位。 [查询示例与验收](README.md#退款查询)

Web 形态查询 `/api/realtime/trades/**` 仍由 bootstrap Controller 返回 Web `SuccessResponse`、`PageResponse` 或 `FailureResponse`，不经过 `MerchantTradeQueryHttpService`；入口 Gateway 不暴露该路径。内部查询客户端不自动重试，超时不转换为普通查询失败。

### loadup-pay-realtime-service 实现

本模块在一个 Maven 工件中保留 domain、app 和 infrastructure 包边界。对外 Java 类型和 HTTP Service 见 [client 契约](#loadup-pay-realtime-client-实现)，安全 HTTP 与启动装配见 [bootstrap 架构](#loadup-pay-realtime-bootstrap-实现)。

#### 应用职责

`TradeProjectionService` 接收 Acquire 的订单、退款分配、退款主单和退款汇总快照，以及 Payment 的付款快照；`MerchantTradeQueryService` 按认证主体范围读取交易投影：商户主体限定到自身 merchant_id，具备读取权限的 SERVICE 主体可全局查询或按可选商户过滤。`RealtimeActorProvider` 为应用服务提供认证主体，来源服务身份仍由安全适配器验证，消息中的 producer 字段不能代替认证身份。

#### 领域与持久化

Domain 模型包括四种投影、退款汇总、来源版本、投影推进状态及处理回执。每种来源独立比较 aggregate/source version：高版本通过条件更新推进，同版本同内容幂等，旧版本不覆盖新事实，同版本冲突拒绝。领域层不依赖 Spring 或 ORM 注解。

Infrastructure 使用数据对象、Mapper、转换器和 `TradeProjectionCodec` 实现存储。投影记录与 `ProjectionReceipt` 在同一数据库事务内更新，保证重复投递返回可复用的处理 ACK。迁移在 `src/main/resources/db/migration/pay/postgresql/realtime`，只由 bootstrap 启动时执行。

#### 不变量与边界

Realtime 是读模型，不写回 acquire/payment，也不裁定支付或退款资金事实。读取按认证主体隔离：商户主体仅能读取自身 `merchant_id`，SERVICE 主体需具备授权 scope 才可跨商户查询；缺订单返回 NOT_FOUND，尚无退款汇总可返回 null。金额和状态以源快照为准，跨来源暂不同步时保留各自版本并表达不一致，不以消费者时钟或到达顺序改写源事实。

消息认证、HTTP 路由与部署参数见 [bootstrap](#loadup-pay-realtime-bootstrap-实现)；客户端投影和商户查询请求见 [client](#loadup-pay-realtime-client-实现)。跨服务数据所有权见[Pay 总体架构](../ARCHITECTURE.md)。

#### 集成测试的数据边界

本模块使用测试数据库初始化及用例间重置管理数据。Testify 即时断言使用所在事务读取业务行，并将异常直接交给测试方法。行键仅用于查询，数据库重置继续负责清理。
