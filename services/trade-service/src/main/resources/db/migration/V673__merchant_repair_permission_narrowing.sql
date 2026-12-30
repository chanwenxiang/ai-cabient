-- MIGRATION_KIND: backfill（ops_role_permission 授权收窄：条件插入 + 条件删除）
-- MIGRATION_REVIEWED: yes（2026-12-30 商户维修申请权收窄，用户已确认按推荐：
--   V665 把 merchant:repair:view/request 自动授予所有持有
--   merchant:devices:detail 的角色，店员等现场角色亦可提交维修申请，面过宽。
--   现收窄为店长 + 补货员，商户管理员保留——管理员代取消他人申请需要可见
--   与 request 码（取消接口同码校验），撤管理员会让代取消入口整体失效）
-- LOCK_RISK: low（ops_role_permission 条件 INSERT/DELETE，行数小）
-- ROLLING_COMPAT: compatible（只收窄授权行；旧副本同码校验，被撤角色在新旧
--   副本上均失去维修入口，属预期收窄；店长/补货员/管理员不受影响）
-- ROLLBACK: 可逆——按 V665 延续口径重新授予 devices:detail 持有角色即可
--   （不建议：回滚即恢复过宽授权面）
-- TABLES: ops_role_permission（ops_role / ops_permission 只读定位）
-- COMPETITOR_REF: not-applicable（既有权限授权收窄，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V672（并行 lane 占用），本脚本取
--     V673；提交前父代理再核最大号，若被占整体顺延并同步本注释。
--   · 角色按 role_key 定位不写死 role id：merchant_store_manager=商户店长、
--     merchant_replenisher=商户补货员（V140 建）、merchant=商户管理员
--     （merchant_admin 为 MerchantTeamAdminService 的别名口径，ops_role
--     实际行以 merchant 为准，两键都列防存量异名行被误撤）。
--   · 撤销面：店员（merchant_staff）、财务（merchant_finance）、客服
--     （merchant_service）及一切经 V665 自动获得两码的自定义/运营角色；
--     自定义角色如确需维修权，迁移后由管理员在角色管理重新授予（重新授予
--     不会被本迁移再次撤销，Flyway 只执行一次）。
--   · 幂等：INSERT ON CONFLICT DO NOTHING、DELETE 带 WHERE，重复执行无副作用。
--   · 验证（部署后只读探针）：
--     SELECT r.role_key, p.perm_code FROM ops_role_permission rp
--     JOIN ops_role r ON r.role_id = rp.role_id
--     JOIN ops_permission p ON p.permission_id = rp.permission_id
--     WHERE p.perm_code IN ('merchant:repair:view', 'merchant:repair:request')
--     ORDER BY r.role_key, p.perm_code;
--     预期仅 merchant / merchant_store_manager / merchant_replenisher
--     （及存量 merchant_admin 异名行，如有）各两行。

-- ① 目标角色补齐两码（店长/补货员/商户管理员；存量已授则冲突跳过）
INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key IN ('merchant_store_manager', 'merchant_replenisher',
                     'merchant', 'merchant_admin')
  AND p.perm_code IN ('merchant:repair:view', 'merchant:repair:request')
ON CONFLICT DO NOTHING;

-- ② 撤销其余角色的两码（V665 自动授权的存量行在此收口）
DELETE FROM ops_role_permission
WHERE permission_id IN (
        SELECT permission_id FROM ops_permission
        WHERE perm_code IN ('merchant:repair:view', 'merchant:repair:request')
      )
  AND role_id NOT IN (
        SELECT role_id FROM ops_role
        WHERE role_key IN ('merchant_store_manager', 'merchant_replenisher',
                           'merchant', 'merchant_admin')
      );
