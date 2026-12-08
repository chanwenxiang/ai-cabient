-- 2026-12-08：xxl-job 业务任务补丁（后台扫描发现：2 个任务缺失 + 2 处 cron 漂移）
--
-- 背景：seed_aicabinet_jobs.sql 是幂等整表种子，但已在跑的库里不会自动补/改：
--   1) withdrawFundingRetryJob（提现备付恢复重试）、merchantDailyReportJob（商户经营日报微信）
--      在 xxl_job_info 中**不存在** ⇒ 这两条链路压根没被调度（备付不足的单不会每小时重试）。
--   2) couponExpiryRemindJob / pointsExpiryJob 库内 cron 是 0 0 0/6 * * ?，
--      与 ScheduleZones 的 0 5 0,6,12,18 * * ? 不一致（提醒落点偏移）。
--
-- 🔴 执行时必须带 --default-character-set=utf8mb4，否则中文 job_desc 会被双重编码写坏（P2-94）：
--   docker exec -i <xxl-mysql> mysql -uroot -p<pass> -D xxl_job --default-character-set=utf8mb4 \
--     < infra/xxl-job/patch_missing_jobs_and_cron.sql
--
-- 幂等：INSERT 用 ON DUPLICATE KEY UPDATE 覆盖回种子值；UPDATE 只改 cron。

INSERT INTO `xxl_job_info`(
  `id`, `job_group`, `job_desc`, `add_time`, `update_time`, `author`, `alarm_email`,
  `schedule_type`, `schedule_conf`, `misfire_strategy`, `executor_route_strategy`,
  `executor_handler`, `executor_param`, `executor_block_strategy`, `executor_timeout`,
  `executor_fail_retry_count`, `glue_type`, `glue_source`, `glue_remark`, `glue_updatetime`,
  `child_jobid`, `trigger_status`, `trigger_last_time`, `trigger_next_time`
) VALUES
(145, 10, '商户经营日报（微信）', now(), now(), 'aicabinet', '',
 'CRON', '0 30 7 * * ?', 'DO_NOTHING', 'FAILOVER',
 'merchantDailyReportJob', '', 'SERIAL_EXECUTION', 600, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(146, 10, '提现备付恢复重试', now(), now(), 'aicabinet', '',
 'CRON', '0 20 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'withdrawFundingRetryJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0)
ON DUPLICATE KEY UPDATE
  `job_desc` = VALUES(`job_desc`),
  `schedule_conf` = VALUES(`schedule_conf`),
  `executor_timeout` = VALUES(`executor_timeout`),
  `trigger_status` = VALUES(`trigger_status`),
  `update_time` = now();

-- 提醒类 cron 与 ScheduleZones.XXL_CRON_BY_TASK 对齐（0 5 0,6,12,18）
UPDATE `xxl_job_info`
   SET `schedule_conf` = '0 5 0,6,12,18 * * ?', `update_time` = now()
 WHERE `executor_handler` IN ('couponExpiryRemindJob', 'pointsExpiryJob');