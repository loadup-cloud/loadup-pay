# 05 实施任务、发布与验收

[设计索引](README.md) · [合约规则](01-contract.md) · [数据库差异](02-state.md) · [接口](03-api.md) · [交互](04-interaction.md)

工作分解同时作为验收清单。代码已接入，运行验证仍待执行。路径相对 loadup-pay，管理前端位于同级 loadup-admin，收银台前端位于 loadup-pay-cashier/loadup-pay-cashier-ui。先完成产品身份及合约冻结，再迁公网入口。

## 本次静态核验

- Java 源码与 MapStruct 类型分析未发现错误，存在未映射来源属性警告。该检查使用本地依赖，未执行 Maven 构建或测试。
- 收银台前端和 Admin 合约页面通过 TypeScript 与 ESLint 检查。Helm 模板中的静态码、收银台及两组公开 API 均指向 Cashier。部署清单包含 Cashier 入站和出站策略。
- 空库 SQL 已导出并通过一致性与数据库规范检查。Cashier 未新增独立数据库。已有环境仍须确认旧快照保留范围和升级方式。
- 以下验收场景仍需运行验证，尤其是数据库并发切版、重复创单、Pod 切换及真实钱包拉起。额度规则发生变化时拒绝复用，当前版本保持生效。

## 1. 工作分解

| 编号 | 前置 | 交付物与代码位置 | 完成证据 |
|---|---|---|---|
| C01 | 无 | ProductCenter 核对 CatalogDefinitions、CatalogAssembler、ProductVersion、ResolvedContractItem。区分稳定产品 ID、产品版本 ID、合约 ID 与版本 | 同产品发两个目录版本，双键定位不变；同名不同产品不串约 |
| C02 | C01 | productcenter-domain、infrastructure 改造 MerchantContract、MerchantContractRevision、MerchantContractGatewayImpl。头按商户和产品唯一，追加独立 revision，切换指针写审计 | PostgreSQL 并发签约、版本追加、相同请求重放、过期 generation 冲突 |
| C03 | C02 | MerchantContractService、CurrentContractGatewayImpl、ContractRuntimeResolver 去除固定 revision 1，提供版本详情与历史分页 | 可读指定旧版本，待启用版本不抢占当前指针，跨产品或摘要异常拒绝 |
| C04 | C01 | CommercialPolicyParser、ValidatedCommercialPolicy、CommercialPolicyConverter、AcquiringTermsCompiler 及 contracts-commercial 增加冻结收银台参数 | 非法路径、类型、提权、空能力拒绝；相同业务规则得到一致摘要 |
| C05 | C02、C04 | PolicyPublicationService、PolicyPublicationCodecImpl、LimitCenter 发布链支持复用、变更与回执匹配 | 两产品共享策略无重复额度，单改主题不初始化，迟到 ACK 不切版 |
| C06 | C03–C05 | OrderAdmissionService、CompiledTermsCodecImpl、授权主体与服务契约。双键锁头，按 orderId 优先重放 | 切版竞争与准入回放满足下表 V01–V08 |
| C07 | C06 | Acquire 的 CheckoutCreateCommand、AcquireOrderCreateCommand、DirectPay、OrderCreationService、OrderCreationCodecImpl、OrderCreationGatewayImpl 和 PaymentAcceptanceService 同步 productId 及条款版本 | 订单、原始意图、首次会话和版本引用一致；损坏快照拒绝 |
| C08 | C04、C07 | Acquire 拆出内部会话摘要、付款、恢复接口。CashierAccess 与 CheckoutSessionOperations 留在 Acquire。拆分 CashierChoices 的资格检查和展示排序 | 无服务身份、无付款人凭据、跨会话及伪造渠道均拒绝，旧付款可查证 |
| C09 | C01 | MerchantCenter 主档、MerchantDTO、创建及更新命令、映射、受限品牌查询、Admin 商户表单增加 Logo | 主档更名可见，图片失败降级，公开响应无个人资料 |
| C10 | C03、C04 | Admin 的产品定义、签约、合约详情、历史版本及切换入口；展示生效版本与预览。启用动作依赖 C05、C06 | 可对比 v1/v2 来源和差异，切版只影响新单，二维码仅带 merchantId |
| C11 | C08、C09 | 新建 loadup-pay-cashier，迁移 CollectionController、CollectionSecurity、CollectionCheckout 中的页面和编排。替换临时 registrations 配置和逐商户凭据，接入受限身份 | 无商户配置文件也能按签约结果创单；未授权商户拒绝 |
| C12 | C11 | 静态托管两个页面并迁移 RequestCashierCapabilities、RequestCashierInteractionProvider、WechatCashierIdentity 及 loadup-pay-cashier/loadup-pay-cashier-ui 的 collect、checkout 及其共享模块 | 真浏览器走通静态码和订单入口；钱包 UA、OAuth 失败、在途恢复符合矩阵 |
| C13 | C10–C12 | Pay 根 POM、BOM、Docker、scripts、deploy、Gateway、网络策略、监控、配置样例与站点文档 | 无库启动，两个副本交替处理同一请求，路由可回切，内部接口无公网入口 |
| C14 | C13 | 切流验收后删除原页面、重复入口、临时商户密钥、旧 H5 名单与多余网络权限 | 仅 Cashier 服务付款人页面，MerchantCenter 恢复内网，商户直付及回调不受影响 |

