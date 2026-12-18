-- Run in the Payment schema. Every returned row needs investigation.
SELECT 'attempt_payment' AS violation, a.id AS record_id
FROM payment_attempt a LEFT JOIN payment_order p ON p.id = a.payment_id
WHERE p.id IS NULL OR p.amount_minor <> a.amount_minor OR p.currency <> a.currency
UNION ALL
SELECT 'refund_payment_or_attempt', r.id
FROM payment_refund_order r
LEFT JOIN payment_order p ON p.id = r.payment_id
LEFT JOIN payment_attempt a ON a.id = r.original_attempt_id
WHERE p.id IS NULL OR a.id IS NULL OR a.payment_id <> r.payment_id OR p.order_id <> r.order_id
   OR p.payee_merchant_id <> r.payee_merchant_id OR p.amount_minor <> r.original_amount_minor;
