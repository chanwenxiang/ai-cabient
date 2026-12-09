-- COMPETITOR_REF: CB-085
-- MIGRATION_KIND: backfill
-- 2026-12-09：后台侧栏分组重组（CB-085）——前端把「仓储+履约仓储」合并为「仓储履约」、
-- 「财务商户」展示层拆为「财务结算/商户管理」。RBAC 目录（ops_permission 的 M 行）
-- 作为角色授权树保持 7 个结构不变，仅把目录显示名与前端对齐，避免菜单管理页
-- 「运营侧栏」tab 的目录名和侧栏对不上。
-- 🔴 不动 perm_code / parent_id / 角色授权关系（ops_role_permission）——零授权风险。
-- 生产已手工执行同两条 UPDATE（2026-12-09 12:xx），本迁移保证新环境一致。

UPDATE ops_permission SET perm_name='仓储履约'
WHERE perm_code='ops:nav:fulfill' AND perm_name='履约仓储';

UPDATE ops_permission SET perm_name='财务与商户'
WHERE perm_code='ops:nav:ops' AND perm_name='财务商户';
