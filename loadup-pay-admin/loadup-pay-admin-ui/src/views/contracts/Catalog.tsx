import { upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { Alert, Button, Checkbox, Form, Input, InputNumber, Select, Space, Table, Tabs } from 'antd'
import { useState } from 'react'

import { kinds, base, type Kind, type Range, type Entry, type Selection } from './useCatalog'
const required = [{ required: true }]
const options = (rows: Entry[]) => rows.map(r => ({ value: r.id, label: r.code + ' · v' + r.version }))
function fields(rows: Entry[], ids?: string[]) {
  return rows.filter(g => ids?.includes(g.id)).flatMap(g => rows.filter(c => g.definition.conditionIds?.includes(c.id)).map(c => ({ ...c, group: g.code })))
}
function Value({ field, value, policy, onChange }: { field: Entry; value?: string; policy?: Range; onChange?: (next: string) => void }) {
  const d = field.definition
  const list = policy?.allowedValues?.length ? policy.allowedValues : d.allowedValues
  if (list?.length || d.type === 'BOOLEAN') return <Select style={{ minWidth: 108 }} value={value} onChange={onChange}
    options={(list?.length ? list : ['true', 'false']).map(v => ({ value: v, label: v === 'true' ? '是' : v === 'false' ? '否' : v }))} />
  return <Input value={value} placeholder={[policy?.minimum ?? d.minimum, policy?.maximum ?? d.maximum].join(' ~ ')} onChange={event => onChange?.(event.target.value)} />
}
const channel = (k: string) => /^channel\.[^.]+\.[^.]+\.[^.]+\.enabled$/.test(k)
export function Signing({ rows, productId, selection, change }: { rows: Entry[]; productId?: string; selection?: Selection; change: (s?: Selection) => void }) {
  const available = rows.filter(r => r.status === 'PUBLISHED')
  const plans = available.filter(r => r.kind === 'SALES_PLAN' && available.some(p => p.id === r.definition.productVersionId && (!productId || p.productId === productId)))
  const plan = plans.find(p => p.id === selection?.planVersionId)
  const product = rows.find(p => p.id === plan?.definition.productVersionId)
  const items = fields(rows, product?.definition.groupIds)
  const defaults = Object.fromEntries(items.map(f => [f.code, plan?.definition.values?.[f.code] ?? product?.definition.defaults?.[f.code] ?? f.definition.defaultValue]))
  const selected = { ...defaults, ...selection?.values }
  const count = new Set(Object.keys(selected).filter(k => channel(k) && selected[k] === 'true').map(k => k.split('.')[1])).size
  const max = plan?.definition.maxChannels ?? 0
  function update(key: string, next: string) {
    if (!selection) return
    const values = { ...selection.values, [key]: next }
    if (values['refund.enabled'] === 'false') {
      delete values['refund.windowSeconds']; delete values['refund.partialAllowed']
    }
    change({ ...selection, values })
  }
  return <>
    <Select style={{ width: 340 }} placeholder="选择已发布销售方案" options={options(plans)} value={plan?.id} onChange={id => {
      const source = rows.find(r => r.id === plans.find(p => p.id === id)?.definition.productVersionId)
      if (source?.productId) change({ planVersionId: id, productId: source.productId, values: {} })
    }} />
    {plan && <>
      {max > 0 && <Alert type={count && count <= max ? 'info' : 'error'} message={'已选 ' + count + ' 个渠道，允许 1 至 ' + max + ' 个'} />}
      <Table size="small" rowKey="id" pagination={false} dataSource={items.filter(f => !(channel(f.code) && defaults[f.code] !== 'true')
        && !(selected['refund.enabled'] === 'false' && ['refund.windowSeconds', 'refund.partialAllowed'].includes(f.code)))} columns={[
        { title: '条件组', dataIndex: 'group' }, { title: '条件', dataIndex: 'code' },
        { title: '默认值', render: (_, f) => defaults[f.code] },
        { title: '签约值', render: (_, f) => plan.definition.merchantPolicies?.[f.code] ? <Value field={f} policy={plan.definition.merchantPolicies[f.code]} value={selected[f.code]} onChange={v => update(f.code, v)} /> : '固定' },
      ]} />
    </>}
  </>
}

export function CatalogEditor({ rows, refresh }: { rows: Entry[]; refresh: () => void }) {
  const request = useUpms()
  const [kind, setKind] = useState<Kind>('PRODUCT')
  const [form] = Form.useForm()
  const [editing, setEditing] = useState<Entry>()
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  const groups = Form.useWatch('groupIds', form)
  const source = Form.useWatch('productVersionId', form)
  const published = (k: Kind) => rows.filter(r => r.status === 'PUBLISHED' && r.kind === k)
  const product = rows.find(r => r.id === source)
  const selected = fields(rows, kind === 'PRODUCT' ? groups : product?.definition.groupIds)
  function edit(row?: Entry) {
    form.resetFields()
    setEditing(row?.status === 'DRAFT' ? row : undefined)
    if (row) form.setFieldsValue({ ...row.definition, code: row.code, version: row.status === 'DRAFT' ? row.version : row.version + 1,
      grants: Object.keys(row.definition.merchantPolicies ?? {}) })
    setFailure('')
  }
  async function execute(action: string, row?: Entry) {
    setBusy(true); setFailure('')
    try {
      let body: object
      if (row) body = { id: row.id, expectedRowVersion: row.rowVersion }
      else {
        const { code, version, grants, ...d } = await form.validateFields()
        let definition: object = d
        if (kind === 'CONDITION') definition = { ...d, key: code }
        if (kind === 'PRODUCT') definition = { ...d, capabilityCode: 'payment.collect' }
        if (kind === 'SALES_PLAN') {
          const merchantPolicies = Object.fromEntries((grants ?? []).map((k: string) => [k, d.merchantPolicies?.[k] ?? {}]))
          definition = { ...d, merchantPolicies, saleStartsAt: new Date().toISOString() }
        }
        body = { kind, code, version, definition, id: editing?.id, expectedRowVersion: editing?.rowVersion }
      }
      await request<Entry>(base + action, body)
      edit(); refresh()
    } catch (err) { setFailure(upmsErrorText(err)) } finally { setBusy(false) }
  }
  return <Space direction="vertical" style={{ width: '100%' }}>
    <Tabs activeKey={kind} onChange={v => { edit(); setKind(v as Kind) }} items={Object.entries(kinds).map(([key, label]) => ({ key, label }))} />
    {failure && <Alert type="error" message={failure} />}
    <Form form={form} layout="vertical" preserve={false} initialValues={{ version: 1, required: true, type: 'BOOLEAN', maxChannels: 0 }}>
      <Space wrap>
        <Form.Item name="code" label="业务编码" rules={required}><Input disabled={!!editing} /></Form.Item>
        <Form.Item name="version" label="版本" rules={required}><InputNumber disabled={!!editing} min={1} precision={0} /></Form.Item>
      </Space>
      {kind === 'CONDITION' && <>
        <Space wrap>
          <Form.Item name="type" label="类型"><Select style={{ width: 130 }} options={['BOOLEAN','INTEGER','DECIMAL','STRING'].map(value => ({ value }))} /></Form.Item>
          <Form.Item name="defaultValue" label="默认值"><Input /></Form.Item>
          <Form.Item name="required" label="必填" valuePropName="checked"><Checkbox /></Form.Item>
          <Form.Item name="minimum" label="数值下限"><Input /></Form.Item><Form.Item name="maximum" label="数值上限"><Input /></Form.Item>
        </Space>
        <Form.Item name="allowedValues" label="候选值（回车分隔）"><Select mode="tags" /></Form.Item>
        <Form.Item name="editableLayers" label="允许调整"><Checkbox.Group options={[{ value: 'SALES_PLAN', label: '销售方案' }, { value: 'MERCHANT', label: '商户签约' }]} /></Form.Item>
      </>}
      {kind === 'CONDITION_GROUP' && <Form.Item name="conditionIds" label="组合已发布条件" rules={required}><Select mode="multiple" options={options(published('CONDITION'))} /></Form.Item>}
      {kind === 'PRODUCT' && <Form.Item name="groupIds" label="选用条件组" rules={required}><Select mode="multiple" options={options(published('CONDITION_GROUP'))} /></Form.Item>}
      {kind === 'SALES_PLAN' && <>
        <Form.Item name="productVersionId" label="产品版本" rules={required}><Select options={options(published('PRODUCT'))} /></Form.Item>
        <Form.Item name="maxChannels" label="商户最多可选渠道（无渠道填 0）" rules={required}><InputNumber min={0} precision={0} /></Form.Item>
        <Form.Item name="grants" label="允许商户调整"><Checkbox.Group options={selected.filter(f => f.definition.editableLayers?.includes('MERCHANT')).map(f => ({ label: f.code, value: f.code }))} /></Form.Item>
      </>}
      {['PRODUCT','SALES_PLAN'].includes(kind) && <Table rowKey="id" size="small" pagination={false} dataSource={selected} columns={[
        { title: '条件组', dataIndex: 'group' }, { title: '条件', dataIndex: 'code' },
        { title: '上级值', render: (_, f) => product?.definition.defaults?.[f.code] ?? f.definition.defaultValue ?? '—' },
        { title: '本层取值', render: (_, f) => kind === 'PRODUCT' || f.definition.editableLayers?.includes('SALES_PLAN')
          ? <Form.Item style={{ margin: 0 }} name={[kind === 'PRODUCT' ? 'defaults' : 'values', f.code]}><Value field={f} /></Form.Item> : '固定' },
        { title: '签约范围', render: (_, f) => kind === 'SALES_PLAN' && f.definition.editableLayers?.includes('MERCHANT')
          ? ['DECIMAL','INTEGER'].includes(f.definition.type ?? '') ? <Space>
            <Form.Item name={['merchantPolicies',f.code,'minimum']}><Input placeholder="最小" /></Form.Item>
            <Form.Item name={['merchantPolicies',f.code,'maximum']}><Input placeholder="最大" /></Form.Item></Space>
            : <Form.Item name={['merchantPolicies',f.code,'allowedValues']}><Select mode="tags" style={{ minWidth: 128 }} /></Form.Item> : '—' },
      ]} />}
      <Space><Button type="primary" loading={busy} onClick={() => void execute('save')}>{editing ? '保存修改' : '创建草稿'}</Button><Button onClick={() => edit()}>清空</Button><Button onClick={refresh}>刷新</Button></Space>
    </Form>
    <Table rowKey="id" size="small" dataSource={rows.filter(r => r.kind === kind)} columns={[
      { title: '编码', dataIndex: 'code' }, { title: '版本', dataIndex: 'version' }, { title: '状态', dataIndex: 'status' },
      { title: '操作', render: (_, r) => <Space><Button onClick={() => edit(r)}>{r.status === 'DRAFT' ? '编辑' : '复制新版'}</Button>
        {r.status !== 'RETIRED' && <Button disabled={busy} onClick={() => void execute(r.status === 'DRAFT' ? 'publish' : 'retire', r)}>{r.status === 'DRAFT' ? '发布' : '停售'}</Button>}</Space> },
    ]} />
  </Space>
}
