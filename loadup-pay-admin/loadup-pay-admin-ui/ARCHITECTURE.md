# Pay 管理端架构

[启动说明](README.md) · [BFF](../ARCHITECTURE.md)

[入口](src/main.tsx) 使用 [产品配置](src/profile.ts) 和 [模块清单](src/modules.ts) 创建路由。Core 负责会话与路由守卫，System 提供认证、账号及系统管理，Inbox 仅开放个人消息。Pay 关闭匿名密码重置。工作台、商户、合约、收款和交易页面由本项目维护，业务菜单仍按 UPMS 授权。

三个公共包通过 pnpm link: 引用同级 loadup-admin/packages 下的源码。Vite 与 TypeScript 使用 loadup-source 条件，React 和路由等依赖由宿主统一解析。普通版和 Pay 分别安装、启动和生成 dist。

## 交易与收款

交易列表和详情按 Realtime 的 amountStatus 区分数据未齐、投影待核对和当前金额一致。缺少汇总时保留空值。

商户与收款菜单共用商户筛选列表。收款菜单按商户加载渠道账户，门店配置按已签约产品展示。/merchantmng/collections 下的 settings、rules 读取当前配置与方案顺序，store、assign 由 BFF 校验写权限。方案归属和规则由 Payment 返回，前端仅提交版本引用。静态码 URL 按分配 ID 获取，禁止在前端拼接商户 ID。

渠道配置按商户共享。账户与已发布方案从 Payment 按商户和游标分页读取。前端用账户编码和方式生成规则，不接收凭证明文。Admin BFF 根据名称和本次发布请求键构造不可变引用，门店保存后沿用该引用。账户发布、暂停、撤销均携带当前版本，未知结果先刷新，禁止自动重试。
