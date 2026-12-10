-- COMPETITOR_REF: —
-- MIGRATION_KIND: schema
-- LOCK_RISK: low（唯一索引建在对账明细表上，量级 = 当日渠道交易行数；不改列、不改金额）
-- MIGRATION_REVIEWED: yes（仅建唯一索引，不改任何数据）
-- TABLES: payment_platform_bill_line (~当日渠道交易行数；建唯一索引一次扫描)
-- NOTES: ① 2026-12-10 复审 #23：该表此前只有非唯一索引 idx_platform_bill_recon / idx_platform_bill_merchant，
--          「对账明细无唯一键」⇒ 并发重跑（定时任务撞运营「立即对账」）可把同一份明细导入两遍；
--        ② 唯一键取 (recon_id, platform_trade_no)：同一份对账内渠道单号唯一，跨对账（不同日）允许重复出现；
--        ③ 刻意<b>不做</b>自动 DELETE 去重 —— 对账明细是证据，迁移静默删行比建索引失败更危险；
--           若历史已有重复行，本索引会失败（fail-closed，可见），届时人工核对后清理再重放；
--        ④ 代码侧配合 PaymentReconciliationMapper.lockDailyRecon（pg_advisory_xact_lock，随事务释放），
--           把「锁已释放、事务未提交」的窗口堵住。

CREATE UNIQUE INDEX IF NOT EXISTS ux_platform_bill_recon_trade
    ON payment_platform_bill_line (recon_id, platform_trade_no);

-- ROLLBACK（仅为回滚说明，不是本迁移执行语句）：
--   DROP INDEX IF EXISTS ux_platform_bill_recon_trade;