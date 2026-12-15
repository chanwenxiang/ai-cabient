-- MIGRATION_KIND: schema（欠款单超时关单扫集改持久化轮转：cabinet_order 加 cancel_attempt_at；不建索引）
-- MIGRATION_REVIEWED: yes（2026-12-15 技术债收口：进程内轮转游标改落库尝试时刻，重启/多实例不回队首）
-- LOCK_RISK: low（ADD COLUMN 无默认值 = 只改目录元数据，不重写表、不取长锁；本迁移**不建索引**——
--   超期 PENDING 候选由既有 status/created_at 语义收窄，量级小；排序只在候选集内做）
-- ROLLBACK: 可逆——
--   ALTER TABLE cabinet_order DROP COLUMN IF EXISTS cancel_attempt_at;
--   （回滚需同批回退 UnpaidOrderService / CabinetOrderMapper 的实现）
-- TABLES: cabinet_order（改：加 cancel_attempt_at）
-- COMPETITOR_REF: CB-003
-- NOTES: 欠款单超时关单原先靠进程内 AtomicReference 按 order_id 轮转：重启回到队首，
--   队头仍被挂账单/失败单占满时要重扫很久才轮到后面的超期单。现改为无状态持久化轮转：
--   每轮取批后批量写 cancel_attempt_at=now（只动本列，不改 status/updated_at），扫集按
--   COALESCE(cancel_attempt_at, created_at) ASC, order_id ASC 取 LIMIT 500——
--   从未尝试的按创建时间最旧优先，尝试过的行排到队尾（按上次尝试时刻轮转）。
--   重启/多实例共享同一进度；不改任何业务状态，也不回填历史行（NULL=尚未尝试）。

ALTER TABLE cabinet_order
    ADD COLUMN IF NOT EXISTS cancel_attempt_at TIMESTAMPTZ;

COMMENT ON COLUMN cabinet_order.cancel_attempt_at IS '超时关单扫集的轮转尝试时刻（V574）：每轮取批后批量写；NULL=尚未尝试，排序按 COALESCE(cancel_attempt_at, created_at)';
