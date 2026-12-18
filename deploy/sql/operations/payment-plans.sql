-- Read-only. Set pay.plan_channel and pay.plan_scope to representative local values.
-- Plain EXPLAIN does not execute business queries. Avoid exporting plans with customer identifiers.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
EXPLAIN (FORMAT JSON)
SELECT p.id, p.order_id, p.row_version, c.generation, c.completed
FROM payment_order p LEFT JOIN payment_recovery_cursor c ON c.id = p.id
WHERE p.state IN ('UNKNOWN', 'CLOSING') AND p.first_unknown_at <= localtimestamp
ORDER BY p.first_unknown_at, p.id LIMIT 101;

EXPLAIN (FORMAT JSON)
SELECT p.id, p.order_id, p.row_version, c.generation, c.completed
FROM payment_refund_order p LEFT JOIN payment_refund_recovery_cursor c ON c.id = p.id
WHERE p.state = 'UNKNOWN' AND p.first_unknown_at <= localtimestamp
ORDER BY p.first_unknown_at, p.id LIMIT 101;

EXPLAIN (FORMAT JSON)
SELECT * FROM payment_channel_transaction_claim
WHERE channel = current_setting('pay.plan_channel') AND account_scope_hash = current_setting('pay.plan_scope')
  AND succeeded_at >= localtimestamp - interval '1 day' AND succeeded_at < localtimestamp
ORDER BY succeeded_at, id LIMIT 1001;

EXPLAIN (FORMAT JSON)
SELECT p.id FROM payment_attempt p LEFT JOIN payment_channel_transaction_claim c ON c.attempt_id = p.id
WHERE p.channel = current_setting('pay.plan_channel') AND p.account_scope_hash = current_setting('pay.plan_scope')
  AND p.submission_started_at IS NOT NULL AND p.submission_started_at < localtimestamp
  AND p.no_collection_evidence_id IS NULL AND c.id IS NULL
ORDER BY p.submission_started_at, p.id LIMIT 1;

EXPLAIN (FORMAT JSON)
SELECT r.id FROM payment_refund_order r LEFT JOIN payment_refund_acceptance_evidence a ON a.id = r.id
WHERE r.channel = current_setting('pay.plan_channel') AND r.account_scope_hash = current_setting('pay.plan_scope')
  AND r.submission_started_at IS NOT NULL AND r.submission_started_at < localtimestamp AND a.id IS NULL
ORDER BY r.submission_started_at, r.id LIMIT 1;
COMMIT;
