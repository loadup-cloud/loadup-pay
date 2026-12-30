# 请求编排边界

[收银台架构](../ARCHITECTURE.md) · [接入](README.md)

- domain 的 WalletEnvironment 计算当前 UA 支持的支付方式。多个钱包标记同时出现时拒绝提供新付款方式。
- app 的 HostedCashier 校验本次付款选择，调用 SessionGateway。恢复与进度查询沿用原会话和原操作，不重新申请付款身份。
- infrastructure 的 AcquireSessions 经 RemoteContractConverter 转换命令与响应。ServletRequestContext 从受信请求构造会话头。CollectionCheckout 查询公开品牌和生效条款，使用专用凭据代创单。微信授权在创单前兑换，后续通过限时票据关联商户和付款人。

静态码仅允许同源 HTTPS /checkout 返回地址。服务不维护交易数据库，合约和准入记录归 MerchantCenter，付款会话归 Acquire。
