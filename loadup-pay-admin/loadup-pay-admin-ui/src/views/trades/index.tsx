import { requestPage, upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import TradeScope, { type Scope } from './TradeScope'
import { ProTable, type ActionType, type ProColumns } from '@ant-design/pro-components'
import { Alert, Button, Descriptions, Drawer, Space, Tabs, Tag, Typography } from 'antd'
import { useCallback, useRef, useState } from 'react'
import {
  accessModes,
  dateParams,
  money,
  orderStates,
  paymentChannels,
  paymentStates,
  refundStates,
  tradeDate,
  type TradeDetail,
  type TradeOrder,
  type TradePayment,
  type TradeRefund,
} from './tradeModels'

type TradeFilters = Scope & {
  merchantOrderNo?: string
  orderId?: string
  refundRequestId?: string
  state?: string
  createdRange?: string[]
}

const stateEnum = (states: Record<string, { text: string; status: 'default' | 'processing' | 'success' | 'warning' | 'error' }>) =>
  Object.fromEntries(Object.entries(states).map(([value, label]) => [value, { text: label.text, status: label.status }]))

const tagColors: Record<string, string> = {
  default: 'default',
  processing: 'blue',
  success: 'green',
  warning: 'orange',
  error: 'red',
}

function StateTag({ label }: { label: { text: string; status: string } }) {
  return <Tag color={tagColors[label.status]}>{label.text}</Tag>
}

function AmountTag({ order }: { order: TradeOrder }) {
  if (order.amountStatus === 'CONSISTENT') return <Tag color="green">一致</Tag>
  if (order.amountStatus === 'OUT_OF_SYNC') return <Tag color="orange">投影待核对</Tag>
  return <Tag>数据未齐</Tag>
}

function ownership<T extends Pick<TradeOrder, 'payeeMerchantId' | 'location'>>(): ProColumns<T>[] {
  return [
    { title: '收款商户', key: 'merchant', width: 210, search: false, render: (_, row) =>
      <div>{row.location?.merchantName || row.payeeMerchantId}<br />
        <Typography.Text type="secondary">{row.location?.merchantCode}</Typography.Text></div> },
    { title: '所属门店', key: 'store', width: 185, search: false, render: (_, row) =>
      <div>{row.location?.storeName || row.location?.storeId || '—'}<br />
        <Typography.Text type="secondary">{row.location?.storeCode}</Typography.Text></div> },
  ]
}

export default function TradeQueryPage() {
  const [scope, setScope] = useState<Scope>({})
  const request = useUpms()
  const [detailId, setDetailId] = useState<string>()
  const [detail, setDetail] = useState<TradeDetail>()
  const [detailLoading, setDetailLoading] = useState(false)
  const [detailError, setDetailError] = useState('')
  const [ordersError, setOrdersError] = useState('')
  const [paymentsError, setPaymentsError] = useState('')
  const [refundsError, setRefundsError] = useState('')
  const ordersTable = useRef<ActionType>(undefined)
  const paymentsTable = useRef<ActionType>(undefined)
  const refundsTable = useRef<ActionType>(undefined)

  const loadOrders = useCallback(async ({ current = 1, pageSize = 20, merchantOrderNo, state, createdRange, payeeMerchantId, merchantKeyword, storeId, storeKeyword }: TradeFilters & {
    current?: number
    pageSize?: number
  }) => {
    setOrdersError('')
    try {
      return await requestPage<TradeOrder>(request, '/trades/orders', {
        page: current, size: pageSize, merchantOrderNo: merchantOrderNo || undefined, state: state || undefined,
        payeeMerchantId, merchantKeyword, storeId, storeKeyword,
        ...dateParams(createdRange),
      })
    } catch (failure) {
      setOrdersError(upmsErrorText(failure))
      return { data: [], total: 0, success: true }
    }
  }, [request])

  const loadPayments = useCallback(async ({ current = 1, pageSize = 20, orderId, state, createdRange, payeeMerchantId, merchantKeyword, storeId, storeKeyword }: TradeFilters & {
    current?: number
    pageSize?: number
  }) => {
    setPaymentsError('')
    try {
      return await requestPage<TradePayment>(request, '/trades/payments', {
        page: current, size: pageSize, orderId: orderId || undefined, state: state || undefined,
        payeeMerchantId, merchantKeyword, storeId, storeKeyword,
        ...dateParams(createdRange),
      })
    } catch (failure) {
      setPaymentsError(upmsErrorText(failure))
      return { data: [], total: 0, success: true }
    }
  }, [request])

  const loadRefunds = useCallback(async ({ current = 1, pageSize = 20, orderId, refundRequestId, state, createdRange, payeeMerchantId, merchantKeyword, storeId, storeKeyword }: TradeFilters & {
    current?: number
    pageSize?: number
  }) => {
    setRefundsError('')
    try {
      return await requestPage<TradeRefund>(request, '/trades/refunds', {
        page: current, size: pageSize, orderId: orderId || undefined,
        refundRequestId: refundRequestId || undefined, state: state || undefined,
        payeeMerchantId, merchantKeyword, storeId, storeKeyword,
        ...dateParams(createdRange),
      })
    } catch (failure) {
      setRefundsError(upmsErrorText(failure))
      return { data: [], total: 0, success: true }
    }
  }, [request])

  const reloadOrders = useCallback(() => {
    void ordersTable.current?.reload()
  }, [])
  const reloadPayments = useCallback(() => {
    void paymentsTable.current?.reload()
  }, [])
  const reloadRefunds = useCallback(() => {
    void refundsTable.current?.reload()
  }, [])

  function openDetail(orderId: string) {
    setDetailId(orderId)
    setDetail(undefined)
    setDetailError('')
    setDetailLoading(true)
    void request<TradeDetail>('/trades/detail', { orderId })
      .then((response) => setDetail(response.data ?? undefined))
      .catch((failure: unknown) => setDetailError(upmsErrorText(failure)))
      .finally(() => setDetailLoading(false))
  }

  function closeDetail() {
    setDetailId(undefined)
    setDetail(undefined)
    setDetailError('')
  }

  const detailColumn: ProColumns<TradeOrder> = {
    title: '操作', key: 'actions', search: false, width: 76,
    render: (_, row) => <Button type="link" size="small" onClick={() => openDetail(row.orderId)}>详情</Button>,
  }

  const orderColumns: ProColumns<TradeOrder>[] = [
    ...ownership<TradeOrder>(),
    { title: '商户订单号', dataIndex: 'merchantOrderNo', width: 180, ellipsis: true, render: (_, row) => row.merchantOrderNo || '—' },
    { title: '订单号', dataIndex: 'orderId', search: false, width: 210, ellipsis: true },
    { title: '订单状态', dataIndex: 'state', valueType: 'select', valueEnum: stateEnum(orderStates), width: 92 },
    { title: '订单金额', dataIndex: 'amountMinor', search: false, width: 110, align: 'right', render: (_, row) => money(row.amountMinor) },
    { title: '已支付', dataIndex: 'paidAmountMinor', search: false, width: 110, align: 'right', render: (_, row) => money(row.paidAmountMinor) },
    { title: '已退款', dataIndex: 'refundedMinor', search: false, width: 110, align: 'right', render: (_, row) => money(row.refundedMinor) },
    { title: '净收入', dataIndex: 'netReceivedMinor', search: false, width: 110, align: 'right', render: (_, row) => money(row.netReceivedMinor) },
    { title: '金额状态', dataIndex: 'amountStatus', search: false, width: 88,
      render: (_, row) => <AmountTag order={row} /> },
    { title: '创建时间', dataIndex: 'createdRange', valueType: 'dateRange', hideInTable: true,
      search: { transform: (value: string[]) => ({ createdRange: value }) } },
    { title: '创建时间', dataIndex: 'orderCreatedAt', search: false, width: 160, render: (_, row) => tradeDate(row.orderCreatedAt) },
    detailColumn,
  ]

  const paymentColumns: ProColumns<TradePayment>[] = [
    ...ownership<TradePayment>(),
    { title: '支付单号', dataIndex: 'paymentId', search: false, width: 210, ellipsis: true },
    { title: '订单号', dataIndex: 'orderId', width: 210, ellipsis: true },
    { title: '支付状态', dataIndex: 'state', valueType: 'select', valueEnum: stateEnum(paymentStates), width: 92 },
    { title: '渠道', dataIndex: 'channel', search: false, width: 92,
      render: (_, row) => (row.channel ? paymentChannels[row.channel] : '—') },
    { title: '接入模式', dataIndex: 'accessMode', search: false, width: 88,
      render: (_, row) => (row.accessMode ? accessModes[row.accessMode] : '—') },
    { title: '金额', dataIndex: 'amountMinor', search: false, width: 110, align: 'right', render: (_, row) => money(row.amountMinor) },
    { title: '创建时间', dataIndex: 'createdRange', valueType: 'dateRange', hideInTable: true,
      search: { transform: (value: string[]) => ({ createdRange: value }) } },
    { title: '发起时间', dataIndex: 'initiatedAt', search: false, width: 160, render: (_, row) => tradeDate(row.initiatedAt) },
    { title: '成功时间', dataIndex: 'succeededAt', search: false, width: 160, render: (_, row) => tradeDate(row.succeededAt) },
    { title: '操作', key: 'actions', search: false, width: 76,
      render: (_, row) => <Button type="link" size="small" onClick={() => openDetail(row.orderId)}>详情</Button> },
  ]

  const refundColumns: ProColumns<TradeRefund>[] = [
    ...ownership<TradeRefund>(),
    { title: '退款单号', dataIndex: 'refundId', search: false, width: 210, ellipsis: true },
    { title: '退款请求号', dataIndex: 'refundRequestId', width: 200, ellipsis: true, render: (_, row) => row.refundRequestId || '—' },
    { title: '订单号', dataIndex: 'orderId', width: 210, ellipsis: true },
    { title: '退款状态', dataIndex: 'state', valueType: 'select', valueEnum: stateEnum(refundStates), width: 92 },
    { title: '金额', dataIndex: 'amountMinor', search: false, width: 110, align: 'right', render: (_, row) => money(row.amountMinor) },
    { title: '创建时间', dataIndex: 'createdRange', valueType: 'dateRange', hideInTable: true,
      search: { transform: (value: string[]) => ({ createdRange: value }) } },
    { title: '创建时间', dataIndex: 'refundCreatedAt', search: false, width: 160, render: (_, row) => tradeDate(row.refundCreatedAt) },
    { title: '成功时间', dataIndex: 'succeededAt', search: false, width: 160, render: (_, row) => tradeDate(row.succeededAt) },
    { title: '操作', key: 'actions', search: false, width: 76,
      render: (_, row) => <Button type="link" size="small" onClick={() => openDetail(row.orderId)}>详情</Button> },
  ]

  const tableProps = {
    params: scope,
    search: { labelWidth: 'auto' as const, defaultCollapsed: false },
    pagination: { defaultPageSize: 20, pageSizeOptions: [10, 20, 50, 100], showSizeChanger: true,
      showTotal: (total: number) => `共 ${total} 条`, locale: { items_per_page: '条/页' } },
    options: { density: false, setting: false },
    locale: { emptyText: '暂无交易数据' },
  }

  const tabs = [
    {
      key: 'orders',
      label: '订单',
      children: (
        <>
          {ordersError && <Alert type="error" showIcon title={ordersError}
            action={<Button size="small" onClick={reloadOrders}>重试</Button>} />}
          <ProTable<TradeOrder, TradeFilters> actionRef={ordersTable} rowKey="orderId" columns={orderColumns}
            request={loadOrders} scroll={{ x: 2300 }} {...tableProps} />
        </>
      ),
    },
    {
      key: 'payments',
      label: '支付',
      children: (
        <>
          {paymentsError && <Alert type="error" showIcon title={paymentsError}
            action={<Button size="small" onClick={reloadPayments}>重试</Button>} />}
          <ProTable<TradePayment, TradeFilters> actionRef={paymentsTable} rowKey="paymentId" columns={paymentColumns}
            request={loadPayments} scroll={{ x: 2200 }} {...tableProps} />
        </>
      ),
    },
    {
      key: 'refunds',
      label: '退款',
      children: (
        <>
          {refundsError && <Alert type="error" showIcon title={refundsError}
            action={<Button size="small" onClick={reloadRefunds}>重试</Button>} />}
          <ProTable<TradeRefund, TradeFilters> actionRef={refundsTable} rowKey="refundId" columns={refundColumns}
            request={loadRefunds} scroll={{ x: 2200 }} {...tableProps} />
        </>
      ),
    },
  ]

  return (
    <section aria-labelledby="trades-heading">
      <Typography.Title id="trades-heading" level={2}>交易查询</Typography.Title>
      <TradeScope apply={setScope} />
      <Tabs items={tabs} destroyOnHidden />
      <Drawer title="交易详情" size="large" open={Boolean(detailId)} onClose={closeDetail}>
        {detailLoading && <Typography.Text type="secondary">加载中…</Typography.Text>}
        {detailError && <Alert type="error" showIcon title={detailError} />}
        {detail && (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            <Descriptions bordered column={2} size="small" title="订单">
              <Descriptions.Item label="订单号" span={2}>{detail.order.orderId}</Descriptions.Item>
              <Descriptions.Item label="商户订单号" span={2}>{detail.order.merchantOrderNo || '—'}</Descriptions.Item>
              <Descriptions.Item label="订单状态">
                <StateTag label={orderStates[detail.order.state]} />
              </Descriptions.Item>
              <Descriptions.Item label="金额状态">
                <AmountTag order={detail.order} />
              </Descriptions.Item>
              <Descriptions.Item label="订单金额">{money(detail.order.amountMinor)}</Descriptions.Item>
              <Descriptions.Item label="已支付">{money(detail.order.paidAmountMinor)}</Descriptions.Item>
              <Descriptions.Item label="已退款">{money(detail.order.refundedMinor)}</Descriptions.Item>
              <Descriptions.Item label="净收入">{money(detail.order.netReceivedMinor)}</Descriptions.Item>
              <Descriptions.Item label="创建时间" span={2}>{tradeDate(detail.order.orderCreatedAt)}</Descriptions.Item>
              <Descriptions.Item label="商户名称">{detail.order.location?.merchantName || '—'}</Descriptions.Item>
              <Descriptions.Item label="商户编码">{detail.order.location?.merchantCode || '—'}</Descriptions.Item>
              <Descriptions.Item label="商户 ID" span={2}>{detail.order.payeeMerchantId}</Descriptions.Item>
              <Descriptions.Item label="门店名称">{detail.order.location?.storeName || '—'}</Descriptions.Item>
              <Descriptions.Item label="门店编码">{detail.order.location?.storeCode || '—'}</Descriptions.Item>
              <Descriptions.Item label="门店 ID" span={2}>{detail.order.location?.storeId || '—'}</Descriptions.Item>
              <Descriptions.Item label="收款方案" span={2}>{detail.order.location?.routingProfileRef || '—'}</Descriptions.Item>
              <Descriptions.Item label="渠道账户版本 ID" span={2}>{detail.order.location?.bindingRevisionIds?.join('、') || '—'}</Descriptions.Item>
              <Descriptions.Item label="订单数据版本">{detail.order.orderSourceVersion}</Descriptions.Item>
              <Descriptions.Item label="退款数据版本">{detail.order.refundSourceVersion ?? '—'}</Descriptions.Item>
            </Descriptions>
            <Descriptions bordered column={1} size="small" title="退款汇总">
              {detail.refundSummary ? (
                <>
                  <Descriptions.Item label="累计退款">{money(detail.refundSummary.refundedMinor)}</Descriptions.Item>
                  <Descriptions.Item label="退款处理中占用">{money(detail.refundSummary.refundReservedMinor)}</Descriptions.Item>
                  <Descriptions.Item label="退款汇总版本">{detail.refundSummary.refundSummaryVersion}</Descriptions.Item>
                </>
              ) : (
                <Descriptions.Item label="状态">退款汇总尚未到达</Descriptions.Item>
              )}
            </Descriptions>
            <Typography.Text type="secondary">快照时间：{tradeDate(detail.snapshotAt || detail.order.snapshotAt)}</Typography.Text>
          </Space>
        )}
      </Drawer>
    </section>
  )
}
