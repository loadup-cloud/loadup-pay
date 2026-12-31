import { LazyRoute, type AdminRouterItem } from '@loadup-cloud/admin-core'
import { AppstoreOutlined, BankOutlined, ShopOutlined } from '@ant-design/icons'
import { lazy } from 'react'

const Merchants = lazy(() => import('.'))
const Products = lazy(() => import('./Products'))
const Collections = lazy(() => import('./Collections'))

const routes: AdminRouterItem[] = [
  {
    path: 'merchants',
    element: <LazyRoute><Merchants /></LazyRoute>,
    meta: { key: '/merchants', label: '商户管理', title: '商户管理', icon: <ShopOutlined />, requiresMenuGrant: true, order: 10 },
  },
  {
    path: 'products',
    element: <LazyRoute><Products /></LazyRoute>,
    meta: { key: '/products', label: '产品与销售方案', title: '产品与销售方案', icon: <AppstoreOutlined />, requiresMenuGrant: true, order: 11 },
  },
  {
    path: 'collections',
    element: <LazyRoute><Collections /></LazyRoute>,
    meta: { key: '/collections', label: '收款管理', title: '收款管理', icon: <BankOutlined />, requiresMenuGrant: true, order: 12 },
  },
]
export default routes
