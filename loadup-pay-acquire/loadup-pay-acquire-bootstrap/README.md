# Acquire 收单 · 启动装配接入

[`AcquireApplication`](src/main/java/io/github/loadup/acquire/AcquireApplication.java) 装配 Acquire 收单的 Web、应用和持久化工件，并提供 Spring Boot 启动入口。

## Maven 工件

`io.github.loadup-cloud:loadup-pay-acquire-bootstrap`。版本由 [Pay BOM](../../loadup-pay-bom/README.md) 管理。

## 使用入口

以 `local` profile 运行 [`AcquireApplication`](src/main/java/io/github/loadup/acquire/AcquireApplication.java)，本地端口为 `8082`。本地参数见 [application-local.yml](src/main/resources/application-local.yml)。部署时按 [application.yml](src/main/resources/application.yml) 提供 `ACQUIRE_JDBC_URL`、数据库用户名和密码、部署代码与固定 schema。需对齐 productcenter、payment 和 realtime 目标。签发与校验托管收银台会话所需的密钥由宿主提供。

打包或部署时按 [服务接入说明](../README.md) 选择依赖和 profile，环境发布流程见 [配置与发布](../../deploy/README.md)。

## Task 调度容量

本地 Worker 启动立即扫描。默认活跃间隔 2 秒、空闲间隔 5 秒，每种类型每轮最多连续处理 3 批，每批默认 100 条。分别通过 `ACQUIRE_TASK_POLL_INTERVAL`、`ACQUIRE_TASK_IDLE_POLL_INTERVAL`、`ACQUIRE_TASK_MAX_BATCHES_PER_POLL` 和 `ACQUIRE_TASK_BATCH_SIZE` 调整。缩短间隔会增加空轮询数据库访问，扩容时同时观察任务积压和连接池等待。

`ACQUIRE_TASK_WORKER_THREADS` 控制共享池大小，默认 4。`pay.acquire.order.deadline`、`pay.acquire.order.close.progress`、`pay.acquire.payment.intent.progress` 各使用 1 个专用线程。默认配置下每实例最多使用 7 个投递线程。按副本数评估数据库连接和下游并发预算，各池仍共享这些资源。

[本层架构](ARCHITECTURE.md) · [服务接入](../README.md)
