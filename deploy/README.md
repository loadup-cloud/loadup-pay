# Pay 发布与 Kubernetes 部署

部署脚本从 `pay.yml` 渲染十个应用的 NetworkPolicy、Deployment 和 Service，并将镜像与配置版本写入 Pod 模板。请使用渲染脚本生成清单。 [部署架构](ARCHITECTURE.md)

## 发布顺序

```mermaid
flowchart TD
    A["确认 context、环境和发布范围"] --> B["核对数据库迁移、权限与连接预算"]
    B --> C["检查配置、签名材料和镜像"]
    C --> D["创建不可变配置快照，归档发布清单"]
    D --> E["全量发布先等待 OAuth2 Server"]
    E --> F["滚动更新并检查 EndpointSlice"]
    F --> G{"镜像和快照与目标一致？"}
    G -->|是| H["验证网关、认证和业务链路"]
    G -->|否| I["暂停切流，检查事件与旧版本兼容性"]
```

从 Pay 仓库根目录操作。先记录 Git 提交、目标集群、命名空间 `loadup-pay`、应用范围和上一次成功发布的镜像与配置版本。平台先安装共享 `loadup-envoy` GatewayClass。使用 `python3 scripts/gateway.py deploy/gateway/values-local.yaml` 离线核对共享 Edge、四个业务入口与两层 NetworkPolicy。使用同一命令附加 `--apply-context orbstack` 发布两个网关 release 并探测域名。test/prod 发布 Acquire 前必须已有 `loadup-pay-cashier-pages` 路由。应用和 [Gateway Helm release](gateway/README.md) 分开发布，变更域名或回调入口时同时记录网关 revision。

**多节点前置检查**　[工作负载模板](pay.yml) 使用 `imagePullPolicy: Never`。[部署脚本](../scripts/deploy.py) 检查本地镜像，无法保证每台可调度节点都有该镜像。使用唯一标签，先确认所有候选节点的容器运行时都有相同镜像及摘要，再滚动发布。出现 `ErrImageNeverPull` 时核对 Pod 所在节点、镜像全名和运行时缓存。未建立镜像分发能力前，不应将本地发布结果作为多节点可用的依据。

## 发布

