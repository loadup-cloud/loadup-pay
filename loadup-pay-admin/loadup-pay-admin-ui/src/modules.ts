import type { AdminModule } from '@loadup-cloud/admin-core'
import { createInboxRoutes } from '@loadup-cloud/admin-inbox'
import { createSystemModules } from '@loadup-cloud/admin-system'
import { profile } from './profile'
import contracts from './views/contracts/contracts.router'
import trades from './views/trades/trades.router'
import workbench from './views/workbench/workbench.router'

const system = createSystemModules({ passwordResetEnabled: false, title: profile.title })

export const modules = [
  system.audit,
  system.auth,
  { id: 'contracts', routes: contracts },
  { id: 'notifications', routes: createInboxRoutes() },
  { id: 'trades', routes: trades },
  system.upms,
  system.users,
  { id: 'workbench', routes: workbench },
] satisfies AdminModule[]
