BEGIN READ ONLY;
SET LOCAL statement_timeout = '30s';
WITH policy AS (
    SELECT localtimestamp(6) AS now_at,
           nullif(current_setting('pay.redact_before', true), '')::timestamp AS cutoff
), candidates AS MATERIALIZED (
    SELECT i.id, i.expires_at
    FROM payment_input i CROSS JOIN policy x
    WHERE i.redacted_at IS NULL AND i.expires_at < x.cutoff
      AND x.cutoff <= x.now_at AND isfinite(x.cutoff)
      AND (
          EXISTS (
              SELECT 1 FROM payment_order p
              WHERE p.id = i.payment_id AND p.order_id = i.order_id
                AND p.allocation_id = i.allocation_id AND p.payee_merchant_id = i.payee_merchant_id
                AND p.amount_minor = i.amount_minor AND p.currency = i.currency
                AND p.state IN ('SUCCEEDED', 'FAILED', 'CLOSED') AND p.terminal_evidence_id IS NOT NULL
          ) OR (
              i.state = 'INIT'
              AND NOT EXISTS (SELECT 1 FROM payment_order p WHERE p.id = i.payment_id)
              AND EXISTS (
                  SELECT 1 FROM payment_gate g JOIN payment_control_receipt r
                      ON r.target_id = g.payment_id AND r.order_id = g.order_id
                  WHERE g.payment_id = i.payment_id AND g.order_id = i.order_id
                    AND g.payee_merchant_id = i.payee_merchant_id AND g.state = 'FENCED'
                    AND r.kind = 'PAYMENT_CLOSE' AND r.no_collection_evidence_id IS NOT NULL
                    AND r.payee_merchant_id = i.payee_merchant_id AND r.caller_service_id = i.caller_service_id
              )
          )
      )
    ORDER BY i.expires_at, i.id
    LIMIT 200
)
SELECT count(*) AS candidates, min(expires_at) AS oldest_expiry FROM candidates;
COMMIT;
