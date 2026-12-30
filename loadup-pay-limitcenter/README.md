# LimitCenter 商户额度

额度提供端与 Payment 证据查证均使用内部 HTTP。默认监听 8080，`local` profile 监听 8084。 [总体架构](../ARCHITECTURE.md)

提供规则激活、多桶预占、执行许可/校验、显式过期、确认/释放和成功退款恢复。事务与原桶恢复规则见 [架构](ARCHITECTURE.md)。

实现边界与内部流程见 [ARCHITECTURE](ARCHITECTURE.md)。

## 能力与入口

所有接口为 POST JSON。内部 Controller 使用 `@InternalApi` 并返回 `ServiceResult`：成功和业务拒绝均为 HTTP 200，系统失败 5xx，认证/授权失败由资源服务器返回 401/403；Java Facade 返回 DTO，业务失败抛 `CommonException`。

| `/api/internal/v1/limitcenter/operations` 路径 | Java Facade | 权限 |
| --- | --- | --- |
| `/activate` | LimitPolicyFacade.activate | `pay:limit:activate` |
| `/reserve` | LimitReservationFacade.reserve | `pay:limit:reserve` |
| `/detail` | LimitReservationFacade.detail | `pay:limit:read` |
| `/begin` | LimitExecutionFacade.beginExecution | `pay:limit:execute` |
| `/verify` | LimitExecutionFacade.verifyExecution | `pay:limit:verify` |
| `/expire` | LimitExecutionFacade.expire | `pay:limit:expire` |
| `/confirm` | LimitSettlementFacade.confirm | `pay:limit:confirm` |
| `/release` | LimitSettlementFacade.release | `pay:limit:release` |
| `/restore-refund` | LimitRefundFacade.restoreRefund | Acquire SERVICE，`pay:limit:refund:restore` |

现有业务 Facade 分别实现九个操作；MerchantLimitFacade 保留进程内组合视图。详情以
operationId 查询，限定原调用 service_id；令牌轮换不改变 service_id。

## 身份与策略来源

资源服务器验证 JWT 签名、issuer、audience、有效期及 token_use=access。adapter 还要求签名
claim：principal_type=SERVICE、service_id，以及 sub=service_id；service 标识最长64字符且不得首尾空白。部署标识与 schema 由本地固定配置决定，不要求 JWT tenant_id。权限取自框架认证结果。请求体与请求头不能指定可信调用身份；本地事务不再绑定租户上下文。

MerchantCenter 获得策略激活权限，Payment 获得付款额度操作权限，Acquire 获得退款恢复权限。这些内部服务接口不直接向商户开放。payment
必须从首次受理事实提供 operationId/paymentId、initiatedAt、金额及原准入 policyId/version/hash，不能接受商户或浏览器任填日期来选择额度窗口。

[MerchantCenter](../loadup-pay-merchantcenter/README.md) 负责发布初始策略并校验激活回执。LimitCenter 只更新自己的库。跨服务激活仍需集成验收。

## 构建与运行

默认 bootstrap 包含 limitcenter 业务装配。下列命令供开发者执行：

```bash
# 在 loadup-pay 根目录，编译并执行所选模块及依赖的测试。
mvnd clean verify -pl loadup-pay-limitcenter/loadup-pay-limitcenter-bootstrap -am

# 沿用既有脚本打包 JAR 与本地镜像，脚本默认跳过测试。
python3 scripts/build.py limitcenter

java \
  -jar loadup-pay-limitcenter/loadup-pay-limitcenter-bootstrap/target/loadup-pay-limitcenter-bootstrap-0.0.1-SNAPSHOT.jar
```

| 环境变量                                              | 用途                                                                |
|-------------------------------------------------------|---------------------------------------------------------------------|
| LIMITCENTER_JDBC_URL                                  | 独立 PostgreSQL 业务库                            |
| LIMITCENTER_JDBC_USERNAME / LIMITCENTER_JDBC_PASSWORD | 外部 Secret 提供的凭证                                              |
| JWT_ISSUER_URI                                        | 服务令牌的可信 issuer                                               |
| —                                                     | 入站 audience 取 `spring.application.name`（limitcenter）           |
| JWT_JWK_SET_URI                                       | 签发方公钥地址                                                      |
| LIMITCENTER_RESERVE_SECONDS                           | 首次预占执行窗口，默认120秒                                         |
| LIMITCENTER_PERMIT_SECRET                             | v1许可HMAC密钥，至少32个随机UTF-8字节，外部Secret注入；无开发默认值 |
| LIMITCENTER_PERMIT_ACTIVE_KEY_ID                      | 默认v1；切换其他版本须同时提供对应keys配置                          |

密钥配置位于 loadup.modules.limitcenter.permit（active-key-id、keys映射）。多副本共享同版本密钥。轮换先在所有副本装载新旧keyId/密钥，再切
active-key-id；保留旧键直至所有在途执行与响应重放不再需要它。不得在同一keyId下换密钥，重放时摘要不匹配会拒绝。移除旧键不会使已存许可通过假签名重发；旧许可的数据库摘要校验可继续工作，但Begin重放会明确报
LIMIT_PERMIT_UNAVAILABLE。不要复用JWT/商户通知密钥。

启动时 Flyway 读取 LimitCenter PostgreSQL 业务迁移和 Framework 的 Sequence 迁移。数据库会话与 JVM/业务 Clock 使用同一系统本地时区，数据库使用 timestamp(6) without time zone。部署时还需按框架数据库约定稳定分配 ID sequence site。现有 deploy/pay.yml
没有这些配置，不直接用于业务上线；需外部覆盖层注入 Secret/ConfigMap 和 SPRING_PROFILES_ACTIVE。

