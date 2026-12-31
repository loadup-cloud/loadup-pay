import { createBridgePayments, type BridgeResult } from './checkout-bridge'
import {
  actionKey,
  unionAction,
  type UnionAction,
  attachPayment,
  CheckoutError,
  choice,
  choiceKey,
  finalPayment,
  forget,
  formatAmount,
  fullPaymentAmount,
  id,
  invocation,
  newOperation,
  order as readOrder,
  parsePayload,
  payment as readPayment,
  persist,
  recovery,
  redirect,
  restoreOperation,
  startBody,
  validateAmount,
  type Channel,
  type Choice,
  type Operation,
  type OrderState,
  type OrderSummary,
  type PaymentAction,
  type PaymentResult,
  type PaymentState,
  type StorageLike,
} from './checkout-core'

export interface CheckoutOption {
  readonly value: string
  readonly label: string
}

export interface CheckoutView {
  readonly message: string
  readonly orderVisible: boolean
  readonly subject: string
  readonly orderIdText: string
  readonly amountText: string
  readonly paidText: string
  readonly heldText: string
  readonly availableText: string
  readonly stateText: string
  readonly amountRules: string
  readonly formHidden: boolean
  readonly fullAmount: string
  readonly amountValue: string
  readonly amountReadOnly: boolean
  readonly amountDisabled: boolean
  readonly choiceValue: string
  readonly choiceDisabled: boolean
  readonly choiceOptions: readonly CheckoutOption[]
  readonly payDisabled: boolean
  readonly payLabel: string
  readonly operationVisible: boolean
  readonly paymentValueText: string
  readonly paymentIdText: string
  readonly paymentStatus: string
  readonly bridgeVisible: boolean
  readonly bridgeDisabled: boolean
  readonly union: UnionAction | null
  readonly launchVisible: boolean
  readonly launchHref: string | null
  readonly refreshDisabled: boolean
}

export interface CheckoutPorts {
  publish(view: CheckoutView): void
  flush(callback: () => void): void
  clickLaunch(): void
  clickBridge(): void
}

interface Envelope {
  result?: { code?: unknown; status?: unknown } | null
  data?: unknown
}

const states: Record<OrderState, string> = {
  INIT: '待付款',
  PENDING: '付款中',
  CLOSING: '关闭处理中',
  CLOSED: '已关闭',
  PAID: '已付清',
}

const paymentStates: Record<PaymentState, string> = {
  INIT: '正在准备支付',
  PROCESSING: '付款处理中',
  UNKNOWN: '等待确认付款结果',
  CLOSING: '正在核对关闭结果',
  SUCCEEDED: '本次付款成功',
  FAILED: '本次付款未成功',
  CLOSED: '本次付款已关闭',
}

const channelNames: Record<Channel, string> = {
  ALIPAY: '支付宝',
  WECHAT: '微信',
  UNIONPAY: '云闪付',
}

const initialMessage = '正在读取订单…'
const initialPaymentStatus = '结果未确认前请保留本次操作。'

export function initialCheckoutView(): CheckoutView {
  return {
    message: initialMessage,
    orderVisible: false,
    subject: '',
    orderIdText: '',
    amountText: '',
    paidText: '',
    heldText: '',
    availableText: '',
    stateText: '',
    amountRules: '',
    formHidden: true,
    fullAmount: '',
    amountValue: '',
    amountReadOnly: false,
    amountDisabled: false,
    choiceValue: '',
    choiceDisabled: false,
    choiceOptions: [],
    payDisabled: true,
    payLabel: '确认本次付款',
    operationVisible: false,
    paymentValueText: '',
    paymentIdText: '',
    paymentStatus: initialPaymentStatus,
    bridgeVisible: false,
    bridgeDisabled: false,
    union: null,
    launchVisible: false,
    launchHref: null,
    refreshDisabled: true,
  }
}

function selectedName(value: Choice): string {
  return `${channelNames[value.channel]} · ${value.method === 'QR_CODE' ? '扫码支付' : value.method === 'JSAPI' ? '客户端内支付' : '网页支付'}`
}

function errorCode(error: unknown): string {
  const code = (error as { code?: unknown } | null | undefined)?.code
  return String(code ?? '').replace(/^ACQUIRE_/, '')
}

export class CheckoutController {
  private readonly params: URLSearchParams
  private readonly deployment: string | null
  private readonly orderId: string | null
  private readonly token: string | null
  private readonly wxTicket: string | null
  private readonly bridgePayments = createBridgePayments()

