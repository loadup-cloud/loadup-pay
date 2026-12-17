# Pay 表结构与命名评审

2026-12-17 · 提案。范围为 Pay 自有 PostgreSQL 初始迁移和其中的公共表，排除依赖迁移、权限数据和重复的部署快照。参见[交易术语](../GLOSSARY.md)、[部署 SQL](../deploy/sql/README.md)和[共享契约](../../LOADUP-CONTRACTS.md)。

## 建议先统一归属

按写入事实的服务确定首段，后接对象和用途。保留已有的 limit_ 和 merchant_。例如一笔订单分两次付款，退款跨两笔付款时，Acquire 负责分配和可退余额，Payment 保存各笔执行证据，Realtime 保存查询副本。按名称中出现的 payment 或 refund 推断归属会分错表。

按应用独立初始化时，域前缀主要帮助检索和审查。访问隔离依靠 schema、数据库角色和服务接口。现有 Task、Sequence 前缀继续由组件管理。暂不新增全局占位符或拆分历史表。若确需同 schema 部署，先验证迁移版本、历史表、共享组件初始化归属、索引名及运行时 SQL 映射。仅替换 Flyway DDL 会使固定表名的 JDBC 查询失败。

## 字段决策

- 保留现有字符串 id、长度和排序规则。商户订单号按 (payee_merchant_id, merchant_order_no) 唯一。保留渠道请求号、渠道流水号及各自唯一范围。新增对外编号应有独立的签发和查询需求，编号格式不能替代商户鉴权。关联列按被引用对象命名，跨域含义不清的 order_id 优先在数据字典注明指向收单订单。
- 一笔付款只有一份退款容量，一笔订单只有一份退款汇总。保留 payment_id 和 order_id 作为相应主键，避免额外代理键削弱一对一约束。
- 核心事实和回执建议取消 deleted。先修订共享契约第 21–22 行及对应检查，再逐表核查写入、读取和唯一性。删除 CHECK 中的 NOT deleted 时保留其余版本、金额和状态条件。配置按启停和版本管理，历史绑定修订仍须可查。公共表单独核实消费者。移除列不会阻止 DELETE，核心事实表应限制运行角色删除权限，归档另定保留策略。
- 保留 amount_minor、CHAR(3) 币种、既有 state 和版本语义。禁止用统一默认币种掩盖缺失输入。收单金额满足已付与占用各自非负、合计不超过应付。超时保留占用，退款不回减累计已付。保留显式条件更新和影响行数检查，区分行版本、事件版本和恢复代次。扩展数据按查询需求选择 JSONB，需原文验签的证据保留原始内容。
- 本轮保留 TIMESTAMP(6) 与 BaseDO 的 LocalDateTime。普通 Spring Data JDBC 聚合 CRUD 由 Framework 自动审计维护 created_at/updated_at；交易手写 SQL 和原子条件更新继续显式维护 updated_at 并保留 created_at，业务时间字段仍显式赋值。跨时区事件可另行采用 TIMESTAMPTZ，先定义时刻语义和旧值时区，核对 JDBC 映射、会话时区、微秒精度及跨区往返。

## 逐表对照

下表按源迁移列出。公共表 loadup_global_unique 暂留，需核实框架引用后再决定归属。表名调整和去列分批验收。

### acquire

| 当前表 | 建议表 | deleted 列 |
|---|---|---|
| order_create_intent | acquire_order_create_intent | 有 |
| acquire_order | 保留 | 有 |
| order_contract_snapshot | acquire_order_contract_snapshot | 有 |
| order_fee | acquire_order_fee | 有 |
| checkout_session | acquire_checkout_session | 有 |
| order_payment_allocation | acquire_order_payment_allocation | 有 |
| order_payment_outcome | acquire_order_payment_outcome | 有 |
| order_close_intent | acquire_order_close_intent | 有 |
| order_extension_receipt | acquire_order_extension_receipt | 有 |
| acquire_payment_event_receipt | 保留 | 有 |
| fee_adjustment | acquire_fee_adjustment | 有 |
| merchant_notification_delivery | acquire_merchant_notification_delivery | 有 |
| merchant_notification_wake_receipt | acquire_merchant_notification_wake_receipt | 有 |
| checkout_session_revocation_receipt | acquire_checkout_session_revocation_receipt | 有 |
| allocation_recovery_cursor | acquire_allocation_recovery_cursor | 有 |
| acquire_recovery_retry_receipt | 保留 | 有 |
| payment_refund_capacity | acquire_payment_refund_capacity | 无 |
| refund_request | acquire_refund_request | 无 |
| refund_allocation_plan | acquire_refund_allocation_plan | 无 |
| order_refund_summary | acquire_order_refund_summary | 无 |

