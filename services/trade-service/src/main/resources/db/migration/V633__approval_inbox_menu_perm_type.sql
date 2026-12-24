-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-24 批次B收口：审批待办独立页 /approval-inbox 菜单权限码恢复 C 级）
-- LOCK_RISK: low（ops_permission 单行更新 perm_type/path，无表锁影响）
-- ROLLBACK: 可逆——UPDATE ops_permission SET perm_type='F', path=NULL WHERE perm_code='ops:approval:list'
-- TABLES: ops_permission（改 1 行）
-- COMPETITOR_REF: N/A（既有权限码类型修正，无业务能力面）
-- NOTES: V232 把 ops:approval:list 改为 F 是因当时无独立菜单页；本批新增 /approval-inbox 独立页并挂该码作菜单项，
--        仍为 F 会让 /rbac/me/nav 不返回该码 ⇒ 全角色（含超管）永久无权访问且侧栏不显示。
--        改回 C（菜单级）并指向 /approval-inbox；角色授权沿用既有行。
UPDATE ops_permission
SET perm_type = 'C', path = '/approval-inbox'
WHERE perm_code = 'ops:approval:list';