1. 准备 Java 25、Maven Daemon、Docker、kubectl 和 Python 依赖，确认目标集群及匹配的 Framework、Modules 和 Testify 制品。 [脚本要求](../scripts/README.md)
2. 为除 Cashier 外的九个数据库应用创建空的 PostgreSQL 数据库或 schema。开发和测试由 Flyway 在启动时初始化。生产关闭应用 Flyway，先由迁移账号完成初始化与授权，已有库需单独评审升级路径。开发环境可用建库脚本，随后按需导入沙箱基础数据。 [部署 SQL](sql/README.md) · [支付宝沙箱](sql/sandbox/README.md)
3. 选择 `APP_ENV`，准备环境变量、Secret、签名文件与 OAuth 客户端注册。test/prod 需要显式设置 `KUBE_CONTEXT`。 [环境配置](config/README.md) · [OAuth 客户端配置](config/README.md#oauth2-server-签名与客户端)
4. 从 Pay 仓库根目录检查配置并发布。将 `all` 换为应用名可缩小范围。全量发布先等待 OAuth server 就绪，再更新其他应用。

```bash
APP_ENV=dev python3 scripts/configmap.py check all
APP_ENV=dev IMAGE_TAG=pay-dev-001 python3 scripts/up.py all
APP_ENV=dev python3 scripts/verify.py all
```

`up.py` 自动计算选定范围的快照版本。`render.py` 可离线预览指定版本的清单。发布已有镜像时，先用 `configmap.py create` 创建快照，再将实际 `CONFIG_VERSION` 和 `SECRET_VERSION` 传给 `deploy.py`。 [脚本参数](../scripts/README.md#构建和发布)

## 分阶段发布与核验

下面以测试环境单独发布 Payment 为例。先在当前 shell 设置已审核的 `KUBE_CONTEXT`、`IMAGE_TAG`，并按[配置手册](config/README.md)准备测试环境材料。第一组命令只做检查，第二组会创建快照并更新集群。

```bash
export APP_ENV=test
export KUBE_CONTEXT="${KUBE_CONTEXT:?请明确指定测试集群}"
export IMAGE_TAG="${IMAGE_TAG:?请指定已分发的镜像标签}"
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get deploy,svc
python3 scripts/configmap.py check payment
```

```bash
SKIP_BUILD=1 python3 scripts/up.py payment
python3 scripts/verify.py payment
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get deployment payment -o yaml
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get pods -l app=payment -o wide
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get endpointslice -l kubernetes.io/service-name=payment
```

将 Deployment 的镜像、ConfigMap 和 Secret 引用逐项对照 `deploy/releases/` 下对应发布清单，再核对 Pod 的实际 imageID、重启次数与就绪端点。清单在滚动完成前写入，不能据此判定成功。若配置引用缺失，检查同一 namespace 的版本和不可变属性；若探针失败，先核对迁移权限、必要依赖和启动日志，避免持续重启掩盖根因。

收银台变更需一起核对 `/collect`、`/checkout`、静态资源和同源 API。切流前确认旧版本能读取已写入的订单快照。若出现错属、重复占用或会话越权，暂停新增付款并保留回调、查询与恢复通道。无法读取新快照时应前向修复。

## 回退与清理

回退时使用归档中的镜像、配置和 Secret 组合，例如：

```bash
APP_ENV=dev SKIP_BUILD=1 IMAGE_TAG=previous CONFIG_VERSION=cfg-previous SECRET_VERSION=sec-previous \
  python3 scripts/deploy.py all
```

配置回退只更新工作负载引用。数据库迁移、OAuth 客户端注册及已提交的资金操作由各自业务流程处理。回退签名材料时考虑仍有效 JWT 对应的验证公钥。

使用 `configmap.py status <app>` 核对旧版本引用，再使用 `configmap.py delete <app> config` 删除 ConfigMap。删除 Secret 需要显式指定 `secret` 或 `all`。工具会检查工作负载、历史 ReplicaSet 和发布归档，遇到引用或读取失败时拒绝删除。

## 配套入口

| 内容 | 文档 |
| --- | --- |
| 收银台、独立管理域名、商户直连 API、回调域名与 TLS | [Gateway 接入](gateway/README.md) · [Gateway 架构](gateway/ARCHITECTURE.md) |
| 指标、日志、链路与 Grafana 看板 | [观测栈接入](observability/README.md) · [观测栈架构](observability/ARCHITECTURE.md) |
| 退款、渠道回调与权限 | [环境配置](config/README.md#退款与渠道回调授权) |

## 发布验证

按目标镜像和快照版本记录空库初始化、服务发现、JWT/TLS、CNI 入站隔离及滚动排空。金融链路还需覆盖付款、关单、退款、未知结果恢复和重复投递。查询端检查投影版本、金额与商户隔离。 `verify.py` 只检查控制面滚动进度与 EndpointSlice 就绪状态，不发送业务请求，也不验证真实流量、鉴权或数据一致性。 [应用架构与验证范围](../ARCHITECTURE.md#运行验证)

APP_ENV=dev 为单副本，test 各应用两副本，prod 的 payment、acquire、limitcenter 三副本，其余两副本。非开发环境渲染 PDB 与节点分布约束。渲染脚本校验每个 Deployment 的滚动策略。部署前核算数据库连接上限，按每个应用的渲染副本数加上清单实际声明的 maxSurge，乘连接池上限求和并预留管理连接。多节点上验证退出、排空、恢复和任务接管。

`verify.py` 独立运行时按下列步骤检查，不发送业务请求：

1. 通过 `select_environment` 解析 `APP_ENV`；非 dev 环境必须显式设置 `KUBE_CONTEXT`，否则在访问集群前失败，不回落到默认集群。
2. 执行 `rollout status`，再读取同一 context、同一命名空间的实际 Deployment：`spec.replicas` 必须是严格整数且不低于该环境基线，并以实际副本数作为端点就绪门槛，扩缩容后不会按较低基线提前放行。
3. 读取同名 Service，校验 `metadata.name`、`namespace`、非空 `uid`、未处于删除中，以及非 headless ClusterIP、`selector` 恰为当前应用、单一 `http`/TCP/8080/`targetPort=http` 端口且未设置 `publishNotReadyAddresses: true`，并拒绝空或未分配的 `clusterIP`。
4. 按 `kubernetes.io/service-name` 读取 EndpointSlice，只统计 `ownerReferences` 中存在 `apiVersion: v1`、`kind: Service`、`controller: true`、名称与 UID 均匹配当前 Service 且自身未删除的 slice；旧 UID、无 owner、其他 kind、名称不符、非 controller 或删除中的 slice 一律忽略。就绪端点需带 `http`/TCP/8080 端口、地址非空、`ready`、非 `terminating`，且 `targetRef` 指向本命名空间、uid 有效的 Pod，跨 slice 按 uid 去重。
5. 每轮轮询重新读取 Service 以处理重建，并在每轮开始和最后一次查询返回后检查单调时钟；成功前再次读取确认 UID 未变化。30 秒是就绪判定窗口，正在执行的 `kubectl` 可能晚于窗口才返回，该结果不会用于放行。

该流程需要目标命名空间的 `get services`、`get deployments` 与 `list endpointslices` 只读权限；缺少 `get services` 时会在读取 Service 阶段失败。结果只代表 Deployment、Service 路由与端点已就绪，不承诺真实业务流量、鉴权或数据一致性已验证。

### PostgreSQL 连接预算

在 Pay 仓库执行 `APP_ENV=prod python3 scripts/connection_budget.py plan.json`。`APP_ENV` 必须显式为 dev、test 或 prod，不设默认值。脚本依赖 PyYAML（见 `scripts/requirements.txt`），读取真实 `deploy/pay.yml` 校验全部九个数据库应用的 Deployment（Cashier 无连接池，不参与预算），不连接集群、不读取地址或密码，也不改写清单。

每个 Deployment 必须声明 `strategy.type=RollingUpdate`、整数 `maxUnavailable: 0` 和整数 `maxSurge: 1`。缺失、百分比、布尔或其他取值，以及 Deployment 缺失、重复或策略漂移都会使全量渲染和预算校验同时失败。全量渲染覆盖全部十个应用；指定单个应用时，渲染和部署只校验所选应用的清单，不覆盖其余应用。连接预算脚本不受发布范围影响，始终读取真实清单校验全部九个数据库应用。峰值使用清单实际返回的 maxSurge（当前为 1），而不是脚本内硬编码的增量。

输入 JSON 按物理实例分组，每组提供 maxConnections、reserved 和 applications。后者按应用名填写连接池上限 pool 和可选的 maxReplicas，九个数据库应用各在且仅在一个实例中出现一次；Cashier 不作为条目填写。拒绝重复的 JSON 键，避免静默覆盖预算；解析失败只提示错误类别，不回显配置内容。不要填写地址和密码。

例如单个应用的配置为 `"payment": {"pool": 10, "maxReplicas": 3}`。每个应用按 (最大副本数 + 渲染时实际 maxSurge) × pool 计入峰值，覆盖滚动发布的重叠副本。未指定 maxReplicas 时取渲染副本数，低于渲染基线会被拒绝。reserved 应包含迁移、监控、运维、其他业务和终止中连接的余量。任一实例 remaining 小于零时命令失败。放行前核对生效值；该预算是按清单副本数与实际 maxSurge 推算的规划峰值，不代表运行时峰值已经验证。reserved 只是规划预留，实际峰值还可能受运行时重试、连接泄漏和终止中连接影响，发布后仍需对账。