## 2. 模块和部署

- loadup-pay-cashier-client 定义付款人侧命令、查询、DTO、错误码和 Facade。不得依赖其他服务 client。
- loadup-pay-cashier-service 内设 domain、app、infrastructure。domain 只处理环境和交互选择，app 编排，infrastructure 通过命名 HTTP 客户端及 RemoteContractConverter 接入 Acquire、ProductCenter、MerchantCenter。无交易写库逻辑。
- loadup-pay-cashier-bootstrap 承载由 loadup-pay-cashier-ui 构建并打包的静态资源、Web Controller、安全过滤、健康探针与 metrics。页面资源首期随 JAR 发布。避免引入数据库 starter、任务轮询和 Flyway。若复用统一启动基线引入数据库自动配置，调整依赖边界并做无 JDBC 环境启动验证。
- scripts/common.py 的应用列表和 bootstrap_project 纳入 cashier。构建、渲染、验证按有无数据库能力区分，数据库运维、DDL 导出、连接预算及 Secret 必填校验不得为 Cashier 生成伪配置。同步 scripts/render_deploy.py 与 deploy/pay.yml。
- Gateway 精确放行页面资源、公开 POST 和授权回跳。保留 /api/acquire 商户入口及现有渠道回调。先删除旧 /api/cashier 前缀匹配的冲突，再切同源资源。网络上允许 Cashier 到所需内部服务和指定授权端，禁止 Cashier 直接访问业务库或发起 Payment 交易。
- DDL 变动覆盖 ProductCenter、Acquire 及实际变更的其他服务，按 PostgreSQL 初始脚本、全库 SQL、部署快照、校验锁及权限清单同步。新表补 lifecycle.json。按仓库要求执行 scripts/check_schema_conventions.py 和 scripts/export_deploy_sql.py --check。未经指定不清理现有环境。

## 3. 关键验收用例

采用 M1/P_STATIC/C10、M1/P_API/C11、M2/P_STATIC/C12 三组独立数据，C10 v3 允许支付宝 H5，v4 只允许微信 JSAPI。下表均为预期结果，不代表已实测。

