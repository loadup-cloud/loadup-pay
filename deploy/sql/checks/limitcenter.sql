-- Run in the LimitCenter schema. Every returned row needs investigation.
SELECT 'reservation_item_parent' AS violation, i.id AS record_id
FROM limit_reservation_item i
LEFT JOIN limit_reservation r ON r.id = i.reservation_id
LEFT JOIN limit_bucket b ON b.id = i.bucket_id
WHERE r.id IS NULL OR b.id IS NULL;
