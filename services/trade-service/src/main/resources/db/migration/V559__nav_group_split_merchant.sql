-- COMPETITOR_REF: CB-085
-- MIGRATION_KIND: backfill
-- 2026-12-09：后台侧栏「财务商户」正式拆为「财务结算」+「商户管理」两组。
-- V558 只改了显示名（当时为规避授权风险未动结构），导致菜单管理页「运营侧栏」
-- 的目录树与前端侧栏组名对不上（前端已拆两组）。本迁移完成结构拆分：
--   ① 新增 M 目录 ops:nav:merchant「商户管理」；
--   ② 4 个商户类 C 项迁入新目录（merchant:list / line-manager:list /
--      merchant-withdraw:list / user:list）；
--   ③ 给**已持有这些 C 项的角色**补授新 M 目录——否则角色授权树缺这一支，
--      管理员无法继续勾选（授权关系不断裂）；
--   ④ ops:nav:ops 显示名 财务与商户 → 财务结算；
--   ⑤ 目录排序固定为 5/6/7/8，幂等可重放。
-- 🔴 不动任何 perm_code 与 C 项自身授权（ops_role_permission 的叶子行原样保留）。

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT 1, 'ops:nav:merchant', '商户管理', 'M', NULL, 6, 'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:nav:merchant');

UPDATE ops_permission SET parent_id = (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:nav:merchant')
WHERE perm_code IN ('ops:merchant:list', 'ops:line-manager:list', 'ops:merchant-withdraw:list', 'ops:user:list');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, m.permission_id
FROM ops_role_permission rp
JOIN ops_permission c ON c.permission_id = rp.permission_id
CROSS JOIN (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:nav:merchant') m
WHERE c.perm_code IN ('ops:merchant:list', 'ops:line-manager:list', 'ops:merchant-withdraw:list', 'ops:user:list')
  AND NOT EXISTS (
    SELECT 1 FROM ops_role_permission x WHERE x.role_id = rp.role_id AND x.permission_id = m.permission_id
  );

UPDATE ops_permission SET perm_name = '财务结算' WHERE perm_code = 'ops:nav:ops';
UPDATE ops_permission SET sort_order = 5 WHERE perm_code = 'ops:nav:ops';
UPDATE ops_permission SET sort_order = 6 WHERE perm_code = 'ops:nav:merchant';
UPDATE ops_permission SET sort_order = 7 WHERE perm_code = 'ops:nav:growth';
UPDATE ops_permission SET sort_order = 8 WHERE perm_code = 'ops:nav:sys';