  private summary: OrderSummary | null = null
  private operation: Operation | null = null
  private busy = false
  private unavailable = false
  private recoveryBlocked = false
  private message = initialMessage
  private paymentStatus = initialPaymentStatus
  private amount = ''
  private choice = ''
  private storage: StorageLike | null = null
  private storageKey: string | null = null
  private pollTimer: ReturnType<typeof setTimeout> | undefined
  private pollCount = 0
  private expiryTimer: ReturnType<typeof setTimeout> | undefined
  private action: PaymentAction | null = null
  private union: UnionAction | null = null
  private launchHref: string | null = null
  private bridgeController: AbortController | null = null
  private renderedActionKey: string | null = null
  private bridgeVisible = false

  constructor(private readonly ports: CheckoutPorts, hash = location.hash) {
    this.params = new URLSearchParams(hash.slice(1))
    this.deployment = this.params.get('deployment')
    this.orderId = this.params.get('order')
    this.token = this.params.get('token')
    this.wxTicket = this.params.get('wxTicket')
    document.addEventListener('visibilitychange', this.onVisibilityChange)
    window.addEventListener('pagehide', this.onPageHide)
    window.addEventListener('pageshow', this.onPageShow)
  }

  private readonly onVisibilityChange = () => {
    if (document.hidden) this.stopPoll()
    else if (this.operation && !this.busy && this.pollCount < 30) {
      void this.refresh(false)
    }
  }

  private readonly onPageHide = () => {
    this.bridgeController?.abort()
    this.stopPoll()
    clearTimeout(this.expiryTimer)
  }

  private readonly onPageShow = (event: PageTransitionEvent) => {
    if (event.persisted && this.operation) void this.refresh(false)
  }

  dispose() {
    document.removeEventListener('visibilitychange', this.onVisibilityChange)
    window.removeEventListener('pagehide', this.onPageHide)
    window.removeEventListener('pageshow', this.onPageShow)
    this.bridgeController?.abort()
    this.stopPoll()
    clearTimeout(this.expiryTimer)
  }

  setAmount(value: string) {
    this.amount = value
    this.publish()
  }

  setChoice(value: string) {
    this.choice = value
    this.publish()
  }

  private publish() {
    this.ports.publish(this.view())
  }

  private view(): CheckoutView {
    const summary = this.summary
    const operation = this.operation
    const payable =
      summary !== null &&
      (summary.state === 'INIT' || summary.state === 'PENDING') &&
      summary.availableToPayMinor > 0n &&
      summary.remainingPaymentCount !== 0n &&
      summary.choices.length > 0
    const supplied = operation ? [operation.choice] : summary?.choices ?? []
    const options = supplied.map((item) => ({
      value: JSON.stringify(item),
      label: selectedName(item),
    }))
    return {
      message: this.message,
      orderVisible: summary !== null,
      subject: summary?.subject ?? '',
      orderIdText: summary ? this.orderId ?? '' : '',
      amountText: summary ? `¥${formatAmount(summary.amountMinor)}` : '',
      paidText: summary ? `¥${formatAmount(summary.paidAmountMinor)}` : '',
      heldText: summary ? `¥${formatAmount(summary.paymentReservedMinor)}` : '',
      availableText: summary ? `¥${formatAmount(summary.availableToPayMinor)}` : '',
      stateText: summary ? states[summary.state] : '',
      amountRules: summary
        ? `单笔 ¥${formatAmount(summary.minimumPaymentMinor)}—¥${formatAmount(summary.maximumPaymentMinor)}` +
          (summary.allowExactRemainderBelowMin
            ? '；无在途付款时，一次付清剩余金额可低于单笔最低金额。'
            : '。') +
          (summary.remainingPaymentCount == null
            ? ''
            : ` 还可发起 ${summary.remainingPaymentCount} 笔付款。`)
        : '',
      formHidden: !summary || (!operation && !payable),
      fullAmount: summary && !operation ? fullPaymentAmount(summary) : '',
      amountValue: this.amount,
      amountReadOnly: !!operation,
      amountDisabled: this.busy || this.unavailable || this.recoveryBlocked,
      choiceValue: this.choice,
      choiceDisabled: this.busy || this.unavailable || this.recoveryBlocked || !!operation,
      choiceOptions: options,
      payDisabled:
        this.busy ||
        this.unavailable ||
        this.recoveryBlocked ||
        (operation ? operation.paymentId !== null : !payable),
      payLabel: operation ? '按原金额重试本次付款' : '确认本次付款',
      operationVisible: !!operation,
      paymentValueText: operation ? `¥${formatAmount(BigInt(operation.amountMinor))}` : '',
      paymentIdText: operation ? operation.paymentId ?? '等待本次请求确认' : '',
      paymentStatus: this.paymentStatus,
      bridgeVisible: this.bridgeVisible,
      bridgeDisabled: this.busy || this.unavailable || this.recoveryBlocked,
      union: this.unavailable || this.recoveryBlocked ? null : this.union,
      launchVisible: this.launchHref !== null,
      launchHref: this.launchHref,
      refreshDisabled: this.busy,
    }
  }

