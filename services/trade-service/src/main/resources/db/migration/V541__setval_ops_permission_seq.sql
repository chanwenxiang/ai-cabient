-- MIGRATION_KIND: backfill
-- V540 显式 INSERT permission_id=730 时漏了序列推进尾巴（当时误以为「未在持久库应用即可重写」，
-- 实际门禁口径是提交进 dev 即冻结 ⇒ setval 拆到本迁移）。
-- SeedSequenceDriftSqlIT.noSequenceLagsBehindSeededIds 抓出：新环境 nextval=726 会撞 730 主键
--（建号即 500，或被 upsert 覆盖）。V106/V107 同款 setval 三行。

SELECT setval(
    pg_get_serial_sequence('ops_permission', 'permission_id'),
    GREATEST((SELECT COALESCE(MAX(permission_id), 1) FROM ops_permission), 1)
);
