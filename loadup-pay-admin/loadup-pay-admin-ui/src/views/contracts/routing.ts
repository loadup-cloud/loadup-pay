import { type useUpms } from '@loadup-cloud/admin-core'

export const routingApi = '/merchantmng/collections/'
export type Rule = { bindingCode: string; channel: string; accessMode: string; method: string }
export type Account = Omit<Rule, 'method'> & {
  state: string; version: number; revision: number; priority: number; capabilities: string[]
}
export const channels: Record<string, string> = { WECHAT: '微信支付', ALIPAY: '支付宝', UNIONPAY: '银联' }
export const methods: Record<string, string> = { PAYMENT_CODE: '付款码', QR_CODE: '扫码', JSAPI: 'JSAPI', H5: 'H5' }
export const modes: Record<string, string> = { DIRECT: '直连', SERVICE_PROVIDER: '服务商' }
export const profileLabel = (ref: string) => ref.replace(/ · ([0-9a-f]{8})[0-9a-f]{24}$/, ' · $1')
export const ruleLabel = (r: Rule) => [r.bindingCode, channels[r.channel], modes[r.accessMode], methods[r.method]].join(' / ')
export const ruleKey = (r: Rule) => JSON.stringify([r.bindingCode, r.channel, r.accessMode, r.method])

async function loadAll<T>(request: ReturnType<typeof useUpms>, payeeMerchantId: string, resource: string, key: (row: T) => string) {
  const rows: T[] = []
  let after: string | undefined
  for (;;) {
    const { data } = await request<T[]>(routingApi + resource, { payeeMerchantId, after })
    if (!Array.isArray(data)) throw new Error('读取收款配置失败')
    rows.push(...data)
    if (data.length < 50) return rows
    const next = key(data[data.length - 1])
    if (!next || next === after) throw new Error('收款配置分页异常')
    after = next
  }
}
export const loadAccounts = (request: ReturnType<typeof useUpms>, merchant: string) =>
  loadAll<Account>(request, merchant, 'accounts', row => row.bindingCode)
export const loadProfiles = (request: ReturnType<typeof useUpms>, merchant: string) =>
  loadAll<string>(request, merchant, 'references', row => row)
