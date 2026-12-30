# Pay 网关发布

从 Pay 仓库根执行。参见 [应用发布](../README.md) 和 [网关架构](ARCHITECTURE.md)。四个域名必须不同，每个 Gateway 有独立的 EnvoyProxy、TLS 引用和网络身份。

| 配置键 | Gateway | 后端 | 对外范围 |
| --- | --- | --- | --- |
| cashier | loadup-pay-cashier | cashier | 收银台、静态资源及会话 API，80 端口只做 308 跳转 |
| admin | loadup-pay-admin | admin | 管理页面和指定 API，默认 ClusterIP，强制来源限制 |
| api | loadup-pay-api | acquire | 商户订单、会话、付款、退款和通知查询 |
| callback | loadup-pay-callback | acquire | 支付和退款通知 |

## 环境配置

按 [默认参数](values.yaml) 创建外部覆盖文件 `pay-gateway-values.yaml`。以下示例需要替换域名、TLS Secret 及核准的管理来源。证书私钥只保存在集群 Secret 中。

```yaml
gateways:
  cashier:
    hostname: pay.example.com
    tlsSecretName: cashier-tls
  admin:
    hostname: admin.example.com
    tlsSecretName: admin-tls
    allowedCIDRs: ["192.0.2.0/24"]
  api:
    hostname: api.example.com
    tlsSecretName: api-tls
    traffic:
      refunds:
        localRps: 30
  callback:
    hostname: callback.example.com
    tlsSecretName: callback-tls
```

Admin 默认只提供集群内地址。需要办公网入口时配置 `serviceType: LoadBalancer` 和对应云厂商的内网 `annotations`，核对实际分配的地址、源 IP 保留和代理信任链。禁止把公共代理的出口地址当作办公网身份。空列表或全网 CIDR 无法通过发布脚本。收银台可用 `tlsNamespace` 引用外部 Secret，届时 Chart 在目标 namespace 创建只指向该 Secret 的 ReferenceGrant。其他证书放在 loadup-pay。

## 平台安装

控制器、CRD 和 GatewayClass 属于平台管理，不打包进 Java SDK。下列命令供有权限的发布者审查后执行。示例中的控制器 release 为 `envoy-gateway-system/eg`，Pay chart release 为 `loadup-pay/loadup-pay-gateway`。使用现有集群时，先核对目标 context、共享 CRD 的版本、所有者和现有 release。

```bash
# 在 loadup-pay 根目录核对本地客户端和目标集群版本。
kubectl --context orbstack version
source deploy/platform/envoy-gateway/versions.env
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
kubectl --context orbstack apply -f deploy/platform/envoy-gateway/gateway-class.yaml
```

