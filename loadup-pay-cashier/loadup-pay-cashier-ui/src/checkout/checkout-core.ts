export const MAX_MINOR = 9223372036854775807n

const integerFields = new Set([
  'amountMinor',
  'paidAmountMinor',
  'paymentReservedMinor',
  'availableToPayMinor',
  'minimumPaymentMinor',
  'maximumPaymentMinor',
  'remainingPaymentCount',
  'version',
])
const orderStates = new Set<OrderState>(['INIT', 'PENDING', 'CLOSING', 'CLOSED', 'PAID'])
const paymentStates = new Set<PaymentState>([
  'INIT',
  'PROCESSING',
  'UNKNOWN',
  'CLOSING',
  'SUCCEEDED',
  'FAILED',
  'CLOSED',
])
const finalStates = new Set<PaymentState>(['SUCCEEDED', 'FAILED', 'CLOSED'])
const channels = new Set<Channel>(['ALIPAY', 'WECHAT', 'UNIONPAY'])
const themes = new Set<Theme>(['DEFAULT', 'COMPACT'])

export type Channel = 'ALIPAY' | 'WECHAT' | 'UNIONPAY'
export type Method = 'H5' | 'JSAPI' | 'QR_CODE'
export type OrderState = 'INIT' | 'PENDING' | 'CLOSING' | 'CLOSED' | 'PAID'
export type PaymentState =
  | 'INIT'
  | 'PROCESSING'
  | 'UNKNOWN'
  | 'CLOSING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'CLOSED'
export type Theme = 'DEFAULT' | 'COMPACT'
export type RecoveryState = 'NOT_OBSERVED' | 'INPUT_REQUIRED' | 'RESOLVED'
export type ActionType = 'FORM_POST' | 'DISPLAY_QR' | 'REDIRECT' | 'INVOKE_JSAPI' | 'WAIT' | 'NONE'

export interface Choice {
  readonly channel: Channel
  readonly method: Method
}

export interface OrderSummary {
  readonly orderId: string
  readonly subject: string
  readonly currency: 'CNY'
  readonly state: OrderState
  readonly amountMinor: bigint
  readonly paidAmountMinor: bigint
  readonly paymentReservedMinor: bigint
  readonly availableToPayMinor: bigint
  readonly minimumPaymentMinor: bigint
  readonly maximumPaymentMinor: bigint
  readonly allowExactRemainderBelowMin: boolean
  readonly remainingPaymentCount: bigint | null
  readonly choices: readonly Choice[]
  readonly themeCode: Theme
  readonly singleOptionAutoLaunch: boolean
}

export interface Operation {
  readonly schemaVersion: 1
  readonly orderId: string
  readonly actionKey: string
  readonly amountMinor: string
  readonly choice: Choice
  readonly paymentId: string | null
}

export interface PaymentAction {
  readonly type: ActionType
  readonly expiresAt?: unknown
  readonly data?: unknown
  readonly [key: string]: unknown
}

export interface PaymentResult {
  readonly orderId: string
  readonly paymentId: string
  readonly accepted: boolean
  readonly state: PaymentState | null
  readonly version: bigint | null
  readonly action: PaymentAction | null
  readonly order: OrderSummary
  readonly [key: string]: unknown
}

export interface RecoveryResult {
  readonly orderId: string
  readonly actionKey: string
  readonly state: RecoveryState
  readonly payment: PaymentResult | null
  readonly [key: string]: unknown
}

export interface InvocationSnapshot {
  readonly channel: 'WECHAT'
  readonly expiresAt: number
  readonly parameters: Readonly<{
    appId: string
    timeStamp: string
    nonceStr: string
    package: string
    signType: 'RSA'
    paySign: string
  }>
}

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem(key: string): void
}

export class CheckoutError extends Error {
  readonly code: string

  constructor(code: string) {
    super(code)
    this.code = code
  }
}

function require(condition: unknown, code = 'INVALID_RESPONSE'): asserts condition {
  if (!condition) throw new CheckoutError(code)
}

function isObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}

export function id(value: unknown, maximum = 64): string {
  require(
    typeof value === 'string' &&
      value.length > 0 &&
      value.length <= maximum &&
      value.trim() === value &&
      // eslint-disable-next-line no-control-regex
      !/[\u0000-\u001f\u007f]/.test(value),
    'INVALID_ID',
  )
  return value
}

