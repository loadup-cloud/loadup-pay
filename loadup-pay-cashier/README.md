# Cashier 收银台

[Pay](../README.md) · [架构](ARCHITECTURE.md)

聚合坐标为 `io.github.loadup-cloud:loadup-pay-cashier`。模块包括 [入口契约](#loadup-pay-cashier-client)、[请求编排](#loadup-pay-cashier-service) 和 [网页宿主](#loadup-pay-cashier-bootstrap)。页面源码独立在 [收银台前端](loadup-pay-cashier-ui/README.md)，使用 React、Vite 和 TypeScript，构建产物随网页宿主 JAR 发布。

## 接入静态码

1. 在 MerchantCenter 维护商户名称、简称和 HTTPS Logo，授予专用 MERCHANT_APP `cashier-static` 对该商户的 CREATE_ORDER。授权令牌仅申请 `pay:acquire:static pay:product:admit`，受众覆盖 Acquire、ProductCenter 和 MerchantCenter。
2. 在 Admin 的「产品与销售方案」发布产品和销售方案，再到「商户管理 → 签约管理」选择已发布方案。销售方案引用 `productVersionId`，签约使用产品跨版本不变的 `productId`。开启合约参数 `checkout.staticQr.enabled`、对应渠道能力和额度发布。静态产品编号配置到 Cashier、Acquire、MerchantCenter 的 `STATIC_QR_PRODUCT_ID`。
3. 配置部署编号、JWT、服务令牌地址及 `SERVICE_AUTH_CLIENT_SECRET`。专用创单密钥使用 `CASHIER_STATIC_CLIENT_SECRET`。微信 JSAPI 另配 `CASHIER_WECHAT_OAUTH_APP_ID` 和 `CASHIER_WECHAT_OAUTH_SECRET`，支付账号和授权 AppID 需匹配。Cashier 的 `CASHIER_PUBLIC_ORIGIN` 使用交易域名并用于固定微信 OAuth 回跳，Admin 用同一变量生成静态码入口，Acquire 的 `ACQUIRE_CHECKOUT_PAGE_URL` 使用同源 `/checkout`。
4. 在[门店收款](../loadup-pay-merchantcenter/README.md#多门店收款)保存配置，打开后台生成的 `/collect?codeId=<随机编号>`。旧 merchantId 链接已移除。普通手机浏览器按合约显示支付宝、微信和云闪付 H5。桌面浏览器可选支付宝 H5 或云闪付动态二维码。支付宝和云闪付内仅展示各自 H5，微信内仅允许已授权的微信 JSAPI。银联配置见 [Payment 渠道](../loadup-pay-payment/README.md#银联云闪付直连)。

## 版本与重试

收银台首次加载时，若当前可付余额符合单笔金额和剩余付款次数限制，则默认填入该余额。修改后可点「全额支付」恢复金额，仍需确认付款。恢复在途付款时锁定原金额。

页面展示的合约仅作预览。提交时使用首次准入锁定的生效版本。合约允许配置 `checkout.option.ALIPAY.H5.priority`、`checkout.option.WECHAT.JSAPI.visible`、`checkout.themeCode` 和 `checkout.singleOptionAutoLaunch`。同一随机请求标识重试保留原金额与订单。仅明确确认金额且唯一可执行选项时允许自动拉起。浏览器跳转或桥接结果不证明付款成功。

### 静态收银台建单授权

具备 `pay:customer:manage` 的管理员在「收款管理 → 门店配置」查看、开通或撤销商户级建单授权。开通后 `cashier-static` 可为该商户各门店创建订单，退款权限独立管理。撤销按授权版本校验，失败后先刷新状态。

静态码建单明确返回失败码 `ACQUIRE_CONTRACT_NOT_ADMITTING` 且无订单数据时，页面提示订单未创建并清除本次待确认记录。商户核对授权和签约状态后，付款人可手动重新提交。超时或响应不确定时保留原请求标识和金额，继续原订单。

## 按工件接入

### loadup-pay-cashier-bootstrap

[收银台](README.md) · [模块架构](ARCHITECTURE.md#loadup-pay-cashier-bootstrap-实现)

坐标 `io.github.loadup-cloud:loadup-pay-cashier-bootstrap`。CashierApplication 装配无状态安全链和同源网页，local 端口 8091。页面资源来自 [收银台前端](loadup-pay-cashier-ui/README.md) 的构建产物，通过 `cashier.ui.dist` 激活 `cashier-ui` profile 打包到 classpath `static/`，初期不单独部署前端容器。配置由 [宿主](loadup-pay-cashier-bootstrap/src/main/resources/application.yml) 注入。入口示例为 `GET /collect?codeId=<随机编号>`。

### loadup-pay-cashier-client

[收银台](README.md) · [模块架构](ARCHITECTURE.md#loadup-pay-cashier-client-实现)

坐标 `io.github.loadup-cloud:loadup-pay-cashier-client`。定义公开品牌与静态创单接口，不暴露商户联系方式。配置由 [宿主](loadup-pay-cashier-bootstrap/src/main/resources/application.yml) 注入。入口示例为 `CollectionFacade.profile(codeId)`。

### loadup-pay-cashier-service

[收银台](README.md) · [模块架构](ARCHITECTURE.md#loadup-pay-cashier-service-实现)

坐标 `io.github.loadup-cloud:loadup-pay-cashier-service`。使用 HttpTemplate 和分受众服务令牌。HostedCashier 处理会话代理和授权，微信网页授权在静态码创单前兑换。配置由 [宿主](loadup-pay-cashier-bootstrap/src/main/resources/application.yml) 注入。入口示例为 `CollectionFacade.checkout(codeId, amountMinor, nonce, null)`。
