# Payment 付款 · 启动装配接入

[`PaymentApplication`](src/main/java/io/github/loadup/payment/PaymentApplication.java) 装配 Payment 付款的 Web、应用和持久化工件，并提供 Spring Boot 启动入口。

## Maven 工件

`io.github.loadup-cloud:loadup-pay-payment-bootstrap`。版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。

## 使用入口

以 `local` profile 运行 [`PaymentApplication`](src/main/java/io/github/loadup/payment/PaymentApplication.java)，本地端口为 `8081`。本地参数见 [application-local.yml](src/main/resources/application-local.yml)。部署时按 [application.yml](src/main/resources/application.yml) 提供 `PAYMENT_JDBC_URL`、数据库用户名和密码、部署代码与固定 schema。按业务启用渠道 profile，配置渠道身份材料与依赖方地址。服务使用自身数据库 schema 中的业务与任务表。

打包或部署时按 [服务接入说明](../README.md) 选择依赖和 profile，环境发布流程见 [配置与发布](../../deploy/README.md)。

## Task 调度容量

本地 Worker 启动立即扫描。默认活跃间隔 2 秒、空闲间隔 5 秒，每种类型每轮最多连续处理 3 批，每批默认 100 条。分别通过 `PAYMENT_TASK_POLL_INTERVAL`、`PAYMENT_TASK_IDLE_POLL_INTERVAL`、`PAYMENT_TASK_MAX_BATCHES_PER_POLL` 和 `PAYMENT_TASK_BATCH_SIZE` 调整。缩短间隔会增加空轮询数据库访问，扩容时同时观察任务积压和连接池等待。

`PAYMENT_TASK_WORKER_THREADS` 控制共享池大小，默认 4。`pay.payment.collection.progress`、`pay.payment.refund.progress` 各使用 1 个专用线程。默认配置下每实例最多使用 6 个投递线程。按副本数评估数据库连接和下游并发预算，各池仍共享这些资源。

[本层架构](ARCHITECTURE.md) · [服务接入](../README.md)