export function minor(text: unknown): bigint {
  require(typeof text === 'string' && /^(0|[1-9]\d{0,18})$/.test(text), 'INVALID_AMOUNT')
  const value = BigInt(text)
  require(value <= MAX_MINOR, 'INVALID_AMOUNT')
  return value
}

function money(value: unknown): bigint {
  require(typeof value === 'bigint' && value >= 0n && value <= MAX_MINOR, 'INVALID_AMOUNT')
  return value
}

export function parseAmount(text: unknown): bigint {
  require(
    typeof text === 'string' && /^(0|[1-9]\d{0,16})(\.\d{1,2})?$/.test(text.trim()),
    'INVALID_AMOUNT',
  )
  const [major, fraction = ''] = text.trim().split('.')
  const value = BigInt(major) * 100n + BigInt(fraction.padEnd(2, '0'))
  require(value > 0n && value <= MAX_MINOR, 'INVALID_AMOUNT')
  return value
}

export function formatAmount(value: bigint): string {
  money(value)
  return `${value / 100n}.${String(value % 100n).padStart(2, '0')}`
}

type ReviverContext = { source?: string }

export function parsePayload<T = Record<string, unknown>>(text: unknown): T {
  require(typeof text === 'string' && text.length <= 65536)
  const parse = JSON.parse as (
    value: string,
    reviver: (key: string, value: unknown, context?: ReviverContext) => unknown,
  ) => unknown
  return parse(text, (key, value, context) => {
    if (!integerFields.has(key)) return value
    if (value == null && (key === 'version' || key === 'remainingPaymentCount')) return null
    if (typeof value === 'string') return minor(value)
    if (context && typeof context.source === 'string') return minor(context.source)
    require(typeof value === 'number' && Number.isSafeInteger(value) && value >= 0, 'UNSAFE_INTEGER')
    return BigInt(value)
  }) as T
}

export function choice(value: unknown): Choice {
  require(
    isObject(value) &&
      channels.has(value.channel as Channel) &&
      (value.method === 'H5' || (value.method === 'QR_CODE' && value.channel === 'UNIONPAY') || (value.method === 'JSAPI' && value.channel === 'WECHAT')),
    'UNSUPPORTED_CHOICE',
  )
  return Object.freeze({ channel: value.channel as Channel, method: value.method as Method })
}

export function choiceKey(value: unknown): string {
  const checked = choice(value)
  return `${checked.channel}/${checked.method}`
}

export function order(value: unknown, orderId: unknown): OrderSummary {
  require(
    isObject(value) &&
      value.orderId === id(orderId) &&
      value.currency === 'CNY' &&
      orderStates.has(value.state as OrderState),
  )
  require(typeof value.subject === 'string' && value.subject.length <= 200)
  const themeCode = value.themeCode ?? 'DEFAULT'
  require(typeof themeCode === 'string' && themes.has(themeCode as Theme))
  const singleOptionAutoLaunch = value.singleOptionAutoLaunch ?? false
  require(typeof singleOptionAutoLaunch === 'boolean')
  const total = money(value.amountMinor)
  const paid = money(value.paidAmountMinor)
  const held = money(value.paymentReservedMinor)
  const available = money(value.availableToPayMinor)
  const minimum = money(value.minimumPaymentMinor)
  const maximum = money(value.maximumPaymentMinor)
  require(total > 0n && paid <= total && held <= total - paid && available <= total - paid - held)
  require(
    minimum > 0n && maximum >= minimum && typeof value.allowExactRemainderBelowMin === 'boolean',
  )
  const slots = value.remainingPaymentCount ?? null
  require(
    slots === null ||
      (typeof slots === 'bigint' && slots >= 0n && slots <= 2147483647n),
  )
  if (value.state === 'PAID') require(paid === total && held === 0n && available === 0n)
  if (value.state === 'CLOSING' || value.state === 'CLOSED') require(available === 0n)
  const supplied = value.choices ?? []
  require(Array.isArray(supplied) && supplied.length <= 16)
  const allowed: Choice[] = []
  const seen = new Set<string>()
  for (const item of supplied) {
    const normalized = choice(item)
    const key = choiceKey(normalized)
    if (!seen.has(key)) {
      seen.add(key)
      allowed.push(normalized)
    }
  }
  return Object.freeze({
    ...value,
    orderId: value.orderId,
    subject: value.subject,
    currency: 'CNY',
    state: value.state as OrderState,
    amountMinor: total,
    paidAmountMinor: paid,
    paymentReservedMinor: held,
    availableToPayMinor: available,
    minimumPaymentMinor: minimum,
    maximumPaymentMinor: maximum,
    allowExactRemainderBelowMin: value.allowExactRemainderBelowMin,
    remainingPaymentCount: slots as bigint | null,
    choices: Object.freeze(allowed),
    themeCode: themeCode as Theme,
    singleOptionAutoLaunch,
  })
}

