ALTER TABLE acquire_recovery_retry_receipt
    DROP CONSTRAINT ck_acquire_recovery_retry_receipt_kind,
    ADD CONSTRAINT ck_acquire_recovery_retry_receipt_kind CHECK (
        kind IN ('PAYMENT_ALLOCATION', 'ORDER_DEADLINE', 'ORDER_CLOSURE', 'ORDER_PROJECTION',
                 'REFUND_DISPATCH', 'REFUND_LIMIT_RESTORE', 'REFUND_PROJECTION'));
