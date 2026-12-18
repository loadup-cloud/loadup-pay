-- One read-only, bounded review page. Not an authorization to remove source data.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '30s';
SELECT p.id, p.updated_at, p.state, p.row_version, p.terminal_evidence_id
FROM payment_order p
WHERE p.updated_at < least(current_setting('pay.archive_before')::timestamp, localtimestamp)
  AND p.state IN ('SUCCEEDED','FAILED','CLOSED') AND p.terminal_evidence_id IS NOT NULL
  AND (p.updated_at, p.id) > (coalesce(nullif(current_setting('pay.after_time', true), '')::timestamp,
                                      '-infinity'::timestamp),
                              coalesce(current_setting('pay.after_id', true), '') COLLATE "C")
  AND NOT EXISTS (SELECT FROM payment_recovery_cursor c WHERE c.id = p.id AND NOT c.completed)
  AND NOT EXISTS (SELECT FROM payment_input i WHERE i.payment_id = p.id AND i.redacted_at IS NULL)
  AND NOT EXISTS (SELECT FROM payment_refund_order r WHERE r.payment_id = p.id
                  AND (r.state NOT IN ('SUCCEEDED','FAILED') OR r.terminal_evidence_id IS NULL
                       OR r.updated_at >= current_setting('pay.archive_before')::timestamp
                       OR EXISTS (SELECT FROM payment_refund_recovery_cursor c
                                  WHERE c.id = r.id AND NOT c.completed)))
ORDER BY p.updated_at, p.id LIMIT 200;
COMMIT;
