-- MIGRATION_KIND: backfill（scheduled_task 单行种子）
-- COMPETITOR_REF: N/A（本迁移只登记任务行，不含业务内容词；表结构/业务语义见 V537）
-- MIGRATION_REVIEWED: yes（2026-12-02 外部审查 P2 修复：分账冲回欠账重放任务登记；
--        只加任务行，不改任何数据语义）
-- LOCK_RISK: low（单行 INSERT ... ON CONFLICT DO NOTHING）
-- TABLES: scheduled_task (+1)
-- NOTES: SplitReversalReplayScheduler.tryBegin("split-reversal-replay") 需登记行，
--        否则运营台不可见/不可启停（V536 同因）。任务每 30 分钟扫描
--        wallet_reversal_pending_cents>0 的分账行，用 debitIfAbsentGuarded 重放冲回
--        （守卫保证冻结未释放时不动账、下轮再试），成功后清欠账列与转人工标记。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, remark) VALUES
('split-reversal-replay', '分账冲回欠账重放', 'TRADE', '每 30 分钟',
 'WA-060/061 转人工的冲回欠账自动消化：每轮 LIMIT 50 扫 wallet_reversal_pending_cents>0 的分账行， debitIfAbsentGuarded 重放（撞冻结不动账下轮再试），成功后条件 UPDATE 清欠账列与转人工标记；refId 每轮唯一防双扣')
ON CONFLICT (task_key) DO NOTHING;
