import { createDeploymentCodeResolver, type AdminProfile } from '@loadup-cloud/admin-core'
import { inboxErrorMessages, NotificationBell, NotificationUnreadProvider } from '@loadup-cloud/admin-inbox'
import { loadSystemMenu, systemErrorMessages } from '@loadup-cloud/admin-system'

export const profile: AdminProfile = {
  title: 'LoadUp Pay Admin',
  homePath: '/workbench',
  SessionProvider: NotificationUnreadProvider,
  HeaderAction: NotificationBell,
  loadMenu: loadSystemMenu,
  http: {
    resolveDeploymentCode: createDeploymentCodeResolver(import.meta.env.VITE_LOADUP_TENANT_CODE || 'local', import.meta.env.DEV),
    errorMessages: { ...systemErrorMessages, ...inboxErrorMessages },
  },
}
