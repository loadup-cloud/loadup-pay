# Gateway API 与 Envoy Gateway

本地 Helm chart 为 Pay 发布交易入口，可独立配置 Admin 管理域名。仓库锁定的控制器及 Gateway API 版本见 [versions.env](versions.env)。 [路由与治理](ARCHITECTURE.md)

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

## OrbStack 本地域名

管理端使用 `https://admin.k8s.orb.local/trades`，收银台使用 `https://cashier.k8s.orb.local/checkout`。OrbStack 解析原生域名并为浏览器连接签发 HTTPS 证书。管理端和收银台通过各自的虚拟主机路由。 [OrbStack Kubernetes 网络](https://docs.orbstack.dev/kubernetes/#loadbalancer-ingress)

OrbStack 的 HTTPS 代理通过 443 转发到 Envoy。Envoy 使用 `loadup-pay-native-upstream-tls` 加密这段连接，证书 SAN 包含两个域名。这个证书只用于 Kubernetes 部署和 Admin 的出站信任。浏览器使用 OrbStack 签发的证书，本机系统已信任 OrbStack 开发 CA 时即可访问。

```sh
kubectl --context orbstack -n loadup-pay create secret tls loadup-pay-native-upstream-tls \
  --cert=deploy/local-config/dev-orbstack/gateway/k8s.orb.local/gateway-upstream.crt \
  --key=deploy/local-config/dev-orbstack/gateway/k8s.orb.local/gateway-upstream.key

helm --kube-context orbstack -n loadup-pay upgrade --install loadup-pay-gateway ./deploy/gateway \
  -f deploy/gateway/values-local.yaml

curl --noproxy '*' https://admin.k8s.orb.local/trades
curl --noproxy '*' https://cashier.k8s.orb.local/checkout
```

集群内 OrbStack 将原生域名解析到 Envoy LoadBalancer。Admin 设置 `PAY_GATEWAY_BASE_URL=https://cashier.k8s.orb.local`，并在 `loadup-gateway` trust bundle 引用 Envoy 证书。Acquire 设置 `ACQUIRE_CHECKOUT_PAGE_URL=https://cashier.k8s.orb.local/checkout`。支付宝沙箱异步通知另用渠道可访问的公网 HTTPS 地址。 [渠道回调配置](../config/README.md#退款与渠道回调授权)

## 升级与验证

升级前核对目标集群的 CRD 和控制器兼容性，归档 values、清单及 Helm revision。使用渲染结果核对主机名、端口、后端和证书引用；发布后检查 GatewayClass Accepted、Gateway Programmed、HTTPRoute Accepted/ResolvedRefs 及策略状态。换证后验证真实 TLS 握手。Helm 回退工作负载之前，先确认旧控制器能读取当前共享 CRD。

以实际环境的探针和业务流量验证路由、JWT、回调原文、超时、限流和 NetworkPolicy。 [发布验证](../README.md#发布验证)
