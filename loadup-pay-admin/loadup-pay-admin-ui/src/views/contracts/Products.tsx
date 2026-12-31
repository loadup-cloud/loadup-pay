import { Alert, Button, Card } from 'antd'
import { CatalogEditor } from './Catalog'
import { useCatalog } from './useCatalog'

export default function Products() {
  const catalog = useCatalog()
  return <Card title="产品与销售方案" extra={<Button onClick={catalog.refresh}>刷新目录</Button>}>
    {catalog.error && <Alert type="error" message={catalog.error} showIcon />}
    <CatalogEditor rows={catalog.rows} refresh={catalog.refresh} />
  </Card>
}
