\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path TO loadup_admin;

INSERT INTO upms_department (id, dept_name, dept_code, created_at, updated_at)
VALUES ('pay-sandbox-dept', '沙箱测试', 'PAY_SANDBOX', now(), now())
ON CONFLICT (id) DO NOTHING;

INSERT INTO upms_role (id, role_name, role_code, created_at, updated_at)
VALUES ('pay-sandbox-admin-role', '沙箱管理员', 'ROLE_SUPER_ADMIN', now(), now())
ON CONFLICT DO NOTHING;

INSERT INTO upms_user (id, username, password, nickname, dept_id, password_update_time, created_at, updated_at)
VALUES ('pay-sandbox-admin', 'pay-sandbox-admin', :'admin_password_hash', '沙箱管理员', 'pay-sandbox-dept', now(), now(), now())
ON CONFLICT DO NOTHING;

INSERT INTO upms_user_role (id, user_id, role_id, created_at, updated_at)
SELECT 'pay-sandbox-admin-user-role', u.id, r.id, now(), now()
FROM upms_user u CROSS JOIN upms_role r
WHERE u.id = 'pay-sandbox-admin'
  AND r.role_code = 'ROLE_SUPER_ADMIN'
ON CONFLICT DO NOTHING;

INSERT INTO upms_role_permission (id, role_id, permission_id, created_at, updated_at)
SELECT 'pay-sandbox-' || md5(r.id || ':' || p.id), r.id, p.id, now(), now()
FROM upms_role r CROSS JOIN upms_permission p
WHERE r.role_code = 'ROLE_SUPER_ADMIN'
  AND p.id IN ('trade-query-menu', 'trade-query-read', 'merchant-menu', 'product-menu', 'collection-menu', 'customer-manage', 'merchant-manage', 'merchant-read', 'merchant-write',
    'merchant-binding-manage', 'merchant-routing-publish',
    'contract-catalog-read', 'contract-catalog-write', 'contract-catalog-publish', 'contract-merchant-read',
    'contract-merchant-sign', 'contract-merchant-manage', 'limit-policy-publish')
ON CONFLICT DO NOTHING;

COMMIT;
