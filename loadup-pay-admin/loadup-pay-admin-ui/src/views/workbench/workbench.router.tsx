import { LazyRoute, type AdminRouterItem } from '@loadup-cloud/admin-core'
import { HomeOutlined } from '@ant-design/icons'
import { lazy } from 'react'

const WorkbenchPage = lazy(() => import('.'))

const routes: AdminRouterItem[] = [
  {
    path: 'workbench',
    element: <LazyRoute><WorkbenchPage /></LazyRoute>,
    meta: { key: '/workbench', label: '工作台', title: '工作台', icon: <HomeOutlined />, order: -1 },
  },
]

export default routes
