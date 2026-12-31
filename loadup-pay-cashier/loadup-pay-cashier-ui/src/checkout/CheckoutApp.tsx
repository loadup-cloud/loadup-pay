import { useEffect, useRef, useState } from 'react'
import { QRCodeSVG } from 'qrcode.react'
import { flushSync } from 'react-dom'
import { CheckoutController, initialCheckoutView } from './checkout-controller'

export function CheckoutApp() {
  const [view, setView] = useState(initialCheckoutView)
  const controllerRef = useRef<CheckoutController | null>(null)
  const launchRef = useRef<HTMLAnchorElement>(null)
  const bridgeRef = useRef<HTMLButtonElement>(null)
  const initialHashRef = useRef(location.hash)

  useEffect(() => {
    const controller = new CheckoutController(
      {
        publish: setView,
        flush: (callback) => flushSync(callback),
        clickLaunch: () => launchRef.current?.click(),
        clickBridge: () => bridgeRef.current?.click(),
      },
      initialHashRef.current,
    )
    controllerRef.current = controller
    controller.startSession()
    return () => {
      controller.dispose()
      if (controllerRef.current === controller) controllerRef.current = null
    }
  }, [])

  return (
    <main>
      <p className="eyebrow">收银台 · 人民币</p>
      <h1>确认本次付款</h1>
      <section aria-label="订单金额与状态" hidden={!view.orderVisible} id="order">
        <h2 id="subject">{view.subject}</h2>
        <dl>
          <div>
            <dt>订单号</dt>
            <dd id="order-id">{view.orderIdText}</dd>
          </div>
          <div>
            <dt>订单总额</dt>
            <dd id="amount">{view.amountText}</dd>
          </div>
          <div>
            <dt>累计已付</dt>
            <dd id="paid">{view.paidText}</dd>
          </div>
          <div>
            <dt>付款处理中</dt>
            <dd id="held">{view.heldText}</dd>
          </div>
          <div>
            <dt>当前可付</dt>
            <dd id="available">{view.availableText}</dd>
          </div>
          <div>
            <dt>订单状态</dt>
            <dd id="state">{view.stateText}</dd>
          </div>
        </dl>
      </section>
      <form
        hidden={view.formHidden}
        id="payment-form"
        noValidate
        onSubmit={(event) => {
          void controllerRef.current?.start({
            preventDefault: () => event.preventDefault(),
            nativeEvent: event.nativeEvent,
          })
        }}
      >
        <h2>本次付款</h2>
        <div className="amount-heading">
          <label htmlFor="payment-amount">本次金额（元）</label>
          {view.fullAmount && (
            <button
              type="button"
              disabled={view.amountDisabled || view.amountValue === view.fullAmount}
              onClick={() => controllerRef.current?.setAmount(view.fullAmount)}
            >
              全额支付 ¥{view.fullAmount}
            </button>
          )}
        </div>
        <input
          aria-describedby="amount-rules"
          autoComplete="off"
          disabled={view.amountDisabled}
          id="payment-amount"
          inputMode="decimal"
          maxLength={20}
          name="amount"
          onChange={(event) => controllerRef.current?.setAmount(event.target.value)}
          placeholder="请输入金额，例如 30.00"
          readOnly={view.amountReadOnly}
          required
          type="text"
          value={view.amountValue}
        />
        <p className="hint" id="amount-rules">
          {view.amountRules}
        </p>
        <label htmlFor="payment-choice">付款方式</label>
        <select
          disabled={view.choiceDisabled}
          id="payment-choice"
          name="choice"
          onChange={(event) => controllerRef.current?.setChoice(event.target.value)}
          required
          value={view.choiceValue}
        >
          {view.choiceOptions.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </select>
        <button disabled={view.payDisabled} id="pay" type="submit">
          {view.payLabel}
        </button>
      </form>
      <p aria-live="polite" id="message" role="status">
        {view.message}
      </p>
      <section aria-label="本次付款进度" hidden={!view.operationVisible} id="payment-operation">
        <h2>本次操作</h2>
        <dl>
          <div>
            <dt>本次金额</dt>
            <dd id="payment-value">{view.paymentValueText}</dd>
          </div>
          <div>
            <dt>付款编号</dt>
            <dd id="payment-id">{view.paymentIdText}</dd>
          </div>
        </dl>
        <p className="hint" id="payment-status">
          {view.paymentStatus}
        </p>
      </section>
      <button
        disabled={view.bridgeDisabled}
        hidden={!view.bridgeVisible}
        id="bridge-pay"
        onClick={() => {
          void controllerRef.current?.bridgeClick()
        }}
        ref={bridgeRef}
        type="button"
      >
        唤起客户端支付
      </button>
      {view.union?.type === 'DISPLAY_QR' && (
        <figure>
          <QRCodeSVG value={view.union.qrCode} size={240} marginSize={4} level="M" />
          <figcaption>打开云闪付扫一扫</figcaption>
        </figure>
      )}
      {view.union?.type === 'FORM_POST' && (
        <form
          method="post"
          action={view.union.gateway}
          onSubmit={(event) => controllerRef.current?.submitUnion(event)}
        >
          {Object.entries(view.union.fields).map(([name, value]) => (
            <input type="hidden" key={name} name={name} value={value} />
          ))}
          <button type="submit">前往云闪付支付</button>
        </form>
      )}
      <a
        className="primary-link"
        hidden={!view.launchVisible}
        href={view.launchHref ?? undefined}
        id="launch"
        onClick={(event) => controllerRef.current?.launchClick(event)}
        ref={launchRef}
        referrerPolicy="strict-origin"
        rel="noopener"
        target="_blank"
      >
        前往支付页面
      </a>
      <button
        className="secondary"
        disabled={view.refreshDisabled}
        id="refresh"
        onClick={() => {
          void controllerRef.current?.refresh(true)
        }}
        type="button"
      >
        刷新状态
      </button>
      <p className="hint">
        返回、关闭支付页或浏览器提示不代表支付成功。请以订单查询结果为准；重新打开原商户链接可恢复当前标签页的付款操作。
      </p>
      <noscript>
        <p>此收银台需要启用 JavaScript。请使用商户提供的其他支付入口。</p>
      </noscript>
    </main>
  )
}
