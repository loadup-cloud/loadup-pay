# 支付宝沙箱清库初始化

这组 PostgreSQL SQL 提供通过业务接口创建的支付宝沙箱基础数据。先让各 Pay 应用用 Flyway 初始化空库，再导入 sandbox 数据。本目录独立于 Flyway。

| 数据库 | SQL | 内容 |
| --- | --- | --- |
| `loadup_authserver` | `oauth-clients.sql` | 各调用方 OAuth 注册和沙箱商户客户端。脚本从各应用配置读取 scope、从本地 Secret 文件读取调用凭证并即时做 BCrypt 散列 |
| `loadup_admin` | `admin.sql` | 开发用 `pay-sandbox-admin` 账号、组织、角色及交易查询权限 |
| `loadup_merchantcenter` | `merchantcenter.sql` | 商户 `PAY-ALIPAY-SANDBOX`、建单授权、防重记录、商户合约和额度回执 |
| `loadup_productcenter` | `productcenter.sql` | 已发布条件、条件组、产品和销售方案 |
| `loadup_limitcenter` | `limitcenter.sql` | 已激活的原额度策略、规则和运行配置 |
| `loadup_payment` | `payment.sql` | 支付宝直连 H5 绑定、渠道路由和发布回执 |

种子保留业务引用 ID、相关创建号段和已提交的业务快照。订单、付款、退款、限额使用流水和队列任务会在运行时生成。私钥、买家登录资料、客户端明文密码和临时回调地址都存放在部署环境。

## 导入

从 `loadup-pay` 根目录执行。使用已安装 `scripts/requirements.txt` 的 Python 环境。命令需要 Docker、PostgreSQL 容器和 `htpasswd`。

```sh
python3 -m venv deploy/local-config/.venv
deploy/local-config/.venv/bin/python -m pip install -r scripts/requirements.txt
deploy/local-config/.venv/bin/python deploy/sql/sandbox/seed.py \
  --config-dir deploy/local-config/dev-orbstack \
  --postgres-container postgres
```

各应用 `secret.env` 内的 `SERVICE_AUTH_CLIENT_SECRET` 应与运行中的 Secret 一致。Admin 密码和下单客户端 `alipay-sandbox` 的密钥首次生成后保存在配置目录下的 `admin/sandbox-admin-password`、`oauth2-server/sandbox-merchant-secret`，文件权限为 `0600`。清数据库时保留本地配置目录。重复导入保留原凭证。仅当原始沙箱商户注册、身份和旧三项权限完全匹配时，补齐直连权限，手工修改过的权限不覆盖。只初始化 Admin 和服务 OAuth 客户端时使用 `--bootstrap-only`。

## 运行配置

