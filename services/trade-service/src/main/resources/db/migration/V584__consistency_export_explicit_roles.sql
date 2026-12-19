-- MIGRATION_KIND: backfill
-- COMPETITOR_REF: N/A（权限收敛内部治理，无新增功能）
-- MIGRATION_REVIEWED: yes（2026-12-19：把 V579 的排除式授权收敛为显式白名单 admin/operator/finance，回收其他角色误获的导出码）
-- LOCK_RISK: low（ops_role_permission 少量行删除 + 幂等插入）
-- TABLES: ops_role_permission
-- NOTES: 先回收非白名单角色的 ops:consistency:export；再按 V579 原意仅给「持 ops:consistency:list 的 admin/operator/finance」补回（admin 无条件）。

DELETE FROM ops_role_permission
WHERE permission_id = (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:consistency:export')
  AND role_id IN (SELECT role_id FROM ops_role WHERE role_key NOT IN ('admin', 'operator', 'finance'));

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_export.permission_id
FROM ops_permission p_list
JOIN ops_role_permission rp ON rp.permission_id = p_list.permission_id
JOIN ops_role r ON r.role_id = rp.role_id
JOIN ops_permission p_export ON p_export.perm_code = 'ops:consistency:export'
WHERE p_list.perm_code = 'ops:consistency:list'
  AND r.role_key IN ('admin', 'operator', 'finance')
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code = 'ops:consistency:export'
ON CONFLICT DO NOTHING;
