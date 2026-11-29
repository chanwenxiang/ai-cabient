-- MIGRATION_KIND: backfill（scheduled_task 单行种子）
-- COMPETITOR_REF: CB-088
-- MIGRATION_REVIEWED: yes（WA-027 当日补跑登记；只加任务行，不改任何数据语义）
-- LOCK_RISK: low（单行 INSERT ... ON CONFLICT DO NOTHING）
-- TABLES: scheduled_task (+1)
-- NOTES: WA-027：商户经营日报当日补跑（09:40 错峰重推 07:30 主跑失败且无人收到的商户）。
--        tryBegin("merchant-daily-report-retry") 需登记行，否则运营台不可见/不可启停（V352/V500 同因）。
--        幂等与失败可见性与主跑同一套：只认 SENT 去重、结果落 FAILED/SENT、失败人数冒泡执行记录。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, remark) VALUES
('merchant-daily-report-retry', '商户经营日报补跑（微信）', 'TRADE', '每日 09:40',
 'WA-027 当日补跑：只重推当日主跑（07:30 merchant-daily-report）留下 FAILED 且该商户无任何 SENT 的日报，有界一轮不循环重试；收件人、开关与幂等口径与主跑一致，失败人数照旧冒泡进执行记录')
ON CONFLICT (task_key) DO NOTHING;
