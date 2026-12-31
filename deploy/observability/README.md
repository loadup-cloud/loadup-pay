# 本地观测组件部署

观测栈用于本地 Kubernetes 排障，统一部署在 `observability` 命名空间。Alloy 以 DaemonSet 运行，存储和查询组件使用单副本。 [信号链路与运行边界](ARCHITECTURE.md)

## 排查 Pay 调用

Pay 的 10 个应用与 Boot 共用 Framework 的 JSON 日志配置。部署渲染给每个 Pay Pod 挂载独立的 2 GiB 磁盘型 emptyDir，设置临时存储请求 256 MiB、上限 3 GiB。容器重启可保留文件，删除 Pod 后依靠 Loki。原 dev PVC 不再挂载，历史卷需单独核对后处理。Tomcat 访问日志关闭，Web 入口由 Framework 记录。

```sh
kubectl -n loadup-pay logs deployment/acquire --tail=100 -f
kubectl -n loadup-pay exec deploy/acquire -- ls -lhR /var/log/loadup
kubectl -n loadup-pay exec deploy/acquire -- tail -100 /var/log/loadup/service/service-digest.log
kubectl -n loadup-pay exec deploy/payment -- tail -100 /var/log/loadup/task/task-digest.log
```

目录按事件创建。常规运行日志见 `application/app.log` 和 `<组件>/<组件>.log`。全局错误见 `application/error.log`。普通路由 10 MB 分卷、归档 3 天，按用途每路 30、50 或 100 MB，错误集合 20 MB 分卷、7 天且最多 100 MB。归档在 `archive/<组件>/`。同一事件只从 stdout 采集一次。

在 Grafana 打开 **LoadUp Component Logs**，按命名空间、应用、组件、用途和级别筛选。搜索框可填订单号、任务 ID 或 traceId。未标记的原始启动输出可通过 Explore 按 namespace 和 container 查询。

```logql
{namespace="loadup-pay", component="service", log_type="digest"} | json | outcome="BIZ_FAILURE"
{namespace="loadup-pay"} |= "替换为TraceId" | json | traceId="替换为TraceId"
{namespace="loadup-pay", component="scheduler"} | json | code="OVERLAP_SKIPPED"
{namespace="loadup-pay", component="channel"} |= "替换为支付单号"
{namespace="loadup-pay", log_type="slow"}
```

一笔支付可能有多次独立请求。先用订单号定位创建、发起或查询摘要，再从日志详情选择 **查看整条 Trace**，移除应用和组件筛选，查看该请求的 HTTP、服务和渠道事件。搜索原始 traceId 也会匹配 Task 日志中的 originTraceId。每次消费和重试都有自己的 traceId，可逐次展开查看渠道调用，并在 Tempo 查看指向任务发布 Span 的链接。时间范围要覆盖延迟执行或重试。响应头 traceId 应与入口日志及所有子调用一致，spanId 可以不同。旧任务仅保存原始 ID 时可补查 originTraceId。历史日志不会自动补字段。

部署验收时用一次可识别的请求核对本地文件、stdout 和 Loki 中的同一条摘要，检查请求字段为 JSON 对象、敏感字段缺失、TraceID 跳转成功。另检查重叠跳过、租约丢失、滚动压缩和 Pod 重建后查询。日志不作为资金终态或审计凭证。

## 组件

| 组件 | Chart | 版本 | 作用 | 本地存储 |
| --- | --- | --- | --- | --- |
| Grafana Alloy | `grafana/alloy` | 1.16.0 | 唯一采集器：抓取指标、读取日志、接收 OTLP | 位置文件用 `emptyDir` |
| Prometheus | `prometheus-community/prometheus` | 31.0.2 | 指标远端写入接收、存储与查询 | `emptyDir` |
| kube-state-metrics | `prometheus-community/kube-state-metrics` | 9.1.1 | Kubernetes 对象状态指标 | 无 |
| Loki | `grafana/loki` | 7.7.0 | 日志存储，SingleBinary 单进程 | `emptyDir` |
| Tempo | `grafana/tempo` | 1.24.4 | 链路存储，单进程 | `emptyDir` |
| Grafana | `grafana/grafana` | 10.5.15 | 查询与看板，数据源已预置 | `emptyDir` |

