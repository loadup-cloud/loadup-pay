import { isSuperAdmin, useUserStore, upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { Alert, App, Button, Checkbox, Drawer, Form, Input, InputNumber, Modal, Popconfirm, Select, Space, Table, Tabs, Tag, Typography } from 'antd'
import { useRef, useState } from 'react'
import { channels, loadAccounts, loadProfiles, methods, modes, profileLabel, routingApi, ruleKey, ruleLabel, type Account, type Rule } from './routing'

const labels: Record<string, string> = { ACTIVE: '已启用', SUSPENDED: '已暂停', REVOKED: '已撤销' }
const options = (map: Record<string, string>) => Object.entries(map).map(([value, label]) => ({ value, label }))
const required = [{ required: true, whitespace: true, message: '请填写此项' }]
type InputAccount = Omit<Account, 'revision' | 'version' | 'state'> & {
  identity: Record<string, string>; credentialReference: string; credentialVersion: string
}

function AccountForm({ account, busy, close, submit }: {
  account?: Account; busy: boolean; close: () => void; submit: (body: object) => void
}) {
  const [form] = Form.useForm<InputAccount>()
  const channel = Form.useWatch('channel', form) ?? account?.channel ?? 'WECHAT'
  const mode = Form.useWatch('accessMode', form) ?? account?.accessMode ?? 'DIRECT'
  const provider = mode === 'SERVICE_PROVIDER'
  const fields = (name: string, label: string, optional = false, max = 32) =>
    <Form.Item key={name} name={['identity', name]} label={label} preserve={false} rules={optional ? [] : required}>
      <Input maxLength={max} autoComplete="off" />
    </Form.Item>
  function publish(values: InputAccount) {
    const identity = Object.fromEntries(Object.entries(values.identity).filter(([, v]) => v?.trim()).map(([k, v]) => [k, v.trim()]))
    submit({ ...values, bindingCode: values.bindingCode.trim(), credentialReference: values.credentialReference.trim(),
      credentialVersion: values.credentialVersion.trim(), identity: { ...identity, type: values.channel + '_V1' },
      expectedVersion: account?.version ?? 0 })
  }
  return <Modal open title={account ? '发布账户新版本' : '新增渠道商户账户'} onCancel={() => { if (!busy) close() }} maskClosable={false}
    footer={<Space><Button disabled={busy} onClick={close}>取消</Button>
      <Popconfirm title="发布后立即启用该账户，引用此编码的方案将使用新配置。确认发布？" onConfirm={() => form.submit()}>
        <Button type="primary" loading={busy}>发布并启用</Button>
      </Popconfirm></Space>}>
    <Alert type="info" showIcon message="请填写已部署的凭证引用与版本。不要输入私钥、证书或授权令牌。更新时需重新填写账户身份。" />
    <Form form={form} layout="vertical" disabled={busy} preserve={false} onFinish={publish}
      initialValues={{ channel: account?.channel ?? 'WECHAT', accessMode: account?.accessMode ?? 'DIRECT',
        bindingCode: account?.bindingCode, capabilities: account?.capabilities ?? [], priority: account?.priority ?? 100 }}>
      <Form.Item name="bindingCode" label="账户编码（商户内唯一）" rules={required}><Input disabled={!!account} maxLength={64} /></Form.Item>
      <Space>
        <Form.Item name="channel" label="渠道"><Select disabled={!!account} style={{ width: 180 }} options={options(channels)}
          onChange={() => {
            form.resetFields(['identity', 'credentialReference', 'credentialVersion'])
            form.setFieldsValue({ accessMode: 'DIRECT', capabilities: [] })
          }} /></Form.Item>
        <Form.Item name="accessMode" label="接入模式"><Select disabled={!!account || channel === 'UNIONPAY'} style={{ width: 150 }} options={options(modes)} /></Form.Item>
        <Form.Item name="priority" label="账户优先级" rules={[{ required: true }]}><InputNumber min={0} max={1000000} precision={0} /></Form.Item>
      </Space>
      {channel === 'WECHAT' && <>
        {fields('appId', provider ? '服务商 AppID' : '微信 AppID')}
        {fields('merchantId', provider ? '服务商商户号' : '微信商户号')}
        {provider && fields('subMerchantId', '子商户号')}
        {provider && fields('subAppId', '子商户 AppID（选填）', true)}
      </>}
      {channel === 'ALIPAY' && <>
        {fields('appId', '支付宝 AppID')}{fields('sellerId', '收款方 Seller ID')}
        {fields('operatorAppId', '运营 AppID（选填）', true)}
        {provider && fields('authorizationReference', '商户授权资源引用', false, 128)}
        {provider && fields('authorizationVersion', '授权资源版本', false, 64)}
      </>}
      {channel === 'UNIONPAY' && <Form.Item name={['identity', 'merId']} label="银联商户号" preserve={false}
        rules={[...required, { pattern: /^[0-9]{15}$/, message: '请输入 15 位数字' }]}><Input maxLength={15} /></Form.Item>}
      <Form.Item name="credentialReference" label="签名凭证引用" rules={required}><Input maxLength={128} autoComplete="off" /></Form.Item>
      <Form.Item name="credentialVersion" label="凭证版本" rules={required}><Input maxLength={64} autoComplete="off" /></Form.Item>
      <Form.Item name="capabilities" label="开通的支付方式" rules={[{ required: true, message: '请选择支付方式' }]}>
        <Checkbox.Group options={options(methods).filter(o => channel === 'UNIONPAY'
          ? ['H5', 'QR_CODE'].includes(o.value) : o.value !== 'QR_CODE')} />
      </Form.Item>
    </Form>
  </Modal>
}

export function MerchantRouting({ merchantId }: { merchantId: string }) {
  const request = useUpms()
  const { message } = App.useApp()
  const session = useUserStore(state => state.session)
  const manage = isSuperAdmin(session) || session?.permissions?.includes('merchant:binding:manage')
  const publish = isSuperAdmin(session) || session?.permissions?.includes('merchant:routing:publish')
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [accounts, setAccounts] = useState<Account[]>([])
  const [profiles, setProfiles] = useState<string[]>([])
  const [editing, setEditing] = useState<{ account?: Account }>()
  const [name, setName] = useState('')
  const [rules, setRules] = useState<Rule[]>([])
  const [selected, setSelected] = useState<string>()
  const [view, setView] = useState<{ ref: string; rules: Rule[] }>()
  const running = useRef(false)
  const last = useRef<{ body: string; key: string } | undefined>(undefined)
  const identity = { payeeMerchantId: merchantId }

  async function run(action: () => Promise<void>) {
    if (running.current) return
    running.current = true
    setBusy(true)
    setError('')
    try { await action() } catch (e) {
      const text = upmsErrorText(e)
      setError(text)
      void message.error(text)
    } finally { running.current = false; setBusy(false) }
  }
  async function refresh() {
    const [a, p] = await Promise.all([loadAccounts(request, merchantId), loadProfiles(request, merchantId)])
    setAccounts(a)
    setProfiles(p)
    setSelected(undefined)
  }
  function write(path: string, payload: object) {
    void run(async () => {
      const body = JSON.stringify([path, merchantId, payload])
      if (last.current?.body !== body) last.current = { body, key: crypto.randomUUID().replace(/-/g, '') }
      const { data } = await request<{ spec?: { profileRef: string } }>(routingApi + path,
        { ...identity, ...payload, requestKey: last.current.key })
      if (!data) throw new Error('未收到发布结果，请先刷新确认')
      last.current = undefined
      setEditing(undefined)
      if (data.spec) {
        setView({ ref: data.spec.profileRef, rules })
        setName('')
        setRules([])
        void message.success('方案已发布，可在门店收款中选择')
      } else void message.success('账户状态已更新')
      await refresh()
    })
  }
  function change(account: Account, action: string) {
    write(action, { bindingCode: account.bindingCode, expectedVersion: account.version })
  }
  const available = accounts.filter(a => a.state === 'ACTIVE').flatMap(a => a.capabilities.map(method =>
    ({ bindingCode: a.bindingCode, channel: a.channel, accessMode: a.accessMode, method })))
  const choices = available.filter(r => !rules.some(item => ruleKey(item) === ruleKey(r)))
  const current = choices.find(r => ruleKey(r) === selected)
  const supported = (r: Rule) => available.some(a => ruleKey(a) === ruleKey(r))
  function move(index: number, offset: number) {
    const next = rules.slice()
    next.splice(index + offset, 0, ...next.splice(index, 1))
    setRules(next)
  }
  const accountTab = <Space direction="vertical" style={{ width: '100%' }}>
    {manage && <Button type="primary" disabled={busy} onClick={() => setEditing({})}>新增渠道账户</Button>}
    <Table dataSource={accounts} rowKey="bindingCode" size="small" pagination={{ pageSize: 8 }} columns={[
      { title: '账户编码', dataIndex: 'bindingCode' },
      { title: '渠道 / 接入', render: (_, a) => channels[a.channel] + ' / ' + modes[a.accessMode] },
      { title: '方式', render: (_, a) => a.capabilities.map((m: string) => methods[m]).join('、') },
      { title: '状态', render: (_, a) => <Tag color={a.state === 'ACTIVE' ? 'green' : 'default'}>{labels[a.state]}</Tag> },
      { title: '版本', render: (_, a) => 'v' + a.revision },
      { title: '操作', render: (_, a) => manage && a.state !== 'REVOKED' && <Space wrap>
        <Button disabled={busy} onClick={() => setEditing({ account: a })}>更新并发布</Button>
        {a.state === 'ACTIVE' && <Popconfirm title="暂停后该账户将不再承接新付款，确认暂停？" onConfirm={() => change(a, 'suspendAccount')}>
          <Button disabled={busy}>暂停</Button></Popconfirm>}
        <Popconfirm title="永久撤销后无法再启用此账户编码，确认撤销？" onConfirm={() => change(a, 'revokeAccount')}>
          <Button disabled={busy} danger>撤销</Button></Popconfirm>
      </Space> },
    ]} />
  </Space>
  const planTab = <Space direction="vertical" size="middle" style={{ width: '100%' }}>
    {publish && <>
      <Typography.Text strong>创建收款方案</Typography.Text>
      <Input disabled={busy} maxLength={64} value={name} placeholder="方案名称，例如上海直营店" onChange={e => setName(e.target.value)} />
      <Space wrap>
        <Select showSearch optionFilterProp="label" disabled={busy} value={selected} onChange={setSelected}
          placeholder="选择已启用的渠道账户和支付方式" style={{ width: 460 }}
          options={choices.map(r => ({ value: ruleKey(r), label: ruleLabel(r) }))} />
        <Button disabled={busy || !current || rules.length >= 100} onClick={() => {
          if (current) setRules([...rules, current])
          setSelected(undefined)
        }}>添加规则</Button>
      </Space>
      <Typography.Text type="secondary">按从上到下的顺序选择首个匹配且可用的账户。发布生成独立版本，门店需另行分配。</Typography.Text>
      {rules.map((r, i) => <Space key={ruleKey(r)}>
        <Typography.Text type={supported(r) ? undefined : 'danger'}>{i + 1}. {ruleLabel(r)}{!supported(r) && '（不可用）'}</Typography.Text>
        <Button disabled={busy || !i} onClick={() => move(i, -1)}>上移</Button>
        <Button disabled={busy || i === rules.length - 1} onClick={() => move(i, 1)}>下移</Button>
        <Button disabled={busy} onClick={() => setRules(rules.filter((_, n) => n !== i))}>移除</Button>
      </Space>)}
      <Popconfirm title={'确认发布「' + name.trim() + '」？发布后规则不可修改。'} onConfirm={() => write('publishProfile', { name: name.trim(), rules })}>
        <Button type="primary" disabled={busy || !name.trim() || !rules.length || !rules.every(supported)}>发布方案</Button>
      </Popconfirm>
    </>}
    <Typography.Text strong>已发布方案</Typography.Text>
    <Select showSearch optionFilterProp="label" style={{ width: '100%' }} disabled={busy} value={view?.ref} placeholder="选择方案查看渠道顺序"
      options={profiles.map(ref => ({ label: profileLabel(ref), value: ref }))}
      onChange={ref => run(async () => {
        const { data } = await request<Rule[]>(routingApi + 'rules', { ...identity, profileRef: ref })
        if (data) setView({ ref, rules: data })
      })} />
    {view?.rules.map((r, i) => <div key={ruleKey(r)}>{i + 1}. {ruleLabel(r)}{!supported(r) && '（当前不可用）'}</div>)}
    {publish && view && <Popconfirm title="覆盖当前编辑内容？" onConfirm={() => {
      setName(profileLabel(view.ref).split(' · ')[0])
      setRules(view.rules)
      setSelected(undefined)
    }}><Button disabled={busy}>复制为新方案</Button></Popconfirm>}
  </Space>
  return <>
    <Button onClick={() => { setOpen(true); void run(refresh) }}>渠道账户与收款方案</Button>
    <Drawer open={open} title={'渠道账户与收款方案 · ' + merchantId} width={920} onClose={() => setOpen(false)}
      extra={<Button disabled={busy} onClick={() => run(refresh)}>刷新</Button>}>
      {error && <Alert showIcon type="error" message={error} />}
      <Tabs items={[{ key: 'account', label: '渠道商户账户', children: accountTab },
        { key: 'plan', label: '收款方案', children: planTab }]} />
      {editing && <AccountForm busy={busy} account={editing.account} close={() => setEditing(undefined)}
        submit={body => write('publishAccount', body)} />}
    </Drawer>
  </>
}