export function fullPaymentAmount(summary: OrderSummary): string {
  if (summary.availableToPayMinor <= 0n) return ''
  const text = formatAmount(summary.availableToPayMinor)
  try {
    validateAmount(text, summary)
    return text
  } catch (error) {
    if (error instanceof CheckoutError) return ''
    throw error
  }
}

export function validateAmount(text: unknown, current: OrderSummary): bigint {
  const value = parseAmount(text)
  require(current.state === 'INIT' || current.state === 'PENDING', 'ORDER_NOT_PAYABLE')
  require(
    current.remainingPaymentCount !== 0n &&
      value <= current.availableToPayMinor &&
      value <= current.maximumPaymentMinor,
    'AMOUNT_UNAVAILABLE',
  )
  const exactRemainder =
    current.paymentReservedMinor === 0n &&
    value === current.amountMinor - current.paidAmountMinor
  require(
    value >= current.minimumPaymentMinor ||
      (current.allowExactRemainderBelowMin && exactRemainder),
    'AMOUNT_BELOW_MINIMUM',
  )
  const remaining = current.availableToPayMinor - value
  if (remaining > 0n) {
    const fewest = 1n + (remaining - 1n) / current.maximumPaymentMinor
    require(
      (current.remainingPaymentCount == null || fewest < current.remainingPaymentCount) &&
        (current.allowExactRemainderBelowMin ||
          fewest <= remaining / current.minimumPaymentMinor),
      'UNPAYABLE_REMAINDER',
    )
  }
  return value
}

export function actionKey(
  cryptoSource: Pick<Crypto, 'getRandomValues'> | null | undefined = globalThis.crypto,
): string {
  require(
    cryptoSource && typeof cryptoSource.getRandomValues === 'function',
    'CRYPTO_UNAVAILABLE',
  )
  const bytes = new Uint8Array(16)
  cryptoSource.getRandomValues(bytes)
  return (
    'pay_' +
    [...bytes].map((value) => value.toString(16).padStart(2, '0')).join('')
  )
}

export function newOperation(
  orderId: string,
  amountMinor: bigint,
  selected: unknown,
  key: string,
): Operation {
  money(amountMinor)
  require(amountMinor > 0n, 'INVALID_AMOUNT')
  return Object.freeze({
    schemaVersion: 1 as const,
    orderId: id(orderId),
    actionKey: id(key, 128),
    amountMinor: String(amountMinor),
    choice: choice(selected),
    paymentId: null,
  })
}

export function restoreOperation(text: unknown, orderId: string): Operation {
  require(typeof text === 'string' && text.length <= 2048, 'RECOVERY_UNAVAILABLE')
  const value = JSON.parse(text) as unknown
  require(
    isObject(value) && value.schemaVersion === 1 && value.orderId === orderId,
    'RECOVERY_UNAVAILABLE',
  )
  const restored = newOperation(
    value.orderId as string,
    minor(value.amountMinor),
    value.choice,
    value.actionKey as string,
  )
  return Object.freeze({
    ...restored,
    paymentId: value.paymentId == null ? null : id(value.paymentId),
  })
}

export function attachPayment(operation: Operation, paymentId: unknown): Operation {
  id(paymentId)
  require(operation.paymentId === null || operation.paymentId === paymentId)
  return Object.freeze({ ...operation, paymentId: paymentId as string })
}

export function persist(
  storage: StorageLike | null | undefined,
  key: string,
  operation: Operation,
): void {
  const text = JSON.stringify(restoreOperation(JSON.stringify(operation), operation.orderId))
  try {
    if (!storage) throw new Error('STORAGE_UNAVAILABLE')
    storage.setItem(key, text)
    require(storage.getItem(key) === text, 'STORAGE_UNAVAILABLE')
  } catch {
    throw new CheckoutError('STORAGE_UNAVAILABLE')
  }
}

export function forget(storage: StorageLike | null | undefined, key: string): void {
  try {
    if (!storage) throw new Error('STORAGE_UNAVAILABLE')
    storage.removeItem(key)
    require(storage.getItem(key) === null, 'STORAGE_UNAVAILABLE')
  } catch {
    throw new CheckoutError('STORAGE_UNAVAILABLE')
  }
}

