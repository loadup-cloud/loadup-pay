# Realtime 真实投影持久化测试

`ProjectionPersistenceIT` 使用 Testify、真实 PostgreSQL Testcontainers、实际 Flyway、
Gateway、Codec、MapStruct、事务管理器与
`TradeProjectionService`。
只由测试提供可信服务主体；没有 mock 数据源、事务、投影或 receipt 仓储，也不需要调用上游服务。

## 测试入口

五组参数化用例覆盖订单、付款、退款、订单退款汇总、退款主单五类投影，共 25 个输入；另有一例付款完整生命周期、一例退款主单全局身份回归、一例全局投影查询与可选商户过滤和一例商户退款号冲突回归，共 29 个测试输入。

| 用例                              | 预期数据库边界                                                                                                                                 |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------|
| 并发相同 delivery                 | 一个投影、一份原始 receipt，两个调用取得相同原始 ACK                                                                                           |
| 同版本不同内容                    | SOURCE_CONFLICT，不改原行，不为冲突事件写 receipt                                                                                              |
| 并发首次写入且同版本内容冲突      | 唯一一个成功，竞争失败者不能覆盖赢家或留下 receipt                                                                                             |
| 并发较新/较旧版本及再次迟到事件   | 最终保留最大版本与对应内容；迟到事件返回 STALE 并单独留下接收 receipt；重放新旧原始 delivery 返回各自原 ACK，投影行和 receipt 数不变          |
| receipt 插入后故障与 ACK 丢失重放 | 实际 receipt 插入后抛错，投影和 receipt 一起回滚；重试可正常提交，原 delivery 保留原 ACK，新 delivery 返回 DUPLICATE，同 delivery 改内容被拒绝 |
| 退款主单全局身份与商户隔离        | 同一 refund_request_id 换商户的新 delivery 返回 SOURCE_CONFLICT，不改原行且不写 receipt；按商户查询只返回该商户自己的退款主单                |
| 商户退款号被其他主单占用          | 不同主单 ID 在同一商户复用已占用的商户退款号返回 SOURCE_CONFLICT，不写新行或 receipt；另一商户复用相同商户退款号可成功，按商户退款号与主单 ID 隔离 |
| 全局投影查询与可选商户过滤        | 省略 payee_merchant_id 时订单、汇总与退款主单可全局读取；传入其他商户过滤时对应结果收窄为空                                                                 |

故障注入继承实际 receipt Gateway，先执行实际 receipt 插入，再抛一次测试异常。
测试中的 SQL 只读取固定枚举限定的投影表及 receipt 表。
ACK 丢失用调用方丢弃返回值建模，不声称已验证实际 HTTP 网络故障。

退款主单的 refund_request_id 全局唯一。写入按 refund_request_id 加行锁后复用读取完整性校验和
`ProjectionFacts.compatible`；同一 ID 换商户的新 delivery 返回 SOURCE_CONFLICT，不进入首次插入重试。
并发首次插入仍由业务键唯一约束触发既有本地重试。查询按调用主体裁剪范围：商户主体总以令牌商户作为 payee_merchant_id，可信 SERVICE 主体可省略 payee_merchant_id 做全局查询，也可传入商户号收窄结果。

## 运行与当前状态

父 POM 的 Failsafe 在 verify 阶段执行 IT；普通 test 阶段不运行这些 IT。需要 Docker 和当前依赖，运行前先安装当前 Realtime Client 快照：

```bash
mvnd clean verify -pl loadup-pay-realtime/loadup-pay-realtime-service -Dit.test=ProjectionPersistenceIT -Dspotless.skip=true -Dspotbugs.skip=true
```

2026-12-28 已在本机 OrbStack Docker 上执行该命令，29 个测试输入通过。该记录只证明当前投影持久化与查询路径，不代表 HTTP/JWT/TLS 或上游投递已验收。
这些用例不证明真实 HTTP/JWT/TLS、上游 Task 投递、查询负载或投影重建/检查点已经验收。

## 2026-10-27 付款生命周期用例源码

新增 INIT version 0（无渠道）→ PROCESSING → UNKNOWN → CLOSING → SUCCEEDED，付款可先于订单保存；迟到 INIT 返回 STALE，新
delivery 的同一终态返回 DUPLICATE，更高版本 UNKNOWN 不能重开成功终态。仍使用实际 PostgreSQL/投影/receipt，尚未构建或执行。

## 2026-12-14 退款主单乱序重放用例源码

`REFUND_REQUEST` 作为第五种参数化投影加入五组并发/幂等用例，使用 Acquire 来源、`refund-request`
权限、`RefundRequestSnapshotDTO.TYPE` 和按 fixture 唯一的商户退款号，并断言乱序收敛后 payload 的最新事实。并发乱序用例新增
F06：重放新旧原始 delivery，断言各自返回原 ACK，投影行与 receipt 数不变。另加同主单 ID 不同商户新 delivery
返回 SOURCE_CONFLICT、无新 receipt、不改行，以及商户查询隔离回归。

随后新增商户退款号冲突回归：不同主单 ID 在同一商户复用已占用的商户退款号时返回 SOURCE_CONFLICT，不写新行或
receipt；另一商户复用相同商户退款号可成功。断言按商户退款号与主单 ID 校验隔离，查询在 `readSnapshot` 内完成；
fixture 的 payee 与 merchantRefundNo 改为构造期固定字段，避免测试内可变状态。

以上用例复用实际 PostgreSQL、迁移、投影和 receipt；未演练真实 Task 乱序投递、多副本并发和 HTTP 故障。
