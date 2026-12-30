# LoadUp Pay

在 LoadUp 工作区内先读[共享约定](../AGENTS.md)。应用归属见[总体架构](ARCHITECTURE.md)，跨服务类型见[契约架构](loadup-pay-contracts/ARCHITECTURE.md)。

## 交易验收

- Acquire 受理交易、管理占用与退款分配，Payment 持有渠道执行证据，LimitCenter 管额度，Realtime 只投影。验证 `0 <= paid + reserved <= amount`。超时或 UNKNOWN 保留占用，PAID/CLOSED 不重开，退款不冲减原订单累计付款或改写成功事实。
- 首次联网前提交本地资格和 attempt，结果独立落库。恢复沿用原付款或退款身份。核对并发回调、重复投递、乱序版本和过期执行者，确保资金、额度不重复变更，旧快照不覆盖新事实。退款额度、通知、费用、投影分别保留目标 ACK。
- guarded 仅映射错误，readSnapshot 读快照，writeLocal 管本地写事务。业务变更、任务和接收回执按所属边界同事务提交。
- 普通 Spring Data JDBC 聚合 CRUD 复用 Framework 自动审计维护创建和更新时间；交易手写 SQL、原子条件更新和业务时间字段显式维护审计与业务时间，不因自动审计放弃条件更新或影响行数检查。

## 服务与发布

- 小服务采用 client/service/bootstrap，service 是普通 JAR，内部保留 domain/app/infrastructure。Acquire、Payment 保留独立分层和 adapter。公开枚举归提供方 client，不引用其他服务 client。消费方仅在 infrastructure 通过 RemoteContractConverter 转成本地模型。共享支付、商业和事件类型按契约归属，渠道 SPI 留在 Payment。
- Pay BOM 导入 Framework 和 Modules BOM。仅用 PostgreSQL，迁移显式写 postgresql，不用 {vendor}、MySQL 驱动或 flyway-mysql。数据库集成验收用 PostgreSQL 容器。变更初始迁移或 JDBC 写入时执行 `python3 scripts/check_schema_conventions.py` 静态检查，更新部署快照后执行 `python3 scripts/export_deploy_sql.py --check`。显式命名 pk_、uk_、ix_、ck_ 并带完整表名。JdbcInsert 指定实际冲突键，变更状态或版本时同步生产者枚举、投影 CHECK 与检查规则。新增表同步 deploy/sql/lifecycle.json，变更权限、索引、过期处理同步脚本与[操作手册](deploy/sql/README.md)。字段字典、主键例外和关联巡检见[表结构规范](deploy/sql/ARCHITECTURE.md)。
- 内部调用走 HTTP，不恢复 Wire、Protobuf 或 Dubbo。按[调用预算](ARCHITECTURE.md#http-静态预算)核对命名客户端、上下游超时和失败处理。平台线程为默认，切换虚拟线程须有正确性和压测证据。
- [Envoy Gateway](deploy/gateway/ARCHITECTURE.md) 只开放白名单路由，内部 API 和 Actuator 不公开。核对 Pod 选择器、网络策略及自动重试关闭。[发布](deploy/ARCHITECTURE.md)按目标镜像及不可变 ConfigMap/Secret 快照核验，分离签名 KeyStore 与动态短期令牌。区分渲染、部署和真实交易证据。
- 服务手册列启动工件、API 和调用身份，架构说明事实归属、事务及恢复路径。支付渠道变更同步站点。