### payment

| 当前表 | 建议表 | deleted 列 |
|---|---|---|
| payment_parent_gate | 保留 | 有 |
| payment_gate | 保留 | 有 |
| payment_order | 保留 | 有 |
| payment_control_receipt | 保留 | 有 |
| payment_input | 保留 | 有 |
| channel_merchant_binding | payment_channel_merchant_binding | 有 |
| channel_binding_revision | payment_channel_binding_revision | 有 |
| channel_binding_change_receipt | payment_channel_binding_change_receipt | 有 |
| payment_attempt | 保留 | 有 |
| routing_profile | payment_routing_profile | 有 |
| payment_channel_receipt | 保留 | 有 |
| payment_result_anomaly | 保留 | 有 |
| channel_transaction_claim | payment_channel_transaction_claim | 有 |
| refund_order | payment_refund_order | 有 |
| refund_channel_receipt | payment_refund_channel_receipt | 有 |
| refund_result_anomaly | payment_refund_result_anomaly | 有 |
| refund_transaction_claim | payment_refund_transaction_claim | 有 |
| refund_recovery_cursor | payment_refund_recovery_cursor | 有 |
| payment_action | 保留 | 有 |
| payment_recovery_cursor | 保留 | 有 |
| payment_recovery_retry_receipt | 保留 | 有 |
| refund_acceptance_evidence | payment_refund_acceptance_evidence | 有 |
| payment_reconciliation_capture | 保留 | 有 |
| payment_reconciliation_line | 保留 | 有 |
| payment_close_evidence | 保留 | 有 |

### productcenter

| 当前表 | 建议表 | deleted 列 |
|---|---|---|
| contract_catalog_version | product_contract_catalog_version | 有 |
| merchant_contract | product_merchant_contract | 有 |
| merchant_contract_revision | product_merchant_contract_revision | 有 |
| order_admission | product_order_admission | 有 |
| contract_limit_publication | product_contract_limit_publication | 有 |

### merchantcenter

| 当前表 | 建议表 | deleted 列 |
|---|---|---|
| loadup_global_unique | 保留 | 有 |
| merchant_profile | 保留 | 有 |
| merchant_relationship | 保留 | 有 |
| merchant_action_grant | 保留 | 有 |

### limitcenter

| 当前表 | 建议表 | deleted 列 |
|---|---|---|
| limit_policy_head | 保留 | 有 |
| limit_policy_revision | 保留 | 有 |
| limit_rule_runtime | 保留 | 有 |
| limit_bucket | 保留 | 有 |
| limit_operation_gate | 保留 | 有 |
| limit_reservation | 保留 | 有 |
| limit_reservation_item | 保留 | 有 |
| limit_execution_grant | 保留 | 有 |
| limit_settlement_receipt | 保留 | 有 |
| limit_refund_receipt | 保留 | 有 |

### realtime

| 当前表 | 建议表 | deleted 列 |
|---|---|---|
| trade_order_projection | realtime_trade_order_projection | 有 |
| trade_payment_projection | realtime_trade_payment_projection | 有 |
| trade_refund_projection | realtime_trade_refund_projection | 有 |
| trade_refund_request_projection | realtime_trade_refund_request_projection | 有 |
| trade_refund_summary | realtime_trade_refund_summary | 有 |
| trade_projection_receipt | realtime_trade_projection_receipt | 有 |

## 实施与验收

1. 先按域修改初始脚本，同步索引、约束名、DO 映射、手写 SQL、测试夹具、沙箱和运维查询，所有表不定义外键。检查生成标识符截断及重名。守护规则只检查实际访问的表，避免误报 payment_id 等合法字段。
2. 单独处理 deleted，检查既有数据是否存在真值，避免放宽过滤后重新暴露停用记录。开发空库同步快照、校验锁和整库 SQL，运行 scripts/export_deploy_sql.py --check。已有数据环境需另行制定升级方案。
3. 在 PostgreSQL 空 schema 验证各应用初始化，再验证同商户重复下单、不同商户同号、并发付款占用、超时恢复、拆分退款、重复回调和乱序投影。本次仅作静态评审。
