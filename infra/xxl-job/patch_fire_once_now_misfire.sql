-- 2026-12-08：资金 / 结算 / 通知类任务改用 FIRE_ONCE_NOW（错过就补跑一次）
--
-- 背景（停摆查因结论）：种子 40 条业务任务原本全是 `DO_NOTHING`。
--   dev 宿主夜间关机 → 02:00 / 02:10 / 03:00 / 08:10 这些触发点落在停机窗口，
--   XXL 按 DO_NOTHING 直接略过：不执行、不写 xxl_job_log、只把 trigger_next_time 往前推。
--   于是「enabled=1 + trigger_status=1」看起来正常，业务表 scheduled_task.last_run_at 却停在
--   11-12 / 11-15，machinePayeeBill 甚至一次没跑（月度 1 日 01:10 也正好在停机窗口）。
--   生产虽然 24h 常开，但**发版重启窗口**跨过触发点同样会丢掉一整天。
--
-- 口径：资金 / 结算 / 通知类「丢一天就是错账或漏通知」的任务补跑一次；
--      巡检 / 归档 / 扫描类保持 DO_NOTHING（补跑只是噪音，下一轮很快就到）。
--
-- 与 seed 的关系：seed_aicabinet_jobs.sql 的这 9 行已同步改为 FIRE_ONCE_NOW；
--   但它是一条多行 INSERT + ON DUPLICATE KEY UPDATE，且 **ON DUPLICATE 不覆盖 misfire_strategy**，
--   所以存量库必须执行本补丁（幂等，可重复跑）。
--
-- 执行：
--   docker exec -i <xxl-mysql> mysql -uroot -p<pass> -D xxl_job --default-character-set=utf8mb4 \
--     < infra/xxl-job/patch_fire_once_now_misfire.sql

UPDATE `xxl_job_info`
   SET `misfire_strategy` = 'FIRE_ONCE_NOW',
       `update_time` = now()
 WHERE `executor_handler` IN (
    'reconciliationJob',        -- 每日对账（10:30 / 14:30）
    'platformFundDailyJob',     -- 平台资金日检（08:10）
    'deviceRentalDailyJob',     -- 租赁账单日检（08:20）
    'warehouseMonthlyCloseJob', -- 仓库月结草稿（02:10）
    'machinePayeeBillJob',      -- 机器账单出账（每月 1 日 01:10）
    'withdrawFundingRetryJob',  -- 提现备付恢复重试（每小时 20 分）
    'merchantDailyReportJob',   -- 商户经营日报（微信，07:30）
    'depositMonthlyRefundJob',  -- 押金按月退还（每月 1 日 01:30）
    'opsFeeBillMonthlyJob'      -- 周期费用月结出账（每月 1 日 01:30）
 );

-- 复核：
-- SELECT id, job_desc, executor_handler, misfire_strategy
--   FROM xxl_job_info WHERE misfire_strategy = 'FIRE_ONCE_NOW' ORDER BY id;   -- 期望 9 行