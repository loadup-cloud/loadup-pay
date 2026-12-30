# Pay 数据库初始化与巡检

[表结构与字段字典](ARCHITECTURE.md) · [返回发布手册](../README.md)

本目录包含本地 PostgreSQL [建库脚本](init-local-databases.sql)，以及 9 个数据库应用在 [PostgreSQL](postgresql/) 上的独立空 schema 初始化脚本；Cashier 无数据库，不在其中。文件名与部署应用名一致。

开发和测试环境由 Flyway 根据应用的 `spring.flyway.locations` 初始化 schema。需要离线验证或手动建表时，可对单独的空 schema 执行对应脚本。脚本按 Flyway 版本顺序包含应用及其 Framework、Modules 依赖的迁移，执行时不写入 Flyway 历史。生成器只导出 PostgreSQL，并把组件迁移中的 `${taskTablePrefix}`、`${sequenceTablePrefix}` 按 `spring.flyway.placeholders` 的默认值 `loadup_` 展开。

Acquire 已有库升级前需补齐 `acquire_refund_request.compensates_request_id` 和唯一索引 `uk_acquire_refund_request_compensation`，评审 Flyway 校验和。先暂停新申请并排空旧版并行退款，逐笔核对未决执行，避免新旧派发逻辑混用。

Admin 初始化脚本包含 UPMS 的 `idx_dept_leader_user_id` 索引，用于删除用户时按负责人查找并解除部门关联。个人登录历史使用组合索引 `idx_login_user_time_id (user_id, login_time DESC, id DESC)`。已有库需评审 UPMS 初始迁移校验和，确认新索引和执行计划后再移除原单列索引 `idx_login_user_id`。

含 Task 的应用使用按任务类型设计的 task_ready 和 task_reclaim 索引，保留跨类型扫描用的 task_lease。已有库需单独评审索引变更和 Flyway 校验和处理，不能直接重跑空库脚本。

修改初始迁移后，从 Pay 仓库根目录重新生成和校验。生成器默认读取同级 Framework 和 Modules checkout，也可以用 `--framework`、`--modules` 指定对应路径。每个迁移段附有源路径和 SHA-256。

```bash
python3 scripts/export_deploy_sql.py
python3 scripts/export_deploy_sql.py --check
python3 scripts/check_schema_conventions.py
```

## 关联与金额巡检

使用只读账号连接对应的应用 schema，分别运行 [Acquire](checks/acquire.sql)、[Payment](checks/payment.sql) 和 [LimitCenter](checks/limitcenter.sql)。每个文件只有一条查询，正常返回零行。结果中的 `violation` 标识异常关系，`record_id` 用于追查原始记录。先核实服务写入历史与执行证据，再决定如何处置。查询会扫描历史数据，大库安排在低峰或只读副本执行。

这些文件位于迁移目录之外，不参与建库和 Flyway 版本管理。初始脚本只适用于空 schema，已有库需另行核对数据、升级路径与校验和。

## 沙箱基础数据

Flyway 初始化完成后，可恢复支付宝沙箱的商户、合约、额度策略、渠道路由和 Admin 登录。 [清库初始化](sandbox/README.md)

## 生产账号与初始化

开发和测试保留启动时 Flyway。生产模板设置 `SPRING_FLYWAY_ENABLED=false`，九个数据库应用各自使用专用登录名及固定 schema；Cashier 不配置数据库登录名、schema 或 Flyway。先由独立迁移账号按应用 Flyway locations 初始化，或仅在全新空库导入对应部署快照。两种方式不要叠加。使用已有库时由迁移负责人核对旧数据、备份、校验和和升级路径。运行账号不持有迁移凭据。先完成结构和授权验收，再发布引用新配置的 Pod。

由 DBA 预建专用、无成员关系的 LOGIN，禁止超级用户、建库、建角色、复制、绕过 RLS 及 schema 所有权。按应用替换下列示例标识符。生成器只输出 SQL，不连接数据库，不创建登录或密码。基于部署快照，Task 和 Sequence 使用默认 loadup_ 前缀。自定义前缀部署先核对实际对象。

```bash
python3 scripts/database_policy.py --app payment --schema loadup_payment --runtime pay_payment_runtime > verify.sql
python3 scripts/database_policy.py --app payment --schema loadup_payment --runtime pay_payment_runtime --grant > grants.sql
```

先审阅输出。对新账号由表所有者在目标库执行 `psql -X -v ON_ERROR_STOP=1 -f grants.sql`。脚本替换该角色在列出的表上的直接授权，再核验实际权限，异常使整个事务回滚。常规巡检只执行 `psql -X -v ON_ERROR_STOP=1 -f verify.sql`。不得将已有共享账号用作新账号。角色和数据库归属、PUBLIC 权限、角色成员关系、表及列权限、Flyway 历史写权限都需核对。脚本不修改 PUBLIC 或其他账号，额外 schema、函数和跨库权限另由 DBA 复核。

