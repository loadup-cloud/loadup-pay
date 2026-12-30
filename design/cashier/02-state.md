# 02 无库设计、持久化与恢复

[设计索引](README.md) · [选约规则](01-contract.md) · [Acquire 当前架构](../../loadup-pay-acquire/ARCHITECTURE.md)

## 1. 可以省掉哪些存储

Cashier 不申请 PostgreSQL 库、schema、账号或连接池，不装 JDBC、Flyway、Sequence、TaskWorker，不建 Redis 或粘性会话依赖。Pod 可随请求切换。业务状态继续由现有服务持有。**省去 Cashier 存储不能省去合约历史与订单快照。**

| 原建议 | 处理 | 读取或重建方式 |
|---|---|---|
| cashier_merchant_profile | 取消 | MerchantCenter 提供名称、简称、Logo，主题取合约 |
| cashier_payment_option | 取消 | 订单条款返回渠道能力、可见性和顺序，Cashier 执行环境过滤 |
| cashier_static_qr | 取消 | MerchantCenter 收款分配持有随机 codeId，停用在门店、分配或合约侧执行 |
| cashier_oauth_binding | 取消 | 钱包账号与支付绑定保持一致，合约只带经审核的公开引用，密钥由平台密钥设施提供 |
| CashierInteractionSession | 取消 | 原会话由 Acquire 持有；页面只保留最少的重试信息与一次性授权上下文 |

首期不缓存合约或商户资格。后续如需缓存仅限公开展示资源，按版本失效。缓存缺失不改变授权，不能把暂停与撤销推迟到缓存过期。

## 2. 必须保留的两级快照

| 数据 | 写入时刻 | 解决的问题 |
|---|---|---|
| MerchantCenter 合约版本 | 每次签约或变更 | 双方签订了哪些产品、规则和条件 |
| MerchantCenter 订单准入 | 首次准入决定 | 对该笔订单、该金额和当时可信事实，实际编译出什么条款 |
| Acquire 订单合约快照 | 订单创建本地事务 | 此后无需依赖最新合约即可付款、恢复、查证及退款 |

合约文本和订单执行条款的粒度不同。只存 contractId 会跟随切版；只存 revision 仍要重新计算条件和历史事实。订单保存版本引用及编译结果，避免每次支付跨服务读取。原始合约完整内容只在 ProductCenter 保存。

## 3. 现有数据库差异与目标

以下为逻辑改造清单，不是已执行的 SQL。开发期直接更新初始脚本和消费者。保留标准 id、审计时间、显式命名约束，使用本地事务校验关联。

| 所属及表 | 现状 | 目标与约束 |
|---|---|---|
| ProductCenter · product_contract_catalog_version | (kind, code, version) 唯一，id 为版本记录 | 在 PRODUCT 版本行保存稳定 product_id，首版生成、后续沿用。同产品同版本唯一，签约时对照 productVersionId 核对归属。非产品目录行不参与该约束 |
| product_merchant_contract | (merchant_id, scope_key) 唯一，status、generation、plan_version_id | 双键替换为 (merchant_id, product_id) 唯一。增加 active_revision，首次生效前可空。plan_version_id 随签约版本存储，不能用当前头字段覆盖历史 |
| product_merchant_contract_revision | 已有独立 id、contract_id、revision、snapshot、snapshot_hash，(contract_id, revision) 唯一 | 复用原表，新增版本仅 INSERT，记录各版本方案、来源、有效期、签署人和唯一变更请求标识、请求摘要。历史查询必须指定合约和版本。相同请求不同内容拒绝 |
| ProductCenter 切版审计 | generation 不能还原每次切换 | 复用可同事务记录的审计设施。若无法满足，新增 product_contract_activation，按 (contract_id, generation) 唯一，记录前后版本、操作者、动作、请求键、时间和发布依据。无需在 Cashier 复制 |
| product_contract_limit_publication | 现有每商户初始策略唯一，部分校验写死 contract_revision=1、policy_version=1 | 将合约版本就绪与额度策略首次初始化区分，详见下节。不能简单删除唯一约束 |
| product_order_admission | 已有 order_id、product_scope_key、合约引用、编译条款及摘要 | 改为稳定 product_id，准入摘要绑定产品和入口类型；订单 ID 唯一。保留拒绝决定及原请求身份 |
| Acquire · acquire_order_create_intent | (payee_merchant_id, merchant_order_no) 唯一，原始意图有请求摘要 | 在原意图载荷和摘要中固定 productId、入口语义。静态码复用 CHECKOUT 和首次会话，避免新增交易模式 |
| acquire_order_contract_snapshot | order_id 唯一，已有合约 ID、版本、代次、两类摘要、configuration 与 payload_hash | 复用该行，增加可检索 product_id 并与载荷交叉校验。现有 CHECK 限定 schema_version=1，必须与新版条款同时改。不要再建 cashier_order |
| acquire_checkout_session、付款分配及结果回执 | 已有令牌摘要、会话绑定、原操作身份与交易证据 | 继续由 Acquire 写入，原子撤销和原付款恢复保持不变 |
| MerchantCenter 主档 | 当前 MerchantDTO 有名称和简称，Logo 来自静态码临时配置 | 主档增加受控 Logo 资源引用，联动管理接口和公开投影。没有 Logo 时显示首字 |

