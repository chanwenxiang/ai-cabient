-- MIGRATION_KIND: backfill（scheduled_task 单行种子）
-- COMPETITOR_REF: CB-104
-- MIGRATION_REVIEWED: yes（2026-12-15 第三轮复核：新增 Spring 常驻任务的登记行；
--        只加任务行，不改任何业务数据）
-- LOCK_RISK: low（单行 INSERT ... ON CONFLICT DO NOTHING）
-- TABLES: scheduled_task (+1)
-- NOTES: PrepOrderCompletionSweeper 的 tryBegin("prep-order-completion-sweep") 需要登记行，
--   否则运营台看不到、不能启停、执行记录无处落（V536/V542 同因）。
--   任务每 10 分钟跑一条 UPDATE…FROM，把「关联补货任务已 COMPLETED 但备货单仍 LOCKED」
--   收口为 COMPLETED：完成链路的回写失败只 WARN（不能把「任务已完成」判成失败），
--   漂移后的单会永久留在汇总/拣货清单里重复计数，这里就是它的兜底出口。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, remark) VALUES
('prep-order-completion-sweep', '备货单终态补偿', 'TRADE', '每 10 分钟',
 'CB-104 终态收口兜底：补货任务完成时按 task_id 回写备货单 COMPLETED（CAS，失败只 WARN），本任务每 10 分钟用一条 UPDATE…FROM 把「任务已 COMPLETED 但单据仍 LOCKED」的单收口，避免它们永久留在备货汇总/拣货清单里重复计数')
ON CONFLICT (task_key) DO NOTHING;
