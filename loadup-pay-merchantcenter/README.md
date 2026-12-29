# Merchant Center

商户主档、经营状态、关系、逐项动作授权和安全商户摘要的权威服务。档案、关系和授权在本应用数据库中管理，签约及合约状态由 ProductCenter 管理。 [应用架构](ARCHITECTURE.md)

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
