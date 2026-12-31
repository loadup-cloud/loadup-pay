export const merchantApi = '/merchantmng/merchants/'
export const types = [
  { label: '企业', value: 'ENTERPRISE' }, { label: '个体工商户', value: 'SELF_EMPLOYED' },
  { label: '个人', value: 'INDIVIDUAL' },
]
export type Merchant = {
  id: string; merchantCode: string; name: string; shortName?: string; logoUrl?: string; type: string
  industry: string; country: string; province?: string; city?: string; status: string; rowVersion: number
  address?: string; registrationNo?: string; contactName?: string; contactPhone?: string; contactEmail?: string
}
