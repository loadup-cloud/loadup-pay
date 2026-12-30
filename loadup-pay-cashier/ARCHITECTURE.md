# Cashier 架构

[Pay 架构](../ARCHITECTURE.md) · [收银台接入](README.md)

Cashier 仅持有请求级数据。无数据库、Redis、Flyway、商户凭据表或支付配置副本。前端源码独立为 `loadup-pay-cashier-ui`，由 React、Vite 和 TypeScript 构建后打包进 bootstrap JAR，访问 /api/collect 和 /api/cashier。后端分别申请 MerchantCenter 品牌读取和静态码预览、Acquire 会话操作两种目标服务令牌，静态创单单独使用受委托应用。

网关移除外部 X-Checkout 系列头。Cashier 只从原始会话、来源、客户端地址、UA 与微信授权结果构造内部头；微信票据加密携带授权商户，Acquire 按订单收款商户核对。Acquire 在内部接口同时检查服务身份和付款会话，重新校验冻结的渠道、金额和时限。禁止在日志记录 Authorization、X-Checkout-Authorization、X-Checkout-Payer、微信授权码和支付动作。

静态码只传 codeId。MerchantCenter 按固定产品解析商户与门店，微信 OAuth state 绑定该码，支付票据绑定实际商户。重试创单仍能解析停用门店的身份，首次准入检查当前状态。首次准入按 merchantId、productId 锁头，订单内持久化合约编号、版本、代次、摘要与 v2 条款。重放优先返回原准入。旧单继续使用冻结条款，撤销会话和订单过期仍有效。恢复和进度查询不依赖本次 UA 是否能发起新付款。

## 银联云闪付

桌面主扫使用 qrcode.react 在浏览器内绘制动态码，不把付款内容传给外部制码服务。手机网页通过固定的银联网关表单提交。前端同时核验动作类型、方式、截止时间与网关白名单。页面 CSP 仅允许两个银联网关表单目标。签名字段和二维码只存在当前视图，恢复通过原操作身份查询。

## 工件边界与实现

### loadup-pay-cashier-bootstrap 实现

[收银台架构](ARCHITECTURE.md) · [接入](README.md#loadup-pay-cashier-bootstrap)

CashierApplication 装配无状态安全链和同源网页，local 端口 8091。构建产物打包到 classpath `static/`，由 Spring Boot 提供。CashierPageConfiguration 保留两个无后缀入口。CashierConfigController 仅返回公开部署编号，CollectionController 只处理收款业务。安全链限定资源的 GET 访问，Framework 响应头规则统一设置 CSP、Referrer-Policy 和缓存策略。依赖方向为 bootstrap → service → client。订单、会话和付款状态由 Acquire 维护，商户展示与生效合约归 MerchantCenter，产品目录归 ProductCenter。

### loadup-pay-cashier-client 实现

[收银台架构](ARCHITECTURE.md) · [接入](README.md#loadup-pay-cashier-client)

定义公开品牌与静态创单接口，不暴露商户联系方式。依赖方向为 bootstrap → service → client。订单、会话和付款状态由 Acquire 维护，商户展示与生效合约归 MerchantCenter，产品目录归 ProductCenter。

### loadup-pay-cashier-service 实现

[收银台架构](ARCHITECTURE.md) · [接入](README.md#loadup-pay-cashier-service)

- domain 的 WalletEnvironment 计算当前 UA 支持的支付方式。多个钱包标记同时出现时拒绝提供新付款方式。
- app 的 HostedCashier 校验本次付款选择，调用 SessionGateway。恢复与进度查询沿用原会话和原操作，不重新申请付款身份。
- infrastructure 的 AcquireSessions 经 RemoteContractConverter 转换命令与响应。ServletRequestContext 从受信请求构造会话头。CollectionCheckout 查询公开品牌和生效条款，使用专用凭据代创单。微信授权在创单前兑换，后续通过限时票据关联商户和付款人。

静态码仅允许同源 HTTPS /checkout 返回地址。服务不维护交易数据库，合约和准入记录归 MerchantCenter，付款会话归 Acquire。
