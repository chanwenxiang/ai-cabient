-- MIGRATION_KIND: backfill
-- ROLLING_COMPAT: compatible（仅 ops_permission 单行 perm_type F→C 与 path 修正，不改表结构；旧副本读权限行字段不变，新菜单页由新前端承载，迁移可滚动先行）
-- MIGRATION_REVIEWED: yes（2026-12-24 批次B收口：审批待办独立页 /approval-inbox 菜单权限码恢复 C 级）
-- LOCK_RISK: low（ops_permission 单行更新 perm_type/path，无表锁影响）
-- ROLLBACK: 可逆——UPDATE ops_permission SET perm_type='F', path=NULL WHERE perm_code='ops:approval:list'
-- TABLES: ops_permission（改 1 行）
-- COMPETITOR_REF: N/A（既有权限码类型修正，无业务能力面）
-- NOTES: V232 把 ops:approval:list 改为 F 是因当时无独立菜单页；本批新增 /approval-inbox 独立页并挂该码作菜单项，
--        仍为 F 会让 /rbac/me/nav 不返回该码 ⇒ 全角色（含超管）永久无权访问且侧栏不显示。
--        改回 C（菜单级）并指向 /approval-inbox；角色授权沿用既有行。
-- 菜单形态须整行还原，不能只改 perm_type/path：V228 原始种子为
-- (650, parent_id=402, '审批待办', 'C', '/approvals', sort_order=135)；
-- V232 降为顶栏按钮时改成 perm_name='审批待办（顶栏）'、sort_order=1、path=NULL
-- （parent_id 仍强制 402）。只改回 C 会让侧栏菜单仍叫「审批待办（顶栏）」且以按钮
-- 排序 1 挤到 402 分组最前。故 parent_id/perm_name/sort_order 一并还原 V228 原值；
-- path 不还原 '/approvals'——该路径 V231 已给 ops:approval:config（审批流配置），
-- 本码指向新独立页 '/approval-inbox'。
UPDATE ops_permission
SET perm_type = 'C',
    path = '/approval-inbox',
    parent_id = 402,
    perm_name = '审批待办',
    sort_order = 135
WHERE perm_code = 'ops:approval:list';
