# Product Center 准入 HTTP 契约

client 持有业务 Facade、Command/Query/DTO、错误码及标准 `ProductHttpService`，提供 POST
`/api/internal/v1/productcenter/admissions/authorize` 与 `/detail`。内部 Controller 使用 `@InternalApi` 返回 `ServiceResult`：成功和业务拒绝 HTTP 200，系统失败 5xx，认证/授权失败 401/403；分页为 `ServiceResult<PageDTO<T>>`。Java Facade 返回 DTO，业务失败抛 `CommonException`。

product-adapter 的 OrderAdmissionController 调用现有 OrderAdmissionFacade，继续验证原调用主体和权限、幂等创建意图、请求摘要、合约与已激活额度。
acquire-infrastructure 注册标准 HTTP 代理，逐请求传递含 productcenter 委托 audience 的商户令牌，目标按应用名约定 http://productcenter:8080。
Acquire 的基础设施通过 DelegatedCredentialResolver 从当前认证上下文解析原 JWT。业务 Actor 只表达主体和业务范围，由各目标服务校验自己的 audience 与权限。
完整签名/issuer/audience/有效期/token_use 校验由 productcenter Resource Server 执行，不使用 Triple 的 exp-only 内部解析。

原共享 proto、Wire mapper、消息生成与自动装配已删除；应用不再依赖 Dubbo binder 或 nacos profile。消费方 infrastructure 使用提供方 Java 契约并通过 RemoteContractConverter 映射本地模型，app/domain 不直接依赖 client.http 或远端 DTO。

迁移状态、序列化与发布验收见 [HTTP 架构](../../ARCHITECTURE.md)。

[客户端接入](README.md)
