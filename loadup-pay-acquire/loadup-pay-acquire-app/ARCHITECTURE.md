# Acquire 收单 · 应用编排架构

## 职责与运行边界

[`OrderCreationService`](src/main/java/io/github/loadup/acquire/app/service/OrderCreationService.java)、[`PaymentInitiationService`](src/main/java/io/github/loadup/acquire/app/service/PaymentInitiationService.java) 组合领域规则和 Gateway。先登记原创单意图，再经远端准入落单。发起付款时保留原占用和 actionKey，远端调用独立于本地写事务。 HTTP 报文与具体 JDBC 适配分别由外层模块处理。

[`RefundBusinessService`](src/main/java/io/github/loadup/acquire/app/service/RefundBusinessService.java) 在订单锁内校验结果身份和版本。当前分配进入终态时只累计一次对应金额，未知笔数先扣除旧状态再计入新状态。其余分配的累计值沿用主单快照。成功与失败合计等于申请金额时，按两项金额判定全部成功、全部失败或部分成功。全量核对见[退款巡检](../../deploy/sql/checks/acquire.sql)。

[本层接入](README.md) · [服务整体设计](../ARCHITECTURE.md)
