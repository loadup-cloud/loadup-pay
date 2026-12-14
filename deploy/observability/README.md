# 本地观测组件部署

观测栈用于本地 Kubernetes 排障，统一部署在 `observability` 命名空间。Alloy 以 DaemonSet 运行，存储和查询组件使用单副本。 [信号链路与运行边界](ARCHITECTURE.md)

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
up{job="loadup-pay"}            # 共八个声明抓取注解的应用，滚动时可能各有多个 Pod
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
三个数据源与业务看板均由 [values-grafana.yaml](values-grafana.yaml) provisioning 预置，Grafana Pod 重建时重新加载这些预置配置。Loki 日志中的 `[traceId,spanId]` 可通过日志详情的 TraceID 链接跳到 Tempo；
Tempo 的 `Logs for this span` 按 trace ID 查询 `loadup-pay` 命名空间日志。实际链路应在产生一条应用请求后通过 Grafana Explore 核对。

## 应用配置

Kubernetes 环境通过 `common.env` 设置 `METRICS_ENABLED=true`。单独运行支持 Prometheus 的应用时，可设置此变量并访问 `/actuator/prometheus`。当前八个应用声明 Prometheus 抓取注解。OAuth2 Server 的 Actuator 配置暴露健康检查。

dev 通过 [公共配置](../config/dev/common.env) 将链路发往 Alloy 的 OTLP HTTP 入口，并以 1.0 的概率采样。test/prod 当前未配置导出端点。修改环境变量后按新版本 ConfigMap 滚动发布。

```text
MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT=http://alloy.observability.svc.cluster.local:4318/v1/traces
MANAGEMENT_TRACING_SAMPLING_PROBABILITY=1.0
```

## Payment 恢复规则

[Prometheus 规则](../payment-recovery-alerts.yml) 和 [promtool 用例](../payment-recovery-alerts-test.yml) 独立维护。本地 Helm 栈不加载这些规则，也未部署 Alertmanager。规则接入前可在 Pay 仓库根目录执行：

```bash
promtool test rules deploy/payment-recovery-alerts-test.yml
```

库存采样通过 `PAYMENT_RECOVERY_INVENTORY_ENABLED` 和可信部署范围显式启用。实际部署验收需核对 exporter 指标名、规则触发与恢复、多副本结果和通知流向。 [Payment 查证与指标](../../loadup-pay-payment/ARCHITECTURE.md#存量观测与升级查证)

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

在原 Helm 命令末尾追加 `-f /tmp/payment-drill.yaml`。确认 Prometheus 规则页加载 loadup-payment-recovery，Alertmanager 按应用和告警类型分组。先停采再恢复，核对通知接收器的 firing 和 resolved 时间，另以模拟渠道构造 UNKNOWN 并核对同一业务结果。测试和生产配置要求 0 < 采样间隔 < 复核时间 < 紧急时间。

### Payment 单副本失联

LoadUpPaymentRecoveryPodMissing 以 kube-state-metrics 的 Ready Pod 为基准，按 namespace 和 pod 比对 Payment 的 up 序列。目标存在且抓取失败由 TargetDown 处理。独立采集源不可用时检查 DiscoveryUnavailable。上线前核对实际标签与 Deployment 名称。在隔离环境移除一个就绪副本的抓取目标，保留另一副本，持续超过五分钟后恢复，核对触发和恢复消息。
