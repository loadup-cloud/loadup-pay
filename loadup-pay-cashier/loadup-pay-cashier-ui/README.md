# 收银台前端

[收银台](../README.md) · [架构](ARCHITECTURE.md)

`loadup-pay-cashier-ui` 是收银台页面的独立前端工程，使用 React、Vite 和 TypeScript。工程位于 `loadup-pay-cashier` 目录内，但不是 Maven 模块，也不单独发布前端容器；构建产物打包进 [Cashier Bootstrap](../loadup-pay-cashier-bootstrap/README.md) 的可执行 JAR，保留 `/collect` 和 `/checkout` 两个页面入口。

## 本地开发

需要 Node `^22.13.0` 或 `>=24.0.0` 和 pnpm `10.34.9`。

```bash
cd loadup-pay-cashier/loadup-pay-cashier-ui
pnpm install --frozen-lockfile
pnpm run dev
```

开发服务器监听 `127.0.0.1:15174`，将 `/collect` 和 `/checkout` 分别映射到 `collect.html` 和 `checkout.html`，并将 `/cashier-config.json` 和 `/api` 代理到默认的 `http://127.0.0.1:8091`。

| 变量 | 默认值 | 用途 |
|---|---|---|
| `LOADUP_CASHIER_API_TARGET` | `http://127.0.0.1:8091` | 开发代理目标 |

收款页从同源 `/cashier-config.json` 获取 deploymentCode，用于业务请求的 X-Tenant-Code。订单页继续从原始会话片段读取部署编号。

## 构建与测试

```bash
pnpm run lint
pnpm test
pnpm run build
```

`pnpm run build` 执行类型检查和一次 Vite 多页构建。两个入口为 `dist/collect.html` 和 `dist/checkout.html`。脚本、共享模块和样式位于 `dist/assets/`，文件名包含内容哈希。

`pnpm test` 使用 Vitest 运行收银台核心模块和桥接模块测试，并直接导入 TypeScript 源码。

## 打包进 Cashier Bootstrap

Maven 默认不执行 pnpm。手工构建前端并打包应用：

```bash
cd loadup-pay-cashier/loadup-pay-cashier-ui
pnpm install --frozen-lockfile
pnpm run build
cd ../..
mvnd --batch-mode clean verify -pl loadup-pay-cashier/loadup-pay-cashier-bootstrap -am \
  -Dcashier.ui.dist="$PWD/loadup-pay-cashier/loadup-pay-cashier-ui/dist"
```

传入 `cashier.ui.dist` 会激活 Bootstrap 的 `cashier-ui` Maven profile，将构建目录复制到可执行 JAR 的 `BOOT-INF/classes/static/`。发布构建脚本会自动完成上述步骤并检查页面引用和 JAR 内的全部构建资源：

```bash
python3 scripts/build.py cashier
```

可通过 `CASHIER_FRONTEND_DIR` 指定其他前端检出目录。初期页面资源只随 Bootstrap JAR 发布，不单独部署前端容器。
