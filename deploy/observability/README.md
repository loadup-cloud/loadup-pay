# 本地观测组件部署

本地调试用的单机观测栈，面向 OrbStack 单节点集群。所有组件单副本、关闭高可用、
不使用持久卷，数据落在 `emptyDir`，Pod 重建即丢弃。

| 组件 | Chart | 版本 | 作用 | 本地存储 |
| --- | --- | --- | --- | --- |
| Grafana Alloy | `grafana/alloy` | 1.16.0 | 唯一采集器：抓取指标、读取日志、接收 OTLP | 位置文件用 `emptyDir` |
| Prometheus | `prometheus-community/prometheus` | 31.0.2 | 指标存储与查询，仅开启远端写入接收 | `emptyDir` |
| kube-state-metrics | `prometheus-community/kube-state-metrics` | 9.1.1 | Kubernetes 对象状态指标 | 无 |
| Loki | `grafana/loki` | 7.7.0 | 日志存储，SingleBinary 单进程 | `emptyDir` |
| Tempo | `grafana/tempo` | 1.24.4 | 链路存储，单进程 | `emptyDir` |
| Grafana | `grafana/grafana` | 10.5.15 | 查询与看板，数据源已预置 | `emptyDir` |

## 信号流

```text
loadup-pay Pods (/actuator/prometheus) ─┐
kubelet / cAdvisor (kube-system) ───────┼─> Alloy ──remote_write──> Prometheus ─┐
kube-state-metrics ─────────────────────┘                                        │
loadup-pay / kube-system Pod 日志 ─────────> Alloy ──push──────────> Loki ───────┼─> Grafana
应用 OTLP (4317/4318) ─────────────────────> Alloy ──OTLP──────────> Tempo ──────┘
```

服务地址（均在本命名空间内）：

| 用途 | 地址 |
| --- | --- |
| Alloy OTLP gRPC / HTTP | `alloy.observability.svc.cluster.local:4317` / `:4318` |
| Alloy UI | `alloy.observability.svc.cluster.local:12345` |
| Prometheus 写入 | `http://prometheus-server.observability.svc.cluster.local/api/v1/write` |
| Prometheus 查询 | `http://prometheus-server.observability.svc.cluster.local:80` |
| Loki | `http://loki.observability.svc.cluster.local:3100` |
| Tempo | `http://tempo.observability.svc.cluster.local:3200` |
| Grafana | `http://grafana.observability.svc.cluster.local` |

## 抓取范围

`Alloy` 是唯一抓取引擎，按 namespace 收窄范围，不做全集群无差别抓取：

- **业务指标**：只发现 `loadup-pay` 中 `prometheus.io/scrape=true` 的 Pod，端口取
  `prometheus.io/port`，路径取 `prometheus.io/path`，并保留容器端口名为 `http` 的目标。
- **kube-system 核心指标**：每个节点抓一次 kubelet `/metrics` 和 `/metrics/cadvisor`；
  cAdvisor 只保留 `namespace=loadup-pay|kube-system` 的容器指标，并保留不带 namespace
  的 `up` 等目标级序列。OrbStack 的 kubelet 当前只返回 `machine_*`，没有容器级序列，
  因此本地看不到 `container_*`，但 `up{job="cadvisor"}` 仍为 1；换到暴露 cAdvisor
  容器指标的运行时后，namespace 过滤即生效。
- **kube-state-metrics**：通过 `--namespaces=loadup-pay,kube-system` 只监听这两个命名空间，
  Alloy 直接抓取其 Service。
- **日志**：只读取 `/var/log/pods` 下 `loadup-pay_*` 与 `kube-system_*` 的日志文件，
  其余命名空间在 Alloy 中直接丢弃。

Prometheus 自身的 `scrape_configs` 为空，所有样本都经 Alloy `remote_write` 写入；
`values-prometheus.yaml` 关闭了 chart 自带的全部默认抓取任务。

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

先安装 Loki、Tempo、Prometheus、kube-state-metrics，再安装 Alloy；Alloy 依赖这些 Service。

