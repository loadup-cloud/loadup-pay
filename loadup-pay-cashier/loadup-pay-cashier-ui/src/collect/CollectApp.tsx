import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react'

interface Profile {
  name: string
  logoUrl?: string | null
  themeCode: 'DEFAULT' | 'COMPACT'
  wechatAuthorizeUrl?: string | null
}

interface Pending {
  codeId: string
  amountMinor: number
  nonce: string
  profile?: Profile | null
}

interface EnvelopeResult {
  result?: { status?: unknown; code?: unknown } | null
  data?: unknown
}

class CheckoutRejected extends Error {}

const wechatPattern = /micromessenger/i

function validProfile(value: unknown): value is Profile {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) return false
  const profile = value as Record<string, unknown>
  return (
    typeof profile.name === 'string' &&
    profile.name.length > 0 &&
    profile.name.length <= 64 &&
    (profile.logoUrl == null ||
      (typeof profile.logoUrl === 'string' && profile.logoUrl.length <= 2048)) &&
    (profile.themeCode === 'DEFAULT' || profile.themeCode === 'COMPACT') &&
    (profile.wechatAuthorizeUrl == null ||
      (typeof profile.wechatAuthorizeUrl === 'string' &&
        profile.wechatAuthorizeUrl.length <= 2048))
  )
}

function randomId(): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) =>
    byte.toString(16).padStart(2, '0'),
  ).join('')
}

let deploymentCode: string | undefined

async function deployment(signal: AbortSignal): Promise<string> {
  if (deploymentCode) return deploymentCode
  const response = await fetch('/cashier-config.json', {
    cache: 'no-store',
    credentials: 'omit',
    redirect: 'error',
    referrerPolicy: 'no-referrer',
    signal,
  })
  if (!response.ok) throw new Error('DEPLOYMENT_UNAVAILABLE')
  const config: unknown = await response.json()
  if (!config || typeof config !== 'object' || !('deploymentCode' in config)
    || typeof config.deploymentCode !== 'string' || !config.deploymentCode.trim()) {
    throw new Error('DEPLOYMENT_INVALID')
  }
  deploymentCode = config.deploymentCode
  return deploymentCode
}

async function post(action: string, body: unknown, headers: Record<string, string> = {}) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 15000)
  try {
    const tenant = await deployment(controller.signal)
    const response = await fetch(`/api/collect/${action}`, {
      method: 'POST',
      redirect: 'error',
      cache: 'no-store',
      credentials: 'omit',
      referrerPolicy: 'no-referrer',
      signal: controller.signal,
      headers: {
        'Content-Type': 'application/json',
        'X-Tenant-Code': tenant,
        ...headers,
      },
      body: JSON.stringify(body),
    })
    if (!response.ok) throw new Error()
    const result = (await response.json()) as EnvelopeResult
    if (
      action === 'checkout' &&
      result.result?.status === 'F' &&
      result.result.code === 'ACQUIRE_CONTRACT_NOT_ADMITTING' &&
      result.data == null
    ) {
      throw new CheckoutRejected()
    }
    if (
      result.result?.status !== 'S' ||
      result.result.code !== 'SUCCESS' ||
      !result.data
    ) {
      throw new Error()
    }
    return result.data
  } finally {
    clearTimeout(timer)
  }
}

