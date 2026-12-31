export type OrderState = 'INIT' | 'PENDING' | 'CLOSING' | 'PAID' | 'CLOSED'
export type PaymentState = 'INIT' | 'PROCESSING' | 'UNKNOWN' | 'CLOSING' | 'SUCCEEDED' | 'FAILED' | 'CLOSED'
export type RefundState = 'INIT' | 'PROCESSING' | 'UNKNOWN' | 'SUCCEEDED' | 'FAILED'
export type PaymentChannel = 'ALIPAY' | 'WECHAT' | 'UNIONPAY'
export type AccessMode = 'DIRECT' | 'SERVICE_PROVIDER'

export type TradeLocation = {
  merchantName?: string
  merchantCode?: string
  storeId?: string
  storeName?: string
  storeCode?: string
  routingProfileRef?: string
  bindingRevisionIds?: string[]
}

export type TradeOrder = {
  orderId: string
  payeeMerchantId: string
  location?: TradeLocation | null
  merchantOrderNo?: string | null
  currency: string
  amountMinor: number
  paidAmountMinor: number
  paymentReservedMinor: number
  state: OrderState
  orderCreatedAt?: string | null
  refundedMinor?: number | null
  netReceivedMinor?: number | null
  orderSourceVersion: number
  refundSourceVersion?: number | null
  amountStatus: 'UNAVAILABLE' | 'CONSISTENT' | 'OUT_OF_SYNC'
  snapshotAt?: string | null
}

export type TradePayment = {
  paymentId: string
  orderId: string
  payeeMerchantId: string
  location?: TradeLocation | null
  amountMinor: number
  currency: string
  state: PaymentState
  channel?: PaymentChannel | null
  accessMode?: AccessMode | null
  initiatedAt?: string | null
  succeededAt?: string | null
  sourceVersion: number
  snapshotAt?: string | null
}

export type TradeRefund = {
  refundId: string
  refundRequestId?: string | null
  paymentId?: string | null
  orderId: string
  payeeMerchantId: string
  location?: TradeLocation | null
  amountMinor: number
  currency: string
  state: RefundState
  refundCreatedAt?: string | null
  succeededAt?: string | null
  sourceVersion: number
  snapshotAt?: string | null
}

export type RefundSummary = {
  orderId: string
  payeeMerchantId: string
  currency: string
  refundedMinor: number
  refundReservedMinor: number
  refundSummaryVersion: number
}

export type TradeDetail = {
  order: TradeOrder
  refundSummary?: RefundSummary | null
  snapshotAt?: string | null
}

type Label = { text: string; status: 'default' | 'processing' | 'success' | 'warning' | 'error' }

export const orderStates: Record<OrderState, Label> = {
  INIT: { text: '初始', status: 'default' },
  PENDING: { text: '待支付', status: 'processing' },
  CLOSING: { text: '关闭中', status: 'warning' },
  PAID: { text: '已支付', status: 'success' },
  CLOSED: { text: '已关闭', status: 'default' },
}

export const paymentStates: Record<PaymentState, Label> = {
  INIT: { text: '初始', status: 'default' },
  PROCESSING: { text: '处理中', status: 'processing' },
  UNKNOWN: { text: '结果未知', status: 'warning' },
  CLOSING: { text: '关闭中', status: 'warning' },
  SUCCEEDED: { text: '成功', status: 'success' },
  FAILED: { text: '失败', status: 'error' },
  CLOSED: { text: '已关闭', status: 'default' },
}

export const refundStates: Record<RefundState, Label> = {
  INIT: { text: '初始', status: 'default' },
  PROCESSING: { text: '处理中', status: 'processing' },
  UNKNOWN: { text: '结果未知', status: 'warning' },
  SUCCEEDED: { text: '成功', status: 'success' },
  FAILED: { text: '失败', status: 'error' },
}

export const paymentChannels: Record<PaymentChannel, string> = {
  ALIPAY: '支付宝',
  WECHAT: '微信支付',
  UNIONPAY: '银联云闪付',
}

export const accessModes: Record<AccessMode, string> = {
  DIRECT: '直连',
  SERVICE_PROVIDER: '服务商',
}

export function money(minor?: number | null) {
  return minor === null || minor === undefined ? '—' : (minor / 100).toFixed(2)
}

export function tradeDate(value?: string | null) {
  return value?.replace('T', ' ').slice(0, 19) || '—'
}

export function dateParams(range?: string[]) {
  return range?.length === 2
    ? { createdFrom: `${range[0]}T00:00:00+08:00`, createdTo: `${range[1]}T23:59:59+08:00` }
    : {}
}