export function startBody(operation: Operation): string {
  const checked = restoreOperation(JSON.stringify(operation), operation.orderId)
  const base = JSON.stringify({
    orderId: checked.orderId,
    actionKey: checked.actionKey,
    choice: checked.choice,
  })
  // Insert only a validated integer literal; JSON.stringify cannot encode BigInt and Number loses int64 precision.
  return base.slice(0, -1) + ',"amountMinor":' + checked.amountMinor + '}'
}

export function payment(
  value: unknown,
  operation: Operation,
  allowNotAccepted = false,
): PaymentResult {
  require(isObject(value) && value.orderId === operation.orderId)
  id(value.paymentId)
  require(operation.paymentId === null || operation.paymentId === value.paymentId)
  const summary = order(value.order, operation.orderId)
  require(typeof value.accepted === 'boolean')
  if (!value.accepted) {
    require(
      allowNotAccepted &&
        operation.paymentId !== null &&
        value.state == null &&
        value.version == null &&
        value.action == null,
    )
  } else {
    require(
      paymentStates.has(value.state as PaymentState) &&
        typeof value.version === 'bigint' &&
        value.version >= 0n,
    )
    if (finalStates.has(value.state as PaymentState) || value.state === 'INIT') {
      require(value.action == null)
    }
  }
  if (value.action != null) {
    require(
      isObject(value.action) &&
        ['FORM_POST', 'DISPLAY_QR', 'REDIRECT', 'INVOKE_JSAPI', 'WAIT', 'NONE'].includes(value.action.type as string),
    )
    if (value.action.type === 'INVOKE_JSAPI') {
      invocation(value.action as PaymentAction, operation.choice)
    }
    if (value.action.type === 'REDIRECT') {
      require(operation.choice.method === 'H5' && operation.choice.channel !== 'UNIONPAY')
    }
    unionAction(value.action as PaymentAction, operation.choice)
  }
  return Object.freeze({
    ...value,
    orderId: value.orderId,
    paymentId: value.paymentId as string,
    accepted: value.accepted,
    state: value.state as PaymentState | null,
    version: value.version as bigint | null,
    action: value.action as PaymentAction | null,
    order: summary,
  })
}

export function finalPayment(value: PaymentResult): boolean {
  return (
    value.accepted === false ||
    (value.state !== null && finalStates.has(value.state))
  )
}

export function recovery(value: unknown, operation: Operation): RecoveryResult {
  require(
    isObject(value) &&
      value.orderId === operation.orderId &&
      value.actionKey === operation.actionKey,
  )
  require(['NOT_OBSERVED', 'INPUT_REQUIRED', 'RESOLVED'].includes(value.state as string))
  if (value.state !== 'RESOLVED') {
    require(value.payment == null && operation.paymentId === null)
    return Object.freeze({ ...value, payment: null }) as RecoveryResult
  }
  require(isObject(value.payment))
  const bound = attachPayment(operation, id(value.payment.paymentId))
  // RESOLVED identifies the original intent; only the nested converged payment carries financial facts.
  return Object.freeze({
    ...value,
    orderId: value.orderId,
    actionKey: value.actionKey,
    state: value.state as RecoveryState,
    payment: payment(value.payment, bound, true),
  })
}

export function redirect(
  action: PaymentAction | null | undefined,
  now = Date.now(),
): string | null {
  if (action == null || action.type !== 'REDIRECT') return null
  require(isObject(action.data) && action.data.type === 'REDIRECT')
  require(
    typeof action.expiresAt === 'string' &&
      action.expiresAt.length <= 64 &&
      /(?:Z|[+-]\d{2}:\d{2})$/.test(action.expiresAt),
  )
  const expires = Date.parse(action.expiresAt)
  require(Number.isFinite(expires))
  if (expires <= now) return null
  const target = action.data.redirectUrl
  require(
    typeof target === 'string' &&
      target.length <= 8192 &&
      target.trim() === target &&
      // eslint-disable-next-line no-control-regex
      !/[\u0000-\u0020\u007f]/.test(target),
  )
  const url = new URL(target)
  require(
    url.protocol === 'https:' &&
      url.hostname.length > 0 &&
      !url.username &&
      !url.password &&
      !url.hash,
  )
  return target
}

