-- Operator trade queries: one visible menu entry plus the API capability. No role receives them automatically.
INSERT INTO upms_permission (id, permission_name, permission_code, permission_type, resource_path, http_method,
                             visible, sort_order, created_at, updated_at)
VALUES ('trade-query-menu', '交易查询', 'menu:trade-query', 1, '/trades', NULL,
        TRUE, 9, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('checkout-contract-menu', '收单合约', 'menu:checkout-contract', 1, '/contracts', NULL,
        TRUE, 10, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('trade-query-read', 'Read trade projections', 'pay:realtime:trade:read', 3, NULL, 'POST',
        TRUE, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);
