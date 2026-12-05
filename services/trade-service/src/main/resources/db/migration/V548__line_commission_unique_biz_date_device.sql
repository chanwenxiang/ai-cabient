-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: high
-- ROLLBACK: 可逆——DROP 新索引 + 按原定义（V133）重建 (manager_id, biz_date, device_id)
-- TABLES: line_commission_daily (~流水表按柜×天一行；dev 0 行，生产随运营天数增长)
-- COMPETITOR_REF: N/A（数据库约束修复，无对外业务语义变更）
-- LOCK_RISK 说明：热表非 CONCURRENTLY 建索引，V301/V547 同款惯例（CONCURRENTLY 不能进事务，
-- Flyway 每迁移一个事务）。表行数 = 柜数 × 运营天数，量级小；生产仍须低峰执行（DROP+CREATE
-- 短持 AccessExclusive/Create 锁）。
-- NOTES: P3-71 —— 线长佣金「同柜同日只付一次」的应用层查重（审计 T4）已升到 (biz_date, device_id)
--        （LineCommissionJob:176 existsByBizDateAndDeviceId），但 DB 唯一键仍是旧口径
--        (manager_id, biz_date, device_id)：换绑线长后两任 manager 各插一行在 DB 层都合法，
--        应用层查重与并发窗口（fixedDelay 批处理 + 手工重跑）挡不住双付。收口为同源口径。
--        前置校验：dev 库 0 行；上线前须核对存量无 (biz_date, device_id) 重复
--        （SELECT biz_date, device_id, count(*) … GROUP BY … HAVING count(*) > 1），
--        有重复则先人工清账再执行本迁移（索引创建会失败报错，fail-loud 不静默）。
--
-- P3-71（2026-12-05）：佣金唯一键收敛到应用层同口径 (biz_date, device_id)。
DROP INDEX IF EXISTS uk_line_commission_daily;
CREATE UNIQUE INDEX IF NOT EXISTS uk_line_commission_daily
    ON line_commission_daily (biz_date, device_id);
