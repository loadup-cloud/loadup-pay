import { createAdminRouter } from '@loadup-cloud/admin-core'
import React from 'react'
import ReactDOM from 'react-dom/client'
import { modules } from './modules'
import { RouterProvider } from 'react-router-dom'
import '@loadup-cloud/admin-core/styles.css'
import { profile } from './profile'

const router = createAdminRouter(modules, profile)

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <RouterProvider router={router} />
  </React.StrictMode>,
)
