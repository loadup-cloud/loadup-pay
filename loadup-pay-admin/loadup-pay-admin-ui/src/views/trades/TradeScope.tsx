import { requestPage, upmsErrorText, useUpms, isSuperAdmin, useUserStore } from '@loadup-cloud/admin-core'
import { Alert, AutoComplete, Button, Space, Typography } from 'antd'
import { useEffect, useState } from 'react'
import { merchantApi, type Merchant } from '../contracts/merchant'

type Store = { storeId: string; storeName: string; storeCode: string }
type Choice = { value: string; id: string }
export type Scope = { payeeMerchantId?: string; storeId?: string; merchantKeyword?: string; storeKeyword?: string }

export default function TradeScope({ apply }: { apply: (value: Scope) => void }) {
  const request = useUpms()
  const session = useUserStore(state => state.session)
  const canRead = isSuperAdmin(session) || session?.permissions?.includes('merchant:read')
  const [merchant, setMerchant] = useState('')
  const [store, setStore] = useState('')
  const [merchants, setMerchants] = useState<Choice[]>([])
  const [stores, setStores] = useState<Choice[]>([])
  const [error, setError] = useState('')
  const merchantId = merchants.find(m => m.value === merchant)?.id

  useEffect(() => {
    if (!canRead || merchantId) return
    let current = true
    const timer = setTimeout(() => {
      const name = merchant.trim()
      const filters = name ? [{ name }, ...(name.length <= 64 ? [{ merchantCode: name }] : [])] : [{}]
      void Promise.all(filters.map(filter => requestPage<Merchant>(request, merchantApi + 'page', { ...filter, page: 1, size: 30 })))
        .then(pages => {
          if (!current) return
          const rows = new Map(pages.flatMap(page => page.data.map(m => [m.id, m] as const)))
          setMerchants(Array.from(rows.values(), m => ({ id: m.id, value: m.name + ' · ' + m.merchantCode })))
        }).catch(e => { if (current) setError(upmsErrorText(e)) })
    }, 250)
    return () => { current = false; clearTimeout(timer) }
  }, [merchant, merchantId, request, canRead])

  useEffect(() => {
    if (!merchantId || !canRead) return
    let current = true
    void request<Store[]>('/merchantmng/collections/stores', { id: merchantId })
      .then(({ data }) => {
        if (current) setStores((data ?? []).map(s => ({ id: s.storeId, value: s.storeName + ' · ' + s.storeCode })))
      }).catch(e => { if (current) setError(upmsErrorText(e)) })
    return () => { current = false }
  }, [merchantId, request, canRead])

  function changeMerchant(value: string) {
    setMerchant(value)
    setStore('')
    setStores([])
    setError('')
  }

  function search() {
    const storeId = stores.find(s => s.value === store)?.id
    apply({
      payeeMerchantId: merchantId, storeId,
      merchantKeyword: merchantId ? undefined : merchant.trim() || undefined,
      storeKeyword: storeId ? undefined : store.trim() || undefined,
    })
  }

  return <>
    <Space wrap style={{ marginBottom: 12 }}>
      <Typography.Text>商户</Typography.Text>
      <AutoComplete aria-label="商户" allowClear style={{ width: 280 }} options={merchants} value={merchant}
        placeholder="商户名称、编码或 ID" onChange={changeMerchant} />
      <Typography.Text>门店</Typography.Text>
      <AutoComplete aria-label="门店" allowClear style={{ width: 260 }} options={stores} value={store}
        placeholder="门店名称、编码或 ID" onChange={setStore}
        filterOption={(v, option) => !!option?.value.toLowerCase().includes(v.toLowerCase())} />
      <Button type="primary" onClick={search}>筛选交易</Button>
      <Button onClick={() => { changeMerchant(''); apply({}) }}>清除范围</Button>
    </Space>
    {error && <Alert type="warning" showIcon message={'候选项加载失败，可直接输入编码查询。' + error} />}
  </>
}
