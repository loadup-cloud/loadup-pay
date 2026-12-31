# Pay 观测架构

Grafana Alloy 以 DaemonSet 运行并采集指标、日志和链路。Prometheus、Loki 和 Tempo 分别存储三类信号，Grafana 通过预置数据源查询。 [安装与验证](README.md)

```mermaid
flowchart LR
    Actuator["Pay Actuator 指标"] --> Alloy
    K8s["kubelet / cAdvisor / kube-state-metrics"] --> Alloy
    App["Pay 与 Boot 组件事件"] --> PodLogs["容器标准输出"]
    App --> Files["Pod 独立目录下的滚动日志"]
    PodLogs --> Alloy
    OTLP["应用 OTLP 链路"] --> Alloy
    Alloy -->|remote_write| Prometheus
    Alloy -->|Loki push| Loki
    Alloy -->|OTLP gRPC| Tempo
    Prometheus --> Grafana
    Loki --> Grafana
    Tempo --> Grafana
```

## 采集范围

| 信号 | 配置与路径 |
| --- | --- |
| 应用指标 | Alloy 在 `loadup-pay` 发现处于 Running 且带 `prometheus.io/scrape=true` 的 Pod，筛选 `http` 容器端口，读取抓取端口和路径注解。当前模板使用 `8080/actuator/prometheus`，抓取任务名为 `loadup-pay`。抓取 relabel 写入 `namespace`、`cluster="local"` 与 `application`，满足恢复告警按组匹配和去重；多集群部署须替换为实际集群标识。 |
| 节点指标 | Alloy 从 Kubernetes 节点发现地址并抓取 kubelet `/metrics` 和 `/metrics/cadvisor`。cAdvisor 只保留 `loadup-pay`、`kube-system` 及无 namespace 的序列。节点级 `up` 与容器指标分别检查。 |
| 对象状态与服务自身指标 | kube-state-metrics 只监听这两个业务及系统命名空间。Alloy 抓取 kube-state-metrics 和 Prometheus 自身的 Service，统一远端写入 Prometheus，其中 kube-state-metrics 写入 `cluster="local"` 供单 Pod 失联告警与抓取目标同组匹配。Prometheus 的 chart 默认抓取任务均关闭。 |
| 日志 | Alloy 读取 `/var/log/pods` 下的 CRI 日志，兼容 Docker 包装。按路径保留 loadup-pay、loadup-boot 和 kube-system。应用 JSON 提取 application、component、log_type 和 level，保留 Pod、容器和命名空间，删除 filename。订单、任务、链路标识仅留正文。 |
| 链路 | Alloy 在 4317（gRPC）、4318（HTTP）接收 OTLP traces，经过批处理后通过 gRPC 写入 Tempo。Pay 应用的 OTLP 指标导出关闭。 |

[Alloy 采集定义](alloy.alloy) · [Alloy DaemonSet](values-alloy.yaml) · [Prometheus 存储](values-prometheus.yaml) · [kube-state-metrics](values-kube-state-metrics.yaml)

## 看板与信号关联

Grafana 启动时载入 Prometheus、Loki、Tempo 数据源与 `LoadUp Pay Metrics`、`LoadUp Component Logs` 看板。看板覆盖实例在线、HTTP QPS、5xx 比例、P95、JVM 堆、CPU、线程和 GC。付款终态及恢复结果应查业务证据和专用指标。

Loki 数据源从应用日志的 JSON `traceId` 正文提取 trace ID 并链接 Tempo。Tempo 使用 `namespace=~"loadup-pay|loadup-boot"` 和正文 trace ID 反查 Loki，trace ID 保留在日志正文。业务积压可通过任务队列按 `task_type` 的 pending/failed/oldest age 指标和 LimitCenter 预占采样指标查询，清单见 [积压监控清单](README.md#业务积压监控清单)。 [Grafana provisioning](values-grafana.yaml) · [Payment 恢复执行指标](../../loadup-pay-payment/ARCHITECTURE.md#恢复执行指标)

## 保留与部署边界

Prometheus、Loki、Tempo 和 Grafana 使用本地临时存储。Prometheus 配置 24 小时保留及 5 GiB `emptyDir`，Loki 配置 168 小时保留，Tempo 使用本地 block/WAL。Pod 重建丢失这些数据，Grafana 的配置随 provisioning 恢复。Alloy 的位置记录和 WAL 同样位于 Pod 临时卷。

应用指标通过集群内部 HTTP 提供。Pay 的 NetworkPolicy 通过 `observability` 命名空间和 `loadup.io/metrics-scraper=true` 标签允许采集。Alloy 使用 ServiceAccount 凭证访问 kubelet，本地抓取配置跳过 kubelet 证书校验，日志读取依赖宿主日志目录和容器运行时的文件路径。当前部署面向本地环境，外部告警通知需另行接入。 [Loki 存储](values-loki.yaml) · [Tempo 存储](values-tempo.yaml) · [Pay 入站策略](../ARCHITECTURE.md#http-入站网络策略)

## 请求与订单关联

TraceId 标识一次请求，Micrometer 在每个服务和执行边界建立子 Span。异步执行从任务保存的 traceparent 恢复上下文。订单号和支付单号用于跨独立请求的业务检索，不作为 Loki 标签或分布式追踪父标识。支付恢复任务从已锁定的支付记录恢复订单与支付标识，渠道回调在验签和身份核对后补充标识。
