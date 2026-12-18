# Pay 表结构与命名规范

2026-12-18 · 范围为 Pay 自有 PostgreSQL 初始迁移和其中的公共表，排除依赖迁移、权限数据和重复的部署快照。参见[交易术语](../GLOSSARY.md)、[部署 SQL](../deploy/sql/README.md)和[共享契约](../../LOADUP-CONTRACTS.md)。

## 领域归属

按写入事实的服务确定首段，后接对象和用途。保留已有的 limit_ 和 merchant_。例如一笔订单分两次付款，退款跨两笔付款时，Acquire 负责分配和可退余额，Payment 保存各笔执行证据，Realtime 保存查询副本。按名称中出现的 payment 或 refund 推断归属会分错表。

按应用独立初始化时，域前缀主要帮助检索和审查。访问隔离依靠 schema、数据库角色和服务接口。现有 Task、Sequence 前缀继续由组件管理。暂不新增全局占位符或拆分历史表。若确需同 schema 部署，先验证迁移版本、历史表、共享组件初始化归属、索引名及运行时 SQL 映射。仅替换 Flyway DDL 会使固定表名的 JDBC 查询失败。

## 字段决策

- 保留现有字符串 id、长度和排序规则。商户订单号按 (payee_merchant_id, merchant_order_no) 唯一。保留渠道请求号、渠道流水号及各自唯一范围。新增对外编号应有独立的签发和查询需求，编号格式不能替代商户鉴权。关联列按被引用对象命名，跨域含义不清的 order_id 优先在数据字典注明指向收单订单。
- 一笔付款只有一份退款容量，一笔订单只有一份退款汇总。保留 payment_id 和 order_id 作为相应主键，避免额外代理键削弱一对一约束。
- 不使用 deleted 或 is_deleted。配置按启停和版本管理，历史绑定修订仍须可查。公共表单独核实消费者。移除列不会阻止 DELETE，核心事实表应限制运行角色删除权限，归档另定保留策略。
- 保留 amount_minor、三位币种、既有 state 和版本语义。禁止用统一默认币种掩盖缺失输入。收单金额满足已付与占用各自非负、合计不超过应付。超时保留占用，退款不回减累计已付。保留显式条件更新和影响行数检查，区分行版本、事件版本和恢复代次。扩展数据按查询需求选择 JSONB，需原文验签的证据保留原始内容。
- 本轮保留 TIMESTAMP(6) 与 BaseDO 的 LocalDateTime。普通 Spring Data JDBC 聚合 CRUD 由 Framework 自动审计维护 created_at/updated_at；交易手写 SQL 和原子条件更新继续显式维护 updated_at 并保留 created_at，业务时间字段仍显式赋值。跨时区事件可另行采用 TIMESTAMPTZ，先定义时刻语义和旧值时区，核对 JDBC 映射、会话时区、微秒精度及跨区往返。

## 历史改名对照

以下为 2026-12-17 整理前后的对照。保留表示沿用旧表名。当前所有表均已移除软删除列。

### acquire

| 原表 | 现表 | 原有 deleted 列 |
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

| 原表 | 现表 | 原有 deleted 列 |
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

| 原表 | 现表 | 原有 deleted 列 |
|---|---|---|
| contract_catalog_version | product_contract_catalog_version | 有 |
| merchant_contract | product_merchant_contract | 有 |
| merchant_contract_revision | product_merchant_contract_revision | 有 |
| order_admission | product_order_admission | 有 |
| contract_limit_publication | product_contract_limit_publication | 有 |

### merchantcenter

| 原表 | 现表 | 原有 deleted 列 |
|---|---|---|
| loadup_global_unique | 保留 | 有 |
| merchant_profile | 保留 | 有 |
| merchant_relationship | 保留 | 有 |
| merchant_action_grant | 保留 | 有 |

### limitcenter

| 原表 | 现表 | 原有 deleted 列 |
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

| 原表 | 现表 | 原有 deleted 列 |
|---|---|---|
| trade_order_projection | realtime_trade_order_projection | 有 |
| trade_payment_projection | realtime_trade_payment_projection | 有 |
| trade_refund_projection | realtime_trade_refund_projection | 有 |
| trade_refund_request_projection | realtime_trade_refund_request_projection | 有 |
| trade_refund_summary | realtime_trade_refund_summary | 有 |
| trade_projection_receipt | realtime_trade_projection_receipt | 有 |

## 关联与审计

