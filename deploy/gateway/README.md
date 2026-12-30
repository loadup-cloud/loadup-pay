# Pay Kubernetes 网关配置

本地 Helm chart 为 Pay 发布交易入口，可独立配置 Admin 管理域名。仓库锁定的控制器及 Gateway API 版本见 [versions.env](versions.env)。 [路由与治理](ARCHITECTURE.md)

## 选择入口模式

| 场景 | 配置 | 实际行为 |
| --- | --- | --- |
| 只配交易域名 | `hostname`、`tlsSecret.name` | 除交易路径外，模板还会挂载部分 Admin POST 路由，发布前须审查暴露范围 |
| 独立管理域名 | 再设 `admin.hostname`、`admin.tlsSecretName` | 两个域名必须不同。管理页面和 API 使用独立 HTTPS 监听器，交易域名移除上述 Admin 路由 |
| 限制管理来源 | 在独立管理域名下设置 `admin.allowedCIDRs` | 非空时生成默认拒绝的 SecurityPolicy。空数组不限制来源，独立域名本身不保证私网隔离 |

在 [values.yaml](values.yaml) 之外维护环境覆盖文件。以下示例保存为 `pay-gateway-values.yaml`，替换两个域名、证书名称和经核准的实际来源网段。证书和私钥只放在 Kubernetes TLS Secret 中。

```yaml
hostname: pay.example.com
tlsSecret:
  name: pay-public-tls
admin:
  hostname: admin.example.com
  tlsSecretName: pay-admin-tls
  allowedCIDRs:
    - "192.0.2.0/24"
proxy:
  replicas: 2
requestsPerSecond: 100
```

示例网段仅供文档演示。检查负载均衡器转发后 Envoy 实际识别的源地址，再从允许和拒绝的网络分别验证。代理副本范围 1–10，交易路由限流值范围 1–10000，按每条路由、每个代理副本计算。扩容会改变总体可承载请求量，不能用该值保证全局额度。参见[参数约束](values.schema.json)。

## 平台安装与权限

控制器、CRD、GatewayClass 属于平台管理，不打包进 Java SDK。下列命令供有权限的发布者审查后执行。
示例中的控制器 release 为 `envoy-gateway-system/eg`，Pay chart release 为 `loadup-pay/loadup-pay-gateway`。使用现有集群时，先核对目标 context、共享 CRD 的版本、所有者和现有 release。

```bash
# 在 loadup-pay 根目录核对本地客户端和目标集群版本。
kubectl --context orbstack version
source deploy/gateway/versions.env
mkdir -p deploy/gateway/rendered

# 分离安装 Standard channel 的 Gateway API 和 Envoy 扩展 CRD。
helm template eg-crds oci://docker.io/envoyproxy/gateway-crds-helm \
  --version "$ENVOY_GATEWAY_VERSION" \
  --set crds.gatewayAPI.enabled=true --set crds.gatewayAPI.channel=standard \
  --set crds.envoyGateway.enabled=true > deploy/gateway/rendered/crds.yaml

# 审查渲染结果后由平台发布者执行。
kubectl --context orbstack apply --server-side -f deploy/gateway/rendered/crds.yaml
helm upgrade --install eg oci://docker.io/envoyproxy/gateway-helm \
  --version "$ENVOY_GATEWAY_VERSION" --namespace envoy-gateway-system \
  --create-namespace --set crds.enabled=false --skip-crds --kube-context orbstack --wait --timeout 5m
```

