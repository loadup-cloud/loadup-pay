# NotificationCenter 架构

应用装配 `loadup-modules-gotone-web` 与 `loadup-modules-inbox-web`，在同一个 PostgreSQL schema 中运行 Gotone、Inbox 和任务队列。发布配置决定每个服务编码的渠道与路由。 [应用接入](README.md)

## 受理与交付

```mermaid
flowchart LR
    Submit["调用服务"] --> Gotone["Gotone 受理"]
    Gotone --> Queue["请求、投递与 Task 同事务保存"]
    Queue --> Worker["渠道 Task Handler"]
    Worker --> Inbox["IN_APP · InboxReceiver"]
    Worker --> Provider["SMTP / SMS / FCM / Webhook"]
    User["用户"] --> Inbox
```

Gotone 冻结发布配置后拆分投递目标，受理和后台交付各自记录状态。外部发送在数据库事务外执行，响应不明时进入 `UNKNOWN`，由运营根据渠道证据核对。站内信以 `deliveryId` 幂等写入 Inbox，写入与投递状态更新共用本地事务。Acquire 继续负责支付商户通知，Payment 负责支付渠道回调。

## 持久化与事务

Flyway 从 framework/postgresql/task、framework/postgresql/sequence、modules/postgresql/gotone 和 modules/postgresql/inbox 加载组件原始迁移。宿主绑定 taskTablePrefix 与 sequenceTablePrefix，默认 loadup_。

2026-12-15 本地 OrbStack PostgreSQL 19 空库验证：Flyway 12.11.0 执行 4 个迁移（Framework task/sequence、Inbox、Gotone），创建 3 张组件表与 12 张模块业务表各一次，应用健康检查为 UP。

## 身份与网络

入口要求已验证的 JWT。提交和查询按 SERVICE 身份及 scope 授权，查询绑定原调用服务；平台管理员按角色操作，收件箱从已认证主体取得接收人，并由 Admin 同源 BFF 转发操作员原令牌后进入内部 Service。部署标识由框架入口校验。NetworkPolicy 允许 Pay 命名空间与指定采集器访问应用端口，不接受入口 Gateway 代理，入口仍执行应用授权。 [部署架构](../deploy/ARCHITECTURE.md#http-入站网络策略)

[Gotone 架构](../../loadup-modules/loadup-modules-gotone/ARCHITECTURE.md) · [Inbox 架构](../../loadup-modules/loadup-modules-inbox/ARCHITECTURE.md)
