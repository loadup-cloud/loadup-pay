# Merchant Center

商户主档、经营状态、关系、逐项动作授权和安全商户摘要的权威服务。档案、关系和授权在本应用数据库中管理，签约、合约状态和门店收款分配均由 MerchantCenter 管理。 [应用架构](ARCHITECTURE.md)

Admin BFF 根据 UPMS 用户权限受理管理命令，再通过目标受众的 SERVICE 令牌调用中心。交易资格核验使用原商户委托。中心按入口核对身份、权限和固定部署标识。

## 入口

- 内部管理：`/api/internal/v1/merchantcenter/management/**`。
- 商户摘要：`/api/internal/v1/merchantcenter/profiles/detail`；交易资格：`/api/internal/v1/merchantcenter/eligibility/authorize`。
- 品牌接口 `/api/internal/v1/merchantcenter/brands/detail` 仅供 Cashier 读取有效商户的公开名称与 Logo。简称为空时返回名称。部署和二维码见 [收银台](../loadup-pay-cashier/README.md)。

## 构建与发布

启动模块为 `loadup-pay-merchantcenter-bootstrap`，默认端口 8080，`local` profile 为 8083。设置 `MERCHANTCENTER_JDBC_*`、`DEPLOYMENT_CODE`、`DEPLOYMENT_DATABASE_SCHEMA`、`JWT_ISSUER_URI` 和 `JWT_JWK_SET_URI`。Flyway 读取 MerchantCenter 业务迁移及 Framework 的 Task 和 Sequence 迁移。 [应用配置](loadup-pay-merchantcenter-bootstrap/src/main/resources/application.yml) · [本地配置](loadup-pay-merchantcenter-bootstrap/src/main/resources/application-local.yml)

从 Pay 根目录发布可运行 `APP_ENV=dev IMAGE_TAG=pay-dev-001 python3 scripts/up.py merchantcenter`。发布后分别验证管理调用、商户委托及收款商户资格。 [发布流程](../deploy/README.md)

## 子模块入口

- 客户端契约的[接入](loadup-pay-merchantcenter-client/README.md)与[设计](loadup-pay-merchantcenter-client/ARCHITECTURE.md)。
- 服务实现的[接入](loadup-pay-merchantcenter-service/README.md)与[设计](loadup-pay-merchantcenter-service/ARCHITECTURE.md)。
- 启动装配的[接入](loadup-pay-merchantcenter-bootstrap/README.md)与[设计](loadup-pay-merchantcenter-bootstrap/ARCHITECTURE.md)。

- [签约、额度发布与订单准入](loadup-pay-merchantcenter-contract/README.md)

## 多门店收款

1. 同一收款商户按产品签约一次。在 Admin 的「渠道账户与收款方案」维护账户、选择支付方式并发布方案。门店分配时直接按方案名称和版本选择。渠道凭证和绑定版本只在 Payment 管理。
2. Admin 的「收款管理 → 门店配置 → 门店收款」按产品设置商户默认方案。新增门店后可选择继承、指定方案或停用。门店编码在商户内唯一，门店状态对全部产品生效。停用商户默认只影响使用默认方案的订单。
3. 在静态码产品下首次保存门店配置后，点「静态码」。只需沿用默认方案的门店也要保存一次继承配置才能领码。切换方案沿用原码。独立收款主体须另建商户和合约。
4. API 创单、托管收银台和直付的可选字段 `storeId` 使用门店 ID。商户订单号仍须在整个商户内唯一。退款按原订单发起，无须传门店或路由。

管理接口前缀为 `/api/merchantmng/collections`。用 `settings` 查门店和当前产品的配置，`store` 新增或停启门店，`rules` 查看渠道顺序，`assign` 按版本保存。示例请求如下。

```json
{"scope":{"merchantId":"M1","productId":"P1"},"storeId":"S1","mode":"PROFILE","profileRef":"shanghai-v2","rowVersion":0}
```

首次写入传 0。变更前读取当前 rowVersion。收到冲突或响应丢失先刷新。INHERIT 和 DISABLED 不传 profileRef。

## 商户筛选

Admin 使用 `POST /api/merchantmng/merchants/page` 组合筛选。示例 `{"name":"上海","type":"ENTERPRISE","country":"CN","status":"ACTIVE","page":1,"size":20}`。merchantId、merchantCode、type、industry、country 和 status 精确匹配，name、shortName、province 和 city 使用字面子串匹配。空条件忽略，记录数和当前页使用相同过滤条件。

门店准入同时冻结所属商户和门店的编码、名称。管理端可用 `POST /api/merchantmng/collections/stores` 传入商户 `id` 获取门店候选，包含已停用门店，以便查询历史交易。