## 安装

从 Pay 仓库根目录执行。宿主机需要能访问 Helm 仓库。

```bash
helm repo add grafana https://grafana.github.io/helm-charts
helm repo add prometheus-community https://prometheus-community.github.io/helm-charts
helm repo update

NS=observability
kubectl create namespace "$NS" --dry-run=client -o yaml | kubectl apply -f -

helm upgrade --install loki grafana/loki --version 7.7.0 -n "$NS" \
  -f deploy/observability/values-loki.yaml

helm upgrade --install tempo grafana/tempo --version 1.24.4 -n "$NS" \
  -f deploy/observability/values-tempo.yaml

helm upgrade --install prometheus prometheus-community/prometheus --version 31.0.2 -n "$NS" \
  -f deploy/observability/values-prometheus.yaml

helm upgrade --install kube-state-metrics prometheus-community/kube-state-metrics --version 9.1.1 -n "$NS" \
  -f deploy/observability/values-kube-state-metrics.yaml

helm upgrade --install grafana grafana/grafana --version 10.5.15 -n "$NS" \
  -f deploy/observability/values-grafana.yaml

# Alloy 的 River 配置单独放在 alloy.alloy，用 --set-file 注入。
helm upgrade --install alloy grafana/alloy --version 1.16.0 -n "$NS" \
  -f deploy/observability/values-alloy.yaml \
  --set-file alloy.configMap.content=deploy/observability/alloy.alloy
```

Alloy 依赖 Loki、Tempo、Prometheus 和 kube-state-metrics 的 Service，安装顺序见上方命令。

## 渲染与配置校验

本次以表中 Chart 版本进行本地 `helm template` 渲染。配置来自渲染产物而非运行中集群。Grafana 10.5.15 Chart 的元数据标记为 deprecated，仍沿用当前版本，升级时需复核数据源和看板 provisioning。

| 检查项 | 结果 |
| --- | --- |
| Pay 的 dev、test、prod 清单 | 各 10 个 Deployment 均设置日志路径、2 GiB emptyDir 与临时存储限制，不生成日志 PVC |
| Alloy 1.22.0 | 挂载渲染的 config.alloy，执行 `alloy validate` 通过 |
| Loki 3.6.20 | 挂载渲染的 config.yaml，执行 `-verify-config=true` 通过，保留期 168h |
| Grafana | 两份看板 JSON 可解析，组件日志看板包含 5 个面板 |

尚未实测应用启动、滚动清理、日志写入 Loki、Grafana 查询或 Tempo 跳转。以下步骤用于部署后验收。

## 验证

```bash
kubectl -n observability get pods
kubectl -n observability get svc
```

检查存储和查询组件的 Pod 就绪，以及合适节点上的 Alloy DaemonSet Pod 就绪。

```bash
# Alloy UI：查看组件健康与抓取目标
kubectl -n observability port-forward svc/alloy 12345:12345

# Prometheus：确认远端写入样本已到达
kubectl -n observability port-forward svc/prometheus-server 9090:80
```

在 Prometheus 中执行：

```promql
up{job="loadup-pay"}            # 共九个声明抓取注解的应用，滚动时可能各有多个 Pod
up{job="kubelet"}               # 单节点应为 1
up{job="cadvisor"}              # 单节点应为 1
up{job="kube-state-metrics"}    # 应为 1
up{job="prometheus"}           # Alloy 抓取 Prometheus 自身
sum by (namespace) (container_cpu_usage_seconds_total{namespace=~"loadup-pay|kube-system"})
```

