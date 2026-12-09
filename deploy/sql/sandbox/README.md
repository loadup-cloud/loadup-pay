# 支付宝沙箱清库初始化

这组 PostgreSQL SQL 复用 2026-12-09 通过业务接口创建的基础数据。先让各 Pay 应用用 Flyway 初始化空库，再导入 sandbox 数据。本目录独立于 Flyway。

| 数据库 | SQL | 内容 |
| --- | --- | --- |
| `loadup_authserver` | `oauth-clients.sql` | 调用方 OAuth 注册、沙箱商户客户端和 Admin 查询客户端。脚本从各应用配置读取 scope、从本地 Secret 文件读取调用凭证并即时做 BCrypt 散列 |
| `loadup_admin` | `admin.sql` | 开发用 `pay-sandbox-admin` 账号、组织、角色及交易查询权限 |
| `loadup_merchantcenter` | `merchantcenter.sql` | 商户 `PAY-ALIPAY-SANDBOX`、建单授权及防重记录 |
| `loadup_productcenter` | `productcenter.sql` | 已发布产品、组合、销售方案、商户合约及额度发布回执 |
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

各应用 `secret.env` 内的 `SERVICE_AUTH_CLIENT_SECRET` 应与运行中的 Secret 一致。Admin 密码和下单客户端 `alipay-sandbox` 的密钥首次生成后保存在配置目录下的 `admin/sandbox-admin-password`、`oauth2-server/sandbox-merchant-secret`，文件权限为 `0600`。清数据库时保留本地配置目录。重复导入会保留现有行和原凭证。只初始化 Admin 和服务 OAuth 客户端时使用 `--bootstrap-only`。

## 运行配置

- Admin 设置 `REALTIME_MERCHANT_ID=20261209010000000000000000000001`，并配置到交易网关的 TLS 信任和 `PAY_GATEWAY_BASE_URL`。这是种子中 `trade-query.default.realtime` 的商户范围。
- Acquire 的 `ACQUIRE_CHECKOUT_PAGE_URL` 指向实际托管收银台，本机为 `https://cashier.k8s.orb.local/checkout`。收银台启用 `ALIPAY` H5。
- Payment 使用支付宝沙箱网关，并挂载包含 `alipay-official-sandbox` 签名密钥的 KeyStore 和对应凭据文档。种子的绑定修订 ID 为 `20261209010000000000000000000002`。在 `loadup.modules.payment.channel-callback.endpoints.<endpointRef>` 配置该 ID 与 `channel=ALIPAY`。在 `loadup.payment.channel.alipay.notifications.notify-urls` 为该 ID 配置本次可公网访问的 `/api/acquire/channel-callbacks/<endpointRef>` 地址。更新后等待应用就绪。 [回调配置](../../CONFIGURATION.md#退款与渠道回调授权)
- 用 `alipay-sandbox` 申请 `pay:acquire:checkout pay:product:admit`，调用 `POST /api/acquire/checkout/create`。传商户 ID、`productScopeKey=alipay-sandbox`、新的商户订单号、`amountMinor=100`、`currency=CNY` 和商品描述。打开返回的收银台，完成沙箱付款，在 Admin 的「交易查询」按订单号验收。

## 2026-12-09 验收

- 独立 PostgreSQL 空库先执行当前建表脚本，再连续导入六份 SQL 两次。核对商户、合约、额度策略、渠道绑定、Admin 用户和 OAuth 客户端各一条，付款表为空。
- OrbStack 清库后用已重建的 `PAY-ALIPAY-SANDBOX` 商户和 `alipay-sandbox` 合约创建 ¥1.00 订单 `20261209010000000000000000010002`。支付宝沙箱付款成功，交易号为 `2026120922001490370509965806`。首次异步通知经 Acquire 转发，Payment 验签并返回 `HTTP 200 success`，订单自动更新为 `PAID`。
- Admin 前端使用 Vite 本地代理。通过该代理登录并调用订单详情接口查到同一笔 `PAID` 订单，已付 100 分。 [Admin 部署方式](../../../loadup-pay-admin/README.md#admin-前端部署)
