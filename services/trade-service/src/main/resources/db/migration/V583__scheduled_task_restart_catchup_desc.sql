-- MIGRATION_KIND: backfill（scheduled_task 单行文案订正）
-- COMPETITOR_REF: N/A（仅订正运营台展示文案，不新增业务语义）
-- MIGRATION_REVIEWED: yes（2026-12-19：V581 的 schedule_desc 与 RestartCatchupJob 每日 12:00 实现不符，单独订正）
-- LOCK_RISK: low（单行 UPDATE）
-- TABLES: scheduled_task (1 row)
-- NOTES: V581 已入库不可改，新增迁移把 restart-catchup 的展示文案改为与实现一致；仅更新旧值命中的行，幂等。

UPDATE scheduled_task
SET schedule_desc = '每日 12:00（含启动后补扫一次）'
WHERE task_key = 'restart-catchup'
  AND schedule_desc = '每 4 小时（含启动后一次）';
