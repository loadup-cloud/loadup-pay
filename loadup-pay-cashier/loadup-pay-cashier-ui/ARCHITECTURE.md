# 收银台前端架构

[收银台架构](../ARCHITECTURE.md) · [接入](README.md)

本工程负责付款人页面的 React 渲染与浏览器交互，不持有商户配置、交易状态或渠道凭据。页面只访问同源 `/cashier-config.json`、`/api/collect/**` 和 `/api/cashier/**`，后端编排、OAuth 凭据兑换、安全过滤与 CSP 仍归 Cashier Bootstrap。网关路由保持 `/collect`、`/checkout` 入口不变，静态资源使用 `/assets/`。

## 代码边界

| 路径 | 职责 |
|---|---|
| `src/collect/CollectApp.tsx` | 静态码收款页 React 组件。校验 `merchantId`、恢复并校验待处理订单、处理微信 OAuth 回跳、校验金额、调用 `/api/collect/profile` 和 `/api/collect/checkout`，成功后跳转 `/checkout#...&collect=1` |
| `src/collect/collect.css` | 收款页样式，使用 `data-theme` 应用 `DEFAULT` 和 `COMPACT` 主题 |
| `src/checkout/CheckoutApp.tsx` | 订单收银台 React 视图。保留原有 DOM 标识、文案和控件绑定，通过 `flushSync` 保证自动拉起前 DOM 已更新 |
| `src/checkout/checkout-controller.ts` | 收银台状态机。解析并清理 URL fragment 中的敏感参数，恢复 `sessionStorage` 操作，串联摘要、发起、进度和恢复接口，管理轮询、页面可见性和原生拉起动作 |
| `src/checkout/checkout-core.ts` | 金额校验与格式化、订单与付款响应解析、操作持久化、恢复判定、跳转地址和原生调用快照等纯函数 |
| `src/checkout/checkout-bridge.ts` | 微信和支付宝原生 Bridge 的可用性、超时、取消与结果判定封装 |
| `tests/` | Vitest 用例，覆盖 `checkout-core` 和 `checkout-bridge` 的校验、金额边界、恢复和桥接结果 |

`CheckoutController` 只向 React 视图发布不可变 `CheckoutView` 快照，DOM 写入、点击触发和定时器调度通过 `CheckoutPorts` 与组件隔离。浏览器返回或桥接回调不视为支付成功，最终状态始终以服务端订单查询为准。

## 构建与宿主装配

Vite 多页构建生成两个 HTML 入口和带内容哈希的脚本与样式。宿主将 dist 复制到 classpath `static/`。Spring MVC 将 /collect 和 /checkout 映射到对应 HTML，Spring Boot 直接提供静态文件。收款页通过 /cashier-config.json 读取部署编号，配置和页面禁止缓存，带哈希的资源缓存一年。页面不包含内联脚本、内联样式或外部脚本依赖，符合宿主下发的 CSP。前端不得记录或暴露订单令牌、授权码、支付链接、付款人标识、密钥或支付动作；生产构建也不需要独立的 Node 运行时或前端容器。
