# 网页宿主边界

[收银台架构](../ARCHITECTURE.md) · [接入](README.md)

CashierApplication 装配无状态安全链和同源网页，local 端口 8091。构建产物打包到 classpath `static/`，由 Spring Boot 提供。CashierPageConfiguration 保留两个无后缀入口。CashierConfigController 仅返回公开部署编号，CollectionController 只处理收款业务。安全链限定资源的 GET 访问，Framework 响应头规则统一设置 CSP、Referrer-Policy 和缓存策略。依赖方向为 bootstrap → service → client。订单、会话和付款状态由 Acquire 维护，商户展示及商业条款分别归 MerchantCenter 和 ProductCenter。
