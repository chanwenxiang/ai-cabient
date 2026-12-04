-- P1-39（2026-12-04）：日毛利锁加**口径版本**列，把「这条记录用哪个口径算出来的」变成显式事实。
-- TABLES: finance_margin_daily_lock（新增列 formula_version，不改既有列）
-- MIGRATION_REVIEWED: yes（已评审：仅 ADD COLUMN IF NOT EXISTS + COMMENT，不重算历史；下方 ROLLBACK 注释里的 DROP COLUMN 仅为回滚说明，不是本迁移执行语句）
-- LOCK_RISK: low（每日一行的锁定表，数据量按天数增长；默认值常量，加列不重写既有行）
-- COMPETITOR_REF: 无
-- NOTES: 本表每天 00:05 由 FinanceMarginLockScheduler 固化「昨日毛利」，而 FinanceReportService
--        对历史日**只读锁定值、不再回算** ⇒ 口径一改历史无法重算，趋势线断在切换点（P1-39 / P1-24）。
--        当前固化的营收取数是 `SUM(cabinet_order.total_amount_cents)`，**无状态过滤、不减退款**
--        （实测 1050 分 vs 净额口径 550 分，差 500 = 两张全额退款单）。
--
--        ⚠️ 默认值刻意写成自解释的 `v1-gross-no-refund` 而不是 `v1`：若只写 v1，后来者会误以为它是
--        「已验证的口径」，而它恰恰是 P1-24 待修的那一版 —— 名字必须自己说出它是含未付、不减退款。
--
--        ⚠️ 本迁移**只加列、不改口径**（P1-24 的 RevenueCaliber 尚未定）。加列的意义在于：
--        口径切换发生**之前**先把版本维度建好，否则切换后历史行与新行混在同一张表里无法区分。
--        报告 §14.8 警告的「顺序反了会把错误固化两遍」指的是「先加版本列、后就改口径」——
--        本迁移配套的写入侧只做**拒绝跨版本覆盖**，不重算任何历史行，因此不触发该风险。
-- ROLLBACK: ALTER TABLE finance_margin_daily_lock DROP COLUMN formula_version;

ALTER TABLE finance_margin_daily_lock
    ADD COLUMN IF NOT EXISTS formula_version VARCHAR(32) NOT NULL DEFAULT 'v1-gross-no-refund';

COMMENT ON COLUMN finance_margin_daily_lock.formula_version IS
    '口径版本。v1-gross-no-refund = SUM(cabinet_order.total_amount_cents) 无状态过滤、不减退款（当前在用，待 P1-24 收口到 RevenueCaliber）';
