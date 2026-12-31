import { requestPage, upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { StaticCheckoutGrant } from './StaticCheckoutGrant'
import { Alert, Button, Drawer, Space, Table } from 'antd'
import { useEffect, useState } from 'react'
import MerchantDirectory from './MerchantDirectory'
import { type Merchant } from './merchant'
import { MerchantRouting } from './MerchantRouting'
import { StoreCollections } from './StoreCollections'

type Contract = { id: string; productId: string; status: string; activeRevision: number }
function StoreProducts({ merchant }: { merchant: Merchant }) {
  const request = useUpms()
  const [page, setPage] = useState(1)
  const [result, setResult] = useState<{ data: Contract[]; total: number }>()
  const [error, setError] = useState('')
  useEffect(() => {
    let current = true
    void requestPage<Contract>(request, '/merchantmng/product/merchant-contracts/page', { merchantId: merchant.id, page, size: 10 })
      .then(data => { if (current) setResult(data) })
      .catch(e => { if (current) setError(upmsErrorText(e)) })
    return () => { current = false }
  }, [merchant.id, page, request])
  if (error) return <Alert type="error" message={error} showIcon />
  return <Table<Contract> rowKey="id" loading={!result} dataSource={result?.data ?? []}
    locale={{ emptyText: '暂无签约产品，请先在商户管理中签约' }}
    pagination={{ current: page, pageSize: 10, total: result?.total ?? 0, showSizeChanger: false,
      onChange: n => { setResult(undefined); setPage(n) } }}
    columns={[
      { title: '已签约产品 ID', dataIndex: 'productId' }, { title: '合约状态', dataIndex: 'status' },
      { title: '生效版本', dataIndex: 'activeRevision' },
      { title: '操作', render: (_, row) => <StoreCollections merchantId={merchant.id} productId={row.productId} /> },
    ]} />
}

export default function Collections() {
  const [merchant, setMerchant] = useState<Merchant>()
  return <>
    <MerchantDirectory title="收款管理" actions={item => <Space wrap>
      <MerchantRouting key={item.id} merchantId={item.id} />
      <Button onClick={() => setMerchant(item)}>门店配置</Button>
    </Space>} />
    {merchant && <Drawer open title={'门店配置 · ' + merchant.name} width={840} onClose={() => setMerchant(undefined)}>
      <StaticCheckoutGrant key={merchant.id} merchantId={merchant.id} />
      <StoreProducts merchant={merchant} />
    </Drawer>}
  </>
}
