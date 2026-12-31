import { upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { Alert, Button, Drawer, Input, Popconfirm, QRCode, Select, Space, Table, Tag, Typography } from 'antd'
import { loadProfiles, profileLabel, type Rule } from './routing'
import { useRef, useState } from 'react'

type Scope = { merchantId: string; productId: string }
type Store = { storeId: string; storeCode: string; storeName: string; active: boolean; rowVersion: number }

type Mode = 'INHERIT' | 'DISABLED' | 'PROFILE'
type Entry = {
  id: string
  staticProduct: boolean
  assignment: { storeId?: string; mode: Mode; profileRef?: string; rowVersion: number }
}
type Settings = { stores: Store[]; entries: Entry[] }
const api = '/merchantmng/collections/'
const labels = { PROFILE: '指定方案', DISABLED: '停用收款', INHERIT: '继承默认' }

export function StoreCollections({ merchantId, productId }: Scope) {
  const request = useUpms()
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const running = useRef(false)
  const [error, setError] = useState('')
  const [settings, setSettings] = useState<Settings>()
  const [code, setCode] = useState('')
  const [name, setName] = useState('')
  const [editing, setEditing] = useState<{ store?: Store; entry?: Entry }>()
  const [mode, setMode] = useState<Mode>('INHERIT')
  const [rules, setRules] = useState<Rule[]>([])
  const [profiles, setProfiles] = useState<string[]>([])
  const [ref, setRef] = useState('')
  const [qr, setQr] = useState<{ label: string; url: string }>()
  const scope = { merchantId, productId }

  async function run(action: () => Promise<void>) {
    if (running.current) return
    running.current = true
    setBusy(true)
    setError('')
    setQr(undefined)
    try { await action() } catch (e) { setError(upmsErrorText(e)) }
    finally { running.current = false; setBusy(false) }
  }

  async function refresh() {
    setEditing(undefined)
    const [{ data }, published] = await Promise.all([
      request<Settings>(api + 'settings', scope), loadProfiles(request, merchantId),
    ])
    setProfiles(published)
    if (!data) throw new Error('无法读取门店配置')
    setSettings(data)
  }

  function edit(store?: Store, entry?: Entry) {
    setQr(undefined)
    setRules([])
    setEditing({ store, entry })
    setMode(entry?.assignment.mode ?? 'INHERIT')
    setRef(entry?.assignment.profileRef ?? '')
  }

  function save() {
    if (!editing) return
    void run(async () => {
      await request(api + 'assign', {
        scope, storeId: editing.store?.storeId, mode,
        profileRef: mode === 'PROFILE' ? ref : undefined,
        rowVersion: editing.entry?.assignment.rowVersion ?? 0,
      })
      await refresh()
    })
  }

  const rows = [undefined, ...(settings?.stores ?? [])].map(store => ({
    store, label: store ? store.storeName + ' · ' + store.storeCode : '商户默认',
    entry: settings?.entries.find(item => (item.assignment.storeId ?? undefined) === store?.storeId),
  }))

  return <>
    <Button onClick={() => { setOpen(true); setSettings(undefined); void run(refresh) }}>门店收款</Button>
    <Drawer title={'门店收款 · ' + productId} open={open} width={840} onClose={() => setOpen(false)}>
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Text>商户 {merchantId} · 门店档案跨产品共用，收款方案仅对当前产品的新订单生效。</Typography.Text>
        {error && <Alert type="error" showIcon message={error} />}
        <Space wrap>
          <Input placeholder="门店编码" maxLength={64} value={code} onChange={e => setCode(e.target.value)} />
          <Input placeholder="门店名称" maxLength={128} value={name} onChange={e => setName(e.target.value)} />
          <Button type="primary" disabled={busy || !code.trim() || !name.trim()} onClick={() => run(async () => {
            await request(api + 'store', { merchantId, storeCode: code.trim(), storeName: name.trim(), active: true, rowVersion: 0 })
            setCode('')
            setName('')
            await refresh()
          })}>新增门店</Button>
          <Button disabled={busy} onClick={() => run(refresh)}>刷新</Button>
        </Space>
        <Table loading={busy} rowKey={row => row.store?.storeId ?? 'default'} dataSource={settings ? rows : []}
          pagination={{ pageSize: 8 }} columns={[
            { title: '收款范围', render: (_, { store, label }) => <Space direction="vertical">
              {label}
              {store && <Typography.Text type="secondary" copyable>{store.storeId}</Typography.Text>}
              {store && !store.active && <Tag color="red">门店停用</Tag>}
            </Space> },
            { title: '方案版本', render: (_, { store, entry }) => entry?.assignment.profileRef ? profileLabel(entry.assignment.profileRef) :
              (entry?.assignment.mode === 'DISABLED' ? '停用收款' : store ? '继承商户默认' : '合约默认') },
            { title: '操作', render: (_, { store, entry, label }) => <Space wrap>
              <Button disabled={busy || store?.active === false} onClick={() => edit(store, entry)}>配置</Button>
              {entry?.staticProduct && entry.assignment.mode !== 'DISABLED' && store?.active !== false &&
                <Button disabled={busy} onClick={() => run(async () => {
                  setEditing(undefined)
                  const { data } = await request<string>('/merchantmng/merchants/collection-url', { id: entry.id })
                  if (data) setQr({ label, url: data })
                })}>静态码</Button>}
              {store && <Popconfirm title="变更门店状态将影响该门店所有产品的新订单，确认继续？" onConfirm={() => run(async () => {
                await request(api + 'store', { ...store, merchantId, active: !store.active })
                await refresh()
              })}><Button disabled={busy} danger={store.active}>{store.active ? '停用' : '启用'}</Button></Popconfirm>}
            </Space> },
          ]} />
        {editing && <Space direction="vertical">
          <Typography.Text strong>{editing.store?.storeName ?? '商户默认'} · 收款设置</Typography.Text>
          <Space wrap>
            <Select<Mode> disabled={busy} value={mode} onChange={value => { setMode(value); setRules([]) }} options={(Object.keys(labels) as Mode[]).map(value => ({
              value, label: value === 'INHERIT' && !editing.store ? '使用合约默认' : labels[value],
            }))} />
            {mode === 'PROFILE' && <Select showSearch optionFilterProp="label" placeholder="选择已发布的收款方案"
              value={ref || undefined} disabled={busy} style={{ width: 310 }} notFoundContent="请先在渠道账户与收款方案中发布"
              options={profiles.map(value => ({ value, label: profileLabel(value) }))}
              onChange={value => { setRef(value); setRules([]) }} />}
            {mode === 'PROFILE' && <Button disabled={busy || !profiles.includes(ref)} onClick={() => run(async () => {
              setRules([])
              const { data } = await request<Rule[]>(api + 'rules', { payeeMerchantId: merchantId, profileRef: ref })
              setRules(data ?? [])
            })}>查看渠道</Button>}
            <Popconfirm title="确认更新收款设置？已创建订单继续使用原方案。" onConfirm={save}>
              <Button type="primary" disabled={busy || (mode === 'PROFILE' && !profiles.includes(ref))}>保存</Button>
            </Popconfirm>
            <Button onClick={() => setEditing(undefined)}>取消</Button>
          </Space>
          {rules.length > 0 && <Table size="small" dataSource={rules} rowKey={r =>
            JSON.stringify([r.bindingCode, r.channel, r.accessMode, r.method])} columns={[
            { title: '路由顺序', render: (_, __, index) => index + 1 },
            { title: '渠道', dataIndex: 'channel' }, { title: '接入', dataIndex: 'accessMode' },
            { title: '支付方式', dataIndex: 'method' }, { title: '绑定编码', dataIndex: 'bindingCode' },
          ]} />}
        </Space>}
        {!editing && !qr && <Typography.Text type="secondary">静态码产品首次保存配置后可显示二维码。切换方案无需重新打印。</Typography.Text>}
        {qr && <Space direction="vertical"><Typography.Text strong>{qr.label}</Typography.Text>
          <QRCode value={qr.url} size={220} /><Typography.Text copyable>{qr.url}</Typography.Text></Space>}
      </Space>
    </Drawer>
  </>
}
