# LimitCenter 额度 · 基础设施接入

提供 LimitCenter 额度的数据库与远端系统适配。生产或本地集成建议沿用服务已有的启动装配。

## Maven 工件

`io.github.loadup-cloud:loadup-pay-limitcenter-infrastructure`。版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。

## 使用入口

由启动模块组装 [`LimitCenterPersistenceConfiguration`](src/main/java/io/github/loadup/limitcenter/infrastructure/config/LimitCenterPersistenceConfiguration.java)、[`PaymentEvidenceHttpClient`](src/main/java/io/github/loadup/limitcenter/infrastructure/client/PaymentEvidenceHttpClient.java) 等适配器。按 [服务配置](../README.md) 启用该应用的 Flyway 目录，设置固定 schema，并为外部调用配置地址和身份。

[本层架构](ARCHITECTURE.md) · [服务接入](../README.md)

## 测试边界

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