- Admin 的交易查询使用 `admin.default.realtime` SERVICE 注册，经集群内 Realtime Service 内部接口 `/api/internal/v1/realtime/trades/**` 调用，受 UPMS 的 `pay:realtime:trade:read` 权限控制，不绑定固定商户；无需配置网关地址或 TLS 信任。
- Acquire 的 `ACQUIRE_CHECKOUT_PAGE_URL` 指向实际托管收银台，本机为 `https://cashier.k8s.orb.local/checkout`；Admin 和 Cashier 的 `CASHIER_PUBLIC_ORIGIN` 使用同源 `https://cashier.k8s.orb.local`，其中 Cashier 还用于固定微信 OAuth 回跳。沙箱合约启用 `checkout.staticQr.enabled` 和 `ALIPAY` H5，在商户 `20261209010000000000000000000001` 的「门店收款」保存方案 `alipay-sandbox-h5`，使用生成的 codeId 链接。Cashier、Acquire、MerchantCenter 的 `STATIC_QR_PRODUCT_ID` 均配置为 `alipay-sandbox`。
- Payment 使用支付宝沙箱网关，并挂载包含 `alipay-official-sandbox` 签名密钥的 KeyStore 和对应凭据文档。种子的绑定修订 ID 为 `20261209010000000000000000000002`。在 `loadup.modules.payment.channel-callback.endpoints.<endpointRef>` 配置该 ID 与 `channel=ALIPAY`。在 `loadup.payment.channel.alipay.notifications.notify-urls` 为该 ID 配置独立回调域名上可公网访问的 `/api/acquire/channel-callbacks/<endpointRef>` 地址。更新后等待应用就绪。 [回调配置](../../config/README.md#退款与渠道回调授权)
- 用 `alipay-sandbox` 申请 `pay:acquire:checkout pay:product:admit`，调用 `POST /api/acquire/checkout/create`。传商户 ID、`productId=alipay-sandbox`、新的商户订单号、`amountMinor=100`、`currency=CNY` 和商品描述。打开返回的收银台，完成沙箱付款，在 Admin 的「交易查询」按订单号验收。

## 直连与回调验收

- 商户 API 通过 `https://api.k8s.orb.local` 调用，带 `X-Tenant-Code: local` 和商户 Bearer 令牌。直连申请 `pay:acquire:create pay:acquire:read pay:acquire:payment:start pay:acquire:payment:recover pay:product:admit`。调用 `POST /api/acquire/payments/direct-pay`，在创单字段上增加固定的 `actionKey`、`firstPaymentAmountMinor=100` 和 `choice={"channel":"ALIPAY","method":"H5"}`。首响应可能尚无支付动作，沿用原商户单号、动作键和参数恢复，不生成第二笔付款。
- 通过 `POST /api/acquire/orders/detail` 传 `{"id":"订单号"}` 核对原单。确认付款后用 `pay:acquire:refund:create` 请求 `POST /api/acquire/refunds/create`，带 `orderId`、独立且固定的 `merchantRefundNo`、`amountMinor` 和 `reasonCode=CUSTOMER_REQUEST`。
- OrbStack 回调入口为 `https://callback.k8s.orb.local/api/acquire/channel-callbacks/alipay-sandbox`。接收官方通知要使用覆盖支付、退款及渠道重试周期的固定公网 HTTPS 地址，只转发该路径的表单 POST，保留原始报文。自动轮换的临时域名可能导致旧单通知无法送达，改动本地配置不能更新已提交给渠道的通知地址。付款前配置 Payment 的 notify URL，结束后恢复本地域名并关闭隧道。不要使用收银台域名。
- 支付宝全额退款可能在原交易通知路径发送 `TRADE_CLOSED`。核对通知的 `out_trade_no` 和 `out_biz_no`、网关路由、验签及原生 ACK。已成功付款不因迟到通知再次入账或改成关闭。退款终态以按原退款号的签名查单为准，核对退款执行与主单均成功、累计付款保持不变、退款预占清零。

## 验证导入和交易

- 导入后确认商户、合约、额度策略、渠道绑定、Admin 账号及 OAuth 客户端齐备。再次导入可核对重复执行是否保留原凭证和已有记录。
- 发起新的沙箱订单，确认通知经 Acquire 转发，Payment 验签并返回渠道原生成功 ACK，订单更新为 `PAID`。在 Admin 交易查询中按订单号核对状态和付款金额。
- 验证退款时使用独立商户退款号，检查退款主单、累计已退、预占以及可退余额。可用同一请求重放验证幂等，再分别核对金额冲突、超额退款和商户令牌越商户查询。 [Acquire 退款接入](../../../loadup-pay-acquire/README.md#退款接入) · [Realtime 退款查询](../../../loadup-pay-realtime/README.md#退款查询)

### 未付款到期验收

新种子的 `order.unpaidAction` 为 `CLOSE`。已有种子因防重不会被覆盖，需同步更新沙箱产品、合约快照及额度发布引用的快照摘要，保留历史订单冻结条款。创建两笔短有效期 H5 订单，取得跳转链接后不付款，等待截止时间、60 秒沙箱宽限和后台轮询。核对订单与付款为 `CLOSED`、付款分配为 `RELEASED`、实付和占用均为零，每笔只有一条额度释放回执，日、周、月和累计金额及次数占用恢复到建单前水平。详见 [支付宝沙箱 H5 到期关单](../../../loadup-pay-payment/ARCHITECTURE.md#支付宝沙箱-h5-到期关单)。

沙箱固定产品 ID 为 alipay-sandbox。初始化前准备 cashier/secret.env 的 SERVICE_AUTH_CLIENT_SECRET 和 CASHIER_STATIC_CLIENT_SECRET。seed.py 为 cashier-static 注册静态创单权限，merchantcenter.sql 只对沙箱商户授予 CREATE_ORDER。使用新空库脚本，不能直接用旧快照覆盖已有交易。

沙箱角色的账户管理和方案发布权限随 admin.sql 分配。请先确认 OAuth 注册包含最新 Admin 服务权限，登录后按沙箱商户查看已有账户。可从收款方案列表复制 alipay-sandbox-h5，改名发布，再在门店收款按名称选择。

沙箱角色通过 merchant-menu、product-menu、collection-menu 分别进入商户管理、产品与销售方案、收款管理。旧的 checkout-contract-menu 已移除。新菜单仅在数据库权限和角色分配生效后可用。
