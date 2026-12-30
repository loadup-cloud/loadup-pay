# Merchant Center 架构

MerchantCenter 持有商户主档、经营状态、关系及逐项动作授权。内部接口分别提供管理、商户摘要和资格核验。[商户合约模块](loadup-pay-merchantcenter-contract/ARCHITECTURE.md) 在本地读取商户事实，签约时调用 ProductCenter。 [接入与配置](README.md)

## 身份与资格

Admin 在 UPMS 校验操作员权限，使用面向 MerchantCenter 的 SERVICE JWT 发起管理请求。MerchantCenter 的 `JwtCustomerActorProvider` 检查 `sub=service_id=admin` 与 `pay:admin:customer:manage`。商户资格从原委托 JWT 读取主体和商户身份，再结合本地关系、动作授权及有效时间判断。持久化边界由本地部署配置和数据库 schema 决定。

## 数据与事务

- `merchant_profile`、`merchant_relationship`、`merchant_action_grant` 及其迁移均归 merchantcenter。GlobalUnique、ID 与序列分配复用 Framework 组件；Sequence 表由 Framework 迁移创建。
- 关系与授权的表、索引和约束随应用迁移管理。 [授权迁移](loadup-pay-merchantcenter-service/src/main/resources/db/migration/pay/postgresql/merchantcenter/V20261021160000__create_customer_authorization.sql)
- 创建、授权、撤销、资格判断均使用主库 READ_COMMITTED 事务。以收款商户主档行锁串行化该商户的授权变更和资格判断；撤销另校验原资源版本。数据库唯一索引作为最终约束。
- 撤销保留原ID和版本历史。PostgreSQL 部分唯一索引限制每个业务键最多存在一个 INIT 或 ACTIVE
  记录。撤销后可用新ID和新幂等键重新授予；到期记录仍需显式撤销。旧关系绑定的授权不会自动改绑到新关系。
- 有效窗口是左闭右开；授权与关系同时满足才可代操作。入参按业务 Clock 的本地时区转换，拒绝超过微秒精度的有效时间，避免 timestamp(6) without time zone
  截断改变边界。
- requestKey 按租户、操作版本、主体类型和主体ID隔离。执行器保存参数 SHA-256 与首次响应快照；同键同参返回首次快照，同键异参报
  幂等冲突结果码（以 client.error 枚举为准）。租户同时进入哈希键，回放再次核对租户精确一致。获取商户行锁后再次检查，处理并发重试。
- GlobalUnique claim 与业务写入使用同一数据源、同一事务；失败一起回滚。重复请求返回首次结果，即使资源后来被撤销，下一次资格判断仍读取最新状态。幂等记录不设置TTL，不删除或复用幂等键。
- 关系与授权使用 参数化 Spring JDBC 读写；当前单租户部署使用配置的默认 schema，表内不保存租户列；不提供运行时跨租户路由，显式维护时间、状态和版本。MapStruct
  使用框架共享配置。

## 商户品牌

主档持有 logoUrl。受限品牌接口只返回名称与 HTTPS 图片地址。页面和钱包交互由 [Cashier](../loadup-pay-cashier/ARCHITECTURE.md) 处理。

## 门店与收款方案

merchant_store 归商户。merchant_collection_assignment 按商户、产品、作用域类型及作用域 ID 唯一，同时保存随机 codeId。商户默认和门店覆盖可以共用同一不可变 RoutingProfile。Admin 通过 Payment 查询归属和有序规则，只把渠道、接入模式、支付方式的集合与方案引用写入 MerchantCenter。浏览器无权提交该集合。合约中可省略 channel.routingProfileRef。

配置写入和首次准入都先锁商户产品合约，再校验门店归属及营业状态。门店未指定时继承商户默认，再继承签约默认。显式停用、无可用引用或能力交集为空则拒绝。首次准入冻结 storeId、最终 profileRef 和能力交集。Payment 按原方案有序规则锁定同商户的有效绑定。付款尝试冻结渠道身份。退款沿用原成功付款和渠道绑定版本，不读取现行门店设置。
