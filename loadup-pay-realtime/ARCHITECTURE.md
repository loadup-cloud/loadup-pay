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