function actionExpiry(action: PaymentAction): number {
  require(
    typeof action.expiresAt === 'string' &&
      action.expiresAt.length <= 64 &&
      /(?:Z|[+-]\d{2}:\d{2})$/.test(action.expiresAt),
  )
  const value = Date.parse(action.expiresAt)
  require(Number.isFinite(value))
  return value
}

export type UnionAction =
  | { type: 'DISPLAY_QR'; qrCode: string }
  | { type: 'FORM_POST'; gateway: string; fields: Readonly<Record<string, string>> }

export function unionAction(
  action: PaymentAction | null,
  selected?: Choice,
  now = Date.now(),
): UnionAction | null {
  if (!action || (action.type !== 'DISPLAY_QR' && action.type !== 'FORM_POST')) return null
  const data = action.data
  require(selected?.channel === 'UNIONPAY' && isObject(data) && data.type === action.type)
  const expiry = actionExpiry(action)
  if (action.type === 'DISPLAY_QR') {
    require(selected.method === 'QR_CODE' && typeof data.qrCode === 'string' && /^[!-~]{1,1024}$/.test(data.qrCode))
    return expiry <= now ? null : { type: action.type, qrCode: data.qrCode }
  }
  require(selected.method === 'H5' && (
    data.gateway === 'https://gateway.95516.com/gateway/api/frontTransReq.do' ||
    data.gateway === 'https://gateway.test.95516.com/gateway/api/frontTransReq.do'
  ))
  // Keep ACP "version" as a signed string, separate from numeric payment versions.
  require(Array.isArray(data.fields) && data.fields.length <= 32)
  const fields: Record<string, string> = Object.create(null)
  for (const field of data.fields) {
    require(isObject(field) && typeof field.name === 'string' &&
      /^[a-zA-Z][a-zA-Z0-9]{0,63}$/.test(field.name) && !Object.hasOwn(fields, field.name) &&
      typeof field.value === 'string' && field.value.length <= 4096)
    fields[field.name] = field.value
  }
  require(fields.version === '5.1.0' && fields.txnType === '01' && fields.txnSubType === '01' &&
    typeof fields.signature === 'string' && fields.signature.length > 0)
  return expiry <= now ? null : {
    type: action.type, gateway: data.gateway, fields: Object.freeze(fields),
  }
}

function exactFields(value: unknown, fields: readonly string[]): void {
  require(
    isObject(value) &&
      Object.keys(value).length === fields.length &&
      fields.every((field) => Object.hasOwn(value, field)),
  )
}

function signedText(value: unknown, maximum: number): string {
  require(
    typeof value === 'string' &&
      value.length > 0 &&
      value.length <= maximum &&
      value.trim() === value &&
      // eslint-disable-next-line no-control-regex
      !/[\u0000-\u001f\u007f]/.test(value),
  )
  return value
}

/** Copies only the server-owned bridge parameters; no browser credentials, code exchange or financial conclusion. */
export function invocation(
  action: PaymentAction | null | undefined,
  selected: unknown,
  now = Date.now(),
): InvocationSnapshot | null {
  if (action == null || action.type !== 'INVOKE_JSAPI') return null
  const checked = choice(selected)
  require(
    checked.channel === 'WECHAT' && checked.method === 'JSAPI',
    'UNSUPPORTED_CHOICE',
  )
  const expiresAt = actionExpiry(action)
  const data = action.data
  exactFields(data, ['type', 'appId', 'timeStamp', 'nonceStr', 'package', 'signType', 'paySign'])
  require(isObject(data))
  require(data.type === 'WECHAT_JSAPI' && data.signType === 'RSA')
  require(typeof data.timeStamp === 'string' && /^[0-9]{1,20}$/.test(data.timeStamp))
  require(
    typeof data.package === 'string' &&
      data.package.startsWith('prepay_id=') &&
      data.package.length > 10,
  )
  require(typeof data.paySign === 'string' && /^[A-Za-z0-9+/]+={0,2}$/.test(data.paySign))
  const parameters = {
    appId: signedText(data.appId, 64),
    timeStamp: data.timeStamp,
    nonceStr: signedText(data.nonceStr, 32),
    package: signedText(data.package, 256),
    signType: 'RSA' as const,
    paySign: signedText(data.paySign, 1024),
  }
  require(Number.isFinite(now))
  if (expiresAt <= now) return null
  return Object.freeze({
    channel: checked.channel,
    expiresAt,
    parameters: Object.freeze(parameters),
  })
}