export function CollectApp() {
  const params = useMemo(() => new URLSearchParams(location.search), [])
  const codeId = params.get('codeId')
  const key = `collect:${codeId}`
  const stateKey = `${key}:state`

  const [publicBrand, setPublicBrand] = useState<Profile | null>(null)
  const [pending, setPending] = useState<Pending | null>(null)
  const [amount, setAmount] = useState('')
  const [nextLabel, setNextLabel] = useState('下一步，选择支付方式')
  const [nextDisabled, setNextDisabled] = useState(false)
  const [message, setMessage] = useState('')
  const [merchantName, setMerchantName] = useState('正在识别商户…')
  const [initial, setInitial] = useState('¥')
  const [formVisible, setFormVisible] = useState(false)
  const [logoVisible, setLogoVisible] = useState(false)
  const wxCode = useRef<string | null>(null)
  const wxState = useRef<string | null>(null)

  function validPending(value: unknown): value is Pending {
    if (value === null || typeof value !== 'object' || Array.isArray(value)) return false
    const candidate = value as Record<string, unknown>
    return (
      candidate.codeId === codeId &&
      typeof candidate.amountMinor === 'number' &&
      Number.isSafeInteger(candidate.amountMinor) &&
      candidate.amountMinor > 0 &&
      candidate.amountMinor <= 9999999999 &&
      typeof candidate.nonce === 'string' &&
      /^[0-9a-f]{32}$/.test(candidate.nonce) &&
      (candidate.profile == null || validProfile(candidate.profile))
    )
  }

  useEffect(() => {
    if (publicBrand) document.body.dataset.theme = publicBrand.themeCode
  }, [publicBrand])

  function authorizeWechat(): boolean {
    const authorizeUrl = publicBrand?.wechatAuthorizeUrl
    if (!authorizeUrl) {
      setMessage('微信暂不可用，请在浏览器中打开收款码。')
      return false
    }
    let target: URL
    try {
      target = new URL(authorizeUrl)
    } catch {
      return false
    }
    const state = target.searchParams.get('state')
    if (
      target.protocol !== 'https:' ||
      target.hostname !== 'open.weixin.qq.com' ||
      target.pathname !== '/connect/oauth2/authorize' ||
      !/^[A-Za-z0-9_-]{1,128}$/.test(state || '')
    ) {
      return false
    }
    sessionStorage.setItem(stateKey, state as string)
    location.replace(target.href)
    return true
  }

  useEffect(() => {
    let active = true
    async function load() {
      if (
        !codeId ||
        codeId.length > 64 ||
        params.getAll('codeId').length !== 1
      ) {
        throw new Error()
      }
      let restored: Pending | null
      try {
        restored = JSON.parse(sessionStorage.getItem(key) ?? 'null') as Pending | null
      } catch {
        restored = null
      }
      if (restored != null && !validPending(restored)) {
        sessionStorage.removeItem(key)
        restored = null
      }
      if (params.has('code') || params.has('state')) {
        history.replaceState(
          null,
          '',
          `/collect?codeId=${encodeURIComponent(codeId)}`,
        )
        const expectedState = sessionStorage.getItem(stateKey)
        sessionStorage.removeItem(stateKey)
        const code = params.getAll('code')
        const state = params.getAll('state')
        if (
          !expectedState ||
          !restored ||
          code.length !== 1 ||
          state.length !== 1 ||
          state[0] !== expectedState ||
          !/^[A-Za-z0-9_-]{1,128}$/.test(code[0] || '')
        ) {
          throw new Error()
        }
        wxCode.current = code[0]
        wxState.current = state[0]
        setMessage('已完成微信授权，请继续核对金额。')
      }
      // A lost create response must be recoverable even after the static product is disabled.
      const profile =
        restored?.profile && validProfile(restored.profile)
          ? restored.profile
          : await post('profile', { id: codeId })
      if (!validProfile(profile)) throw new Error()
      if (!active) return
      setPublicBrand(profile)
      setMerchantName(profile.name)
      setInitial(Array.from(profile.name)[0] ?? '¥')
      setLogoVisible(false)
      if (
        wechatPattern.test(navigator.userAgent) &&
        !profile.wechatAuthorizeUrl &&
        !wxCode.current
      ) {
        setMessage('商户暂未开通微信内付款，请在浏览器中打开收款码。')
        return
      }
      if (restored) {
        setPending(restored)
        setAmount((restored.amountMinor / 100).toFixed(2))
        setNextLabel('继续原订单')
      } else if (wechatPattern.test(navigator.userAgent) && !wxCode.current) {
        setNextLabel('授权后支付')
      }
      setFormVisible(true)
    }
    load().catch(() => {
      if (!active) return
      wxCode.current = null
      wxState.current = null
      setMerchantName('暂时无法收款')
      setMessage('请检查收款码、网络及浏览器存储权限后重试。')
    })
    return () => {
      active = false
    }
    // The page loads once from the query string and session storage.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (nextDisabled) return
    const value = amount.trim()
    const [yuan, fen = ''] = value.split('.')
    const minor = Number(yuan + fen.padEnd(2, '0'))
    if (!/^(0|[1-9]\d{0,7})(\.\d{1,2})?$/.test(value) || minor < 1) {
      setMessage('请输入大于零的金额，最多保留两位小数。')
      return
    }
    setNextDisabled(true)
    setMessage('')
    try {
      let current = pending
      if (!current) {
        const nonce = randomId()
        current = {
          codeId: codeId as string,
          amountMinor: minor,
          nonce,
          profile: publicBrand,
        }
        setPending(current)
      }
      setAmount((current.amountMinor / 100).toFixed(2))
      setNextLabel('继续原订单')
      sessionStorage.setItem(key, JSON.stringify(current))
      const wechat = wechatPattern.test(navigator.userAgent)
      if (wechat && !wxCode.current) {
        if (authorizeWechat()) return
        setNextDisabled(false)
        return
      }
      const headers: Record<string, string> = wxCode.current
        ? { 'X-Wechat-Code': wxCode.current, 'X-Wechat-State': wxState.current ?? '' }
        : {}
      const target = new URL(
        await post('checkout', {
          codeId,
          amountMinor: current.amountMinor,
          nonce: current.nonce,
        }, headers) as string,
      )
      if (
        target.origin !== location.origin ||
        target.pathname !== '/checkout' ||
        !target.hash
      ) {
        throw new Error()
      }
      const separator =
        target.hash.endsWith('#') || target.hash.endsWith('&') ? '' : '&'
      target.hash += `${separator}collect=1`
      sessionStorage.removeItem(key)
      location.replace(target.href)
    } catch (error) {
      wxCode.current = null
      wxState.current = null
      if (error instanceof CheckoutRejected) {
        setMessage('订单未创建，请联系商户检查收款授权和签约状态，恢复后重新提交。')
        try {
          sessionStorage.removeItem(key)
        } catch {
          setMessage('订单未创建，请联系商户核对收款授权，并检查浏览器存储权限后重新打开收款码。')
          return
        }
        setPending(null)
        setNextLabel('重新提交')
        setNextDisabled(false)
        return
      }
      setMessage('暂未确认订单，请继续原订单或联系商户核对。')
      setNextDisabled(false)
    }
  }

  const logoUrl = publicBrand?.logoUrl?.startsWith('https://')
    ? publicBrand.logoUrl
    : undefined

  return (
    <>
      <main>
        <header>
          <div id="badge">
            <span hidden={logoVisible} id="initial">
              {initial}
            </span>
            <img
              alt=""
              hidden={!logoVisible}
              id="logo"
              onError={() => setLogoVisible(false)}
              onLoad={() => setLogoVisible(true)}
              referrerPolicy="no-referrer"
              src={logoUrl}
            />
          </div>
          <div>
            <small>付款给</small>
            <h1 id="merchant">{merchantName}</h1>
          </div>
        </header>
        <form hidden={!formVisible} id="form" onSubmit={handleSubmit}>
          <label htmlFor="amount">
            付款金额 <small>人民币</small>
          </label>
          <div className="money">
            ¥
            <input
              autoComplete="off"
              id="amount"
              inputMode="decimal"
              maxLength={11}
              onChange={(event) => setAmount(event.target.value)}
              placeholder="0.00"
              readOnly={pending !== null}
              required
              value={amount}
            />
          </div>
          <button disabled={nextDisabled} id="next" type="submit">
            {nextLabel}
          </button>
        </form>
        <p id="status" role="status">
          {message}
        </p>
      </main>
      <footer>请核对商户名称及金额后再付款</footer>
    </>
  )
}
