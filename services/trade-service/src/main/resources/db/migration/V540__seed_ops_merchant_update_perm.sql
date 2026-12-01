-- MIGRATION_KIND: backfill
-- ops:merchant:update：商户角色模板 CRUD 权限码补种（PermissionCodeDriftTest 抓出的漏种）。
-- 使用点：OpsGapFeaturesController POST/PUT/DELETE /merchant-role-templates（c460d985 引入，
-- @RequiresPermissions("ops:merchant:update")）与 CompetitiveGapService.requireAnyPermission
-- (..., "ops:merchant:update", "ops:rbac:assign")——运营 RBAC 管理员走 ops:rbac:assign 兜底，
-- 故无需向其它运营角色单独授权。
-- 挂商户列表菜单（171，ops:merchant:list）下按钮级 F；授超级管理员（role 1）。
-- permission_id=730：生产/本地 dev 现存最大 725，取空隙。

INSERT INTO ops_permission (permission_id, parent_id, perm_code, perm_name, perm_type, path, sort_order)
VALUES (730, 171, 'ops:merchant:update', '编辑商户角色模板', 'F', NULL, 22)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT 1, p.permission_id
FROM ops_permission p
WHERE p.perm_code = 'ops:merchant:update'
  AND NOT EXISTS (
    SELECT 1 FROM ops_role_permission r
    WHERE r.role_id = 1 AND r.permission_id = p.permission_id
  );

-- 🔴 显式 id INSERT 必须把序列推到 MAX（V106/V107 同款尾巴）：否则新环境 nextval=726
-- 会撞 730 主键（SeedSequenceDriftSqlIT.noSequenceLagsBehindSeededIds 抓的就是这个）。
SELECT setval(
    pg_get_serial_sequence('ops_permission', 'permission_id'),
    GREATEST((SELECT COALESCE(MAX(permission_id), 1) FROM ops_permission), 1)
);
