import {
  CheckoutError,
  invocation,
  type InvocationSnapshot,
  type PaymentAction,
} from './checkout-core'

type NativeResult =
  | {
      err_msg?: unknown
      resultCode?: unknown
    }
  | null
  | undefined

interface NativeBridge {
  invoke?(
    method: string,
    parameters: Readonly<Record<string, string>>,
    callback: (value: NativeResult) => void,
  ): void
  call?(
    method: string,
    parameters: Readonly<Record<string, string>>,
    callback: (value: NativeResult) => void,
  ): void
}

export interface BridgeHost {
  WeixinJSBridge?: NativeBridge
  AlipayJSBridge?: NativeBridge
}

export interface BridgeEvents {
  addEventListener(name: string, listener: () => void): void
  removeEventListener(name: string, listener: () => void): void
}

export interface BridgeOptions {
  window?: BridgeHost | null
  document?: BridgeEvents | null
  now?: () => number
  setTimeout?: (callback: () => void, delay: number) => unknown
  clearTimeout?: (handle: unknown) => void
  readyTimeoutMs?: number
  callbackTimeoutMs?: number
}

export type BridgeStatus =
  | 'EXPIRED'
  | 'ABORTED'
  | 'UNAVAILABLE'
  | 'RETURNED'
  | 'CANCELLED'
  | 'UNKNOWN'

export interface BridgeResult {
  readonly status: BridgeStatus
  readonly invoked: boolean
}

/** Native callbacks are interaction hints only. Every return still requires the original server-side query. */
export function createBridgePayments(options: BridgeOptions = {}) {
  const host = options.window ?? (globalThis as unknown as BridgeHost)
  const events = options.document ?? (globalThis.document as unknown as BridgeEvents)
  const now = options.now ?? (() => Date.now())
  const later =
    options.setTimeout ??
    ((callback: () => void, delay: number) => globalThis.setTimeout(callback, delay))
  const cancel =
    options.clearTimeout ??
    ((handle: unknown) => globalThis.clearTimeout(handle as number))
  const readyTimeoutMs = options.readyTimeoutMs ?? 5000
  const callbackTimeoutMs = options.callbackTimeoutMs ?? 60000

  if (
    !host ||
    !events ||
    typeof events.addEventListener !== 'function' ||
    typeof events.removeEventListener !== 'function' ||
    typeof now !== 'function' ||
    typeof later !== 'function' ||
    typeof cancel !== 'function' ||
    !Number.isSafeInteger(readyTimeoutMs) ||
    readyTimeoutMs < 1 ||
    readyTimeoutMs > 30000 ||
    !Number.isSafeInteger(callbackTimeoutMs) ||
    callbackTimeoutMs < 1 ||
    callbackTimeoutMs > 300000
  ) {
    throw new CheckoutError('BRIDGE_UNAVAILABLE')
  }
  let active: object | null = null

  function invoke(
    action: PaymentAction | null | undefined,
    selected: unknown,
    { signal }: { signal?: AbortSignal | null } = {},
  ): Promise<BridgeResult> {
    if (active !== null) return Promise.reject(new CheckoutError('BRIDGE_BUSY'))
    if (
      signal != null &&
      (typeof signal.addEventListener !== 'function' ||
        typeof signal.removeEventListener !== 'function' ||
        typeof signal.aborted !== 'boolean')
    ) {
      return Promise.reject(new CheckoutError('BRIDGE_UNAVAILABLE'))
    }
    let maybeSnapshot: InvocationSnapshot | null
    try {
      maybeSnapshot = invocation(action, selected, now())
    } catch (error) {
      return Promise.reject(error)
    }
    if (action?.type !== 'INVOKE_JSAPI') {
      return Promise.reject(new CheckoutError('UNSUPPORTED_CHOICE'))
    }
    if (maybeSnapshot === null) {
      return Promise.resolve(Object.freeze({ status: 'EXPIRED' as const, invoked: false }))
    }
    const snapshot = maybeSnapshot
    if (signal?.aborted) {
      return Promise.resolve(Object.freeze({ status: 'ABORTED' as const, invoked: false }))
    }

    return new Promise<BridgeResult>((resolve) => {
      let settled = false
      let invoked = false
      let timer: unknown
      const token = {}
      active = token
      const readyEvent = snapshot.channel === 'WECHAT' ? 'WeixinJSBridgeReady' : 'AlipayJSBridgeReady'
      const finish = (status: BridgeStatus) => {
        if (settled) return
        settled = true
        cancel(timer)
        events.removeEventListener(readyEvent, tryLaunch)
        signal?.removeEventListener('abort', abort)
        if (active === token) active = null
        resolve(Object.freeze({ status, invoked }))
      }
      const abort = () => finish(invoked ? 'UNKNOWN' : 'ABORTED')
      const callback = (value: NativeResult) => {
        // Never consume callbackUrl, memo, signatures, or browser claims of financial success.
        const cancelled =
          snapshot.channel === 'WECHAT'
            ? value?.err_msg === 'get_brand_wcpay_request:cancel'
            : value?.resultCode === '6001' || value?.resultCode === 6001
        finish(cancelled ? 'CANCELLED' : 'RETURNED')
      }

      function tryLaunch() {
        if (settled || invoked) return
        if (signal?.aborted) {
          abort()
          return
        }
        if (now() >= snapshot.expiresAt) {
          finish('EXPIRED')
          return
        }
        const bridge =
          snapshot.channel === 'WECHAT' ? host.WeixinJSBridge : host.AlipayJSBridge
        const launch = snapshot.channel === 'WECHAT' ? bridge?.invoke : bridge?.call
        if (typeof launch !== 'function') return
        invoked = true
        cancel(timer)
        events.removeEventListener(readyEvent, tryLaunch)
        timer = later(() => finish('UNKNOWN'), callbackTimeoutMs)
        try {
          launch.call(
            bridge,
            snapshot.channel === 'WECHAT' ? 'getBrandWCPayRequest' : 'tradePay',
            { ...snapshot.parameters },
            callback,
          )
        } catch {
          // The native call might already have reached the wallet. Do not classify it as no collection.
          finish('UNKNOWN')
        }
      }

      try {
        events.addEventListener(readyEvent, tryLaunch)
        signal?.addEventListener('abort', abort, { once: true })
        timer = later(
          () => finish(now() >= snapshot.expiresAt ? 'EXPIRED' : 'UNAVAILABLE'),
          Math.min(readyTimeoutMs, Math.max(1, snapshot.expiresAt - now())),
        )
        tryLaunch()
      } catch {
        finish(invoked ? 'UNKNOWN' : 'UNAVAILABLE')
      }
    })
  }

  return Object.freeze({ invoke })
}
