import { useUserStore, isSuperAdmin, upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { Alert, App, Button, Col, Divider, Drawer, Form, Input, Popconfirm, Row, Select, Space } from 'antd'
import { useState } from 'react'
import Contracts from './Contracts'
import MerchantDirectory from './MerchantDirectory'
import { merchantApi, types, type Merchant } from './merchant'

const basic = [
  ['merchantCode', '商户编码', 64], ['name', '商户名称', 200], ['shortName', '简称', 100], ['logoUrl', 'Logo 地址', 512],
  ['type', '商户类型', 32], ['industry', '行业编码', 64], ['country', '国家代码', 2], ['province', '省份', 64], ['city', '城市', 64],
] as const
const privateFields = [
  ['registrationNo', '登记号', 64], ['address', '详细地址', 500], ['contactName', '联系人', 100],
  ['contactPhone', '联系电话', 32], ['contactEmail', '联系邮箱', 200],
] as const

function Profile({ item, close, saved, writable }: { item?: Merchant; close: () => void; saved: () => void; writable: boolean }) {
  const request = useUpms()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function save(values: Record<string, string>) {
    if (busy || !writable) return
    setBusy(true)
    try {
      const body = Object.fromEntries(Object.entries(values).map(([k, v]) => [k, v?.trim()]))
      for (const [field] of privateFields) if (!body[field]) delete body[field]
      await request(merchantApi + (item ? 'update' : 'create'), {
        ...body, country: body.country.toUpperCase(), id: item?.id, expectedRowVersion: item?.rowVersion,
      })
      saved()
    } catch (e) { setError(upmsErrorText(e)) }
    finally { setBusy(false) }
  }
  const initial = item ? Object.fromEntries(basic.map(([k]) => [k, item[k]])) : { type: 'ENTERPRISE', country: 'CN' }
  return <Drawer open title={item ? '商户信息 · ' + item.name : '新增商户'} width={680} onClose={close} maskClosable={!busy}>
    {error && <Alert showIcon type="error" message={error} />}
    <Form layout="vertical" initialValues={initial} disabled={busy || !writable} onFinish={save}>
      <Row gutter={16}>
        {basic.map(([key, label, max]) => <Col key={key} xs={24} sm={12}>
          <Form.Item name={key} label={label} rules={[
            { required: ['merchantCode', 'name', 'type', 'industry', 'country'].includes(key), whitespace: true },
            ...(['merchantCode', 'industry'].includes(key) ? [{ pattern: /^[A-Za-z0-9][A-Za-z0-9_.-]*$/, message: '请输入字母或数字开头的编码' }] : []),
            ...(key === 'country' ? [{ pattern: /^[a-zA-Z]{2}$/, message: '请输入两位国家代码' }] : []),
            ...(key === 'logoUrl' ? [{ pattern: /^https:\/\//, message: '请输入 HTTPS 地址' }] : []),
          ]}>
            {key === 'type' ? <Select options={types} /> : <Input maxLength={max} disabled={busy || !writable || (!!item && key === 'merchantCode')} />}
          </Form.Item>
        </Col>)}
      </Row>
      <Divider>登记与联系信息</Divider>
      {item && <Alert type="info" message="敏感信息仅展示脱敏提示，留空保留原值。" />}
      <Row gutter={16}>
        {privateFields.map(([key, label, max]) => <Col key={key} xs={24} sm={12}>
          <Form.Item name={key} label={label}><Input autoComplete="off" maxLength={max} placeholder={item?.[key]} /></Form.Item>
        </Col>)}
      </Row>
      {writable && <Button type="primary" loading={busy} htmlType="submit">保存商户</Button>}
    </Form>
  </Drawer>
}

export default function Merchants() {
  const request = useUpms()
  const { message } = App.useApp()
  const session = useUserStore(state => state.session)
  const can = (permission: string) => isSuperAdmin(session) || !!session?.permissions?.includes(permission)
  const [profile, setProfile] = useState<{ item?: Merchant }>()
  const [signing, setSigning] = useState<Merchant>()
  const [revision, refresh] = useState(0)

  async function status(item: Merchant) {
    try {
      await request(merchantApi + 'status', { id: item.id, expectedRowVersion: item.rowVersion,
        status: item.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE' })
      refresh(n => n + 1)
    } catch (e) { void message.error(upmsErrorText(e)) }
  }

  return <>
    <MerchantDirectory title="商户管理" revision={revision}
      extra={can('merchant:write') && <Button type="primary" onClick={() => setProfile({})}>新增商户</Button>}
      actions={item => <Space wrap size={4}>
        <Button size="small" onClick={() => setProfile({ item })}>商户信息</Button>
        {can('contract:merchant:read') && <Button size="small" type="primary" onClick={() => setSigning(item)}>签约管理</Button>}
        {can('merchant:manage') && <Popconfirm title={'确认' + (item.status === 'ACTIVE' ? '停用' : '启用') + item.name + '？'}
          onConfirm={() => status(item)}><Button size="small" danger={item.status === 'ACTIVE'}>{item.status === 'ACTIVE' ? '停用' : '启用'}</Button></Popconfirm>}
      </Space>} />
    {profile && <Profile item={profile.item} close={() => setProfile(undefined)} writable={can('merchant:write')}
      saved={() => { setProfile(undefined); refresh(n => n + 1); void message.success('商户已保存') }} />}
    {signing && <Drawer open width={1100} title={'签约管理 · ' + signing.name + ' · ' + signing.merchantCode} onClose={() => setSigning(undefined)}>
      <Contracts merchant={signing} />
    </Drawer>}
  </>
}