若 `up{job="cadvisor"}` 有值但 `container_*` 为空，查看 kubelet 是否提供容器级样本。 [采集范围与约束](ARCHITECTURE.md#采集范围)

```bash
# Loki：确认已有 loadup-pay 日志标签
kubectl -n observability port-forward svc/loki 3100:3100
curl -s http://localhost:3100/loki/api/v1/labels

# Tempo：确认就绪
kubectl -n observability port-forward svc/tempo 3200:3200
curl -s http://localhost:3200/ready

# Grafana
kubectl -n observability port-forward svc/grafana 3000:80
```

Grafana 地址 `http://localhost:3000`，默认 `admin` / `loadup-local`。Prometheus、Loki、Tempo
三个数据源与业务看板均由 [values-grafana.yaml](values-grafana.yaml) provisioning 预置，Grafana Pod 重建时重新加载这些预置配置。Loki 日志中的 JSON 字段 `traceId` 可通过日志详情的 TraceID 链接跳到 Tempo；
Tempo 的 `Logs for this span` 按 trace ID 查询 `loadup-pay` 和 `loadup-boot` 命名空间日志。实际链路应在产生一条应用请求后通过 Grafana Explore 核对。

## 应用配置

Kubernetes 环境通过 `common.env` 设置 `METRICS_ENABLED=true`。单独运行支持 Prometheus 的应用时，可设置此变量并访问 `/actuator/prometheus`。当前九个应用声明 Prometheus 抓取注解，Cashier 包含在内；OAuth2 Server 的 Actuator 配置只暴露健康检查。

dev 通过 [公共配置](../config/dev/common.env) 将链路发往 Alloy 的 OTLP HTTP 入口，并以 1.0 的概率采样。test/prod 当前未配置导出端点。修改环境变量后按新版本 ConfigMap 滚动发布。

```text
MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT=http://alloy.observability.svc.cluster.local:4318/v1/traces
MANAGEMENT_TRACING_SAMPLING_PROBABILITY=1.0
```

## Payment 恢复规则

[Prometheus 规则](../payment-recovery-alerts.yml) 和 [promtool 用例](../payment-recovery-alerts-test.yml) 独立维护。本地 Helm 栈不加载这些规则，也未部署 Alertmanager。规则接入前可在 Pay 仓库根目录执行：

```bash
promtool test rules deploy/payment-recovery-alerts-test.yml
promtool check rules deploy/payment-recovery-alerts.yml
```

本机未安装 `promtool` 时可使用已缓存的 Prometheus 镜像执行：

```bash
docker run --rm --entrypoint promtool -v "$PWD/deploy:/rules:ro" -w /rules \
  prom/prometheus:v3.5.0 test rules payment-recovery-alerts-test.yml
docker run --rm --entrypoint promtool -v "$PWD/deploy:/rules:ro" -w /rules \
  prom/prometheus:v3.5.0 check rules payment-recovery-alerts.yml
```

`LoadUpPaymentUnknownNeedsReview` 和 `LoadUpPaymentUnknownUrgent` 先按实例计算：`fresh` 与各自动态阈值只在 `cluster`、`namespace`、`job`、`instance` 完全一致时匹配，复核区间的上下限按实例并对齐 `kind` 求交，避免同实例 `payment` 与 `refund` 串级；再按 `cluster`、`namespace`、`job`、`application`、`kind` 聚合该等级新鲜副本的最大年龄。两副本同时进入同一等级时只产生一条组告警，副本交替成为最大值时 `for: 2m` 不会因 `instance` 变化重置；任一新鲜副本进入 URGENT 会抑制同组 REVIEW。过期、未初始化、禁用或抓取失败的副本不参与业务分组，仍由保留 `instance` 的采样健康告警定位。用例覆盖双副本去重与最大值、副本交替、过期高值排除、跨副本升级互斥、同实例跨 `kind` 隔离、恢复和分组隔离。

`LoadUpPaymentRecoveryIntegrity` 单独告警缺失订单、游标或非终态业务的异常完成游标。先核对原任务与业务记录，禁止直接补发。退款库存包含 PROCESSING 与 UNKNOWN，等待时长从首次提交开始计算。

`LoadUpPaymentRecoveryTaskFailed` 在同样 `fresh` 前提下，按 `cluster`、`namespace`、`job`、`application`、`kind` 聚合各实例 `loadup_payment_recovery_inventory_failed_count` 的最大值；任一固定类别（`collection`、`refund`、`delivery`）大于 0 持续 `for: 1m` 触发 warning。`failed_count` 与 `failed_oldest_age_seconds` 由后台库存采样按只读快照统计原生 `FAILED` 任务的 `COUNT` 与 `MIN(updated_at)`；`FAILED` 仅表示任务技术重试耗尽，不代表资金失败或未收款，不得据此改单、补成功或释放额度。告警查证使用 `POST /api/payment/operations/recovery/tasks/failed` 与 `/detail`，恢复下游后通过 `/retry` 审计重试原任务。无新鲜样本时不参与业务告警，仍由采样健康与输入缺失告警覆盖。

分组假设同一 `cluster`、`namespace`、`job`、`application` 只对应一个部署组。规则中的 `job="loadup-pay"` 与 `application="payment"` 已硬编码，不能靠改名隔离；若同一命名空间并存两个使用相同 `job`、`application` 标签的独立部署，业务告警会合并，此时须改用不同命名空间，或为各部署维护独立的规则实例（独立规则文件与评估）来隔离。`cluster`、`namespace` 等参与聚合和匹配的标签必须实际写入样本：external labels 只在对外通信（remote write、federation、Alertmanager）时附加，不进入本地存储，也不参与本地查询和规则评估，因此需在 Alloy 抓取 relabel 中把 `cluster`、`namespace` 附加到 `up` 和全部恢复指标，否则会破坏组内匹配与跨组隔离。本地 `alloy.alloy` 已在应用 Pod 与 kube-state-metrics 抓取 relabel 固定写入 `cluster="local"`；多集群部署须替换为实际集群标识。滚动期间新旧配置副本可短暂并存，阈值仍按各自实例判定。

组告警不携带 `instance`，用以下查询定位副本：

```promql
# 参与业务判定的新鲜副本
loadup_payment_recovery_inventory:fresh{job="loadup-pay",application="payment"}

# 各副本的 UNKNOWN 年龄和动态阈值
loadup_payment_recovery_inventory_unknown_oldest_age_seconds{job="loadup-pay",application="payment"}
loadup_payment_recovery_inventory_unknown_review_after_seconds{job="loadup-pay",application="payment"}
loadup_payment_recovery_inventory_unknown_urgent_after_seconds{job="loadup-pay",application="payment"}

# 组内新鲜副本最大年龄
max by (cluster, namespace, job, application, kind) (
  loadup_payment_recovery_inventory_unknown_oldest_age_seconds{job="loadup-pay",application="payment"}
  and on (cluster, namespace, job, instance)
  loadup_payment_recovery_inventory:fresh
)

# FAILED 恢复任务数量与最老年龄
loadup_payment_recovery_inventory_failed_count{job="loadup-pay",application="payment"}
loadup_payment_recovery_inventory_failed_oldest_age_seconds{job="loadup-pay",application="payment"}
```

库存采样通过 `PAYMENT_RECOVERY_INVENTORY_ENABLED` 和可信部署范围显式启用。实际部署验收需核对 exporter 指标名、规则触发与恢复、多副本结果和通知流向。 [Payment 查证与指标](../../loadup-pay-payment/ARCHITECTURE.md#存量观测与升级查证)

### Payment 恢复告警查证

`LoadUpPaymentRecoveryMetricsMissing` 以 `up{job="loadup-pay",application="payment"} == 1` 为入口，按 `cluster`、`namespace`、`job`、`instance` 逐实例核对完整输入：`enabled`、`initialized`、`sample_age_seconds`、`sample_interval_seconds` 四个基础指标，`unknown_review_after_seconds`、`unknown_urgent_after_seconds` 两个分级阈值，`unknown_oldest_age_seconds` 的 `payment`、`refund`、`payment_closing` 三种 `kind`，以及 `failed_count` 的 `collection`、`refund`、`delivery` 三种 `kind`。每一种都必须存在；额外 `kind` 或重复标签不能替代缺失项，跨实例也不互补。缺失只影响依赖该输入的判定：缺少某个 `kind` 时仅该 `kind` 的等级判定静默，其余有效 `kind` 仍按各自阈值告警；因此该告警触发时先恢复采集，而不是把缺失当作零 UNKNOWN；`up{...} == 0` 由 TargetDown 处理，不重复报缺失。

诊断步骤：

1. 在 Prometheus 按涉事实例查询 `up{job="loadup-pay",application="payment"}` 和上述指标，确认缺失的具体指标或 `kind`。
2. 用 `loadup_payment_recovery_inventory:fresh{job="loadup-pay",application="payment"}` 查看副本新鲜度，并结合 `LoadUpPaymentRecoveryInventoryUnavailable`、`LoadUpPaymentRecoveryTargetDown`、`LoadUpPaymentRecoveryTargetMissing` 区分采样失败、目标失联与输入缺失。
3. 核对 `PAYMENT_RECOVERY_INVENTORY_ENABLED`、可信部署范围、调度器与只读快照刷新失败原因；缺失或过期都不等于零 UNKNOWN。

授权查证：登录后通过 `POST /api/payment/operations/recovery/unknown/list` 分页读取当前部署范围内待查 UNKNOWN。该接口只接受已配置的运维 SERVICE（`loadup.modules.payment.recovery-operations-service-id`，默认 `pay-ops`）且须具备 `pay:payment:recovery:read` 权限；结果按租户限定并返回 `Cache-Control: no-store`。请求体按指标 `kind` 选择查询集合：`payment`、`payment_closing` 查 `COLLECTION`，`refund` 查 `REFUND_CHILD`（交付类 `kind` 不受理），并必填 `minimumLevel`（如 `REVIEW` 或 `URGENT`）与 `limit`（1 到 100，如 `50`），例如 `{"kind":"COLLECTION","minimumLevel":"REVIEW","limit":50}`；当 `hasMore` 为 true 时，将响应的 `nextFirstUnknownAt`、`nextRecordId` 分别填入下次请求的 `afterFirstUnknownAt`、`afterRecordId`。只通过既有审计流程对原始任务做受控重试。

FAILED 任务查证使用 `POST /api/payment/operations/recovery/tasks/failed`（请求体含 `kind` 与 `limit`，`collection` 对应付款恢复任务、`refund` 对应退款恢复任务、`delivery` 对应结果/投影交付任务），逐项核对返回的 `nativeTaskId`、`nativeStatus`、`attempts`、`nextExecuteAt` 与 `retryable`；`POST /api/payment/operations/recovery/tasks/detail` 按 `kind`、`subjectId`、`generation` 读取原任务。下游恢复后，经 `POST /api/payment/operations/recovery/tasks/retry` 提交原 `expectedTaskId`、`expectedAttempts`、`expectedNextExecuteAt`、`requestKey`、`reason`，管理端还要提供 `X-Payment-Recovery-Operator`；重试与审计回执同事务写入，同一 `requestKey` 返回同一回执，过期前提返回冲突且不写回执。

禁止按告警改金融状态：等级年龄、计数和名义金额都是观测值。不得依据告警自动改单、补成功、释放额度，或推断支付、退款失败；必须保留全部金融证据与已占用容量。

默认本地栈不加载上述规则与 Alertmanager；2026-12-16 A01 在本地 OrbStack 通过隔离 Helm overlay 临时加载规则、Alertmanager 与集群内测试接收器完成通知送达演练，演练后已恢复默认栈并删除接收器和临时环境变量：

- UNKNOWN 超时：用支付模拟器关闭未付款交易使付款进入 `UNKNOWN`，Payment 临时阈值设为 30s/45s/600s；`LoadUpPaymentUnknownNeedsReview` pending 后 firing，接收器于 `2026-12-16T05:27:18Z` 收到通知（`startsAt` `05:27:08.072Z`）。随后模拟渠道标记已付并经恢复查询完成付款（`SUCCEEDED`），`endsAt` `05:28:38.072Z`，接收器于 `05:32:18Z` 收到 resolved；resolved 延迟来自 Alertmanager 默认 `group_interval`。
- 采样中断：保留 `PAYMENT_RECOVERY_INVENTORY_ENABLED=true` 并将扫描调度暂停，使 `initialized=0`；`LoadUpPaymentRecoveryInventoryUnavailable` 于 `05:38:18Z` 送达 firing（`startsAt` `05:38:08.072Z`）。恢复调度后采样新鲜并初始化完成，`endsAt` `05:39:38.072Z`，接收器于 `05:43:18Z` 收到 resolved。中断前后业务快照一致（订单状态、版本、尝试、动作与回执计数均未变化）。
- 同一演练中既有 `FAILED` 恢复任务也实际送达了 `LoadUpPaymentRecoveryTaskFailed` 通知。
- 多副本聚合：临时启用 Alertmanager 与集群内接收器，Payment 2 副本 5 秒采样下收到带 `cluster="local"` 的 `LoadUpPaymentRecoveryTaskFailed` collection 与 delivery 首次 firing 通知各 1 条，未按副本重复。未在真实资金渠道、外部通知网络、渠道签名或生产 Alertmanager 上验证，真实验收环境仍待复核。

2026-12-16 本地 OrbStack 多副本指标验证：临时将 Payment 扩为 2 副本并启用 5 秒恢复库存采样，更新 Alloy 抓取 relabel 后 Prometheus 实际存有 2 条带 `cluster="local"` 的 `up`、`initialized` 与新鲜样本序列；按规则表达式查询 `fresh` 返回 2 个实例，`LoadUpPaymentRecoveryTaskFailed` 的聚合表达式按 `kind` 只返回 `collection=4` 与 `delivery=4` 各一条，`LoadUpPaymentRecoveryPodMissing` 为 0 条。此前发现 `alloy.alloy` 未给恢复指标写入 `cluster`，会让跨集群分组和 PodMissing 在真实多集群部署中失去隔离；已为应用 Pod 和 kube-state-metrics 抓取补充固定 `cluster="local"` 并重启 Alloy 复验。随后通过隔离 Alertmanager 与集群内 webhook 接收器完成 2 副本聚合 firing 通知送达验证（collection/delivery 各 1 条，未按副本重复）；未覆盖生产外部通知网络，演练后已恢复默认 Prometheus、删除接收器并恢复 Payment 单副本及默认关闭采样配置。

## 业务积压监控清单

Framework 任务队列按已注册 `TaskHandler.taskType()` 暴露 `loadup_task_type_pending`、`loadup_task_type_failed` 与
`loadup_task_type_oldest_age`（`task_type` 标签，年龄单位为秒）；LimitCenter 后台采样暴露
`loadup_limitcenter_reservation_active_count` 与 `loadup_limitcenter_reservation_active_oldest_age_seconds`（`state` 标签取
`reserved`、`executing`）。查询示例：

```promql
# Acquire 未确认投递与 Payment 结果投递任务
max by (cluster, namespace, application, task_type) (
  loadup_task_type_oldest_age{job="loadup-pay",task_type=~"pay\\.payment\\.outcome\\.acquire\\.v1|pay\\.payment\\.outcome\\.limit\\.v1|pay\\.payment\\.outcome\\.risk\\.v1"}
)
loadup_task_type_failed{job="loadup-pay",task_type=~"pay\\.payment\\.outcome\\.acquire\\.v1|pay\\.payment\\.outcome\\.limit\\.v1|pay\\.payment\\.outcome\\.risk\\.v1"}

# Realtime 投影积压（Payment 快照与 Acquire/退款投影）
max by (cluster, namespace, application, task_type) (
  loadup_task_type_oldest_age{job="loadup-pay",task_type=~"pay\\.payment\\.snapshot\\.realtime\\.v1|pay\\.acquire\\.snapshot\\.realtime\\.v1|pay\\.acquire\\.refund\\.project\\.(request|allocation|summary)\\.v1"}
)
loadup_task_type_failed{job="loadup-pay",application="acquire",task_type=~"pay\\.acquire\\.refund\\.project\\.(request|allocation|summary)\\.v1"}

# Acquire 商户通知积压
loadup_task_type_pending{job="loadup-pay",application="acquire",task_type="pay.acquire.merchant-notification"}
loadup_task_type_failed{job="loadup-pay",application="acquire",task_type="pay.acquire.merchant-notification"}
loadup_task_type_oldest_age{job="loadup-pay",application="acquire",task_type="pay.acquire.merchant-notification"}

# LimitCenter 额度占用（RESERVED/EXECUTING）
loadup_limitcenter_reservation_active_count{job="loadup-pay",application="limitcenter"}
loadup_limitcenter_reservation_active_oldest_age_seconds{job="loadup-pay",application="limitcenter"}
```

积压告警的触发阈值、持续时长、值班人、复核流程与升级时限须由运维结合业务窗口在验收环境确认后写入独立规则；未确认前只作为诊断指标。不得依据积压指标自动改单、补成功或释放额度。

## 卸载

```bash
helm -n observability uninstall alloy prometheus kube-state-metrics loki tempo grafana
kubectl delete namespace observability
```

删除命名空间会一并删除 `emptyDir` 数据，不影响 `loadup-pay` 业务数据。

## 版本升级

版本集中记录在上表。升级时核对 `values-*.yaml` 的兼容项，审查渲染结果后重新执行安装命令。Alloy 的采集定义以 [alloy.alloy](alloy.alloy) 为准。

### 隔离验收环境

使用现有 Prometheus 安装命令时追加第二个 values 文件。先在 Pay 根目录运行以下命令，将地址替换为实际集群内测试接收器。

```bash
python3 scripts/recovery_rules.py http://receiver.observability.svc.cluster.local/alerts > /tmp/payment-drill.yaml
```

在原 Helm 命令末尾追加 `-f /tmp/payment-drill.yaml`。确认 Prometheus 规则页加载 loadup-payment-recovery，Alertmanager 按 `alertname`、`cluster`、`namespace`、`job`、`application`、`kind` 分组（与 `scripts/recovery_rules.py` 生成的 `group_by` 一致）。先停采再恢复，核对通知接收器的 firing 和 resolved 时间，另以模拟渠道构造 UNKNOWN 并核对同一业务结果。测试和生产配置要求 0 < 采样间隔 < 复核时间 < 紧急时间。

### Payment 单副本失联

LoadUpPaymentRecoveryPodMissing 以 kube-state-metrics 的 Ready Pod 为基准，按 `cluster`、`namespace`、`pod` 比对 Payment 的 `up` 序列；两侧标签需一致，`cluster` 缺失会按空值匹配，多集群场景必须在 `kube_pod_status_ready` 与 `up` 上实际附加。目标存在且抓取失败由 TargetDown 处理。独立采集源不可用时检查 DiscoveryUnavailable。上线前核对实际标签与 Deployment 名称。在隔离环境移除一个就绪副本的抓取目标，保留另一副本，持续超过五分钟后恢复，核对触发和恢复消息。

启用 Prometheus 导出后，Acquire 每 30 秒采集当前代次失败、超过 30 分钟的 HELD 和 CLOSING、逾期 5 分钟仍待执行的到期任务及通知耗尽数量。loadup_acquire_recovery_count 的 notification_unsent 仅统计许可次数为零的过期记录。LoadUpAcquireRecoveryBlocked 触发后按 kind 核实原任务及业务状态，按 Acquire 手册审计重试。LoadUpAcquireRecoveryUnavailable 表示采样超过 120 秒未刷新或缺失。LoadUpAcquireDeliveryBacklog 提示快照失败或投递积压超过 300 秒。

## OrbStack 本机访问 Grafana

安装 [OrbStack Edge](../gateway/README.md#orbstack-本地域名) 和 Grafana 后，从 Pay 根目录执行 `sh deploy/observability/grafana-orbstack.sh`。打开 [Grafana](https://grafana.k8s.orb.local/) 使用原账号登录。仅提供 HTTPS，浏览器使用 OrbStack 证书。上游证书有效期一年，续期时给脚本加 `--renew`。

Edge 按域名透传 TLS，独立的 Grafana Gateway 通过 PROXY v2 获取来源，仅允许本机出口 `192.168.194.1/32`。本机可用 `curl --noproxy '*' https://grafana.k8s.orb.local/api/health` 检查数据库状态。若返回 403，核对 OrbStack 本机出口与 [SecurityPolicy](grafana-orbstack.yaml) 的地址。
