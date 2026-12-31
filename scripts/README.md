# Pay 开发与发布脚本

构建需要 Java 25、Maven Daemon 和 Docker，发布还需要 kubectl。渲染和发布脚本通过 PyYAML 读取本地清单，在当前 Python 环境安装依赖即可。所有命令从 Pay 仓库根目录执行。

```bash
python3 -m pip install -r scripts/requirements.txt
```

| 入口 | 用途 |
| --- | --- |
| `python3 scripts/build.py [all|应用]` | 构建选定 Pay 应用的 JAR 和本地镜像。构建 Admin 和 Cashier 时先用 pnpm 构建前端并校验 JAR 内资源；Maven 从本地仓库或已配置的远端解析依赖 |
| `python3 scripts/up.py [all|应用]` | 准备版本化配置，再构建和发布 |
| `python3 scripts/configmap.py <动作> [all|应用]` | 检查配置、计算版本、创建快照，以及查看或删除指定版本 |
| `python3 scripts/render.py [all|应用]` | 离线输出绑定了镜像和配置版本的发布清单 |
| `python3 scripts/deploy.py [all|应用]` | 发布使用指定配置版本的镜像 |
| `python3 scripts/verify.py [all|应用]` | 等待 Deployment 完成滚动发布，校验实时 Service 路由与按 Service UID 归属的 EndpointSlice 就绪端点 |
| `python3 scripts/database_policy.py --help` | 生成应用账号权限检查 SQL，可显式生成带事务的授权脚本。不会连接数据库 |
| `python3 scripts/review_payment_plans.py plans.json` | 离线汇总五类查询计划，见[采集命令](../deploy/sql/README.md#执行计划与索引) |
| `python3 scripts/check_schema_conventions.py` | 校验 Pay 字段字典、状态契约、版本边界、索引与约束、JDBC 写入审计、冲突键及部署快照，见[规则与边界](../deploy/sql/ARCHITECTURE.md) |
| `python3 scripts/check_module_boundaries.py` | 检查 Pay 的 Maven 模块、BOM、跨服务依赖和合并后的包边界 |
| `python3 scripts/export_deploy_sql.py [--check]` | 按各应用的 Flyway 配置生成或校验 [部署 SQL](../deploy/sql/README.md) |

`verify.py` 在原有 `rollout status` 检查之外，额外读取同名 Service 的路由、ClusterIP 与归属 UID，因此相较原 rollout 检查还需要目标命名空间的 `get services` 只读权限；缺少时会在读取 Service 阶段失败，不会跳过校验。EndpointSlice 仍按 `kubernetes.io/service-name` 选择器读取，只统计由当前 Service UID 拥有且自身未删除的 slice。`verify.py` 只检查控制面对象，不发送业务请求，也不验证真实流量、鉴权或数据一致性。

## PostgreSQL 空库初始化

在本地 PostgreSQL 实例准备 `admin` 角色，向维护库执行初始化 SQL。数据库名与 dev 配置的 JDBC 地址对应。

```bash
psql -X --dbname=postgres --username=admin --file=deploy/sql/init-local-databases.sql
```

应用启动时由 Flyway 在配置的 schema 中执行当前初始迁移。每个应用显式加载自己的 PostgreSQL 迁移及所用 Framework、Modules 迁移；Task 和 Sequence 建表脚本由 Framework 组件提供，表名前缀通过 `spring.flyway.placeholders` 绑定，默认 `loadup_`。开发期改表时直接更新当前初始迁移，使用空库验证。

## 构建和发布

先准备匹配的 Framework、Modules、Testify 制品及对应 BOM。开发环境位于 `deploy/config/dev`，其他环境使用 `APP_ENV` 选择。配置内容、Payment 密钥库和 OAuth 客户端登记见 [环境配置](../deploy/config/README.md)。

```bash
APP_ENV=dev python3 scripts/configmap.py check payment
APP_ENV=dev IMAGE_TAG=pay-dev-001 python3 scripts/up.py payment
```

构建 Admin 需要`loadup-pay-admin/loadup-pay-admin-ui` 和同级 `loadup-admin` 工作区提供的公共包，构建 Cashier 需要 `loadup-pay-cashier/loadup-pay-cashier-ui`；可用 `ADMIN_FRONTEND_DIR`、`CASHIER_FRONTEND_DIR` 覆盖位置。单独构建时可指定 `IMAGE_TAG`。发布已有镜像时使用 `SKIP_BUILD=1`，并指定已创建的配置版本。

```bash
IMAGE_TAG=pay-dev-002 python3 scripts/build.py payment
APP_ENV=dev python3 scripts/configmap.py create payment
IMAGE_TAG=pay-dev-002 CONFIG_VERSION=cfg-example SECRET_VERSION=sec-example python3 scripts/render.py payment
SKIP_BUILD=1 IMAGE_TAG=pay-dev-002 CONFIG_VERSION=cfg-example SECRET_VERSION=sec-example python3 scripts/deploy.py payment
```

快照版本根据内容生成。配置或密钥改动后再次执行 `configmap.py create`，使用新快照的版本。通过 `configmap.py versions` 可读取版本号。test/prod 发布时显式指定 `KUBE_CONTEXT`。开发环境默认使用 OrbStack，本地镜像的默认前缀为 `loadup-pay`，命名空间为 `loadup-pay`。

全量发布先等待 OAuth server 就绪，再发布业务应用。网关和可选的 Headlamp 各自使用部署清单，见 [网关说明](../deploy/gateway/README.md) 和 [Headlamp 清单](../deploy/headlamp.yml)。发布和配置版本的操作细节见 [部署配置](../deploy/README.md)。
