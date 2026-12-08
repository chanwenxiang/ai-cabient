-- 2026-12-08（CB-033 取证，平台资金池备付余额长期不动）
--
-- 现象：线上 xxl_job_info 里「每日对账」仍是 seed 首版 cron `0 30 1 * * ?`（凌晨 01:30）。
--       微信 T+1 资金账单次日 9 点后才生成，01:30 拉取必撞 STATEMENT_CREATING（账单正在生成中），
--       于是 /v3/bill/fundflowbill 抛错 → 整条 reconciliation 任务 FAILED → 台账余额当日不调平，
--       且当时没有第二次机会（2026-12-06 01:30 连续两条 500 failed:reconciliation 即此）。
-- 代码侧已按「10:30 主跑 + 14:30 重试」写死默认 cron
--       （aicabinet.reconciliation.scheduled-cron = 0 30 10,14 * * *，ReconciliationScheduler:46-50），
--       seed_aicabinet_jobs.sql 里 job 104 也是该值；仅已部署库仍是旧值，故补这条对齐。
--
-- 执行位置：xxl-job 自己的 MySQL（库名见 XXL_DB / xxl_job），不是业务库 aicabinet。
-- 幂等：重复执行只把 schedule_conf 覆盖为同一值。

UPDATE xxl_job_info
   SET schedule_conf = '0 30 10,14 * * ?',
       trigger_status = 1
 WHERE executor_handler = 'reconciliationJob';

-- 平台资金日检同批核对（08:10，无需改，仅用于确认排期存在且启用）：
-- SELECT id, job_desc, executor_handler, schedule_conf, trigger_status FROM xxl_job_info
--  WHERE executor_handler IN ('reconciliationJob', 'platformFundDailyJob');