同域强一致写入在一个事务内校验父记录、归属及金额。跨域只消费契约和已验证的执行证据。Pay 不建外键。退款容量和汇总是仅有的两张非 id 主键表，仍须同时维护两个审计时间。申请和分配的创建时间参与快照，任何结果更新都保留原值。租约领取写修改时间并核对本批行数。详见 [Acquire](../loadup-pay-acquire/ARCHITECTURE.md#退款业务与余额) 和[关联巡检](../deploy/sql/README.md#关联与金额巡检)。

| 本地关联 | 校验责任 |
|---|---|
| 订单费用、退款申请 → 收单订单 | Acquire 校验订单与商户，锁定原订单 |
| 分配 → 申请、付款容量 | Acquire 验证分配总额、申请 ID、付款和订单归属，按版本更新 |
| 付款尝试、退款执行 → 付款单 | Payment 持有执行证据，退款关联原付款及原尝试 |
| 预留项 → 额度预留、额度桶 | LimitCenter 在本地交易中维护预留和桶余额 |

## 字段字典与状态契约

| 语义 | PostgreSQL 定义 | 约定 |
|---|---|---|
| 主键及订单、付款、退款申请引用 | VARCHAR(64) | C 排序，保持原有业务标识 |
| currency | VARCHAR(3) | 人民币业务仍显式校验 CNY |
| state、status、kind、source、result、channel | VARCHAR(32) | C 排序，state 表示状态机，status 用于管理状态或外部结果。沿用原有对外取值 |
| channel_request_no | VARCHAR(64) | 存储上限，渠道自身的长度和格式规则继续生效 |
| 摘要与哈希 | VARCHAR(64) | snapshot_hash 含格式前缀，用 VARCHAR(128)。不对所有摘要强加同一编码 |
| created_at、updated_at | TIMESTAMP(6) | 无时区，应用与数据库会话使用同一时区。创建列仅在插入时写入 |
| row_version、source_version、generation | BIGINT | 行版本和来源版本非负，恢复代次从零起，商户合约代次从一开始 |
| execution_version | BIGINT | 未关联执行的 INIT 分配使用 -1，执行建立后非负，终态必须为正 |
| revision、policy_version、目录 version | INT | 正数。latest_version 允许尚未发布时为零。密钥版本、凭据版本是字符串标识 |

表主键命名为 `pk_<表名>`。唯一索引、普通索引和检查约束使用 `uk_<表名>_<用途>`、`ix_<表名>_<用途>`、`ck_<表名>_<用途>`。Payment 在组件表 loadup_task 上追加的恢复索引沿用 ix_payment_failed_recovery_task。冲突处理使用数据库返回的完整键名，禁止将显式主键写成 PRIMARY。任何改名均同步修改 Java 冲突分支和部署快照。

订单、付款、退款申请及分配的投影状态与生产者契约一致。状态 CHECK 限制可存值，迁移顺序仍由业务状态机、原版本和条件更新控制。增加状态时同步提供方、消费者和初始化脚本。修改数据库类型不放宽渠道协议。

## CI 静态检查

在 Pay 根目录运行 `python3 scripts/check_schema_conventions.py`。检查失败会列出规则号和对象或文件，退出码为 1。CI 的 lint 阶段执行相同命令。

| 规则 | 检查范围 |
|---|---|
| DB001–004 | 固定域前缀，MerchantCenter 公共表 loadup_global_unique 例外。禁止软删除列、外键，核对主键及上述两个例外 |
| DB005–006 | 创建、修改时间均为非空无时区 TIMESTAMP(6) |
| DB007–009 | 金额字段以 _minor 结尾且为 BIGINT，检查常见漏写后缀的名称。row_version 为非空非负 BIGINT，保留两种按状态限制版本的写法 |
| DB010–012 | 按完整表名校验 pk_、uk_、ix_ 和 ck_。检查 63 字节上限、应用内重名和相同表上的重复索引定义 |
| DB013 | 检查字段字典中的文本宽度及 C 排序 |
| DB014–015 | 检查生产 Java 中可识别的 Pay 表 UPDATE 是否赋值 updated_at，核对 JdbcInsert 直接引用的主键和唯一键，能识别 INSERT 目标时还要匹配表归属 |
| DB016 | 按应用核对 Pay 迁移段、源文本及 SHA-256。工作区另执行 `python3 scripts/export_deploy_sql.py --check` 核对所有依赖和整份快照 |
| DB017 | 检查 state、status 限制，并比对已登记的生产者枚举、退款申请状态集合和投影 |
| DB018 | 核对版本、代次和修订字段的类型与边界，包括退款执行初始值 |
| DB019 | 手写 INSERT 包含两列审计时间，UPDATE 不得覆盖 created_at |
| DB020 | 自有表逐表登记且只属于一个生命周期类别 |
| DB021 | 生产迁移隔离，按应用快照核对授权清单和删除白名单，运行账号不能清除支付输入密文 |
| DB022 | 核对 Payment 恢复、对账和输入过期索引的表名、键序及部分索引条件 |
| DB023 | 只读巡检与维护分离，核对预览条件、终态证明、批量上限、跳锁和显式清除开关 |

检查器按本仓库初始脚本的 CREATE TABLE、CREATE INDEX 和 JDBC 字面量格式解析。动态拼装的表名、复杂表达式、等价索引以及跨行资金一致性需要人工评审或数据库验收。新增语法时同步扩展检查器。PostgreSQL 空库初始化、退款终态与回滚、并发领取及租约恢复仍需集成验收。