## 验证边界

验证额度恢复时应覆盖返回 `NO_ACTION`、恢复金额和恢复笔数的实际策略，同时核对全桶并发回滚及许可密钥轮换。

本地 `local` profile 的许可签名使用 `application-local.yml` 中的开发密钥。通过 `LIMITCENTER_PERMIT_SECRET` 提供至少 32 个 UTF-8 字节的环境专用密钥。

## 按工件接入

`io.github.loadup-cloud:loadup-pay-limitcenter-service` 是普通 JAR，保留四个内部包。client 提供接口，bootstrap 装配服务和迁移资源。

[adapter](#service-内的-adapter-包) · [app](#service-内的-app-包) · [bootstrap](#loadup-pay-limitcenter-bootstrap) · [client](#loadup-pay-limitcenter-client) · [domain](#service-内的-domain-包) · [infrastructure](#service-内的-infrastructure-包)

### service 内的 adapter 包

[`LimitCenterController`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/adapter/web/LimitCenterController.java)、[`LimitCenterSecurityConfiguration`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/adapter/security/LimitCenterSecurityConfiguration.java) 是典型入口，路由包含 `/api/internal/v1/limitcenter/operations`。统一处理九个内部 POST，由资源端验证服务令牌，再按操作检查 scope 与可信主体。

### service 内的 app 包

查阅 [`LimitReservationService`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/app/service/LimitReservationService.java)、[`LimitExecutionService`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/app/service/LimitExecutionService.java) 对应的业务接口。

### loadup-pay-limitcenter-bootstrap

以 `local` profile 运行 [`LimitCenterApplication`](loadup-pay-limitcenter-bootstrap/src/main/java/io/github/loadup/limitcenter/LimitCenterApplication.java)，本地端口为 `8084`。本地参数见 [application-local.yml](loadup-pay-limitcenter-bootstrap/src/main/resources/application-local.yml)。部署时按 [application.yml](loadup-pay-limitcenter-bootstrap/src/main/resources/application.yml) 提供 `LIMITCENTER_JDBC_URL`、数据库用户名和密码、部署代码与固定 schema。配置本服务服务令牌、签发 HMAC 执行许可所需的 `loadup.modules.limitcenter.permit` 属性 及到 Payment 的证据查询身份。

打包或部署时按 [服务接入说明](README.md) 选择依赖和 profile，环境发布流程见 [配置与发布](../deploy/README.md)。

### loadup-pay-limitcenter-client

通过 [`LimitReservationFacade`](loadup-pay-limitcenter-client/src/main/java/io/github/loadup/limitcenter/client/facade/LimitReservationFacade.java)、[`LimitCenterHttpService`](loadup-pay-limitcenter-client/src/main/java/io/github/loadup/limitcenter/client/http/LimitCenterHttpService.java) 查阅本地 Facade 或声明式 HTTP 契约。跨服务调用方在自己的基础设施中注册 HTTP 代理，为声明的目标提供基础地址和对应认证。服务路径与权限见 [服务接入说明](README.md)。

### service 内的 domain 包

先从 [`LimitReservation`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/domain/model/LimitReservation.java)、[`LimitBucket`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/domain/model/LimitBucket.java) 确认业务约束，再在应用层编排操作。在基础设施层实现需要的 Gateway，使用项目已有的持久化和远端适配。

### service 内的 infrastructure 包

由启动模块组装 [`LimitCenterPersistenceConfiguration`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/infrastructure/config/LimitCenterPersistenceConfiguration.java)、[`PaymentEvidenceHttpClient`](loadup-pay-limitcenter-service/src/main/java/io/github/loadup/limitcenter/infrastructure/client/PaymentEvidenceHttpClient.java) 等适配器。按 [服务配置](README.md) 启用该应用的 Flyway 目录，设置固定 schema，并为外部调用配置地址和身份。

#### 测试边界

`LimitRefundPersistenceIT` 使用独立 PostgreSQL 19 Testcontainers、真实 Flyway 与 `JdbcTransactionManager`，通过真实
`LimitRefundService`、`LimitTransactions`、JDBC Gateway 及 MapStruct 转换器验证退款额度恢复。数据库预置 gate、已确认
reservation、原窗口 amount/count bucket、reservation item 与 CONFIRM 收据；策略和调用身份使用固定测试桩。测试覆盖累计
退款差额恢复、次数仅在全额退款时恢复一次、迟到较低累计不回退、重复命令返回原 ACK、同退款 ID 变更证据冲突，以及回执落库后
异常触发时桶、item 与回执的整体回滚和重试单次恢复。ACK 断言对齐 Acquire `RefundBusinessTaskConfiguration` 核对
`operationId`、`paymentId`、`refundId`、`refundVersion`、`businessEventId`、`refundEvidenceId`、
`cumulativePaymentRefundedMinor` 与 `verifiedPaymentRefundVersion`。第三个场景通过 `LimitRefundGateway` 装饰器仅在最初两次
事务外查询无回执时用带超时 `CyclicBarrier(2)` 同步两个独立线程，事务内绝不等待，验证同一全额退款并发双投递返回相等的
RESTORED ACK，收据业务键唯一，桶与 item 只变更一次并核对行版本。断言均按键读取真实数据库行，不模拟被测写入；测试直接调用
`LimitRefundService`，不覆盖 HTTP 适配、令牌解析、网络重试及 Acquire 任务调度等非服务内边界。
