import { LazyRoute, type AdminRouterItem } from '@loadup-cloud/admin-core'
import { TransactionOutlined } from '@ant-design/icons'
import { lazy } from 'react'

const TradeQueryPage = lazy(() => import('.'))

const routes: AdminRouterItem[] = [
  {
    path: 'trades',
    element: <LazyRoute><TradeQueryPage /></LazyRoute>,
    meta: { key: '/trades', label: '交易查询', title: '交易查询', icon: <TransactionOutlined />, requiresMenuGrant: true, order: 9 },
  },
]

export default routes
