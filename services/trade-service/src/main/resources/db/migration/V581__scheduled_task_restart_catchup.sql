-- MIGRATION_KIND: backfill（scheduled_task 单行种子）
-- COMPETITOR_REF: N/A（运维可靠性内部机制，非业务功能；补跑判据与既有幂等原语同源，未新增业务口径）
-- MIGRATION_REVIEWED: yes（2026-12-17：新增 Spring 常驻补跑任务的登记行；只加任务行，不改业务数据）
-- LOCK_RISK: low（单行 INSERT ... ON CONFLICT DO NOTHING）
-- TABLES: scheduled_task (+1)
-- NOTES: RestartCatchupJob 的 tryBegin("restart-catchup") 需要登记行，否则运营台看不到、
--   不能启停、执行记录无处落（V536/V542/V570/V575 同因）。
--   任务在启动时延迟一次 + 每天 12:00 扫一次：按业务表判据（非失败痕迹）补回 XXL-JOB
--   重启窗口内因「执行器地址为空」触发失败的日/月级一次性任务；已跑过则跳过，幂等。
--   首版只补 finance-margin（判据=finance_margin_daily_lock 昨日行），后续按判据清晰度扩。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, remark) VALUES
('restart-catchup', '重启漏跑补跑', 'SYSTEM', '每 4 小时（含启动后一次）',
 '补回 XXL-JOB 重启窗口内因执行器未注册而触发失败的一次性日/月任务：按业务表判据判断是否漏跑（不看 xxl_job_log 失败痕迹），漏则走既有幂等业务方法补跑，已跑过则跳过。Spring 常驻不进 XXL 托管清单（否则与被测任务同生共死）')
ON CONFLICT (task_key) DO NOTHING;
