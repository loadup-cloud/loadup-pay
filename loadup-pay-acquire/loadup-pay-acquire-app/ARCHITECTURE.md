# Acquire 收单 · 应用编排架构

## 职责与运行边界

[`OrderCreationService`](src/main/java/io/github/loadup/acquire/app/service/OrderCreationService.java)、[`PaymentInitiationService`](src/main/java/io/github/loadup/acquire/app/service/PaymentInitiationService.java) 组合领域规则和 Gateway。先登记原创单意图，再经远端准入落单。发起付款时保留原占用和 actionKey，远端调用独立于本地写事务。 HTTP 报文与具体 JDBC 适配分别由外层模块处理。

[`RefundBusinessService`](src/main/java/io/github/loadup/acquire/app/service/RefundBusinessService.java) 在订单锁内校验结果身份和版本。当前分配进入终态时只累计一次对应金额，未知笔数先扣除旧状态再计入新状态。其余分配的累计值沿用主单快照。成功与失败合计等于申请金额时，按两项金额判定全部成功、全部失败或部分成功。全量核对见[退款巡检](../../deploy/sql/checks/acquire.sql)。

商户通知、人工唤醒记录和收银台会话撤销记录的分页入口在参数及调用身份校验后使用 `OrderCreationTransactions.readSnapshot`。同一请求内的关联记录读取、归属检查、总数统计和当页查询共享一个只读 `REPEATABLE_READ` 事务。调用方不得携带外层事务，否则返回 `ACQUIRE_INVALID_STATE`。不同分页请求各自读取新快照。

商户通知先锁投递行，再核验 Task 租约并登记许可和后继任务。租约不足时由原 Task 重试，许可提交后才允许在事务外发送。人工唤醒等待投递锁后再次查询回执，避免把同一操作的重放判定为版本冲突。

[本层接入](README.md) · [服务整体设计](../ARCHITECTURE.md)