| 编号 | 操作 | 预期证据 |
|---|---|---|
| V01 | M1 扫标准码，另用商户 API 指定 P_API | 分别命中 C10、C11；切换到 M2 只能命中 C12 |
| V02 | 未签 P_STATIC，伪造 scope、版本或产品字段 | 不回退到其他合约，不产生可支付订单 |
| V03 | 新签 v4 未启用，v3 仍有效；再切到 v4 | 前后两单快照分别是 v3 和 v4，v3 内容和摘要未改 |
| V04 | 准入和切版并发，反向控制锁获取顺序 | v3 准入先提交则固定 v3，v4 启用先提交则固定 v4。每单仅一份准入，版本与条款摘要一致 |
| V05 | v3 准入提交后断网，启用 v4，原 nonce 重试 | 同 orderId、同 v3、同初始会话。换金额冲突；超出落单窗口不改签 |
| V06 | v3 订单部分付款后切 v4，再续付、恢复、退款 | 保持 v3 商业条款；历史成功金额不回退，退款沿原分配；真实渠道停用时不得改用 v4 |
| V07 | 合约暂停、终止、到期、版本指针缺失或错属 | 新订单拒绝。历史订单按冻结条款及独立撤销策略处理，仍可查证 |
| V08 | 额度复用、发布失败、乱序回执、并发启用 | 无重复额度、未就绪版本不可启用，旧回执不覆盖当前代次 |
| V09 | 微信 UA 强制提交支付宝，支付宝 UA 强制提交微信；浏览器伪造 OpenID | 展示与提交双重拒绝，不创建新占用 |
| V10 | 缺少授权、错误 state、重用授权码、AppID 不匹配 | 拒绝拉起，无错误付款身份，已受理的付款仍可查询 |
| V11 | Cashier 无任何数据库和 Redis 变量，切换副本并终止原 Pod | 可启动和恢复，订单不重复，已有会话撤销仍生效 |
| V12 | 双击提交、渠道超时、重复回调、进度乱序 | 同一动作只占用一次，UNKNOWN 保留占用，始终满足 0 ≤ paid + reserved ≤ amount |
| V13 | 1.234 元、0 元、Logo 失效、无候选、页面返回和刷新 | 非法金额被拒绝，首字降级，无空白页，不自动重付 |
| V14 | 检查公网路由、鉴权、日志和浏览器存储 | 内部接口不可达，无原始令牌、密钥、授权码或支付链接泄漏 |
| V15 | A 在 v3 创单未付，v4 删除支付宝、改费率和退款条件后首次付款；同时创建 B | A 仍可按 v3 用支付宝，费用和退款按 v3；B 按 v4。核对两单快照摘要与付款、费用、退款记录 |
| V16 | 关闭当前合约查询或使其报错，再对已有有效订单首付、续付及退款 | 不调用当前合约查询或重新准入；原快照可用时按原条款处理。损坏快照时告警，不回退到最新版本 |

## 4. 发布与回退

1. 盘点现有 scope 到稳定产品 ID 的映射、存量未结订单、准入恢复窗口、会话和额度版本。映射缺失或同一双键对应多个合约头时停止切换并输出冲突清单。不得按名称自动合并。
2. 分开验收合约升级和页面迁移。先在指定空环境验证新版目录、签约、发布、创单、付款、退款和并发恢复。所有读取端能验证目标版本后才允许写入新版本。未授权旧数据兼容时不在有存量的环境直接升级。
3. 部署 Cashier 到内网验证，按同一交易域名成组切换 /collect、/checkout、脚本和 API。旧网关及镜像保留到验收完成，旧页面只允许访问同版本兼容后端。不得用会真实创单或付款的影子流量做对比。
4. 观察创单错误率、无可用方式比例、OAuth 失败、恢复成功率、调用延迟和订单快照一致性。发现串约、重复占用、会话越权或错属，立即停止新增付款入口，保持查证和回调。
5. 页面回切只回到能读当前快照、识别当前主体并恢复原会话的版本。旧服务仅支持 v1 时不能直接回滚至旧写入端。已签版本和订单事实不删除，业务回退通过新签修订完成。无可读版本时保留查证链并前向修复。
