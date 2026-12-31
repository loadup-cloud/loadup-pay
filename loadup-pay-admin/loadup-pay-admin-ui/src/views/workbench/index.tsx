import { RecentNotifications } from '@loadup-cloud/admin-inbox'
import { Typography } from 'antd'

export default function WorkbenchPage() {
  return (
    <section aria-labelledby="workbench-heading">
      <Typography.Title id="workbench-heading" level={2}>工作台</Typography.Title>
      <RecentNotifications />
    </section>
  )
}
