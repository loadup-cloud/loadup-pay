import { upmsErrorText, useUpms, isSuperAdmin, useUserStore } from '@loadup-cloud/admin-core'
import { Alert, Button, Popconfirm, Space, Tag, Typography } from 'antd'
import { useCallback, useEffect, useState } from 'react'

type Grant = { id: string; version: number; state: string; validFrom: string; validTo?: string }
const base = '/merchantmng/grants/'

export function StaticCheckoutGrant({ merchantId }: { merchantId: string }) {
  const session = useUserStore(state => state.session)
  const allowed = isSuperAdmin(session) || session?.permissions?.includes('pay:customer:manage')
  const request = useUpms()
  const [grant, setGrant] = useState<Grant | null>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [now, setNow] = useState(() => Date.now())
  const refresh = useCallback(async () => {
    setError('')
    setGrant(undefined)
    try {
      const { data } = await request<Grant[]>(base + 'static-checkout', { id: merchantId })
      setNow(Date.now())
      setGrant(data?.[0] ?? null)
    } catch (e) {
      setError(upmsErrorText(e))
    }
  }, [merchantId, request])
  useEffect(() => { if (allowed) void refresh() }, [allowed, refresh])
  useEffect(() => {
    if (!allowed || grant?.state !== 'ACTIVE') return
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [allowed, grant])
  if (!allowed) return null

  async function change() {
    if (busy || grant === undefined) return
    setBusy(true)
    setError('')
    try {
      const requestKey = crypto.randomUUID()
      if (grant) {
        await request(base + 'revoke', { id: grant.id, expectedVersion: grant.version, requestKey })
      } else {
        await request(base + 'create', {
          principalType: 'MERCHANT_APP', principalId: 'cashier-static', payeeMerchantId: merchantId,
          action: 'CREATE_ORDER', validFrom: new Date().toISOString(), requestKey,
        })
      }
      await refresh()
    } catch (e) {
      setGrant(undefined)
      setError(upmsErrorText(e))
    } finally {
      setBusy(false)
    }
  }
  const active = grant?.state === 'ACTIVE' && Date.parse(grant.validFrom) <= now
    && (!grant.validTo || Date.parse(grant.validTo) > now)
  return <Space direction="vertical" style={{ marginBottom: 20 }}>
    <Space wrap>
      <Typography.Text strong>静态收银台建单授权</Typography.Text>
      {grant !== undefined && <Tag color={active ? 'green' : 'default'}>{active ? '已授权' : grant ? '未生效或已过期' : '未授权'}</Tag>}
      {grant !== undefined && <Popconfirm title={grant ? '撤销后该商户所有门店的静态码将无法新建订单，确认撤销？' : '允许静态收银台为该商户所有门店创建订单，直至撤销？'}
        onConfirm={change} okText="确定" cancelText="取消">
        <Button loading={busy} danger={!!grant}>{grant ? '撤销授权' : '开通建单授权'}</Button>
      </Popconfirm>}
      <Button type="link" disabled={busy || (!error && grant === undefined)} onClick={refresh}>刷新授权</Button>
    </Space>
    <Typography.Text type="secondary">仅允许 cashier-static 创建订单，不包含退款权限。{grant?.validTo && '有效至 ' + new Date(grant.validTo).toLocaleString()}</Typography.Text>
    {error && <Alert type="error" message={error} description="请先刷新授权状态，再决定是否继续。" />}
  </Space>
}
