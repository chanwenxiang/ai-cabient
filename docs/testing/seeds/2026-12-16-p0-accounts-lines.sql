-- TEST-2026-12 P0 账号与线路造数（一次性 SQL 记录，测试计划 §6.2）
-- 执行日期：2026-12-16
-- 环境：服务器 prod-profile 测试环境 https://cabinet.easygovm.com
--       库容器 ai-cabinet-postgres-1 / 库 aicabinet@V578
-- 执行方式：
--   psql -v ON_ERROR_STOP=1 -v pw_hash='<测试账号密码 bcrypt hash，运行期传入，不入库本文件>' -f 本文件
-- 说明：
--   1) 因无运营超管登录密码，按测试计划 §6.2 用一次性 SQL 替代业务 API 造数；
--      未写 admin_audit_log（API 路径本应留痕，此处按一次性 SQL 记录差异）。
--   2) 采购账号使用新建测试角色 test_buyer（最小权限集：采购/仓库/审批待办/SKU 只读）；
--      财务账号复用内置 finance(role_id=4) 角色。
--   3) 线路仅补现有线长 L1（manager_id=1796633000000000001）：
--      line_route + line_route_member(MANAGER=100000008) + line_device(ACTIVE=EG858564255060)。
--      B23 所需 L2/停用线长、第二台柜机、第二商户属后续造数，本次不建。
--   4) 测试账号手机号 19900000002（采购）/ 19900000003（财务），密码仅在交付沟通中告知，不写入仓库。
--
-- 回滚（仅清理本次造数，按需手工执行）：
--   DELETE FROM line_device WHERE device_id = 'EG858564255060'
--     AND manager_id = 1796633000000000001 AND status = 'ACTIVE';
--   DELETE FROM line_route_member
--    WHERE route_id = (SELECT route_id FROM line_route WHERE route_name = 'TEST-2026-12-深圳线');
--   DELETE FROM line_route WHERE route_name = 'TEST-2026-12-深圳线';
--   DELETE FROM ops_user_role WHERE user_id IN (100000010, 100000011);
--   DELETE FROM ops_user_department WHERE user_id IN (100000010, 100000011);
--   DELETE FROM user_account WHERE user_id IN (100000010, 100000011);
--   DELETE FROM user_info WHERE user_id IN (100000010, 100000011);
--   DELETE FROM ops_role_permission
--    WHERE role_id = (SELECT role_id FROM ops_role WHERE role_key = 'test_buyer');
--   DELETE FROM ops_role WHERE role_key = 'test_buyer';

BEGIN;

-- 1) 采购测试角色 test_buyer（当前 RBAC 无独立采购角色）
INSERT INTO ops_role (role_key, role_name, status, remark)
VALUES ('test_buyer', '测试采购(2026-12)', 'ACTIVE',
        'TEST-2026-12 P0 造数：采购独立最小权限角色')
RETURNING role_id AS buyer_role_id
\gset

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT :buyer_role_id, p.permission_id
  FROM ops_permission p
 WHERE p.perm_code IN (
     'ops',
     'ops:dashboard:view',
     'ops:nav:overview',
     'ops:nav:fulfill',
     'ops:sku:list',
     'ops:warehouse:list',
     'ops:warehouse:edit',
     'ops:procurement:list',
     'ops:procurement:edit',
     'ops:approval:list'
 );

-- 2) 运营采购/运营财务独立账号（OPERATOR）
INSERT INTO user_info (user_id, phone_number, name, account_type, verified, status, password_hash)
VALUES
    (100000010, '19900000002', 'TEST-2026-12-采购', 'OPERATOR', true, 'ACTIVE', :'pw_hash'),
    (100000011, '19900000003', 'TEST-2026-12-财务', 'OPERATOR', true, 'ACTIVE', :'pw_hash');

INSERT INTO user_account (user_id, balance_cents, frozen_cents)
VALUES (100000010, 0, 0), (100000011, 0, 0);

INSERT INTO ops_user_role (user_id, role_id)
VALUES (100000010, :buyer_role_id),
       (100000011, 4);

INSERT INTO ops_user_department (user_id, dept_id, is_primary)
VALUES (100000010, 3, true),  -- PROCUREMENT 采购部
       (100000011, 2, true);  -- FINANCE 财务部

-- 3) 线路 TEST-2026-12-深圳线（绑定现有线长 L1）
INSERT INTO line_route (route_name, manager_id, remark, status)
VALUES ('TEST-2026-12-深圳线', 1796633000000000001,
        'TEST-2026-12 P0 线路造数（绑定线长 L1）', 'ACTIVE')
RETURNING route_id AS seed_route_id
\gset

INSERT INTO line_route_member
    (route_id, user_id, role, commission_basis, commission_rate_bps, commission_per_unit_cents, status)
VALUES (:seed_route_id, 100000008, 'MANAGER', 'GMV', 100, 0, 'ACTIVE');

-- 4) 线长 L1 ←→ 柜机 ACTIVE 绑定（CB-106 运行时线长范围按 line_device=ACTIVE + line_manager=ACTIVE 反查）
INSERT INTO line_device (manager_id, device_id, status)
VALUES (1796633000000000001, 'EG858564255060', 'ACTIVE');

COMMIT;
