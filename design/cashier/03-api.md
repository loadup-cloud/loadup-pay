# 03 收银台接口、身份与交易时序

[设计索引](README.md) · [无库恢复](02-state.md) · [客户端规则](04-interaction.md)

公网普通 JSON 使用 MVC POST、SuccessResponse / FailureResponse。内部 API 使用 @InternalApi、ServiceResult 和按 audience 签发的 JWT。页面、OAuth 和渠道协议保留原生响应。客户端只能依赖稳定结果码。

## 1. 交易域名

| 入口 | 方法与输入 | 目标行为 |
|---|---|---|
| /collect | GET codeId | 入口协议固定标准静态码产品，页面只读 codeId，忽略第三方扫码跟踪参数，拒绝重复码参数 |
| /api/collect/profile | POST IdQuery | 校验可公开的产品入口，返回 name、logoUrl、themeCode、必要授权提示。未签、停用和不存在对外统一不可用 |
| /api/collect/checkout | POST codeId、amountMinor、nonce | 绑定固定产品，服务端生成商户订单号，返回同源 checkoutUrl。保持现有字符串响应 |
| /cashier-config.json | GET | 返回当前公开部署编号 deploymentCode，不缓存 |
| /assets/** | GET | 直接提供带内容哈希的构建资源 |
| /checkout | GET | 原链接片段携带部署、订单和短期会话凭据，进入页面立即清除地址栏中的敏感参数 |
| /api/cashier/order/summary | POST IdQuery + 原会话 | 展示原订单、可付金额、有效期、商户展示信息、冻结主题和有序方式 |
| /api/cashier/payments/start | POST orderId、actionKey、amountMinor、choice + 原会话 | Cashier 校验环境并准备身份，Acquire 再校验会话及冻结条款，返回标准支付动作 |
| /api/cashier/payments/progress | POST 付款 IdQuery + 原会话 | 查证本会话既有付款 |
| /api/cashier/payments/recover | POST orderId、actionKey、amountMinor、choice + 原会话 | 依原受理身份恢复；已有付款不要求新授权 |
| /api/acquire/checkout/create | POST 商户身份、payeeMerchantId、productId、merchantOrderNo、金额等 | 仍由 Acquire 处理商户主动创单，产品字段按新版契约同步替换 |

静态码创单仍只接受金额和请求标识等既有字段。productId、contractId、revision、productScopeKey、渠道账户、回跳 URL、付款人标识均不可由静态码前端指定。商户 API、DirectPay、沙箱工具和内部准入使用明确的 productId，原 productScopeKey 的替换是破坏性契约变更，不能宣传为通用 API 无变化。

## 2. 新增或调整的内部契约

以下路径相对于 /api/internal/v1。均不经公网网关。服务令牌按受众分别申请 pay:product:checkout:preview、pay:merchant:brand:read 和 pay:acquire:cashier 权限。

| 路径 | 调用者 | 关键入参与输出 |
|---|---|---|
| /merchantcenter/checkout/target | Cashier SERVICE | codeId、productId。返回商户和可选门店 ID，供首次创单和重放使用 |
| /merchantcenter/checkout/preview | Cashier SERVICE | codeId、productId。返回商户 ID、门店名称、themeCode 和 wechatJsapi，不返回整个合约 |
| /merchantcenter/brands/detail | Cashier SERVICE | IdQuery；仅已启用商户的展示名（简称优先）和受控 Logo，不返回联系方式、证件、经营地址 |
| /acquire/checkout/static/create | Cashier 专用创单身份 | merchantId、storeId、productId、nonce、amountMinor。Acquire 固定 CNY，校验入口产品，派生订单号、确定标题，返回首次会话 |
| /acquire/cashier/order/summary | Cashier SERVICE + 付款人会话 | 按原会话返回订单、冻结候选及 UI 条款投影，禁止向浏览器转发原始配置、路由或费率 |
| /acquire/cashier/payments/start | 同上 | 原始付款命令及受信交互输入；不接受客户端自报资格、渠道身份或 IP |
| /acquire/cashier/payments/progress、/acquire/cashier/payments/recover | 同上 | 仅原会话对应付款可查证或恢复 |

现有 Acquire → MerchantCenter 的准入契约增加 productId，通过经认证的专用主体及权限识别静态码入口。保留 orderId、收款商户、金额、币种、调用方摘要和原请求摘要。MerchantCenter 返回含 terms.productId、contractId、revision、generation、snapshotHash、compiledTermsHash、terms 的准入结果。Acquire 在落库前校验全部身份和金额，Payment 接收的 AdmittedOrderTermsDTO 同步携带 terms.productId。

## 3. 三类调用身份

1. **静态码代创单。** 首期建议由受控的专用 MERCHANT_APP 代表平台入口，逐收款商户授予 CREATE_ORDER，复用 MerchantCenter 资格校验。使用专用 scope 限制为静态码产品和创单入口，原商户普通创单、退款、查询、会话管理均不得接受该专用授权。Acquire 校验专用客户端身份、JWT audience 和权限，MerchantCenter 校验同一受委托主体、入口、产品和实际商户授权。令牌通过受控凭据链获取，不能按请求参数选择凭据。上线前须验证实际平台主体、关系、授权模型和跨服务 audience。若该主体不具备逐商户授权，拒绝接入；不把 SERVICE 伪装为商户。
2. **普通商户。** 原商户或商户应用的认证、授权和订单归属不变。现有 PrincipalType 和 merchant_action_grant CHECK 只支持 MERCHANT、MERCHANT_APP。若将来支持 SERVICE 代创单，需单独设计身份、动作、审计和约束变更。原沙箱按商户保存密钥的配置不迁入 Cashier。
3. **付款人。** 浏览器向 Cashier 提供原会话 Bearer。Cashier 调用 Acquire 时 Authorization 承载目标服务 JWT，原短期凭据用单独的内部敏感头传递，来源 Origin 按原请求核验并透传。网关清除外部伪造的内部头，重复认证头拒绝。Acquire 逐次检查令牌、部署、Origin、会话归属、撤销及期限。服务凭证单独不能读订单或发起付款。

商户订单号保留静态码命名空间。Acquire 对初次请求按受信入口、商户、原 nonce 确定稳定身份，不把金额或合约版本拼进订单号，否则篡改金额会得到新订单。产品、金额、币种和请求来源进入幂等冲突校验。商户改名后重放从原意图取标题。切换调用主体或订单号算法前必须处理所有待恢复请求，旧主体不能直接改绑给新主体。

## 4. 版本竞争与重放示例

```mermaid
sequenceDiagram
    participant C as Cashier
    participant A as Acquire
    participant P as MerchantCenter
    participant M as MerchantCenter
    C->>A: M1 + P_STATIC + nonce + 123 分
    A->>A: A0 写意图，固定 orderId 和产品
    A->>P: 按 orderId 请求准入
    P->>M: 事务外核验商户与代创单权限
    P->>P: 锁 M1 和 P_STATIC 的合约头，写 C10 v3 准入
    P--xA: 响应丢失
    P->>P: 管理操作启用 C10 v4
    C->>A: 原 nonce 和原金额重试
    A->>P: 沿用原 orderId
    P-->>A: 命中原准入，返回 C10 v3
    A->>A: 订单、v3 快照、首次会话同事务提交
    A-->>C: 原订单的 checkoutUrl
    C->>A: 后续付款
    A->>A: 校验冻结的 v3，不查当前 v4
```

创单接口不能在识别重放前依赖当前签约预览。入口页面发现待确认请求时先提供恢复路径，即使新的公开预览已不可用也不能诱导另建一笔。原决定可重放与当前是否有权获取会话必须分别校验。

## 5. 调用预算和失败语义

目标沿用交易域名 15 秒 API 上限。静态码创单整条链共享截止时间，Cashier 给 Acquire 至多 12 秒，Acquire 给 ProductCenter 至多 6 秒，后者给 MerchantCenter 至多 4 秒。各级为嵌套上限，不能累加独立重试。预览不进入付款热路径。微信授权换码与付款启动共用剩余预算；预算不足时勿开始新的外部调用。上线前核对线程池、连接池等待和 Payment 现有预算。

- 未授权返回既有认证语义，业务拒绝使用本地稳定码。产品未签、合约暂停、版本不可用和无可用方式在内部区分，对外只展示必要提示。
- 传输失败、响应解码失败、超时都不能推断付款失败。保留 nonce 或 actionKey 及已知付款 ID，先恢复、再查证。禁用网关和 HTTP 客户端自动重试与重定向。
- 不记录原始授权码、令牌、完整链接、支付动作或回调正文。指标按入口、环境、支付品牌、结果类型聚合。商户、订单及会话 ID 不作指标标签。
