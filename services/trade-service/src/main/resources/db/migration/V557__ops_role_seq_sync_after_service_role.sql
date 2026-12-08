-- MIGRATION_KIND: backfill
-- 2026-12-09：V555 显式插入 role_id=12（客服 merchant_service）时未推进 ops_role 的序列，
-- 结果 MAX(role_id)=12 而 ops_role_role_id_seq 仍停在 11 ⇒ 新环境里任何「不指定 role_id 的建号」
-- 都会先发 12 撞 ops_role_pkey（CI 的 SeedSequenceDriftSqlIT 正是抓这条：新环境建号即 500）。
--
-- 修法：把序列推到当前 MAX(role_id)（动态取值，不硬编码 12；空表时落 1）。
-- 幂等：setval 可重复执行，结果一致。
SELECT setval(
    pg_get_serial_sequence('ops_role', 'role_id'),
    COALESCE((SELECT MAX(role_id) FROM ops_role), 1),
    true
);