  private notice(text: string) {
    this.message = text
    this.publish()
  }

  private stopPoll() {
    clearTimeout(this.pollTimer)
    this.pollTimer = undefined
  }

  private paintOrder(value: unknown) {
    const summary = readOrder(value, this.orderId)
    if (!this.operation && !this.summary) {
      this.amount = fullPaymentAmount(summary)
    }
    this.summary = summary
    document.body.dataset.theme = summary.themeCode
    this.paintControls()
  }

  private paintControls() {
    const summary = this.summary
    const operation = this.operation
    const supplied = operation ? [operation.choice] : summary?.choices ?? []
    if (operation) {
      this.choice = JSON.stringify(operation.choice)
      this.amount = formatAmount(BigInt(operation.amountMinor))
    } else {
      const values = supplied.map((item) => JSON.stringify(item))
      if (!values.includes(this.choice)) this.choice = values[0] ?? ''
    }
    this.publish()
  }

  private paintAction(value: PaymentAction | null) {
    clearTimeout(this.expiryTimer)
    let href: string | null = null
    this.union = null
    let native = null
    if (!this.unavailable && value != null) {
      this.union = unionAction(value, this.operation?.choice)
      href = redirect(value)
      if (value.type === 'INVOKE_JSAPI') native = invocation(value, this.operation?.choice)
    }
    // Polling the same immutable action must not cancel a native interaction already in progress.
    const identity = native == null ? null : JSON.stringify(native)
    if (this.bridgeController && identity !== this.renderedActionKey) {
      this.bridgeController.abort()
    }
    this.renderedActionKey = identity
    this.action = value
    this.launchHref = href
    this.bridgeVisible = native !== null
    if (href === null && native === null && this.union === null) {
      this.publish()
      return
    }
    const delay = Math.min(
      2147483647,
      Math.max(0, Date.parse(value?.expiresAt as string) - Date.now()),
    )
    this.expiryTimer = setTimeout(() => {
      try {
        this.paintAction(this.action)
      } catch (error) {
        this.failure(error)
      }
      if (this.launchHref === null && !this.bridgeVisible && !this.union && this.operation) {
        this.notice('支付动作已到期，请刷新核对原付款；不要另建付款重复尝试。')
      }
    }, delay)
    this.publish()
  }

  private schedulePoll() {
    this.stopPoll()
    if (!this.operation || this.unavailable || this.recoveryBlocked || document.hidden) return
    if (this.pollCount >= 30) {
      this.notice('付款结果仍待确认，请稍后手动刷新；本次操作已保留。')
      return
    }
    this.pollTimer = setTimeout(() => {
      void this.refresh(false)
    }, 3000)
  }

