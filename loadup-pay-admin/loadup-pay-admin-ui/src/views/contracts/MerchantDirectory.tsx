import { requestPage, upmsErrorText, useUpms } from '@loadup-cloud/admin-core'
import { Alert, Button, Card, Col, Form, Input, Row, Select, Space, Table, Tag, Typography } from 'antd'
import { useEffect, useState, type ReactNode } from 'react'

import { merchantApi, types, type Merchant } from './merchant'

type Props = { title: string; extra?: ReactNode; revision?: number; actions: (merchant: Merchant) => ReactNode }
const statuses = [{ label: '启用', value: 'ACTIVE' }, { label: '停用', value: 'INACTIVE' }]
const fields = [
  ['name', '商户名称', 200], ['merchantCode', '商户编码', 64], ['merchantId', '商户 ID', 64],
  ['status', '状态', 16], ['shortName', '简称', 100], ['type', '商户类型', 32],
  ['industry', '行业编码', 64], ['country', '国家代码', 2], ['province', '省份', 64], ['city', '城市', 64],
] as const

export default function MerchantDirectory({ title, extra, revision, actions }: Props) {
  const request = useUpms()
  const [form] = Form.useForm()
  const [expanded, setExpanded] = useState(false)
  const [query, setQuery] = useState({ filters: {}, page: 1, size: 10 })
  const [result, setResult] = useState<{ data: Merchant[]; total: number }>({ data: [], total: 0 })
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(true)

  useEffect(() => {
    let current = true
    async function read() {
      setLoading(true)
      setError('')
      try {
        const page = await requestPage<Merchant>(request, merchantApi + 'page', { ...query.filters, page: query.page, size: query.size })
        if (current) setResult(page)
      } catch (e) {
        if (current) { setError(upmsErrorText(e)); setResult({ data: [], total: 0 }) }
      } finally { if (current) setLoading(false) }
    }
    void read()
    return () => { current = false }
  }, [query, request, revision])

  function search(values: Record<string, string | undefined>) {
    const filters = Object.fromEntries(Object.entries(values).filter(([, v]) => v?.trim())
      .map(([key, v]) => [key, key === 'country' ? v?.trim().toUpperCase() : v?.trim()]))
    setQuery({ ...query, filters, page: 1 })
  }

  return <Space direction="vertical" size="middle" style={{ width: '100%' }}>
    <Card title={title} extra={extra}>
      <Form form={form} layout="vertical" onFinish={search}>
        <Row gutter={16}>
          {fields.map(([key, label, limit], i) => <Col key={key} xs={24} sm={12} xl={6} style={i >= 4 && !expanded ? { display: 'none' } : undefined}>
            <Form.Item label={label} name={key}>
              {key === 'status' || key === 'type'
                ? <Select allowClear placeholder="全部" options={key === 'status' ? statuses : types} />
                : <Input allowClear maxLength={limit} placeholder={['name','shortName','province','city'].includes(key) ? '支持部分匹配' : '精确匹配'} />}
            </Form.Item>
          </Col>)}
        </Row>
        <Space>
          <Button htmlType="submit" type="primary" loading={loading}>查询</Button>
          <Button onClick={() => { form.resetFields(); search({}) }}>重置</Button>
          <Button type="link" onClick={() => setExpanded(!expanded)}>{expanded ? '收起筛选' : '更多筛选'}</Button>
        </Space>
      </Form>
    </Card>
    {error && <Alert type="error" showIcon message={error} />}
    <Card title={'商户列表 · ' + result.total} extra={<Button disabled={loading} onClick={() => setQuery({ ...query })}>刷新</Button>}>
      <Table<Merchant> loading={loading} dataSource={result.data} rowKey="id" scroll={{ x: 1060 }}
        pagination={{ current: query.page, pageSize: query.size, total: result.total, showSizeChanger: true,
          onChange: (page, size) => setQuery({ ...query, page: size === query.size ? page : 1, size }) }}
        columns={[
          { title: '商户名称 / 简称', width: 195, render: (_, m) => <Space direction="vertical" size={0}>
            <Typography.Text strong>{m.name}</Typography.Text><Typography.Text type="secondary">{m.shortName}</Typography.Text>
          </Space> },
          { title: '商户编码 / ID', width: 235, render: (_, m) => <Space direction="vertical" size={0}>
            {m.merchantCode}<Typography.Text type="secondary" copyable>{m.id}</Typography.Text>
          </Space> },
          { title: '类型', render: (_, m) => types.find(t => t.value === m.type)?.label ?? m.type },
          { title: '行业', dataIndex: 'industry' },
          { title: '地区', render: (_, m) => [m.country, m.province, m.city].filter(Boolean).join(' · ') },
          { title: '状态', render: (_, m) => <Tag color={m.status === 'ACTIVE' ? 'green' : 'default'}>{m.status === 'ACTIVE' ? '启用' : '停用'}</Tag> },
          { title: '操作', width: 254, fixed: 'right', render: (_, m) => actions(m) },
        ]} />
    </Card>
  </Space>
}
