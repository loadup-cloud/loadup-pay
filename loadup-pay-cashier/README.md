# Cashier 收银台

[Pay](../README.md) · [架构](ARCHITECTURE.md)

聚合坐标为 `io.github.loadup-cloud:loadup-pay-cashier`。模块包括 [入口契约](loadup-pay-cashier-client/README.md)、[请求编排](loadup-pay-cashier-service/README.md) 和 [网页宿主](loadup-pay-cashier-bootstrap/README.md)。页面源码独立在 [收银台前端](loadup-pay-cashier-ui/README.md)，使用 React、Vite 和 TypeScript，构建产物随网页宿主 JAR 发布。

## 接入静态码

1. 在 MerchantCenter 维护商户名称、简称和 HTTPS Logo，授予专用 MERCHANT_APP `cashier-static` 对该商户的 CREATE_ORDER。授权令牌仅申请 `pay:acquire:static pay:product:admit`，受众覆盖 Acquire、ProductCenter 和 MerchantCenter。
2. 在 Admin 的「收单合约」发布产品、套餐和销售计划。套餐引用 `productVersionId`，签约使用产品跨版本不变的 `productId`。开启合约参数 `checkout.staticQr.enabled`、对应渠道能力和额度发布。静态产品编号配置到 Cashier、Acquire、ProductCenter 的 `STATIC_QR_PRODUCT_ID`。
3. 配置部署编号、JWT、服务令牌地址及 `SERVICE_AUTH_CLIENT_SECRET`。专用创单密钥使用 `CASHIER_STATIC_CLIENT_SECRET`。微信 JSAPI 另配 `CASHIER_WECHAT_OAUTH_APP_ID` 和 `CASHIER_WECHAT_OAUTH_SECRET`，支付账号和授权 AppID 需匹配。Cashier 的 `CASHIER_PUBLIC_ORIGIN` 使用交易域名并用于固定微信 OAuth 回跳，Admin 用同一变量生成静态码入口，Acquire 的 `ACQUIRE_CHECKOUT_PAGE_URL` 使用同源 `/checkout`。
4. 打开 `/collect?merchantId=M1001`。普通手机浏览器按合约显示支付宝、微信和云闪付 H5。桌面浏览器可选支付宝 H5 或云闪付动态二维码。支付宝和云闪付内仅展示各自 H5，微信内仅允许已授权的微信 JSAPI。银联配置见 [Payment 渠道](../loadup-pay-payment/loadup-pay-payment-channel/README.md#银联云闪付直连)。

## 版本与重试

页面展示的合约仅作预览。提交时使用首次准入锁定的生效版本。合约允许配置 `checkout.option.ALIPAY.H5.priority`、`checkout.option.WECHAT.JSAPI.visible`、`checkout.themeCode` 和 `checkout.singleOptionAutoLaunch`。同一随机请求标识重试保留原金额与订单。仅明确确认金额且唯一可执行选项时允许自动拉起。浏览器跳转或桥接结果不证明付款成功。