  private failure(error: unknown) {
    const code = errorCode(error)
    if (
      code === 'SESSION_UNAUTHORIZED' ||
      code === 'SESSION_UNAVAILABLE' ||
      code === 'AUTH_UNAVAILABLE'
    ) {
      this.unavailable = true
      this.stopPoll()
      this.paintAction(null)
      this.notice('会话已不可用，请向商户获取新链接；已有付款请由商户核对，勿重复支付。')
    } else if (code === 'STORAGE_UNAVAILABLE' || code === 'RECOVERY_UNAVAILABLE') {
      this.recoveryBlocked = true
      this.stopPoll()
      this.notice('本次操作信息无法可靠保存或读取，请保留页面并联系商户核对。')
    } else if (this.operation) {
      this.stopPoll()
      this.notice('本次结果尚未确认，操作信息已保留。请刷新查询或按原金额重试，不要另建付款。')
    } else if (code === 'UNPAYABLE_REMAINDER') {
      this.notice('按此金额付款后，剩余金额无法在单笔限额和剩余次数内付清。请调整本次金额。')
    } else if (
      [
        'INVALID_AMOUNT',
        'INVALID_ARGUMENT',
        'AMOUNT_UNAVAILABLE',
        'AMOUNT_EXCEEDED',
        'AMOUNT_BELOW_MINIMUM',
        'ORDER_NOT_PAYABLE',
      ].includes(code)
    ) {
      this.notice(
        code === 'AMOUNT_BELOW_MINIMUM'
          ? '金额低于单笔最低金额；最后一笔请填写准确尾款。'
          : code === 'INVALID_AMOUNT' || code === 'INVALID_ARGUMENT'
            ? '请输入大于 0、最多两位小数的金额。'
            : '金额或可付状态已变化，请按当前可付金额和单笔规则填写，必要时刷新状态。',
      )
    } else if (code === 'UNSUPPORTED_CAPABILITY') {
      this.notice('当前环境暂不支持该付款方式，请刷新后重试或更换浏览器。')
    } else {
      this.notice('暂时无法确认订单状态，请刷新重试。金额与付款结果以服务端为准。')
    }
  }

