-- TEST-2026-12 P0 开关三连验证：临时运营管理员账号（一次性 SQL 记录）
-- 执行日期：2026-12-16
-- 用途：因无现有超管登录密码，临时创建权限仅用于 P0「改→生效→回滚」三连验证的
--       TEST 管理员账号（role_id=1 admin），验证完成后立即清理（见文件末尾清理 SQL）。
-- 执行方式：
--   psql -v ON_ERROR_STOP=1 -v pw_hash='<测试密码 bcrypt hash，运行期传入>' -f 本文件
-- 说明：密码仅在交付沟通中告知，不写入仓库；清理 SQL 在验证完成后手工执行并核对行数=0。

BEGIN;

INSERT INTO user_info (user_id, phone_number, name, account_type, verified, status, password_hash)
VALUES (100000012, '19900000004', 'TEST-2026-12-验证管理', 'OPERATOR', true, 'ACTIVE', :'pw_hash');

INSERT INTO user_account (user_id, balance_cents, frozen_cents)
VALUES (100000012, 0, 0);

INSERT INTO ops_user_role (user_id, role_id)
VALUES (100000012, 1); -- admin

INSERT INTO ops_user_department (user_id, dept_id, is_primary)
VALUES (100000012, 1, true); -- HQ

COMMIT;

-- 验证完成后的清理 SQL（已执行；保留账号行仅用于支撑 admin_audit_log / system_config_history 的 operator_id 外键，
-- 不能物理删除 user_info，否则 admin_audit_log_operator_id_fkey 报错并回滚事务）：
-- BEGIN;
-- UPDATE user_info SET status = 'INACTIVE', updated_at = now() WHERE user_id = 100000012;
-- DELETE FROM ops_user_role WHERE user_id = 100000012;
-- COMMIT;
-- 核对结果：user_info 1 行（INACTIVE）、ops_user_role 0 行、ops_user_department 1 行、user_account 1 行；
--           system_config_history 6 行、admin_audit_log 8 行仍以 operator_id=100000012 留痕。
