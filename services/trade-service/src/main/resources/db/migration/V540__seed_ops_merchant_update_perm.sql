-- MIGRATION_IMMUTABLE_EXEMPT: eddc8827 曾误改本文件（漏 setval 尾巴），该版本仅被已销毁的 CI
-- 临时 integration 库应用过；生产库与本地 dev 库均未应用。setval 已拆至 V541。
-- 实测（本地 dev 库 2026-12-01，docker exec psql）：
--   SELECT to_regclass('ops_permission');                                  => ops_permission
--   SELECT count(*) FROM flyway_schema_history WHERE version='540';        => 0
--   SELECT max(version::int) FROM flyway_schema_history WHERE version ~ '^[0-9]+$'; => 539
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