## 验证

```bash
kubectl -n observability get pods
kubectl -n observability get svc
```

期望：每个组件至少 1 个 Pod 为 `Running`，Alloy 为 DaemonSet（单节点即 1 个 Pod）。

```bash
# Alloy UI：查看组件健康与抓取目标
kubectl -n observability port-forward svc/alloy 12345:12345

# Prometheus：确认远端写入样本已到达
kubectl -n observability port-forward svc/prometheus-server 9090:80
```

在 Prometheus 中执行：

```promql
up{job="loadup-pay"}            # 8 个已暴露 /actuator/prometheus 的应用
up{job="kubelet"}               # 单节点应为 1
up{job="cadvisor"}              # 单节点应为 1
up{job="kube-state-metrics"}    # 应为 1
sum by (namespace) (container_cpu_usage_seconds_total{namespace=~"loadup-pay|kube-system"})
```

`container_*` 在 OrbStack 上为空，原因见“抓取范围”。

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
三个数据源与业务看板均由 [values-grafana.yaml](values-grafana.yaml) provisioning 预置，Pod
重启后自动恢复。Loki 日志中的 `[traceId,spanId]` 可通过日志详情的 TraceID 链接跳到 Tempo；
Tempo 的 Trace 也能按 `traceId` 反查 `loadup-pay` 命名空间日志：数据源开启了 `customQuery`，
`Logs for this span` 使用 `{namespace="loadup-pay"} |= "<traceId>"`，而不是默认的
`service_name` / `namespace` 标签组合。

## 与应用对接

- 应用已声明 `prometheus.io/scrape=true`、`prometheus.io/port=8080`、
  `prometheus.io/path=/actuator/prometheus`，容器端口名为 `http`。
- 应用 Pod 的入站 NetworkPolicy 只允许 `observability` 中带
  `loadup.io/metrics-scraper=true` 标签的 Pod 访问 8080；Alloy 的 Pod 已带该标签。
- 应用通过 `loadup-components-observability` 传递引入 `spring-boot-starter-opentelemetry`，
  无需额外依赖；应用自身已关闭 OTLP 指标导出，指标继续走 Prometheus。
- `config/dev/common.env` 为全部应用统一开启链路导出：

  ```text
  MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT=http://alloy.observability.svc.cluster.local:4318/v1/traces
  MANAGEMENT_TRACING_SAMPLING_PROBABILITY=1.0
  ```

  修改 `common.env` 后需重新生成 `<app>-config` ConfigMap 并滚动应用 Pod；镜像本身无需改动。
- test/prod 未设置导出端点；对接远端 Collector 时在对应环境的 `common.env` 覆盖同一个变量即可。

## 本地限制

- 全部组件单副本、无高可用；节点或 Pod 重启后指标、日志、链路数据丢失。
- Grafana 的 sqlite 也在 `emptyDir` 中，Pod 重建后登录会话失效，需要重新登录。
- `readOnlyRootFilesystem` 下 Loki 与 Tempo 的数据目录由 `emptyDir` 显式挂载。
- Alloy 同时挂载宿主 `/var/log` 与 `/var/lib/docker/containers`；后者用于解析
  `/var/log/pods/*/*/*.log` 指向容器运行时日志的符号链接。
- kubelet 抓取使用 `insecure_skip_verify` 适配本地自签证书，仅限本地使用。
- 不部署 Alertmanager、Prometheus 规则或通知通道；`../payment-recovery-alerts.yml`
  仍为独立的规则源码，未接入本栈。

## 卸载

```bash
helm -n observability uninstall alloy prometheus kube-state-metrics loki tempo grafana
kubectl delete namespace observability
```

删除命名空间会一并删除 `emptyDir` 数据，不影响 `loadup-pay` 业务数据。

## 版本升级

版本集中记录在上表。升级时同步修改 `values-*.yaml` 中的兼容项，并重新执行安装命令；
`helm upgrade --install` 会原地更新。Alloy 的 River 配置以 `alloy.alloy` 为准。
