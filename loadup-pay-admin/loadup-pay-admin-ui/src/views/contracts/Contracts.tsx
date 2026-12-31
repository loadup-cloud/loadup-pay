import { requestPage, upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { Alert, Button, Descriptions, Popconfirm, Space, Table, Tag, Typography } from 'antd'
import { useEffect, useRef, useState } from 'react'

import type { Merchant } from './merchant'
type Configuration = { values: Record<string, { value: string }>; origins: Record<string, { layer: string; sourceCode: string; sourceVersion: number }> }
type Contract = { id: string; productId: string; merchantId: string; planVersionId: string; revision: number; activeRevision: number; generation: number; status: string; snapshotHash: string; items: Record<string, { configuration: Configuration }> }
import { Signing } from './Catalog'
import { useCatalog, type Selection } from './useCatalog'
const contracts = '/merchantmng/product/merchant-contracts/'
const pageSize = 10
type CheckoutOption = { brand: string; method: string; visible: boolean; priority: number; reason: string }
type CheckoutEnvironment = { label: string; choices: string[]; hidden: string[]; note: string }
type CheckoutView = { staticQrEnabled: boolean; themeCode: string; singleOptionAutoLaunch: boolean; channels: string[]; options: CheckoutOption[]; environments: CheckoutEnvironment[] }

function checkoutView(contract?: Contract): CheckoutView | undefined {
  const item = Object.values(contract?.items ?? {}).find(entry => entry.configuration.values['trade.amountModel'])
  if (!item) return undefined
  const values = item.configuration.values
  const read = (key: string) => values[key]?.value
  const flag = (key: string, fallback: boolean) => {
    const raw = read(key)
    return raw == null ? fallback : raw === 'true'
  }
  const channels = Object.entries(values)
    .filter(([key, entry]) => /^channel\.[A-Z0-9_]+\.(DIRECT|SERVICE_PROVIDER)\.[A-Z0-9_]+\.enabled$/.test(key) && entry.value === 'true')
    .map(([key]) => key.replace(/^channel\./, '').replace(/\.enabled$/, '').replace(/\.(DIRECT|SERVICE_PROVIDER)\./, ' · '))
    .sort()
  const hasCapability = (brand: string, method: string) => ['DIRECT', 'SERVICE_PROVIDER'].some(mode =>
    read(`channel.${brand}.${mode}.${method}.enabled`) === 'true')
  const options = ['ALIPAY', 'WECHAT', 'UNIONPAY'].flatMap(brand =>
    (brand === 'UNIONPAY' ? ['H5', 'QR_CODE'] : ['H5', 'JSAPI']).map(method => {
    const prefix = `checkout.option.${brand}.${method}`
    const capability = hasCapability(brand, method)
    const configuredVisible = read(prefix + '.visible')
    const visible = configuredVisible == null ? true : configuredVisible === 'true'
    const rawPriority = read(prefix + '.priority')
    const priority = rawPriority == null ? 500 : Number(rawPriority)
    return {
      brand, method,
      visible: capability && visible,
      priority: Number.isFinite(priority) ? priority : 500,
      reason: !capability ? '未签约该渠道方式' : !visible ? '合约隐藏该托管方式' : '可展示',
    }
  }))
  const environment = (label: string, predicate: (option: CheckoutOption) => boolean, note: string): CheckoutEnvironment => {
    const relevant = options.filter(predicate)
    const visible = relevant.filter(option => option.visible)
      .sort((left, right) => left.priority - right.priority || left.brand.localeCompare(right.brand) || left.method.localeCompare(right.method))
    return {
      label,
      choices: visible.map(option => `${option.brand} ${option.method} · 优先级 ${option.priority}`),
      hidden: relevant.filter(option => !option.visible).map(option => `${option.brand} ${option.method}：${option.reason}`),
      note,
    }
  }
  return {
    staticQrEnabled: flag('checkout.staticQr.enabled', false),
    themeCode: read('checkout.themeCode') || 'DEFAULT',
    singleOptionAutoLaunch: flag('checkout.singleOptionAutoLaunch', false),
    channels,
    options,
    environments: [
      environment('微信 MicroMessenger', option => option.brand === 'WECHAT' && option.method === 'JSAPI', '仅微信 JSAPI；另须部署微信网页授权应用，缺少配置时隐藏'),
      environment('支付宝 AlipayClient', option => option.brand === 'ALIPAY' && option.method === 'H5', '仅已部署的支付宝 H5，不展示微信或未接入的 JSAPI'),
      environment('云闪付', option => option.brand === 'UNIONPAY' && option.method === 'H5', '仅银联直连 H5'),
      environment('普通移动浏览器', option => option.method === 'H5', '按合约展示支付宝、微信、云闪付 H5'),
      environment('桌面浏览器', option => option.method === 'QR_CODE' || (option.brand === 'ALIPAY' && option.method === 'H5'), '支付宝 H5 或云闪付主扫'),
    ],
  }
}

function CheckoutPreview({ contract }: { contract?: Contract }) {
  const view = checkoutView(contract)
  if (!view) return null
  return <Space direction="vertical" style={{ width: '100%' }}>
    <Typography.Title level={5}>收银台</Typography.Title>
    <Descriptions size="small" column={4} items={[
      { key: 'staticQr', label: '静态码开关', children: <Tag color={view.staticQrEnabled ? 'green' : undefined}>{view.staticQrEnabled ? '允许' : '关闭'}</Tag> },
      { key: 'theme', label: '主题', children: view.themeCode },
      { key: 'single', label: '单选行为', children: view.singleOptionAutoLaunch ? '唯一可执行选项时允许拉起' : '不自动拉起' },
      { key: 'channels', label: '可用渠道', children: view.channels.length ? view.channels.join('、') : '未签约可用渠道' },
    ]} />
    <Table size="small" pagination={false} rowKey={row => row.brand + row.method} dataSource={view.options} columns={[
      { title: '渠道', dataIndex: 'brand' }, { title: '方式', dataIndex: 'method' },
      { title: '托管可见性', render: (_, row) => <Tag color={row.visible ? 'green' : undefined}>{row.visible ? '展示' : '隐藏'}</Tag> },
      { title: '优先级', dataIndex: 'priority' }, { title: '说明', dataIndex: 'reason' },
    ]} />
    <Typography.Text strong>环境过滤预览</Typography.Text>
    <Table size="small" pagination={false} rowKey="label" dataSource={view.environments} columns={[
      { title: '环境', dataIndex: 'label' },
      { title: '可展示方式', render: (_, row) => row.choices.length ? <Space wrap size={4}>{row.choices.map(choice => <Tag key={choice} color="blue">{choice}</Tag>)}</Space> : '当前环境不可付' },
      { title: '隐藏原因', render: (_, row) => row.hidden.length ? row.hidden.join('；') : '无' },
      { title: '运行约束', dataIndex: 'note' },
    ]} />
    <Typography.Text type="secondary">预览仅按该版本生效值过滤，不签发支付会话；实际方式以首次准入冻结条款及实际执行能力为准。</Typography.Text>
  </Space>
}

function fields(contract?: Contract) {
  const result = new Map<string, { value: string; origin: string }>()
  for (const [item, { configuration }] of Object.entries(contract?.items ?? {})) {
    for (const [key, value] of Object.entries(configuration.values)) {
      const source = configuration.origins[key]
      result.set(item + ' / ' + key, { value: value.value, origin: source ? [source.layer, source.sourceCode, source.sourceVersion].join(' · ') : '—' })
    }
  }
  return result
}

function Comparison({ current, target }: { current?: Contract; target: Contract }) {
  const left = fields(current), right = fields(target)
  const rows = Array.from(new Set([...left.keys(), ...right.keys()])).sort().map(key => ({
    key, before: left.get(key)?.value, after: right.get(key)?.value, from: left.get(key)?.origin, to: right.get(key)?.origin,
  }))
  return <Table size="small" dataSource={rows} scroll={{ x: 820 }} columns={[
    { title: '条款', dataIndex: 'key' }, { title: '生效值', dataIndex: 'before' }, { title: '原来源', dataIndex: 'from' },
    { title: '所选值', render: (_, row) => row.before !== row.after ? <Tag color="blue">{row.after ?? '移除'}</Tag> : row.after },
    { title: '所选来源', dataIndex: 'to' },
  ]} />
}

export default function Contracts({ merchant }: { merchant: Merchant }) {
  const request = useUpms()
  const [active, setActive] = useState<Contract>()
  const [target, setTarget] = useState<Contract>()
  const [rows, setRows] = useState<Contract[]>([])
  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const catalog = useCatalog()
  const [selection, select] = useState<Selection>()
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const keys = useRef(new Map<string, string>())
  const running = useRef(false)
  function keyFor(body: object) {
    const ref = JSON.stringify(body)
    if (!keys.current.has(ref)) keys.current.set(ref, crypto.randomUUID())
    return keys.current.get(ref)!
  }
  async function run(operation: () => Promise<void>) {
    if (running.current || loading) return
    running.current = true
    setError(''); setNotice(''); setLoading(true)
    try { await operation() } catch (e) { setError(upmsErrorText(e)) }
    finally { running.current = false; setLoading(false) }
  }
  async function post<T>(path: string, body: object) {
    const { data } = await request<T>(path, body)
    if (data == null) throw new Error('未返回业务数据')
    return data
  }
  async function list(id: string, number = 1, head?: Contract) {
    const filter = head ? { contractId: head.id } : { merchantId: id }
    const result = await requestPage<Contract>(request, contracts + (head ? 'history' : 'page'), { ...filter, page: number, size: pageSize })
    setPage(number); setRows(result.data); setTotal(result.total); setActive(head); setTarget(undefined)
    select(undefined)
  }
  useEffect(() => {
    let current = true
    void requestPage<Contract>(request, contracts + 'page', { merchantId: merchant.id, page: 1, size: pageSize })
      .then(result => { if (current) { setRows(result.data); setTotal(result.total) } })
      .catch(reason => { if (current) setError(upmsErrorText(reason)) })
      .finally(() => { if (current) setLoading(false) })
    return () => { current = false }
  }, [merchant.id, request])
  async function sign(preview: boolean) {
    if (!selection) throw new Error("请选择销售方案")
    const payload = { merchantId: merchant.id, ...selection }
    const body = { ...payload, requestKey: keyFor({ payload, generation: active?.generation }) }
    if (preview) { setTarget(await post<Contract>(contracts + 'preview', body)); return }
    const result = active
      ? await post<Contract>(contracts + 'append', { contractId: active.id, expectedGeneration: active.generation, baseRevision: active.activeRevision, terms: body })
      : await post<Contract>(contracts + 'sign', body)
    await open(result.id)
    setTarget(result); setNotice('已保存版本，请确认额度发布成功后启用。')
  }
  async function open(id: string) {
    const head = await post<Contract>(contracts + 'detail', { id })
    await list(head.merchantId, 1, head)
  }
  async function activate(row: Contract) {
    if (!active) return
    const body = { contractId: active.id, expectedGeneration: active.generation, expectedActiveRevision: active.activeRevision, targetRevision: row.revision }
    await post(contracts + 'activate', { ...body, requestKey: keyFor(body) })
    await open(active.id); setNotice('新版本已启用，已创订单保持原条款。')
  }
  return <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      {catalog.error && <Alert type="error" message={catalog.error} />}
      {error && <Alert type="error" message={error} />}
      {notice && <Alert type="success" message={notice} />}
      <Typography.Text strong>{active ? '合约版本历史' : '已签约产品'}</Typography.Text>
      {active && <Space><Button onClick={() => run(() => list(merchant.id))}>返回合约列表</Button>当前生效 v{active.activeRevision} · {active.status}</Space>}
      <Table loading={loading} rowKey={row => row.id + '-' + row.revision} dataSource={rows} pagination={{ current: page, pageSize, total, showSizeChanger: false, onChange: number => run(() => list(merchant.id, number, active)) }} columns={[
        { title: '产品 ID', dataIndex: 'productId' }, { title: '计划版本 ID', dataIndex: 'planVersionId' },
        { title: '版本', render: (_, row) => <Tag color={row.activeRevision === row.revision ? 'green' : undefined}>v{row.revision}</Tag> },
        { title: '操作', render: (_, row) => active ? <Space wrap>
          <Button onClick={() => setTarget(row)}>对比条款</Button>
          <Popconfirm title="按该修订准备额度？" onConfirm={() => run(async () => {
            const receipt = await post<{ state: string; deliveryStatus: string }>('/productmng/limit-publications/publish', {
              payeeMerchantId: row.merchantId, productId: row.productId, expectedContractId: row.id,
              expectedRevision: row.revision, expectedSnapshotHash: row.snapshotHash,
            })
            setNotice('额度状态 ' + receipt.state + ' · 投递 ' + receipt.deliveryStatus)
          })}><Button>准备额度</Button></Popconfirm>
          {row.revision >= active.activeRevision && <Button onClick={() => run(async () => {
            const result = await post<{ state: string }>('/productmng/limit-publications/publish', { payeeMerchantId: row.merchantId, productId: row.productId, expectedContractId: row.id, expectedRevision: row.revision, expectedSnapshotHash: row.snapshotHash })
            setNotice('额度发布状态 ' + result.state)
          })}>发布额度</Button>}
          {row.revision > active.activeRevision && <Popconfirm title="启用该版本？只影响新订单。" onConfirm={() => run(() => activate(row))}><Button>启用</Button></Popconfirm>}
        </Space> : <Space wrap>
          <Button onClick={() => run(() => open(row.id))}>版本历史</Button>
        </Space> },
      ]} />
      <Typography.Title level={5}>{active ? '追加版本' : '首次签约'}</Typography.Title>
      <Signing rows={catalog.rows} productId={active?.productId} selection={selection} change={v => { select(v); setTarget(undefined) }} />
        <Space><Button onClick={() => run(() => sign(true))}>预览条款</Button><Popconfirm title="确认签署并保存快照？" onConfirm={() => run(() => sign(false))}><Button type="primary">{active ? '追加版本' : '签约'}</Button></Popconfirm></Space>
      {target && <Comparison current={active} target={target} />}
      <CheckoutPreview contract={target ?? active} />
  </Space>
}
