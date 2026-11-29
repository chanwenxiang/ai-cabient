-- MIGRATION_KIND: backfill
-- COMPETITOR_REF: CB-093
-- MIGRATION_REVIEWED: yes（第三方收款方查看/维护权限种子；维护权仅 admin）
-- LOCK_RISK: low（仅 ops_permission / ops_role_permission 条件插入）
-- TABLES: ops_permission, ops_role_permission
-- NOTES: 与 V531 拆迁移，避免 schema 与数据写语句混在同一文件。

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:finance:view'),
       'ops:settlement:view', '第三方收款方查看', 'C', '/settlement-payees', 45, 'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:settlement:view');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:settlement:view'),
       'ops:settlement:edit', '第三方收款方维护', 'F', NULL, 1, 'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:settlement:edit');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:settlement:view'
WHERE p_source.perm_code IN ('ops:finance:view', 'ops:procurement:edit', 'ops:org:edit', 'ops:device:edit')
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code IN ('ops:settlement:view', 'ops:settlement:edit')
ON CONFLICT DO NOTHING;
