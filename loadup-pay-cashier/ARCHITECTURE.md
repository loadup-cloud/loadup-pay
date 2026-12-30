# Cashier 架构

[Pay 架构](../ARCHITECTURE.md) · [收银台接入](README.md)

Cashier 仅持有请求级数据。无数据库、Redis、Flyway、商户凭据表或支付配置副本。前端源码独立为 `loadup-pay-cashier-ui`，由 React、Vite 和 TypeScript 构建后打包进 bootstrap JAR，访问 /api/collect 和 /api/cashier。后端分别申请 MerchantCenter 品牌读取和静态码预览、Acquire 会话操作两种目标服务令牌，静态创单单独使用受委托应用。

网关移除外部 X-Checkout 系列头。Cashier 只从原始会话、来源、客户端地址、UA 与微信授权结果构造内部头；微信票据加密携带授权商户，Acquire 按订单收款商户核对。Acquire 在内部接口同时检查服务身份和付款会话，重新校验冻结的渠道、金额和时限。禁止在日志记录 Authorization、X-Checkout-Authorization、X-Checkout-Payer、微信授权码和支付动作。

静态码只传 codeId。MerchantCenter 按固定产品解析商户与门店，微信 OAuth state 绑定该码，支付票据绑定实际商户。重试创单仍能解析停用门店的身份，首次准入检查当前状态。首次准入按 merchantId、productId 锁头，订单内持久化合约编号、版本、代次、摘要与 v2 条款。重放优先返回原准入。旧单继续使用冻结条款，撤销会话和订单过期仍有效。恢复和进度查询不依赖本次 UA 是否能发起新付款。

## 从扫码到付款恢复

```mermaid
sequenceDiagram
    participant C as Cashier
    participant M as MerchantCenter
    participant A as Acquire
    participant P as Payment
    C->>M: codeId 解析收款分配，预览可用方式
    C->>A: 受委托身份提交创单命令
    A->>M: 按原订单身份请求准入
    M-->>A: 返回准入结果及合约版本
    A->>A: 冻结订单条款并建立收银台会话
    A-->>C: 返回会话入口
    C->>A: 校验会话并提交付款动作
    A->>P: 按原付款身份发起执行
    alt 执行结果明确
        P-->>A: 付款结果与凭据
    else 超时或结果未知
        C->>A: 查询进度或恢复原动作
        A->>P: 查证原执行
    end
```

直接打开 `/checkout` 的订单从已有会话进入，跳过静态码预览和创单。预览到首次准入之间若商户停用门店或切换合约，以首次准入校验为准。浏览器环境只能缩小可展示的付款方式，提交时仍由 Acquire 校验订单条款。

| 故障或变更 | 恢复依据 | 验收要点 |
| --- | --- | --- |
| 扫码后切换 Cashier Pod | codeId、受委托身份、原创单请求键 | 不依赖 Pod 内存或会话粘滞 |
| 订单创建后切换合约 | Acquire 订单快照 | 新单使用生效版本，旧单的金额、渠道与期限保持原约束 |
| 支付动作响应丢失 | 原会话、动作键和 Payment 执行记录 | 先查进度，未知时保留占用，不以新动作重复扣款 |
| 页面更新后会话撤销或过期 | Acquire 的会话与订单状态 | 拒绝新付款，保留服务端查证和回调处理 |

[收单事务与恢复](../loadup-pay-acquire/ARCHITECTURE.md) · [渠道执行证据](../loadup-pay-payment/ARCHITECTURE.md) · [网关路由](../deploy/gateway/ARCHITECTURE.md)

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
