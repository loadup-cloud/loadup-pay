# Product Center

产品目录、条件、组合、销售方案、商户合约、条款解析、支付准入和额度发布的权威服务。目录发布、签约和状态变更均在本地执行。暂停合约与新单准入使用同一合约锁，签约前通过 SERVICE 凭证查询 MerchantCenter 的安全商户资料。 [应用架构](ARCHITECTURE.md)

Admin BFF 使用面向 ProductCenter 的 SERVICE 令牌管理目录及合约。Acquire 使用原商户凭证访问准入接口，ProductCenter 按合约和已校验的主体作出决策。

## 入口

- 内部管理：`/api/internal/v1/productcenter/management/**`。
- 交易准入：`/api/internal/v1/productcenter/admissions/authorize`、`/detail`。
- 额度发布与回执：`/api/internal/v1/productcenter/management/limit-publications/**`。

## 付款时限

`order.waitSeconds` 最小为 65 秒。CLOSE 订单指定初始截止时间时，从准入起也须至少有 65 秒。KEEP_PENDING 的订单截止时间不限制续付，每笔新付款使用冻结的等待时长。渠道提交至少需要 60 秒，默认多留的 5 秒用于调度和取整。生产配置应按实际排队和调用耗时留足余量。发布前请核对现有短时合约。

## 分笔付款与全额退款

启用退款且仅支持全额退款时，若允许多笔付款，须使用 `CLOSE` 并满足 `refund.windowSeconds > order.maxWaitSeconds + order.extensionMaxSeconds`。例如最长初始等待 24 小时，最多再延期 2 小时，退款窗口必须超过 26 小时。建议为结果确认和退款申请留出额外时间。

`KEEP_PENDING` 没有收款期限上限。仅支持全额退款时，须启用 `payment.maxSuccessfulPaymentsEnabled` 并将 `payment.maxSuccessfulPayments` 设为 1。发布或新单准入时，不符合条件的配置会被拒绝。上线前请核对已有合约。

## 构建与发布

启动模块为 `loadup-pay-productcenter-bootstrap`，默认端口 8080，`local` profile 为 8085。配置 `PRODUCTCENTER_JDBC_*`、固定部署标识、JWT issuer/JWKS，以及调用 MerchantCenter、LimitCenter 的服务凭证。Flyway 读取 ProductCenter 业务迁移及 Framework 的 Task 和 Sequence 迁移。 [应用配置](loadup-pay-productcenter-bootstrap/src/main/resources/application.yml) · [本地配置](loadup-pay-productcenter-bootstrap/src/main/resources/application-local.yml)

从 Pay 根目录发布可运行 `APP_ENV=dev IMAGE_TAG=pay-dev-001 python3 scripts/up.py productcenter`。目录或额度配置变更后，核对发布版本、交易准入快照和 LimitCenter 回执。 [发布流程](../deploy/README.md) · [商业策略编译](ARCHITECTURE.md#商业策略编译)

## 子模块入口

| 工件职责 | 接入 | 设计 |
| --- | --- | --- |
| 客户端契约 | [README](loadup-pay-productcenter-client/README.md) | [ARCHITECTURE](loadup-pay-productcenter-client/ARCHITECTURE.md) |
| 启动装配 | [README](loadup-pay-productcenter-bootstrap/README.md) | [ARCHITECTURE](loadup-pay-productcenter-bootstrap/ARCHITECTURE.md) |
| Web 适配 | [README](loadup-pay-productcenter-adapter/README.md) | [ARCHITECTURE](loadup-pay-productcenter-adapter/ARCHITECTURE.md) |
| 应用编排 | [README](loadup-pay-productcenter-app/README.md) | [ARCHITECTURE](loadup-pay-productcenter-app/ARCHITECTURE.md) |
| 领域模型 | [README](loadup-pay-productcenter-domain/README.md) | [ARCHITECTURE](loadup-pay-productcenter-domain/ARCHITECTURE.md) |
| 基础设施 | [README](loadup-pay-productcenter-infrastructure/README.md) | [ARCHITECTURE](loadup-pay-productcenter-infrastructure/ARCHITECTURE.md) |

## 收单合约版本

Admin 使用 /api/merchantmng/product/merchant-contracts 下的 sign、append、history、activate。创建版本提交 contractId、expectedGeneration、baseRevision 和完整 terms。生效操作提交 expectedActiveRevision、targetRevision、requestKey 与合约编号及预期代次。未启用版本不参与新订单。收银台条款和产品编号见 [接入说明](../loadup-pay-cashier/README.md)。
