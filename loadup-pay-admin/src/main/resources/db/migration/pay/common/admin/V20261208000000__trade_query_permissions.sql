-- Operator trade queries: one visible menu entry plus the API capability. No role receives them automatically.
INSERT INTO upms_permission (id, permission_name, permission_code, permission_type, resource_path, http_method,
                             visible, sort_order, created_at, updated_at)
VALUES ('trade-query-menu', '交易查询', 'menu:trade-query', 1, '/trades', NULL,
        TRUE, 9, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('merchant-menu', '商户管理', 'menu:merchants', 1, '/merchants', NULL,
        TRUE, 10, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('product-menu', '产品与销售方案', 'menu:products', 1, '/products', NULL,
        TRUE, 11, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('collection-menu', '收款管理', 'menu:collections', 1, '/collections', NULL,
        TRUE, 12, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('trade-query-read', 'Read trade projections', 'pay:realtime:trade:read', 3, NULL, 'POST',
        TRUE, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);
