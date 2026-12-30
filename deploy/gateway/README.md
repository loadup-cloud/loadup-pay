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

安装 scripts/requirements.txt 中的依赖并准备 Helm、kubectl 和 curl。脚本默认只渲染，核对每个 Gateway、代理、后端、管理来源和应用 NetworkPolicy。只有传入目标 context 才会等待共享类就绪、执行服务端 dry-run 并升级业务 Helm release。升级后脚本等待当前 generation 的 Gateway、Listener、路由和策略就绪，超时会报告未通过的资源。默认只发布四个业务 Gateway。OrbStack 还会发布独立的平台入口，应用部署仍单独执行。

```bash
mkdir -p deploy/gateway/rendered
python3 scripts/gateway.py pay-gateway-values.yaml > deploy/gateway/rendered/pay.yaml
python3 scripts/gateway.py pay-gateway-values.yaml --apply-context "${KUBE_CONTEXT:?请指定集群}"
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get gateway,httproute,envoyproxy
kubectl --context "$KUBE_CONTEXT" -n loadup-pay get clienttrafficpolicy,backendtrafficpolicy,securitypolicy
```

验收 Gateway Programmed、HTTPRoute Accepted/ResolvedRefs 和各策略状态。核对各代理 Pod 标签与 NetworkPolicy、TLS、管理来源允许与拒绝、错误域名和错误方法拒绝、内部接口不可达。渠道验签与交易需在授权环境单独验收。

## OrbStack 本地域名

[本地配置](values-local.yaml) 设置 `orbStackEdge: true`，仅允许使用 orbstack context。脚本用同一份配置先对两个 Chart 做服务端 dry-run，再依次升级 `loadup-pay-gateway` 和 [loadup-edge](../platform/edge/Chart.yaml)，两者均在 loadup-pay 命名空间。业务 Chart 管理四个 ClusterIP 网关和代理入站策略，平台 Chart 管理共享 LoadBalancer、TLSRoute、TCPRoute、Admin 上游策略及 ReferenceGrant。无需单独维护 Envoy 镜像或启动配置。

先按平台安装步骤准备共享类，确认集群提供 Gateway API v1 的 TLSRoute、TCPRoute 和 ReferenceGrant，发布身份能在 envoy-gateway-system 创建授权与网络策略。单节点 80/443 由 loadup-edge 使用。浏览器使用 OrbStack 证书，上游业务网关证书覆盖四个 SAN。Admin 默认只信任本机来源 192.168.194.1/32，按实际网络核对，不能把 Edge 或 ServiceLB 的地址加入白名单。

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


### 本地验收与故障定位

脚本会等待五个 Gateway、监听器和策略的当前版本生效，核对 Edge 挂载四条 TLSRoute 和一条 TCPRoute，再探测四个 HTTPS 域名。Admin 与 Cashier 页面应返回 200。商户订单详情缺少租户头，回调缺少有效报文，预期均为 400。这些探测不发起交易。首次启动时 ServiceLB 可能尚未保留源地址，脚本有限重试。持续失败时检查以下资源。

```sh
kubectl --context orbstack -n loadup-pay get gateway,tlsroute,tcproute,httproute
kubectl --context orbstack -n envoy-gateway-system get svc,referencegrant,networkpolicy
kubectl --context orbstack -n envoy-gateway-system logs -l gateway.envoyproxy.io/owning-gateway-name=loadup-pay-admin -c envoy --tail=20
curl --noproxy '*' -sS -D - -o /dev/null http://cashier.k8s.orb.local/checkout
```

检查 308 的 Location 和管理日志中的 client、peer。前者应为客户端来源，后者应为 Edge Pod IP。非可信 Pod 经 Edge 访问管理端应返回 403，直接访问业务代理端口应无法建立连接。应用层 8080 的授权表见 [网络策略](../ARCHITECTURE.md#http-入站网络策略)。

两个 Helm release 独立记录 revision，跨 release 操作不具备原子性。回退时先核对对应版本的 Service 名称、PROXY 协议与来源策略，再同步恢复配套版本。停用本地共享入口时先卸载 loadup-edge，随后使用独立入口配置重新发布业务网关；仅切换 values 不会删除另一个 release。
