-- MIGRATION_KIND: backfill
-- COMPETITOR_REF: CB-012
-- MIGRATION_REVIEWED: yes（风控事件确认处置与黑名单管理拆权；原黑名单角色自动保留处置能力）
-- LOCK_RISK: low（权限树单行插入与角色授权，不改历史业务数据）
-- TABLES: ops_permission, ops_role_permission
-- NOTES: ops:risk:dispose 仅用于确认处置风控事件；ops:risk:blacklist 继续用于黑名单管理。

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:risk:list'),
       'ops:risk:dispose',
       '确认处置风控事件',
       'F',
       NULL,
       3,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:risk:dispose');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:risk:dispose'
WHERE p_source.perm_code = 'ops:risk:blacklist'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code = 'ops:risk:dispose'
ON CONFLICT DO NOTHING;
