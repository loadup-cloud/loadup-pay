# Acquire 真实持久化测试

`AcquiringFinancialPersistenceIT` 使用 Testify、真实 PostgreSQL Testcontainers、实际 Flyway、生成 Mapper、实际
Gateway/Codec/MapStruct，
并调用真实 PaymentInitiationService/Operations、PaymentProgressService/OutcomeOperations、RefundBusinessService、
RefundBusinessStoreImpl、RefundBusinessEvents、OrderCreationTransactions、订单费用与商户通知逻辑。只模拟跨服务 payment 的权威返回。
退款用例通过真实下单/付款流程准备已支付订单，直接调用真实 `RefundBusinessStoreImpl.registerCollection` 与 `insert`
构造单笔部分退款预留，不使用 SQL 伪造余额；服务授权 actor 为测试合成的 payment 服务身份。
没有 mock 数据源、事务管理器、业务 Gateway 或 Task；商户通知使用真实事件逻辑，合约配置关闭商户发送。

## 测试入口

| 用例                                    | 真实数据库断言                                                                                        |
|-----------------------------------------|-------------------------------------------------------------------------------------------------------|
| ORDER/DIRECT_PAY 原意图重建（两组输入） | 用对应原 payload/digest 重建完整订单/快照/归属，不把 DIRECT_PAY 送入 ORDER 解码器                     |
| 并发相同 actionKey                      | 一份 allocation、一次金额/次数预占、一份恢复游标/原生任务、一份订单 Task 快照；相同 paymentId         |
| A2 Task 后故障                          | 真实 publish 后抛错，预占/次数/allocation/恢复游标/native task/Task 全回滚，payment.accept 尚未调用   |
| A3 Task 后故障                          | 真实金额/receipt/费用确认与调整/Task 写后异常，全部回滚；原权威成功仍可查回，再次收敛与重放只生效一次 |
| 并发相同成功事实                        | 已付金额不重复、占用归零，一份 receipt/费用调整，仅新增一份 PAID 快照                                 |
| 已有 receipt 后同版本不同证据           | 拒绝冲突，金额/费用/receipt/Task 保持原记录                                                           |
| 退款 UNKNOWN 保留预留与成功恢复         | UNKNOWN 保留容量与预留；成功 Task 写后抛错整体回滚；重放/重复/迟到返回原 ACK，预留清零/已退仅增一次，按 biz_id 与 Task 核对 |
| 退款投影任务独立登记 | 主单、每笔分配与汇总各自绑定 deliveryId，UNKNOWN 不新增汇总，写事务回滚与结果重放均不多发任务 |
| 退款 FAILED 释放预留                    | 释放容量与汇总预留、不增加已退、费用不记账，无 LIMIT_TASK 记录                                          |

故障注入类继承真实 OrderSnapshotEvents/RefundBusinessEvents，先调用原 publish/restoreLimit，再抛出一次测试异常；其中
restoreLimit 抛出专用 `InjectedLimitRestoreException` 并由用例精确断言，避免其他异常造成假阳性；没有用 mock
或替代 SQL 代替 Task 写入。Task 后台 worker 在测试配置关闭，避免投递影响原子性观察。计数通过实际 Mapper、JdbcTemplate 和
Testify 读取最终记录。退款用例验证本地受理、费用与 Outbox/原生 Task 的持久化边界，不涉及实际 payment、realtime 或
limitcenter 消费端，也不代表真实进程重启或跨服务投递恢复已验证。

## 退款额度 Task 的 HTTP 投递与重试

`RefundLimitHttpDeliveryIT` 使用独立 PostgreSQL Testify 容器、真实 Flyway 与任务表，经 `DatabaseResetExtension` 在用例间清库；
在写事务内调用真实 `RefundBusinessEvents.restoreLimit` 提交 `pay.acquire.refund.limit.v1` Task（后台 worker 关闭），
测试线程手动驱动真实 `JdbcTaskRepository.claim/fail/complete` 与 handler/`HttpTemplate`；HTTP 层不自动重试，失败由任务层重试：
定向 SQL 提前 `next_execute_at` 后真实 `claim` 重领，校验原 `id`/`bizId`/`payload` 不变、`attempts` 递增，两次投递命令完全一致
（含原 `financialEvidence`），成功后 `complete` 删除任务且无后继。模拟端边界：`127.0.0.1` 随机端口 JDK `HttpServer` 模拟 LimitCenter
restore-refund POST，核对路径、Bearer 合成令牌、`Content-Type`/`Accept` 与请求体映射，按 `refundId` 幂等、只应用一次并保存原
ACK；覆盖断连（`TRANSPORT`/`CONNECTION`）、读超时（`TIMEOUT`）和 HTTP 200 错误/过期 ACK（`DEPENDENCY_UNAVAILABLE`）后的原命令重试。
仅本地回环与合成身份，不连接真实 LimitCenter/OAuth/JWT/JWKS/TLS 或外部网络，不覆盖真实后台 worker 调度、租约抢占、HTTP Controller 适配或跨进程故障。

## 退款额度后台 Worker 跨进程验证

`RefundLimitWorkerProcessIT` 在父进程隔离 PostgreSQL 数据库并启动两个子 JVM；子进程中的 TaskWorker 由 Spring
`SmartLifecycle` 真实调度，OAuth2 `client_credentials` 走真实 `ServiceAuthAutoConfiguration`，本地 HTTP token 与
LimitCenter 桩使用合成签名 JWT。缺权限 403 后原任务由后台重试；有效请求处理后 ACK 阻塞时强制结束首个子进程，
数据库时间断言仍持租约，原租约自然到期后，第二个进程换 token 重领原任务，ACK 后删除任务且桩仅应用一次。不覆盖真实 OAuth
服务器、LimitCenter 部署、TLS、旧进程恢复或多 Pod。

## 运行与当前状态

父 POM 的 Failsafe 在 verify 阶段执行 IT；普通 test 阶段不运行这些 IT。前置条件：Docker、Java 25，以及当前版本
`loadup-testify`（根 POM 的 `loadup.testify.version`）已安装到本地 Maven 仓库。此前已于 2026-12-15 在 Pay 根目录执行以下定向命令
验证既有用例：

```bash
mvnd -B -ntp -nsu \
  -Dskip.spotless=true -Dspotless.skip=true -Dskip.spotbugs=true -Dspotbugs.skip=true \
  clean verify -pl loadup-pay-acquire/loadup-pay-acquire-infrastructure -am \
  -Dtest=RefundBusinessServiceTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=RefundLimitHttpDeliveryIT,AcquiringFinancialPersistenceIT,RefundLimitWorkerProcessIT -Dfailsafe.failIfNoSpecifiedTests=false
```

当前结果：`RefundBusinessServiceTest` 8 个用例通过，`RefundLimitHttpDeliveryIT` 4 个用例通过，
`AcquiringFinancialPersistenceIT` 9 个用例在真实 PostgreSQL 容器中通过，`RefundLimitWorkerProcessIT` 2 个用例通过，无失败、错误或跳过。这些用例验证本地受理/收敛、
退款额度 HTTP 投递重试与原生持久化边界，不代表真实 payment/limitcenter HTTP/JWT/TLS、渠道资金、商户签名投递或
多实例故障演练已通过。
投影版本并发、其他 R1 组合故障，以及 review 全清单继续推进。