首次创建由双键唯一索引解决并发，失败事务回滚后再读取原请求结果。后续同一事务中锁合约头、检查 expectedGeneration、分配下一版本、插入签约快照及变更回执。启用可以晚于签约，另行锁头、核对发布回执并条件更新 active_revision 和 generation，要求影响一行。新单准入与切版遵循相同锁序。暂停与恢复改变 generation，不重写已签内容。回退应追加一个复制已审核旧条款的新版本，保留完整时间线。

## 4. 额度发布是多版本的前置条件

不能假定合约 v2 对应额度策略 v2。当前 PolicyPublicationCodecImpl、初始发布流程和 DDL 都有单版本假设。LimitCenter 已有 limit_policy_head 和按 (policy_id, policy_version) 唯一的 limit_policy_revision。实施时分两步处理。

1. 同商户的其他产品、仅调整收银台展示的版本，若额度主体、作用域、规则及摘要全部相同且允许共享，复用原 ACTIVE 策略。为每个 (contract_id, contract_revision) 单独记录已核验的策略引用。不能再次初始化额度或清空已用额度。
2. 额度变化时按额度域规则申请新策略或新版本，校验版本顺序、原占用和窗口连续性。首次初始化的唯一保护仅约束真正的初始化。发布记录区分初始化、复用及变更；回执核对商户、合约、版本、策略及摘要。未实现变更协议前禁止启用这类新版本。
3. 不同产品独立计量时使用经批准的独立额度作用域。共享计量时不可通过换产品或切合约重置额度。旧订单继续引用旧条款；遇到实时额度拒绝按原订单返回，不替换版本重试。迟到 ACK 不能切换合约头。

## 5. 恢复与故障注入

| 故障点 | 恢复依据 | 必须观察到的结果 |
|---|---|---|
| 静态码提交后浏览器超时 | 原 codeId、入口、nonce、金额 | 相同业务订单号、同一初始会话；换金额冲突 |
| A0 已写意图，尚未准入即切版 | 原产品和请求，首次准入时的有效版本 | 新准入只落一个版本 |
| 已准入 v3，响应丢失后启用 v4 | ProductCenter 原 orderId 的准入决定 | 原 v3 落单；超出 materializeBefore 按原恢复规则处理，不改用 v4 |
| 订单已付一部分、重开页面或撤销会话 | Acquire 订单及会话 | 按冻结条款续付；撤销后拒绝新付款，在途继续查证 |
| Payment 已提交，Cashier 重启 | 原 actionKey、订单、会话和付款 ID | 先 recover/progress，UNKNOWN 保留占用，禁止新建同一付款 |
| 浏览器丢失令牌和重试上下文 | 原商户查单或受控重新签发 | 不靠 merchantId 找最近订单，不自动补单，不承诺跨设备恢复 |
| OAuth 返回时实例已替换 | 浏览器短期关联信息和钱包单次授权码 | 任意副本可处理；缺失、过期或不匹配重新授权，不重建已受理付款 |

浏览器只在当前标签保存待确认的 nonce、金额、操作键等最小数据，令牌不落 Web Storage。若创单重放能取回原会话，nonce 必须按敏感凭据对待，强随机、短期、禁止日志和 URL，服务端仍校验调用主体和原请求。保留原会话过期上限。
