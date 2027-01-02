-- MIGRATION_KIND: backfill（ops 备货单管理页权限种子，仅 ops_permission / ops_role_permission 条件插入）
-- MIGRATION_REVIEWED: yes（2026-12-31 P1 第1批：备货单后端/商户端已有，缺运营后台管理页。
--   新增 ops:prep-order:list（C 菜单叶子，挂「补货与仓储」目录）/ edit / export 三个按钮码，
--   并沿用「持有同族补货权限的角色自动延续」模式授权，不写死角色 id）
-- LOCK_RISK: low（ops_permission / ops_role_permission 小表条件插入）
-- ROLLING_COMPAT: compatible（仅新增权限码与授权行，旧副本不读新码；新副本上线前运营侧
--   无该菜单，不影响既有接口；回滚旧副本后多出的权限行只决定授权树可见、无访问副作用）
-- ROLLBACK: 可逆——删除 ops_permission 中三个 ops:prep-order:* 码及其 ops_role_permission 授权行
--   （代码须同步回滚，否则后台备货单页接口因无码可持有而 403）
-- TABLES: ops_permission、ops_role_permission
-- COMPETITOR_REF: CB-104（备货单两段式与后台列表/详情形态；本迁移只补权限，无新业务表）
-- NOTES:
--   · 号段：2026-12-31 落码时 dev 最大号 V676；并行 lane（Loomy 商户商品上下架）已占用
--     V677（feat/merchant-product-off-shelf），本批顺延从 V678 起（V678/V679/V680），
--     提交前父代理再核最大号，若被占则整体顺延并同步改注释中的 V678 字样。
--   · 菜单码为 C 型（ops:nav:fulfill 下），页面 /prep-orders 与 menu.ts 同码；
--     写/导出为 F 型子码，分别授予持有 ops:replenishment:edit / ops:replenishment:export 的角色。

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:nav:fulfill'),
       'ops:prep-order:list',
       '备货单管理',
       'C',
       '/prep-orders',
       15,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:prep-order:list');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:prep-order:list'),
       'ops:prep-order:edit',
       '修改备货单商品',
       'F',
       NULL,
       1,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:prep-order:edit');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:prep-order:list'),
       'ops:prep-order:export',
       '导出备货单',
       'F',
       NULL,
       2,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:prep-order:export');

-- 授权延续：持有同族补货权限的角色自动获得对应新码（自定义角色同理跟随，不写死角色 id）
INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:prep-order:list'
WHERE p_source.perm_code = 'ops:replenishment:list'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:prep-order:edit'
WHERE p_source.perm_code = 'ops:replenishment:edit'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:prep-order:export'
WHERE p_source.perm_code = 'ops:replenishment:export'
ON CONFLICT DO NOTHING;
