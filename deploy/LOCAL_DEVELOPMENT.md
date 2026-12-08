# 历史本地运行记录

本文保留 2026-11-03 的实际检查范围和限制，所述镜像、应用名与配置均为历史版本。当前源码已更名并合并管理应用，不能直接复用下列旧发布命令。当前配置见 [配置与发布](CONFIGURATION.md)，待办见 [路线图](../ROADMAP.md)。

## 2026-11-03 AuthServer 发布验证

- 八个应用统一镜像标签 `auth-20261103-verified`，context `orbstack`、namespace `loadup-pay`，Deployment 与 Service EndpointSlice 均就绪。
- 配置版本 `cfg-dev-75c1d739c3ec`，环境与 KeyStore Secret 版本 `sec-dev-5221047f7b4d`；完整引用清单已归档到 deploy/releases。
- 框架必要组件及八个应用已执行 clean 构建，未执行单元或集成测试。
- 实际验证：client_credentials 签发约 5 分钟令牌，JWKS 仅公开公钥；错误凭证/越权 scope 拒绝；支付应用验证令牌后，对不存在的 ID 返回 PAYMENT_NOT_FOUND；缺令牌/错误 audience/篡改签名拒绝。只做不存在记录的查询，没有付款或退款写请求。
- 实际共享 OAuth 客户端成功申请配置 scope，同一注册重复获取复用缓存，未注册租户路由拒绝；未等待令牌过期，不把此检查当成续取或轮换验收。
- 修复 Spring JwsHeader 算法对象转 Nimbus JSON 的错误；资源认证结果改用 JWT 专用类型，经过默认凭证清理仍保留已验证 JWT 与 LoadUpUser，相关测试源码已补。
- 本地同时滚动曾触发 PostgreSQL 连接耗尽。dev 池上限 5、最小空闲 1；脚本改为 AuthServer 就绪后逐个更新消费者。最终观察每应用 2 个数据库连接，历史重启记录保留。
- `https://pay.loadup.local/checkout` 通过当前自签名 CA 检查返回 HTTP 200。完整业务、长期续取、密钥轮换与动态租户 schema 路由仍待验收。

> 下述 release-001 记录早于上方 AuthServer 发布记录，按日期和版本分别解读。当前授权应用见 [OAuth2 Server](../loadup-pay-oauth2-server/README.md)。

# 本地开发环境

本说明对应 2026-11-03 的 orbstack 环境。业务镜像使用 release-001，单元测试按用户要求跳过；平台就绪不代表金融链路验收通过。

后续源码已改为 [dev/test/prod 环境配置](config/README.md)，dev 复用本机已有密钥和有效 JWT，并增加本地公钥验签。
新模式不再需要 JWT/JWKS 服务；旧运行中的 release-001 仍依赖下文记录的 JWKS，须先构建发布新镜像再退役服务。
本文下方为原发布记录，不代表本次配置重构已经部署或验收。

## 基础服务与配置

- 数据库复用本机 Docker 的 PostgreSQL，地址 host.docker.internal:5432。九应用各自使用 loadup_<app> 数据库；发布时由 Flyway 校验已有 public schema，不清空数据库。不要改用 postgres.orb.local：容器重建后经该别名的新 JDBC 连接在 SSL 协商阶段被断开（EOFException）。
- S3 复用用户已有的 RustFS Docker 容器，地址 http://rustfs.orb.local:9000，启用 path-style，开发 bucket 为 loadup-pay-reconciliation-local。
  访问凭证从现有容器读取，仅保存到本地忽略目录和 Kubernetes Secret；不在本文或模板中记录。
- 本次未继续使用 S3Mock；临时 Deployment/Service/NetworkPolicy 已移除，曾创建的 loadup-local-s3 PVC 保留，不删除其数据。
- JWT 信任源为 loadup-local-jwks.loadup-pay.svc.cluster.local:8080。Nginx 只提供 /.well-known/jwks.json，不提供登录或令牌签发 API。
  所有应用仍启用完整 JWT 校验，issuer 与 JWK Set URI 指向该本地服务。

公共 JWKS ConfigMap 由本地 RSA 公钥生成，私钥不挂载到 Pod。
私钥及令牌元数据保存在 deploy/local-config/local-development-pki/，业务密钥和服务 JWT 位于对应的本地配置目录；整个 local-config/ 已被 Git 忽略。
已生成 8 份按调用方、目标受众、__default__ 租户与明确权限限定的 SERVICE JWT，有效期 30 天；到期前需重新签发并更新可变 service-tokens Secret。
本地业务 HMAC/指纹密钥首次随机生成后保持稳定，不在每次发布时重新生成。

原 deploy/local-development.yml 的公共 JWKS 服务清单已在公钥模式重构中移除；运行资源待新镜像迁移后单独退役。
现有 Docker PostgreSQL、RustFS 的容器与数据卷仍由本机维护。

## 发布版本与启动预算

首轮 cfg-20261103 / sec-20261103 已完成资源预检，但七个 JVM 同时冷启动耗时超过原 120 秒探针预算，容器被 Kubernetes 重启，首轮未通过 rollout。
原配置和候选清单均保留；随后使用 cfg-20261103-r2 / sec-20261103 发布同一批 release-001 镜像。

启动探针每 2 秒检查、最多失败 180 次，冷启动预算为 360 秒；Deployment progressDeadlineSeconds 为 600 秒，发布等待上限为 660 秒。
这些是当前本地冷启动预算，健康检查仍检查实际 liveness/readiness/db；不以放宽健康结果替代启动成功。
首轮从未就绪的旧 ReplicaSet 已缩为 0，保留 ReplicaSet/配置/镜像记录，不删除数据库、密钥或业务数据。

复用已构建镜像的发布入口：

```bash
SKIP_BUILD=1 IMAGE_TAG=release-001 CONFIG_VERSION=cfg-20261103-r2 SECRET_VERSION=sec-20261103 \
  python3 scripts/deploy.py all
```

首次构建已执行窄范围的七个 bootstrap 及其依赖 clean package，没有执行测试；同一镜像标签不重建覆盖。
发布清单保存在忽略目录 deploy/releases/，记录只含配置引用，不含 Secret 数据。

## 本次发布结果

第二轮发布脚本正常退出：七应用均为 release-001，ConfigMap 为各应用的 cfg-20261103-r2，环境 Secret 为 sec-20261103；
七个 Deployment 均 1/1 Available，七个 Service 均有就绪 EndpointSlice。新副本没有重启，数据库连接与已有 Flyway migration 校验成功。

已完成的只读检查：

- customer 的 /actuator/health/readiness 返回 200。
- 经 Envoy Gateway 访问 HTTPS /checkout 与 /checkout.js 均返回 200，使用本地证书进行 TLS 校验。
- 在 reconciliation 容器中，使用已部署的 S3 凭证对 RustFS 开发 bucket 发起签名 HEAD，返回 200。
- 9 条 HTTPRoute 均 Accepted=True / ResolvedRefs=True，原 reconciliation 缺少后端的问题已解除。
- 七个应用入站 NetworkPolicy 已存在；这只证明对象已部署，尚未覆盖所有允许/拒绝或跨租户隔离测试。

这些检查不创建订单、付款、退款或对账批次，不替代真实 JWT 授权矩阵、业务幂等、渠道回调、故障恢复、压测和配置回退验收。

网关入口、证书与本机 hosts 配置见 [Envoy Gateway](gateway/README.md)；完整业务与压测条件仍按 [最终验收](ACCEPTANCE.md) 处理。
