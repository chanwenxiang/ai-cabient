-- MIGRATION_KIND: backfill（notification_dispatch_outbox 加 DEAD 上报标记列 + 历史 DEAD 行回填已提醒；不建索引）
-- MIGRATION_REVIEWED: yes（2026-12-15 技术债收口：DEAD 兜底从「15 分钟窗口」改为落库标记）
-- LOCK_RISK: low（ADD COLUMN 无默认值 = 只改目录元数据，不重写表、不取长锁；本迁移**不建索引**——
--   DEAD 行本就极少，按 status='DEAD' AND dead_alerted_at IS NULL 扫全表成本可忽略）
-- ROLLBACK: 可逆——
--   ALTER TABLE notification_dispatch_outbox DROP COLUMN IF EXISTS dead_alerted_at;
--   （回滚需同时回退 NotificationDispatchOutboxScheduler/Mapper 的标记列实现，否则列不存在会报错）
-- TABLES: notification_dispatch_outbox（改：加 dead_alerted_at 列，可空）
-- COMPETITOR_REF: CB-003
-- NOTES: 原 DEAD 兜底靠「15 分钟内新转 DEAD」时间窗口：窗口扫描间隔 60s、窗口 15 分钟尚可，
--   但若某轮调度被阻塞/重启超过 15 分钟，新死的行会永久漏报（没有持久化「是否已提醒」的载体）。
--   现改为落库标记：扫 status='DEAD' AND dead_alerted_at IS NULL，运营卡上报成功才 CAS 打标
--   （UPDATE ... WHERE id=? AND dead_alerted_at IS NULL），上报失败不打标 ⇒ 下一轮重试（至少一次）；
--   ops_exception 按 notification-outbox:{id} 去重，重复上报不会刷屏。
--   历史 DEAD 行按 2026-12-14 既定决策「不补卡」：回填 dead_alerted_at = updated_at，避免上线瞬间
--   对已有 DEAD 历史行补发重复运营卡；不回填业务数据、不改 status/updated_at。

ALTER TABLE notification_dispatch_outbox
    ADD COLUMN IF NOT EXISTS dead_alerted_at TIMESTAMPTZ;

COMMENT ON COLUMN notification_dispatch_outbox.dead_alerted_at IS 'DEAD 已上报运营卡的时刻（V573）：上报成功才 CAS 写；NULL=尚未提醒，上报失败不写以便下一轮重试';

UPDATE notification_dispatch_outbox
SET dead_alerted_at = updated_at
WHERE status = 'DEAD'
  AND dead_alerted_at IS NULL;