  private async request(path: string, body: string): Promise<unknown> {
    const controller = new AbortController()
    const timeout = setTimeout(() => controller.abort(), 15000)
    try {
      const response = await fetch(path, {
        method: 'POST',
        cache: 'no-store',
        credentials: 'omit',
        redirect: 'error',
        referrerPolicy: 'no-referrer',
        signal: controller.signal,
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${this.token}`,
          'X-Tenant-Code': this.deployment as string,
          ...(this.wxTicket &&
          !path.endsWith('/progress') &&
          !path.endsWith('/recover')
            ? { 'X-Wechat-Ticket': this.wxTicket }
            : {}),
        },
        body,
      })
      if (response.status === 401 || response.status === 403) {
        throw new CheckoutError('AUTH_UNAVAILABLE')
      }
      if (!response.ok) throw new CheckoutError('REQUEST_UNCERTAIN')
      const envelope = parsePayload<Envelope>(await response.text())
      if (
        !envelope.result ||
        envelope.result.code !== 'SUCCESS' ||
        envelope.result.status !== 'S' ||
        !envelope.data
      ) {
        throw new CheckoutError(
          typeof envelope.result?.code === 'string'
            ? envelope.result.code
            : 'REQUEST_UNCERTAIN',
        )
      }
      return envelope.data
    } finally {
      clearTimeout(timeout)
    }
  }

  private applyPayment(raw: unknown, fromProgress: boolean) {
    const result = readPayment(raw, this.operation as Operation, fromProgress)
    this.operation = attachPayment(this.operation as Operation, result.paymentId)
    this.paintOrder(result.order)
    this.paymentStatus = result.accepted
      ? paymentStates[result.state as PaymentState]
      : '本次付款未受理'
    // Starting can observe a terminal payment before acquire has applied its contribution. Refresh must converge it first.
    if (fromProgress && finalPayment(result)) {
      forget(this.storage, this.storageKey as string)
      this.operation = null
      this.paintAction(null)
      this.stopPoll()
      this.amount = this.summary ? fullPaymentAmount(this.summary) : ''
      this.notice(
        result.state == null
          ? '本次付款未被受理，请以当前订单状态为准。'
          : result.state === 'SUCCEEDED' && this.summary?.state === 'PAID'
            ? '订单已付清。'
            : result.state === 'SUCCEEDED'
              ? '本次付款成功，可按剩余金额继续付款。'
              : result.state === 'FAILED'
                ? '本次付款未成功，请联系商户核对支付渠道配置。'
                : '本次付款已关闭，请核对订单后再操作。',
      )
    } else {
      persist(this.storage, this.storageKey as string, this.operation)
      this.paintAction(finalPayment(result) ? null : result.action)
      this.notice(
        finalPayment(result)
          ? '正在核对付款对订单的影响，请稍候。'
          : this.union?.type === 'DISPLAY_QR'
            ? '请使用云闪付扫描二维码，付款后请等待结果确认。'
            : this.union?.type === 'FORM_POST'
              ? '请前往银联确认付款，返回后请核对订单状态。'
          : this.bridgeVisible
            ? '支付资料已准备好，请点击唤起客户端支付；返回后将继续核对结果。'
            : this.launchHref !== null
              ? '支付地址已准备好，请点击前往支付；返回后将继续核对结果。'
              : `${paymentStates[result.state as PaymentState]}，请稍候或手动刷新。`,
      )
    }
  }

  private async recoverOriginal(): Promise<boolean> {
    const result = recovery(
      await this.request(
        '/api/cashier/payments/recover',
        startBody(this.operation as Operation),
      ),
      this.operation as Operation,
    )
    if (result.state === 'RESOLVED') {
      const resolved = result.payment as PaymentResult
      this.operation = attachPayment(this.operation as Operation, resolved.paymentId)
      this.applyPayment(resolved, true)
      return true
    }
    // Neither a missing local intent nor a pending input authorizes a new action key.
    this.paintOrder(
      await this.request(
        '/api/cashier/order/summary',
        JSON.stringify({ id: this.orderId }),
      ),
    )
    this.notice(
      result.state === 'INPUT_REQUIRED'
        ? '已找到原付款意图，支付资料尚待确认；请保留本次操作，可按原金额重试。'
        : '暂未观察到本次付款意图；本次操作已保留，可按原动作键和金额重试，不能据此判断未收款。',
    )
    return false
  }

  async refresh(manual = true): Promise<void> {
    if (this.busy || this.unavailable) return
    if (!manual && this.pollCount >= 30) return
    if (manual) this.pollCount = 0
    else this.pollCount++
    this.busy = true
    this.stopPoll()
    this.paintControls()
    let succeeded = false
    try {
      if (this.operation?.paymentId) {
        this.applyPayment(
          await this.request(
            '/api/cashier/payments/progress',
            JSON.stringify({ id: this.operation.paymentId }),
          ),
          true,
        )
      } else if (this.operation) {
        await this.recoverOriginal()
      } else {
        this.paintOrder(
          await this.request(
            '/api/cashier/order/summary',
            JSON.stringify({ id: this.orderId }),
          ),
        )
        const summary = this.summary as OrderSummary
        this.notice(
          summary.state === 'PAID'
            ? '订单已付清。'
            : summary.state === 'CLOSED'
              ? '订单已关闭。'
              : summary.choices.length
                ? '请核对本次付款金额和支付方式。'
                : '当前客户端无可用付款方式或金额，请更换浏览器或联系商户。',
        )
      }
      succeeded = true
    } catch (error) {
      this.failure(error)
    } finally {
      this.busy = false
      this.paintControls()
      if (succeeded) this.schedulePoll()
    }
  }

  async start(event: { preventDefault(): void; nativeEvent: Event }): Promise<void> {
    event.preventDefault()
    if (
      this.busy ||
      this.unavailable ||
      this.recoveryBlocked ||
      this.operation?.paymentId
    ) {
      return
    }
    const newOperationConfirmed = !this.operation && event.nativeEvent.isTrusted
    this.busy = true
    this.pollCount = 0
    this.stopPoll()
    this.paintControls()
    let succeeded = false
    try {
      if (this.operation && (await this.recoverOriginal())) {
        succeeded = true
        return
      }
      if (!this.operation) {
        const selected = choice(JSON.parse(this.choice))
        const summary = this.summary as OrderSummary
        if (!summary.choices.some((item) => choiceKey(item) === choiceKey(selected))) {
          throw new CheckoutError('UNSUPPORTED_CHOICE')
        }
        const amount = validateAmount(this.amount, summary)
        const candidate = newOperation(this.orderId as string, amount, selected, actionKey())
        persist(this.storage, this.storageKey as string, candidate) // Durable intent metadata precedes the first HTTP call; never stores the capability.
        this.operation = candidate
        this.pollCount = 0
      }
      this.notice('正在提交付款，请稍候…')
      this.paymentStatus = '正在提交本次固定金额…'
      this.paintControls()
      const summary = this.summary as OrderSummary
      const autoLaunch =
        summary.singleOptionAutoLaunch === true &&
        summary.choices.length === 1 &&
        newOperationConfirmed
      this.applyPayment(
        await this.request(
          '/api/cashier/payments/start',
          startBody(this.operation as Operation),
        ),
        false,
      )
      if (autoLaunch && this.action && !this.unavailable) {
        if (this.action.type === 'REDIRECT' && redirect(this.action)) {
          this.ports.flush(() => {
            this.publish()
          })
          this.ports.clickLaunch()
        }
        if (this.action.type === 'INVOKE_JSAPI') {
          setTimeout(() => {
            this.ports.flush(() => {
              this.publish()
            })
            this.ports.clickBridge()
          }, 0)
        }
      }
      succeeded = true
    } catch (error) {
      this.failure(error)
    } finally {
      this.busy = false
      this.paintControls()
      if (succeeded) this.schedulePoll()
    }
  }

  async bridgeClick(): Promise<void> {
    if (
      this.busy ||
      this.unavailable ||
      this.recoveryBlocked ||
      !this.operation?.paymentId ||
      this.action?.type !== 'INVOKE_JSAPI'
    ) {
      return
    }
    const paymentId = this.operation.paymentId
    const selectedAction = this.action
    const selected = this.operation.choice
    const controller = new AbortController()
    this.bridgeController = controller
    this.busy = true
    this.stopPoll()
    this.paintControls()
    let query = false
    let result: BridgeResult
    try {
      result = await this.bridgePayments.invoke(selectedAction, selected, {
        signal: controller.signal,
      })
      if (!this.unavailable && this.operation?.paymentId === paymentId) {
        this.notice(
          result.status === 'UNAVAILABLE'
            ? '请在对应支付客户端打开原商户链接；本次付款信息已保留。'
            : result.status === 'EXPIRED'
              ? '支付动作已到期，正在核对原付款结果。'
              : result.status === 'CANCELLED'
                ? '已返回收银台，正在核对原付款结果。'
                : '正在核对原付款结果，请勿另建付款。',
        )
        query = true
      }
    } catch (error) {
      this.failure(error)
    } finally {
      if (this.bridgeController === controller) this.bridgeController = null
      this.busy = false
      this.paintControls()
      // Native success, cancellation, exceptions and missing callbacks never change local financial state.
      if (
        query &&
        !document.hidden &&
        !this.unavailable &&
        this.operation?.paymentId === paymentId
      ) {
        await this.refresh(true)
      } else {
        this.schedulePoll()
      }
    }
  }

  submitUnion(event: { preventDefault(): void }) {
    if (this.unavailable || this.recoveryBlocked ||
        unionAction(this.action, this.operation?.choice)?.type !== 'FORM_POST') {
      event.preventDefault()
      this.paintAction(null)
      this.notice('支付动作已到期，请刷新核对原付款。')
    }
  }

  launchClick(event: { preventDefault(): void }) {
    try {
      if (this.unavailable || redirect(this.action) === null) {
        event.preventDefault()
        this.paintAction(null)
        this.notice('支付地址不可用，请刷新核对原付款结果。')
        return
      }
      this.notice('请在支付页面确认；此处显示的结果以订单查询为准。')
    } catch (error) {
      event.preventDefault()
      this.paintAction(null)
      this.failure(error)
    }
  }

  startSession() {
    try {
      // Strip both fragment and query before any authenticated request. Nothing persists the bearer capability.
      history.replaceState(null, '', location.pathname)
      if (
        ['deployment', 'order', 'token'].some(
          (key) => this.params.getAll(key).length !== 1,
        ) ||
        !this.deployment ||
        !this.orderId ||
        !this.token ||
        !/^[A-Za-z0-9_-]{1,64}\.[A-Za-z0-9_-]{43}$/.test(this.token) ||
        (this.wxTicket !== null &&
          (this.params.getAll('wxTicket').length !== 1 ||
            !/^[A-Za-z0-9_-]{1,1024}$/.test(this.wxTicket)))
      ) {
        throw new CheckoutError('INVALID_LINK')
      }
      if (!/^[a-z][a-z0-9-]{0,63}$/.test(this.deployment)) {
        throw new CheckoutError('INVALID_LINK')
      }
      id(this.orderId)
      this.storageKey =
        'loadup.checkout.v1:' +
        JSON.stringify([this.deployment, this.orderId, this.token.split('.')[0]])
      try {
        this.storage = window.sessionStorage
        const saved = this.storage.getItem(this.storageKey)
        if (saved !== null) this.operation = restoreOperation(saved, this.orderId)
      } catch {
        throw new CheckoutError('RECOVERY_UNAVAILABLE')
      }
      void this.refresh(true)
    } catch (error) {
      if (errorCode(error) === 'RECOVERY_UNAVAILABLE') {
        this.failure(error)
        void this.refresh(true)
      } else {
        this.recoveryBlocked = true
        this.notice('收银台链接无效，请重新打开商户提供的原链接。')
      }
      this.paintControls()
    }
  }
}
