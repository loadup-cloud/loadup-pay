import { requestPage, upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { useEffect, useState } from 'react'

export const kinds = { PRODUCT: '产品信息', SALES_PLAN: '销售方案', CONDITION_GROUP: '条件组', CONDITION: '条件库' }
export type Kind = keyof typeof kinds
export type Range = { minimum?: string; maximum?: string; allowedValues?: string[] }
type Definition = Range & {
  type?: string; defaultValue?: string; editableLayers?: string[]; conditionIds?: string[]
  groupIds?: string[]; productVersionId?: string; defaults?: Record<string, string>
  values?: Record<string, string>; merchantPolicies?: Record<string, Range>; maxChannels?: number
}
export type Entry = { id: string; kind: Kind; code: string; version: number; rowVersion: number; status: string; productId?: string; definition: Definition }
export type Selection = { productId: string; planVersionId: string; values: Record<string, string> }
export const base = '/productmng/catalog/'
export function useCatalog() {
  const request = useUpms()
  const [rows, setRows] = useState<Entry[]>([])
  const [error, setError] = useState('')
  const [revision, reload] = useState(0)
  useEffect(() => {
    let current = true
    async function fetchKind(kind: string) {
      const items: Entry[] = []
      for (let page = 1; ; page++) {
        const result = await requestPage<Entry>(request, base + 'page', { kind, page, size: 100 })
        items.push(...result.data)
        if (items.length >= result.total || !result.data.length) return items
      }
    }
    void Promise.all(Object.keys(kinds).map(fetchKind)).then(data => {
      if (current) { setRows(data.flat()); setError('') }
    }).catch(reason => { if (current) setError(upmsErrorText(reason)) })
    return () => { current = false }
  }, [request, revision])
  return { rows, error, refresh: () => reload(v => v + 1) }
}