使用官方 chart 的 RBAC，不给业务 Pod 增加 Kubernetes API 权限。业务清单已关闭 ServiceAccount token 自动挂载。
单独管理 CRD 与 chart-templated safe-upgrades policy 的规则见 [官方 Helm 安装说明](https://gateway.envoyproxy.io/v1.9/install/install-helm/)。
本版本的 CRD 通过 chart dependency 管理，单独使用 --skip-crds 不足以禁用该 dependency；复用已有兼容 CRD 时显式设置 crds.enabled=false。
云平台拥有兼容 CRD 时遵循该分支的 safeUpgradePolicy 设置；不要把 --skip-crds 当成禁用所有集群级 chart 资源。

## Pay 入口配置

本目录是只包含原生 Gateway API/Envoy 扩展资源的本地 Helm chart，不包含控制器、业务镜像或证书数据。
先按 [配置发布说明](../README.md) 准备应用与 namespace，再准备有效的 TLS Secret、域名和 LoadBalancer。

```bash
helm template loadup-pay-gateway ./deploy/gateway --namespace loadup-pay \
  --kube-version 1.36.5 --set-string hostname=pay.example.com \
  --set-string tlsSecret.name=loadup-pay-public-tls > deploy/gateway/rendered/pay.yaml

# 审查配置及证书引用后，由发布者执行。
helm upgrade --install loadup-pay-gateway ./deploy/gateway --namespace loadup-pay \
  --set-string hostname=pay.example.com --set-string tlsSecret.name=loadup-pay-public-tls \
  --kube-context orbstack --wait --timeout 5m
```

hostname 和 tlsSecret.name 必填，示例域名不能代替实际 DNS/证书。HTTPS 443 终止 TLS；HTTP 80 只返回 308 HTTPS 重定向，不转发业务。
调用方和渠道通知地址直接配置 HTTPS，不依靠金融客户端跟随重定向。默认两个代理副本；参数 proxy.replicas 不代表跨节点高可用已经验收。
Gateway/Route 位于 loadup-pay，代理采用默认 envoy-gateway-system namespace 和非 mergeGateways 模式；改变这些部署条件必须同步网络策略。

TLS Secret 默认同 namespace，无需 ReferenceGrant。指定 tlsSecret.namespace 时，仅跨 namespace 场景创建该 namespace 中的 ReferenceGrant，
授权来自 loadup-pay 的 Gateway 读取指定 Secret 名称；目标 namespace 和证书由平台先准备。原生 Grant 不支持限定来源 Gateway 名称，因此写 Gateway 的权限必须受控。
没有跨 namespace 后端 Service 引用，也没有宽泛的 Secret 授权。

## 用环境文件发布双域名

以下命令与前面的单域名示例二选一。先安装平台依赖并准备同名 Service。每次更新都传完整环境文件，避免遗漏管理域名导致路由模式变化。

```bash
export KUBE_CONTEXT="${KUBE_CONTEXT:?请指定目标集群}"
mkdir -p deploy/gateway/rendered
helm template loadup-pay-gateway ./deploy/gateway -n loadup-pay \
  -f pay-gateway-values.yaml > deploy/gateway/rendered/pay.yaml
kubectl --context "$KUBE_CONTEXT" apply --dry-run=server -f deploy/gateway/rendered/pay.yaml
```

核对渲染清单中的监听域名、证书引用、HTTPRoute、限流和来源策略。检查两个域名的 DNS 都指向预期负载均衡器，管理证书位于 `loadup-pay`。确认无误后执行发布。

```bash
helm --kube-context "$KUBE_CONTEXT" -n loadup-pay upgrade --install loadup-pay-gateway \
  ./deploy/gateway -f pay-gateway-values.yaml --wait --timeout 5m
kubectl --context "$KUBE_CONTEXT" get gatewayclass loadup-pay-envoy -o yaml
kubectl --context "$KUBE_CONTEXT" -n loadup-pay describe gateway loadup-pay
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get httproute -o yaml
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get backendtrafficpolicy,securitypolicy
```

## OrbStack 本地域名

管理端使用 `https://admin.k8s.orb.local/trades`，收银台使用 `https://cashier.k8s.orb.local/checkout`。OrbStack 解析原生域名并为浏览器连接签发 HTTPS 证书。管理端和收银台通过各自的虚拟主机路由。 [OrbStack Kubernetes 网络](https://docs.orbstack.dev/kubernetes/#loadbalancer-ingress)

OrbStack 的 HTTPS 代理通过 443 转发到 Envoy。Envoy 使用 `loadup-pay-native-upstream-tls` 加密这段连接，证书 SAN 包含两个域名。这个证书只用于 Kubernetes 部署。浏览器使用 OrbStack 签发的证书，本机系统已信任 OrbStack 开发 CA 时即可访问。

```sh
kubectl --context orbstack -n loadup-pay create secret tls loadup-pay-native-upstream-tls \
  --cert=deploy/local-config/dev-orbstack/gateway/k8s.orb.local/gateway-upstream.crt \
  --key=deploy/local-config/dev-orbstack/gateway/k8s.orb.local/gateway-upstream.key

helm --kube-context orbstack -n loadup-pay upgrade --install loadup-pay-gateway ./deploy/gateway \
  -f deploy/gateway/values-local.yaml

curl --noproxy '*' https://admin.k8s.orb.local/trades
curl --noproxy '*' https://cashier.k8s.orb.local/checkout
```

集群内 OrbStack 将原生域名解析到 Envoy LoadBalancer。Admin 的操作员交易查询通过集群内部 Service DNS 直接调用 Realtime，不经过 Gateway；Acquire 设置 `ACQUIRE_CHECKOUT_PAGE_URL=https://cashier.k8s.orb.local/checkout`。支付宝沙箱异步通知另用渠道可访问的公网 HTTPS 地址。 [渠道回调配置](../config/README.md#退款与渠道回调授权)

## 升级与验证

升级前核对目标集群的 CRD 和控制器兼容性，归档 values、清单及 Helm revision。使用渲染结果核对主机名、端口、后端和证书引用；发布后检查 GatewayClass Accepted、Gateway Programmed、HTTPRoute Accepted/ResolvedRefs 及策略状态。换证后验证真实 TLS 握手。Helm 回退工作负载之前，先确认旧控制器能读取当前共享 CRD。

以实际环境的探针和业务流量验证路由、JWT、回调原文、超时、限流和 NetworkPolicy。 [发布验证](../README.md#发布验证)

## 故障定位与回退

| 现象 | 优先检查 |
| --- | --- |
| Gateway 无地址或未 Programmed | GatewayClass 控制器、Envoy 服务和 LoadBalancer 分配事件 |
| HTTPS 握手失败 | 域名是否匹配证书、证书链与到期时间、Secret 命名空间和跨域 ReferenceGrant |
| 404 或路由未接受 | 核对 HTTPRoute 的 parentRefs、sectionName、hostname、方法及精确路径。浏览器 GET 不能验证 POST 路由 |
| 403 或 429 | 分别核对来源网段、应用身份与授权、各代理副本限流指标 |
| 503 或超时 | 查 ResolvedRefs、后端 Service 8080、EndpointSlice 就绪地址及应用入站策略，不为付款请求开启自动重试 |

验证交易域名的 HTTP 重定向和 HTTPS 页面，确认内部 API、Actuator 没有被映射到内部服务。渠道通知应在受控环境验证原始报文、验签和 ACK。网关健康无法证明回调处理成功。

用 `helm --kube-context "$KUBE_CONTEXT" -n loadup-pay history loadup-pay-gateway` 找到已验收版本。确认旧证书、服务和路由仍然可用后，将 `REVISION` 设为目标编号再执行以下命令。回退后重新检查两个域名的路由和来源限制，单独核对外部 DNS、证书和平台 CRD。

```bash
helm --kube-context "$KUBE_CONTEXT" -n loadup-pay rollback loadup-pay-gateway \
  "${REVISION:?请指定已验收的版本号}" --wait --timeout 5m
```
