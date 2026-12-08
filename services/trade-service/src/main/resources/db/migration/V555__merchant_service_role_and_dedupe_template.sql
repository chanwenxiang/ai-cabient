-- MIGRATION_KIND: backfill
-- 2026-12-08：商户推荐岗位两处收口
--
-- ① 删除重复岗位 REPLENISHER
--    V140 新增 REPLENISHER（补货员，排序 35），与 V125 的 REPLENISH（补货员，排序 20）同名；
--    V554 归一后两条 permission_hint 都是 merchant_replenisher，而 MerchantTeamAdminService
--    用 containsKey 去重 ⇒ REPLENISHER 永远不生效，运营台却多出一条同名的「补货员」。
--    保留 REPLENISH（先建、排序在前），删除 REPLENISHER。幂等。
DELETE FROM merchant_role_template WHERE template_key = 'REPLENISHER';

-- ② 客服从「并到店员」升级为独立团队角色 merchant_service（role_id 12）
--    此前 CS 模板的 permission_hint 被 V554 归到 merchant_staff，结果是「推荐岗位叫客服、
--    授予的角色叫店员」，商户端团队里看到的角色名与岗位名对不上。
--    权限取客诉/订单所需的最小集，不含补货/现场作业：
--      portal:access（进门户）、nav:biz（经营工具）、orders:list（柜机订单）、
--      disputes:list（争议处理）、disputes:reply（争议回复）、devices:list（定位柜机）
INSERT INTO ops_role (role_id, role_key, role_name, remark)
VALUES (12, 'merchant_service', '商户客服', '客诉与订单协同，不含现场作业')
ON CONFLICT (role_key) DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT 12, permission_id
  FROM ops_permission
 WHERE perm_code IN (
    'merchant:portal:access',
    'merchant:nav:biz',
    'merchant:orders:list',
    'merchant:disputes:list',
    'merchant:disputes:reply',
    'merchant:devices:list'
 )
ON CONFLICT DO NOTHING;

-- ③ CS（客服）模板指向新角色
UPDATE merchant_role_template
   SET permission_hint = 'merchant_service'
 WHERE template_key = 'CS';

COMMENT ON COLUMN merchant_role_template.permission_hint IS
    '关联商户团队角色键（merchant / merchant_staff / merchant_finance / merchant_store_manager / merchant_replenisher / merchant_service）；V125 曾存权限码串，V554 归一，V555 客服独立';