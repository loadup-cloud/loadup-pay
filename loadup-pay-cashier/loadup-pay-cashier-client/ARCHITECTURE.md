# 入口契约边界

[收银台架构](../ARCHITECTURE.md) · [接入](README.md)

定义公开品牌与静态创单接口，不暴露商户联系方式。依赖方向为 bootstrap → service → client。订单、会话和付款状态由 Acquire 维护，商户展示及商业条款分别归 MerchantCenter 和 ProductCenter。
