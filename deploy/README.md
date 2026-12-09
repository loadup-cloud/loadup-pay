# LoadUp Pay 指标与本地观测栈

指标链路：Spring Boot 应用 `/actuator/prometheus` → Grafana Alloy 抓取 → Prometheus（远端写入）→ Grafana。
日志链路：Alloy 读取 `loadup-pay`、`kube-system` Pod 日志 → Loki。
追踪链路：Alloy 接收 OTLP → Tempo。

本地观测栈（Alloy + Prometheus + kube-state-metrics + Loki + Tempo + Grafana）的单副本、无持久化部署、
抓取范围与安装命令见 [observability/README.md](observability/README.md)。

## 1. 应用

本地开发默认关闭指标注册及 Prometheus exporter，不向 localhost:4318 推送 OTLP metrics。
需要本地查看指标时，设置环境变量 `METRICS_ENABLED=true` 后重启应用。
`pay.yml` 已为八个业务 Deployment 设置此变量为 true 并声明抓取注解；`oauth2-server` 不抓取指标。

七个 bootstrap 与 `notificationcenter` 单模块均引入 `micrometer-registry-prometheus`，版本沿用 Spring Boot BOM，
开放 health 和 prometheus。统一附加 application 标签，启用 HTTP 延迟直方图用于 P95。
指标包含 Actuator 自动采集的 JVM、进程、HTTP 指标；支付成功率、订单金额等业务指标需要另行埋点，
HTTP 5xx 比例不代表支付失败率。

按项目现有方式重新构建应用镜像并更新部署。`pay.yml` 的 Pod 模板已声明：

```yaml
prometheus.io/scrape: "true"
prometheus.io/port: "8080"
prometheus.io/path: "/actuator/prometheus"
```

指标端口沿用 8080，容器端口名为 `http`。发布使用明确镜像标签与配置版本，按
[配置与发布](CONFIGURATION.md) 准备不可变配置和可变令牌 Secret。不要直接 apply `pay.yml`；它是渲染模板。

```bash
IMAGE_TAG=metrics-001 CONFIG_VERSION=cfg-001 SECRET_VERSION=sec-001 python3 loadup-pay/scripts/deploy.py all
kubectl -n loadup-pay port-forward service/payment 18080:8080
# 在另一个终端执行，应返回 Prometheus 文本格式，包含 application="payment"
curl -fsS http://localhost:18080/actuator/prometheus
```

指标端点无需业务 JWT，仅应通过集群内网访问；不要通过公网 Ingress 暴露 `/actuator/prometheus`。
各应用已提供入站 NetworkPolicy；采集器 Pod 使用 `loadup.io/metrics-scraper=true` 标签从 `observability`
访问 TCP 8080。Alloy 已带此标签，真实 CNI 隔离待验收，见 [网络策略](NETWORK_POLICY.md)。

## 2. 本地观测栈

采集、存储与界面统一放在 `observability/`，采用 Helm chart，单副本、`emptyDir`、无高可用。
抓取范围收窄为业务命名空间 `loadup-pay` 和 `kube-system` 核心端点，避免全集群无差别抓取。

安装、验证、卸载和版本锁定见 [observability/README.md](observability/README.md)。当前锁定版本：

| 组件 | Chart | 版本 |
| --- | --- | --- |
| Grafana Alloy | `grafana/alloy` | 1.16.0 |
| Prometheus | `prometheus-community/prometheus` | 31.0.2 |
| kube-state-metrics | `prometheus-community/kube-state-metrics` | 9.1.1 |
| Loki | `grafana/loki` | 7.7.0 |
| Tempo | `grafana/tempo` | 1.24.4 |
| Grafana | `grafana/grafana` | 10.5.15 |

Prometheus 只开启远端写入接收，`scrape_configs` 为空；服务发现、namespace 过滤和 cAdvisor 命名空间
过滤都在 Alloy 的 [alloy.alloy](observability/alloy.alloy) 中完成。Grafana 的 Prometheus、Loki、Tempo
数据源和业务看板都通过 [values-grafana.yaml](observability/values-grafana.yaml) provisioning 预置。

## 3. UNKNOWN 分级查证规则源码

[规则文件](payment-recovery-alerts.yml) 是独立 Prometheus groups/rules，非 Helm values 或 Kubernetes 清单；需后续显式通过
rule_files 加载，当前没有修改现有监控 release。
规则按本进程阈值、采样间隔及完整样本新鲜度判断 REVIEW/URGENT。
`kind=payment_closing` 表示仍待查证的关单，和 UNKNOWN 付款、子退款使用同一分级阈值。旧/未初始化库存单独告警。默认仍需显式启用
PAYMENT_RECOVERY_INVENTORY_ENABLED 和可信租户范围。
指标来源、运营 API 及限制见 [分级查证](../loadup-pay-payment/ARCHITECTURE.md)。本地观测栈不部署 Alertmanager、规则或通知通道。
[promtool 用例](payment-recovery-alerts-test.yml) 覆盖阈值与互斥、新鲜度/初始化、禁用和 target-down；可后续在 deploy 目录运行
promtool test rules payment-recovery-alerts-test.yml，本轮不执行。
exporter 实际名称、PromQL 匹配、规则触发/恢复、多副本重复与真实通知均待运行验收；本文不将规则源码视为已上线告警。