| 身份 | 责任 |
|---|---|
| 迁移账号 | 管理专属 schema、对象、Flyway 历史和授权。凭据仅在迁移阶段使用 |
| 运行账号 | 仅访问本应用清单内的表。Pay 自有表无 DELETE、TRUNCATE。证据和幂等表读写以新增为主，退款受理证据为加行锁仅额外允许更新 updated_at |
| 只读巡检 | 使用独立账号按需读取统计或脱敏列，不授予支付输入密文、密钥及令牌读取权 |
| 维护与归档 | 独立授权，按批次审计。密文清除只需读取筛选列和修改 payment_input 的 ciphertext、redacted_at、updated_at，不向运行账号授予这些清除权限 |

Task 已完成记录、OAuth 授权和 UPMS 管理数据的删除按 [组件白名单](../../scripts/database_policy.py) 授权。回滚应用前确认旧读路径能处理已清除的输入。旧版本不支持空密文时暂停清除并先部署兼容读路径。

## 执行计划与索引

在 Payment schema 设置与应用相同的 search_path 和时区。先用 [inventory.sql](operations/inventory.sql) 读取表大小、扫描量、统计刷新及重置时间，再对相同数据分布采集改造前后计划。将下列占位值替换为有代表性的渠道和账户范围。原始计划可能含查询参数，保留在受控目录。

```bash
umask 077
psql -XqAt -v ON_ERROR_STOP=1 -c "SET pay.plan_channel='WECHAT'; SET pay.plan_scope='REPLACE_WITH_SCOPE'" \
  -f deploy/sql/operations/payment-plans.sql > plans.json
python3 scripts/review_payment_plans.py plans.json
```

[计划脚本](operations/payment-plans.sql) 分别采集付款未知、退款未知、成功实收窗口、付款未决及退款未决查询。按游标时间和 ID 排序，渠道窗口先按渠道和账户等值匹配。已有退款受理窗口、Realtime 商户倒序分页及 LimitCenter 到期领取索引继续复用。观察额外排序、顺序扫描和估算成本，小表顺序扫描可以合理。普通 EXPLAIN 无实际耗时。上线评审需比较同负载的 P95、缓冲读取、写延迟、索引大小及统计窗口，不能只依据零扫描删除索引。

## 生命周期与归档

[生命周期清单](lifecycle.json) 对 Pay 自有表逐表分类，组件表遵循各自组件策略。默认没有按表龄自动删除的任务。没有保留期决定、争议冻结未解除或缺少恢复验证时保留源数据。

| 分类 | 保留、复核与处理 |
|---|---|
| fact | 交易、占用、退款、汇总及费用按完整业务链保存，未知和未完成记录不进入归档 |
| evidence | 保存渠道证据、修订引用和对账明细。保留原文、摘要、身份及可验证性 |
| deduplication | 覆盖所有请求重试、迟到事件和重放窗口。不能因业务终态释放唯一键 |
| coordination | gate、cursor、intent 需核对执行代次、租约、任务和所有目标 ACK。保留封禁事实 |
| configuration | 版本化、停用并保留被历史交易引用的修订 |
| projection | 从权威快照重建后先比对来源版本、金额、条数与摘要，保留重放回执 |
| sensitive | 仅按下述流程清除到期付款输入密文，保留身份、摘要、绑定及原版本 |

设置会话参数 pay.archive_before 为经审批的本地截止时刻，执行 [Payment 归档候选](operations/archive-candidates.sql)。每次最多 200 行，按上一页最后的 updated_at 和 id 同时设置 pay.after_time、pay.after_id 续读。候选仍须核对退款窗口、完整交付 ACK、任务、争议与冻结。记录批次、截止时间、版本、水位、条数、金额和摘要。复制到受控归档后复核来源版本未变，按订单抽样恢复并核对余额、证据和回执。此脚本不复制、不删除、不修改源表。

### 过期支付输入

仅在所有读端均支持 redacted_at 后启用。使用与应用一致的本地时区和新会话，设置 pay.redact_before 为经过审批且不晚于当前时间的截止时刻。先执行 [只读预览](operations/payment-input-preview.sql)。过期且付款有终态证据，或从未受理且具备 FENCED 与关单无扣款证明，才可入选。未决、缺证、未到期或已清除记录跳过。预览不会认领记录，并发下实际数量可能更少。

[单批清除](operations/payment-input-redaction.sql) 额外要求同一新会话显式设置 pay.redact_confirm 为 ERASE_EXPIRED_INPUT。每次单独审批并执行一批，限制 200 行，跳过已锁行，核对 candidates、redacted 和最早到期时间，结束后关闭会话。不可逆地将活动记录密文置空并记录清除时刻，不改变资金、状态、幂等键和绑定关系。数据库备份、WAL 和副本的留存需另行管理。该操作不会自动随迁移、部署或服务启动执行。

门店与收款分配随 merchantcenter 初始合约脚本建表，权限清单见 lifecycle.json。空库验收时检查 merchant_store 和 merchant_collection_assignment 的商户唯一约束、版本检查及运行角色权限。停用保留分配与历史码的身份映射。已有库部署前须安排结构迁移及换码。

## 交易归属字段

Acquire 订单和退款申请、Payment 付款和退款、Realtime 五张业务投影表增加 `store_id`、`store_code`、`store_name`、`merchant_code`、`merchant_name`、`routing_profile_ref` 及商户门店索引。存量库须先备份，按原订单快照的 `terms.storeId` 和商户 ID 校验归属，缺少历史名称时只能使用回填时档案。未指定门店的订单保持门店列为空。原始事件、签约快照和资金状态不参与回填。
