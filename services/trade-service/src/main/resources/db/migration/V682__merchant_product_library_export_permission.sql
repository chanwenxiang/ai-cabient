-- MIGRATION_KIND: backfill（商户端商品库/铺货模板导出专用权限码种子，仅 ops_permission / ops_role_permission 条件插入）
-- MIGRATION_REVIEWED: yes（2026-12-31 P1 第1批收口：商户端商品库/模板导出原先只凭查看码
--   merchant:product-library:view 即可整表导出，门槛低于后台导出（ops:product-library:export + list 双码）。
--   新增 F 型导出码 merchant:product-library:export，挂在 merchant:product-library:view 之下；
--   接口改为 export + view 双码 AND（注解 + service 各一次），只授予同时持有查看码与既有导出级
--   权限 merchant:reports:export 的角色（不写死角色 id，不扩大授权面）
-- LOCK_RISK: low（ops_permission / ops_role_permission 小表条件插入）
-- ROLLING_COMPAT: compatible（仅新增权限码与授权行；旧副本不读新码，商户端旧导出仍按 view 放行；
--   新副本上线后无该码的角色导出 403，由运营在角色树补授即可，不影响查看/编辑/铺货）
-- ROLLBACK: 可逆——删除 ops_permission 中 merchant:product-library:export 码及其 ops_role_permission 授权行
--   （代码须同步回滚，否则商户端导出接口因无码可持有而 403）
-- TABLES: ops_permission、ops_role_permission
-- COMPETITOR_REF: CB-109（商品库/铺货模板；同业导出与列表同权限，我方按「导出=列表超集」收紧为双码）
-- NOTES:
--   · 号段：V681 已用于铺货覆盖价应用台账；本迁移顺延 V682（同批 V683 对齐滞销覆盖天数新键现值）。
--   · 授权延续：只给「同时持有 merchant:product-library:view 与 merchant:reports:export」的角色补导出码，
--     原本只能查看的角色不自动获得导出能力（这正是收紧点）。
--   · 导出仍走 ExportGuardAspect（限流 / 5000 行封顶 / EXPORT_CSV 审计）与 service 层业务审计
--     PRODUCT_LIBRARY_ITEMS_EXPORT / DISTRIBUTION_TEMPLATES_EXPORT。

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant:product-library:view'),
       'merchant:product-library:export',
       '导出商品库与铺货模板',
       'F',
       NULL,
       2,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:product-library:export');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_view
JOIN ops_role_permission rp ON rp.permission_id = p_view.permission_id
JOIN ops_permission p_export ON p_export.perm_code = 'merchant:reports:export'
JOIN ops_role_permission rp2 ON rp2.permission_id = p_export.permission_id
                            AND rp2.role_id = rp.role_id
JOIN ops_permission p_new ON p_new.perm_code = 'merchant:product-library:export'
WHERE p_view.perm_code = 'merchant:product-library:view'
ON CONFLICT DO NOTHING;
