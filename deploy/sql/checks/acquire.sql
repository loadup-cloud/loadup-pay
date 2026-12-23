-- Run in the Acquire schema. Every returned row needs investigation.
WITH allocation AS (
    SELECT refund_request_id, sum(amount_minor) AS total,
           sum(CASE WHEN state = 'SUCCEEDED' THEN amount_minor ELSE 0 END) AS succeeded,
           sum(CASE WHEN state = 'FAILED' THEN amount_minor ELSE 0 END) AS failed,
           count(*) FILTER (WHERE state = 'UNKNOWN') AS unknown_count
    FROM acquire_refund_allocation_plan GROUP BY refund_request_id
), balance AS (
    SELECT payment_id,
           sum(CASE WHEN state = 'SUCCEEDED' THEN amount_minor ELSE 0 END) AS refunded,
           sum(CASE WHEN state IN ('INIT','PROCESSING','UNKNOWN') THEN amount_minor ELSE 0 END) AS reserved
    FROM acquire_refund_allocation_plan GROUP BY payment_id
), totals AS (
    SELECT order_id, count(*) AS collected_count, sum(payment_amount_minor) AS collected,
           sum(refunded_minor) AS refunded, sum(reserved_minor) AS reserved
    FROM acquire_payment_refund_capacity GROUP BY order_id
)
SELECT 'fee_order' AS violation, f.id AS record_id
FROM acquire_order_fee f LEFT JOIN acquire_order o ON o.id = f.order_id
WHERE o.id IS NULL
UNION ALL
SELECT 'request_order_or_totals', r.id
FROM acquire_refund_request r
LEFT JOIN acquire_order o ON o.id = r.order_id
LEFT JOIN allocation a ON a.refund_request_id = r.id
LEFT JOIN acquire_order_refund_summary s ON s.order_id = r.order_id
WHERE o.id IS NULL OR o.payee_merchant_id <> r.payee_merchant_id OR o.currency <> r.currency
   OR s.order_id IS NULL OR a.total IS NULL OR a.total <> r.amount_minor
   OR a.succeeded <> r.succeeded_minor OR a.failed <> r.failed_minor OR a.unknown_count <> r.unknown_count
UNION ALL
SELECT 'plan_request_or_capacity', p.id
FROM acquire_refund_allocation_plan p
LEFT JOIN acquire_refund_request r ON r.id = p.refund_request_id
LEFT JOIN acquire_payment_refund_capacity c ON c.payment_id = p.payment_id
WHERE r.id IS NULL OR c.payment_id IS NULL OR c.order_id <> r.order_id
UNION ALL
SELECT 'consumed_without_capacity', a.payment_id
FROM acquire_order_payment_allocation a
LEFT JOIN acquire_payment_refund_capacity c ON c.payment_id = a.payment_id
WHERE a.state = 'CONSUMED' AND c.payment_id IS NULL
UNION ALL
SELECT 'order_collection_totals', o.id
FROM acquire_order o
LEFT JOIN totals t ON t.order_id = o.id
WHERE o.paid_amount_minor <> coalesce(t.collected, 0)
   OR o.successful_payment_count <> coalesce(t.collected_count, 0)
UNION ALL
SELECT 'capacity_payment_or_balance', c.payment_id
FROM acquire_payment_refund_capacity c
LEFT JOIN acquire_order o ON o.id = c.order_id
LEFT JOIN acquire_order_payment_allocation a ON a.payment_id = c.payment_id
LEFT JOIN balance b ON b.payment_id = c.payment_id
WHERE o.id IS NULL OR a.id IS NULL OR a.order_id <> c.order_id OR a.amount_minor <> c.payment_amount_minor
   OR a.state <> 'CONSUMED' OR c.refunded_minor <> coalesce(b.refunded, 0)
   OR c.reserved_minor <> coalesce(b.reserved, 0)
UNION ALL
SELECT 'summary_order_or_balance', s.order_id
FROM acquire_order_refund_summary s
LEFT JOIN acquire_order o ON o.id = s.order_id
LEFT JOIN totals t ON t.order_id = s.order_id
WHERE o.id IS NULL OR t.order_id IS NULL OR t.refunded <> s.refunded_minor OR t.reserved <> s.reserved_minor;
