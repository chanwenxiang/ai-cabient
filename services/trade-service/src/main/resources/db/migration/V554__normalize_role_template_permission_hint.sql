-- MIGRATION_KIND: backfill
-- 2026-12-08：merchant_role_template.permission_hint 语义归一化（运营台「关联角色」显示英文）
--
-- 背景：V125 建表种子里 CS / REPLENISH / WAREHOUSE 三条写的是「权限码串」，
--       而 V140 起新增/更新的模板写的是「团队角色键」。前端 el-select（allow-create）
--       遇到不在选项里的值会直接回显原值 ⇒ 弹窗里出现
--       `merchant:orders:list,merchant:disputes:list` 这种裸英文；
--       后端 MerchantTeamAdminService 又按角色键匹配推荐岗位，这三条命不中 ⇒
--       「推荐岗位覆盖团队角色名称/描述」对它们是失效的。
--
-- 映射依据（本地 ops_role_permission 实测）：
--   merchant_staff        含 merchant:orders:list / merchant:disputes:list
--                         → CS（客服）归「商户店员」
--   merchant_replenisher  含 merchant:devices:list / merchant:replenishment:view|request
--                         → REPLENISH（补货员）/ WAREHOUSE（仓库员）归「商户补货员」
--
-- 幂等：仅当 permission_hint 仍是那条旧权限串时才改；已归一或人工改过的行不动。
UPDATE merchant_role_template
   SET permission_hint = 'merchant_staff'
 WHERE template_key = 'CS'
   AND permission_hint = 'merchant:orders:list,merchant:disputes:list';

UPDATE merchant_role_template
   SET permission_hint = 'merchant_replenisher'
 WHERE template_key IN ('REPLENISH', 'WAREHOUSE')
   AND permission_hint = 'merchant:devices:list,merchant:replenishment:list';

COMMENT ON COLUMN merchant_role_template.permission_hint IS
    '关联商户团队角色键（merchant / merchant_staff / merchant_finance / merchant_store_manager / merchant_replenisher）；V125 曾存权限码串，V554 归一';