使用官方 chart 的 RBAC，不给业务 Pod 增加 Kubernetes API 权限。业务清单已关闭 ServiceAccount token 自动挂载。单独管理 CRD 与 chart-templated safe-upgrades policy 的规则见 [官方 Helm 安装说明](https://gateway.envoyproxy.io/v1.9/install/install-helm/)。本版本 CRD 通过 chart dependency 管理，复用已有兼容 CRD 时显式设置 `crds.enabled=false`。

## 静态核对与发布

安装 scripts/requirements.txt 中的依赖并准备 Helm。脚本默认只渲染，核对每个 Gateway、代理、后端、管理来源和应用 NetworkPolicy。只有传入目标 context 才会等待共享类就绪、执行服务端 dry-run 并升级业务 Helm release。升级后脚本等待当前 generation 的 Gateway、Listener、路由和策略就绪，超时会报告未通过的资源。平台与应用仍分别发布。

```bash
mkdir -p deploy/gateway/rendered
python3 scripts/gateway.py pay-gateway-values.yaml > deploy/gateway/rendered/pay.yaml
python3 scripts/gateway.py pay-gateway-values.yaml --apply-context "${KUBE_CONTEXT:?请指定集群}"
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get gateway,httproute,envoyproxy
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get clienttrafficpolicy,backendtrafficpolicy,securitypolicy
```

### 旧版本切换与回退

旧版使用 Helm 管理的 loadup-pay-envoy，且已有 Gateway 的 gatewayClassName 可能无法原地更改。先归档旧 revision、域名、证书、网络策略和镜像，核对旧类没有其他使用方。安排维护窗口，在停止入口流量后由平台按变更流程退役旧 Gateway 和旧业务 release，确认旧类释放，再按新配置安装。不要直接复用旧 values。新装时先准备 namespace、证书和共享类，发布网关，然后同步发布 Cashier、Admin、Acquire 的 NetworkPolicy，后端就绪后再切 DNS。商户和渠道必须使用各自域名，收银台没有 Acquire 回退路由。

验收 Gateway Programmed、HTTPRoute Accepted/ResolvedRefs 和各策略状态。确认四组代理 Pod 标签与 NetworkPolicy 一致，分别核对 TLS、管理来源允许与拒绝、登录、收银台资源、错误域名和错误方法拒绝、内部接口不可达。渠道验签与交易需在授权环境单独验收。跨版本回退要同时恢复原 Chart、类、应用策略和 DNS，不能只退 Helm。保持共享平台类及 CRD 不动。

## OrbStack 本地域名

[本地配置](values-local.yaml) 启用 `orbStackSni`，仅允许使用 orbstack context。四个 Gateway 各有独立 ClusterIP 和一个代理副本。单节点的 80/443 由 pay-local-sni 独占，不能同时运行其他占用这两个宿主端口的 LoadBalancer。浏览器使用 OrbStack 证书，集群上游 TLS 证书覆盖四个 SAN。先按平台安装步骤准备共享类，确认本机管理来源为 192.168.194.1/32，变更时按实际情况调整。

初次安装或换证时执行下列命令。证书文件位于 Git 忽略目录，已部署环境可跳过生成步骤。完成网关安装后按 [应用发布](../README.md) 同步应用和网络策略，尤其是 Admin、Cashier、Acquire、Realtime 和 NotificationCenter。

```sh
umask 077
d=deploy/local-config/dev-orbstack/gateway/k8s.orb.local
mkdir -p "$d"
openssl req -x509 -newkey rsa:2048 -nodes -days 365 -subj '/CN=cashier.k8s.orb.local' \
  -addext 'subjectAltName=DNS:cashier.k8s.orb.local,DNS:admin.k8s.orb.local,DNS:api.k8s.orb.local,DNS:callback.k8s.orb.local' \
  -keyout "$d/pay-four.key" -out "$d/pay-four.crt"
kubectl --context orbstack -n loadup-pay create secret tls loadup-pay-four-tls \
  --cert="$d/pay-four.crt" --key="$d/pay-four.key" --dry-run=client -o yaml | \
  kubectl --context orbstack apply --server-side -f -

python3 scripts/gateway.py deploy/gateway/values-local.yaml --apply-context orbstack

curl --noproxy '*' https://admin.k8s.orb.local/trades
curl --noproxy '*' https://cashier.k8s.orb.local/checkout
# 未登录时应收到 Acquire 的 UNAUTHENTICATED，空回调应返回 400
curl --noproxy '*' -H 'X-Tenant-Code: local' -H 'Content-Type: application/json' -d '{}' https://api.k8s.orb.local/api/acquire/orders/detail
curl --noproxy '*' -i -X POST https://callback.k8s.orb.local/api/acquire/channel-callbacks/invalid-check
```

现有 TLS Secret 只有在证书包含全部所需 SAN 时才能复用，否则先重建 Secret。支付宝沙箱异步通知仍需渠道可访问的公网 HTTPS 地址，本地验证应通过受控隧道指向回调 Gateway。Admin 的操作员交易查询通过集群内部 Service DNS 调用 Realtime；Acquire 的 `ACQUIRE_CHECKOUT_PAGE_URL` 仍指向交易域名的 `/checkout`。 [渠道回调配置](../config/README.md#退款与渠道回调授权)
