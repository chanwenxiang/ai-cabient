-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（数据一致性导出此前借用 ops:consistency:list；独立为 ops:consistency:export，按原持有 list 的非只读角色延续授权；viewer 不授导出，对齐 V178）
-- LOCK_RISK: low（仅 ops_permission / ops_role_permission 条件插入与授权）
-- TABLES: ops_permission, ops_role_permission
-- NOTES: ops:consistency:export 挂在 ops:consistency:list 下；持 list 的 admin/operator/finance 获授，只读角色（V178 明确无导出）除外。

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:consistency:list'),
       'ops:consistency:export',
       '导出数据一致性',
       'F',
       NULL,
       30,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:consistency:export');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_role r ON r.role_id = rp.role_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:consistency:export'
WHERE p_source.perm_code = 'ops:consistency:list'
  AND r.role_key <> 'viewer'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code = 'ops:consistency:export'
ON CONFLICT DO NOTHING;
