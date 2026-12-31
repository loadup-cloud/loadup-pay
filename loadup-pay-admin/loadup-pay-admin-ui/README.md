# LoadUp Pay Admin 前端

[应用架构](ARCHITECTURE.md) · [后端与部署](../README.md)

使用 Node.js 22.13+（22.x）或 24+ 和 pnpm 10.34.9。将 loadup-admin 和 loadup-pay 并列检出。从工作区根目录执行以下命令，无需启动普通版前端。

```sh
pnpm --dir loadup-admin install --frozen-lockfile
cd loadup-pay/loadup-pay-admin/loadup-pay-admin-ui
pnpm install --frozen-lockfile
pnpm dev
```

打开 http://127.0.0.1:5174/ 。开发代理默认连接本地 OrbStack 的 https://admin.k8s.orb.local，仅对此本地域名跳过自签证书校验。使用端口转发时在本目录的 .env.local 设置 `LOADUP_API_TARGET=http://127.0.0.1:18080`。开发部署代码由 VITE_LOADUP_TENANT_CODE 指定，默认 local。

执行 `pnpm run build` 生成独立 dist。生产环境由 Admin BFF 提供 /admin-config.json 与 /api。

## 收款管理

### 门店收款

在「收款管理 → 门店配置」按已签约产品打开「门店收款」。使用 merchant:read 查询方案、查看二维码，使用 merchant:write 新增门店、停启及分配已发布的方案。保存后仅影响新订单。旧 merchantId 静态码需要重新生成。

### 渠道账户与收款方案

在「收款管理」查询商户后，打开「渠道账户与收款方案」。可在签约前完成账户和方案配置。

1. 在渠道商户账户页新增微信、支付宝或银联账户。填入实际渠道身份、已部署的凭证引用和版本，选择已开通方式，确认发布。更新账户须重新填写身份和凭证引用，暂停的账户可发布新版本恢复，永久撤销后编码不可复用。
2. 在收款方案页填写名称，从启用账户中逐条选择支付方式。按优先顺序排列，可复制已发布方案再编辑。编辑内容仅保留在当前页面，发布后生成独立版本。
3. 在产品行打开门店收款，选择商户默认或具体门店，选「指定方案」。按名称搜索并查看渠道顺序后保存。相同名称以版本短码区分。发布新方案不会自动切换已分配门店。

查询需要 merchant:read。管理账户需要 merchant:binding:manage，发布方案需要 merchant:routing:publish，门店分配需要 merchant:write。服务端仍逐项检查权限。

## 业务菜单

| 菜单 | 路由 | 操作 |
|---|---|---|
| 商户管理 | `/merchants` | 商户查询、创建、资料维护、停启、签约和合约版本管理 |
| 产品与销售方案 | `/products` | 产品信息、销售方案、条件组和条件库的维护与发布 |
| 收款管理 | `/collections` | 渠道商户账户、收款方案、门店分配与静态码 |

商户管理与收款管理默认分页展示商户。名称、简称、省份、城市支持部分匹配，商户 ID、编码、类型、行业、国家代码和状态精确匹配。多个条件同时生效。签约从已发布销售方案中选择，产品维护使用独立入口。

### 静态收银台建单授权

具备 `pay:customer:manage` 的管理员在「收款管理 → 门店配置」查看、开通或撤销商户级建单授权。开通后 `cashier-static` 可为该商户各门店创建订单，退款权限独立管理。撤销按授权版本校验，失败后先刷新状态。

### 交易查询范围

在「交易查询」选择商户后可选其门店，点击「筛选交易」后，订单、支付、退款共享范围。「清除范围」清空两项条件。候选列表需要 `merchant:read`，具备交易查询权限的用户也可以直接输入名称片段、完整编码或 ID。详情展示订单归属、收款方案及渠道账户版本 ID。
