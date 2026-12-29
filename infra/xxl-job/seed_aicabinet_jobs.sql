-- AI Cabinet：业务定时任务种子（XXL-JOB 3.4.x）
--
-- 范围：**全部业务定时任务**（2026-09-16 起全量托管，生产为多实例部署，由调度中心单选派发；
--   见 XxlJobManagedTasks.KEYS）。刻意排除 2 个：scheduled-task-stale-monitor（超期看护，
--   必须留在 Spring 才能检测调度中心故障）与 cache-purge（本机缓存清理，每实例自清、不进运营台）。
--
-- 时区约定：Asia/Shanghai（与 aicabinet.schedule.zone / ScheduleZones 一致；
--   admin MySQL URL 已带 serverTimezone=Asia/Shanghai）
-- 首次初始化：挂到 xxl-job-mysql 的 docker-entrypoint-initdb.d（见 docker-compose.xxljob.yml）
-- 🔴 initdb 只在数据卷首次初始化执行，存量调度库不会自动吃到新增排期。
--   2026-12-29 起 scripts/deploy-prod.sh 每次部署自动幂等重跑本文件并逐 handler
--   对账（验收 #2：147-158 号排期未落存量库 ⇒ 商户P0事件告警补报 / 微信支付分查单对账
--   让位无触发、从未执行）；由 check-deploy-compose-chain.mjs 规则 D 守护。
-- 已有库手动升级（非 deploy-prod.sh 路径时，幂等）： 
--   docker exec -i <xxl-mysql> mysql -uroot -pxxljob --default-character-set=utf8mb4 xxl_job \
--     < infra/xxl-job/seed_aicabinet_jobs.sql
--   🔴 `--default-character-set=utf8mb4` **不可省**（P2-94，2026-12-04）。
--   容器内 LANG 常为 C/POSIX ⇒ mysql 客户端默认按 latin1 发送，而服务端列是 utf8mb4，
--   于是把 UTF-8 字节逐字节当 latin1 字符存下去 = 经典 double-encode mojibake。
--   实证：活库 40 条业务 job 有 39 条 job_desc 首字节落在 C3 段（HEX=C3A6C593C2AA…），
--   「未付订单自动取消」8 个字变成 CHAR_LENGTH=24（正好 3 倍），运营在调度台只能靠
--   handler 名（如 unpaidCancelJob）辨认任务。本文件本身是正确 UTF-8（已逐字节验），
--   问题只在导入时的客户端连接字符集。
--   已有乱码库带 --default-character-set=utf8mb4 重跑本文件即可：ON DUPLICATE
--   KEY UPDATE 以正确中文覆盖 job_desc；不带该参数重跑才会把乱码再写一遍。
--
-- 路由：FAILOVER（多实例下单选一台执行，失败的自动转下一台）；阻塞：SERIAL_EXECUTION。
-- misfire：日/月级资金任务 FIRE_ONCE_NOW（错过补跑一次；R19-B 补齐线长佣金/毛利固化/
--   商户日结扣费三条，此前 DO_NOTHING 时发版窗口跨过 00:05/00:20 即丢一整天账）。
--   ON DUPLICATE 同步覆盖 misfire_strategy 与 executor_timeout——否则改了种子重跑不生效，
--   存量库永远停在旧策略（此前须另跑 patch_fire_once_now_misfire.sql）。trigger_status
--   刻意不覆盖：运营在调度台手动停掉的 job 不应被重跑种子悄悄重新启用。
-- executor_fail_retry_count：只读巡检类 0，写型/资金/通知类 1~2。
-- executor_timeout：🔴 **禁止写 0**（R19-22，2026-11-12）。XXL-JOB 把 0 解释为「永不超时」，
--   而阻塞策略是 SERIAL_EXECUTION ⇒ 一个悬挂（死锁/等外部回调/线程被占死）的任务会让该 job
--   永久卡死：之后每次触发都排在同一个执行器后面，调度中心侧没有任何报错，现象只有
--   「这个任务再也没跑过」，而运营台台账还显示 enabled=true。
--   取值 = cron 周期 ×4~5，最小 120s，最长 3600s：30s→120 / 1min→300 / 5min→600 /
--   10~15min→900 / 每小时→1200 / 6 小时与日→1800 / 月→3600。改 cron 时必须同步改这一列，
--   由 scripts/check-xxl-job-wiring.mjs 规则 3.12 校验（timeout>0 且 ≤ 6×周期）。
-- cron 必须与 ScheduleZones.XXL_CRON_BY_TASK 一致，由 scripts/check-xxl-job-wiring.mjs 静态校验。
-- id 必须唯一：本文件是**一条**多行 INSERT + ON DUPLICATE KEY UPDATE，两行撞同一个 id 时 MySQL 不报错，
--   而是让后一行把前一行**就地覆盖** ⇒ 前一个 job 在调度中心永不存在、且没有任何报错痕迹。
--   实证（2026-10-26 G8-38）：id=133 同时排给 disputeAutoWaiveJob 与 platformFundDailyJob，活库
--   xxl_job_info 只剩后者，37 条种子实落 36 条 ⇒ 争议超时自动免单在 XXL 档下永不触发。
--   现由 check-xxl-job-wiring.mjs 的 id 唯一性规则拦截；新增任务取当前最大 id+1（现为 158）。

INSERT INTO `xxl_job_group`(`id`, `app_name`, `title`, `address_type`, `address_list`, `update_time`)
VALUES (10, 'trade-service', 'AI Cabinet trade-service', 0, NULL, now())
ON DUPLICATE KEY UPDATE `app_name`=VALUES(`app_name`), `title`=VALUES(`title`), `update_time`=VALUES(`update_time`);

INSERT INTO `xxl_job_info`(
  `id`, `job_group`, `job_desc`, `add_time`, `update_time`, `author`, `alarm_email`,
  `schedule_type`, `schedule_conf`, `misfire_strategy`, `executor_route_strategy`,
  `executor_handler`, `executor_param`, `executor_block_strategy`, `executor_timeout`,
  `executor_fail_retry_count`, `glue_type`, `glue_source`, `glue_remark`, `glue_updatetime`,
  `child_jobid`, `trigger_status`, `trigger_last_time`, `trigger_next_time`
) VALUES
-- ── 交易会话与订单 ──────────────────────────────────────────────────────
(101, 10, '未付订单自动取消', now(), now(), 'aicabinet', '',
 'CRON', '0 0/15 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'unpaidCancelJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(102, 10, '充值单自动取消', now(), now(), 'aicabinet', '',
 'CRON', '0 0/5 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'rechargeCancelJob', '', 'SERIAL_EXECUTION', 600, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(112, 10, '开门超时会话清理', now(), now(), 'aicabinet', '',
 'CRON', '0/30 * * * * ?', 'DO_NOTHING', 'FAILOVER',
 'sessionOpeningExpireJob', '', 'SERIAL_EXECUTION', 120, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(113, 10, '补货会话超时清理', now(), now(), 'aicabinet', '',
 'CRON', '0 0/1 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'sessionRestockExpireJob', '', 'SERIAL_EXECUTION', 300, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(114, 10, '消费者开门超时清理', now(), now(), 'aicabinet', '',
 'CRON', '0 0/1 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'sessionDoorOpenExpireJob', '', 'SERIAL_EXECUTION', 300, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(115, 10, '识别结算超时升级', now(), now(), 'aicabinet', '',
 'CRON', '0 0/1 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'sessionRecognizingExpireJob', '', 'SERIAL_EXECUTION', 300, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- ── 设备 ────────────────────────────────────────────────────────────────
(116, 10, '设备离线巡检', now(), now(), 'aicabinet', '',
 'CRON', '0 0/1 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'devicePresenceOfflineJob', '', 'SERIAL_EXECUTION', 300, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(110, 10, '稳定在线自动解锁', now(), now(), 'aicabinet', '',
 'CRON', '0 0/5 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'deviceStableOnlineAutoUnlockJob', '', 'SERIAL_EXECUTION', 600, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(118, 10, '温控计划下发', now(), now(), 'aicabinet', '',
 'CRON', '0 0/1 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'tempPlanApplyJob', '', 'SERIAL_EXECUTION', 300, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- F6/BR7（2026-11-18）：分账重试与日结通知的 executor_fail_retry_count 2 → 0。
-- 两者都含不可回滚的外部动作，调度器失败重试会越过业务幂等口径重复执行；
-- 改由任务自身幂等 + 下一轮定时扫描收敛。只影响新初始化的 XXL 调度库，
-- 存量库需运维同步改 job 配置（部署取证清单留痕）。
-- ── 资金 / 财务 ─────────────────────────────────────────────────────────
(103, 10, '分账重试', now(), now(), 'aicabinet', '',
 'CRON', '0 0/15 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'profitSharingRetryJob', '', 'SERIAL_EXECUTION', 900, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(104, 10, '每日对账', now(), now(), 'aicabinet', '',
 'CRON', '0 30 10,14 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'reconciliationJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(105, 10, '线长佣金入账', now(), now(), 'aicabinet', '',
 'CRON', '0 20 0 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'lineCommissionJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(106, 10, '财务保证金固化', now(), now(), 'aicabinet', '',
 'CRON', '0 5 0 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'financeMarginJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(119, 10, '周期费用月结出账', now(), now(), 'aicabinet', '',
 'CRON', '0 30 1 1 * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'opsFeeBillMonthlyJob', '', 'SERIAL_EXECUTION', 3600, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(140, 10, '商户日结通知（T+1）', now(), now(), 'aicabinet', '',
 'CRON', '0 20 0 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'merchantDailyIncomeNotifyJob', '', 'SERIAL_EXECUTION', 1800, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(141, 10, '机器账单出账（付场地方）', now(), now(), 'aicabinet', '',
 'CRON', '0 10 1 1 * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'machinePayeeBillJob', '', 'SERIAL_EXECUTION', 3600, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(142, 10, '押金按月退还（对齐老系统）', now(), now(), 'aicabinet', '',
 'CRON', '0 30 1 1 * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'depositMonthlyRefundJob', '', 'SERIAL_EXECUTION', 3600, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- ── 营销 ────────────────────────────────────────────────────────────────
(108, 10, '优惠券过期处理', now(), now(), 'aicabinet', '',
 'CRON', '0 0 2 * * ?', 'DO_NOTHING', 'FAILOVER',
 'couponExpireJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(120, 10, '优惠券临期提醒', now(), now(), 'aicabinet', '',
 'CRON', '0 5 0,6,12,18 * * ?', 'DO_NOTHING', 'FAILOVER',
 'couponExpiryRemindJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(109, 10, '积分过期管理', now(), now(), 'aicabinet', '',
 'CRON', '0 5 0,6,12,18 * * ?', 'DO_NOTHING', 'FAILOVER',
 'pointsExpiryJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(121, 10, '选品诊断每日刷新', now(), now(), 'aicabinet', '',
 'CRON', '0 0 4 * * ?', 'DO_NOTHING', 'FAILOVER',
 'skuReviewDailyJob', '', 'SERIAL_EXECUTION', 1800, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- ── 运维 / 系统 ─────────────────────────────────────────────────────────
(107, 10, '数据一致性巡检', now(), now(), 'aicabinet', '',
 'CRON', '0 0/5 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'dataConsistencyJob', '', 'SERIAL_EXECUTION', 600, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(122, 10, '异常卡点扫描', now(), now(), 'aicabinet', '',
 'CRON', '0/30 * * * * ?', 'DO_NOTHING', 'FAILOVER',
 'opsExceptionScannerJob', '', 'SERIAL_EXECUTION', 120, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(123, 10, '补偿任务处理', now(), now(), 'aicabinet', '',
 'CRON', '0/30 * * * * ?', 'DO_NOTHING', 'FAILOVER',
 'compensationProcessJob', '', 'SERIAL_EXECUTION', 120, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- L2-3：124 补偿任务重试（compensationRetryJob）已随 TCC/分布式事务死代码下线移除
(125, 10, '商户工作台通知', now(), now(), 'aicabinet', '',
 'CRON', '0 0/15 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'merchantNotifyJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(126, 10, '争议 SLA 巡检', now(), now(), 'aicabinet', '',
 'CRON', '0 0/15 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'disputeSlaJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(143, 10, '争议超时自动免单', now(), now(), 'aicabinet', '',
 'CRON', '0 0/15 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'disputeAutoWaiveJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(127, 10, '补货超时收口', now(), now(), 'aicabinet', '',
 'CRON', '0 0/1 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'replenishmentTimeoutJob', '', 'SERIAL_EXECUTION', 300, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(144, 10, '将邑商品状态轮询', now(), now(), 'aicabinet', '',
 'CRON', '0 0/1 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'jiangyiProductStatePollJob', '', 'SERIAL_EXECUTION', 300, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(128, 10, '库存临期预警', now(), now(), 'aicabinet', '',
 'CRON', '0 0 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'expiryAlertJob', '', 'SERIAL_EXECUTION', 1200, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(129, 10, '增长日志归档', now(), now(), 'aicabinet', '',
 'CRON', '0 0 3 * * ?', 'DO_NOTHING', 'FAILOVER',
 'growthLogArchiveJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(130, 10, 'SLA 日快照', now(), now(), 'aicabinet', '',
 'CRON', '0 5 0 * * ?', 'DO_NOTHING', 'FAILOVER',
 'slaSnapshotJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(111, 10, '设备可用性 KPI 日快照', now(), now(), 'aicabinet', '',
 'CRON', '0 10 1 * * ?', 'DO_NOTHING', 'FAILOVER',
 'deviceAvailabilityKpiDailyJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(131, 10, '风控事件自动处置', now(), now(), 'aicabinet', '',
 'CRON', '0 0/15 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'riskAutoDispositionJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- 提现打款超时兜底（H38）：写型任务（置 FAILED + 解冻资金），故 fail_retry_count=1
(132, 10, '提现打款超时兜底', now(), now(), 'aicabinet', '',
 'CRON', '0 0/10 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'withdrawPayingTimeoutJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- 备付恢复重试：每小时按渠道结果重试 NOT_ENOUGH/备付不足单，失败不重复告警
(146, 10, '提现备付恢复重试', now(), now(), 'aicabinet', '',
 'CRON', '0 20 * * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'withdrawFundingRetryJob', '', 'SERIAL_EXECUTION', 900, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- CB-033 平台资金日检：备付金缺口推送 + 归集交叉核对
(133, 10, '平台资金日检', now(), now(), 'aicabinet', '',
 'CRON', '0 10 8 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'platformFundDailyJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- CB-034 租赁账单日检：月租幂等出账 + 欠租逾期锁柜/结清解锁
(134, 10, '租赁账单日检', now(), now(), 'aicabinet', '',
 'CRON', '0 20 8 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'deviceRentalDailyJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- 仓库月结草稿自动生成（V348 账期制，2026-10-13 用户拍板 A）：每日 02:10 幂等检查，
-- 刚结束账期(26~25)无草稿则生成；只算差异不扣款，财务线下核对
(135, 10, '仓库月结草稿生成', now(), now(), 'aicabinet', '',
 'CRON', '0 10 2 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'warehouseMonthlyCloseJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- MA-377 商户经营日报（微信）：07:30 单独推昨日销售额/笔数/客单价。
-- 与 00:20 的「商户日结通知（T+1）」分开排期——站内信静默入库、微信是真弹窗，
-- 混在一起的结局是半夜把商户叫醒，然后对方关掉提醒。
(145, 10, '商户经营日报（微信）', now(), now(), 'aicabinet', '',
 'CRON', '0 30 7 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'merchantDailyReportJob', '', 'SERIAL_EXECUTION', 600, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
-- 2026-12-24 落码自审 A3：12 个新托管任务（cron 与 ScheduleZones.XXL_CRON_BY_TASK 逐条一致；
-- device-event-outbox-retry 为 Spring 常驻，不排期）
(147, 10, '商户P0事件告警补报', now(), now(), 'aicabinet', '',
 'CRON', '0 0/5 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'merchantIncidentAlertRetryJob', '', 'SERIAL_EXECUTION', 600, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(148, 10, '录像90天到期删除', now(), now(), 'aicabinet', '',
 'CRON', '0 40 3 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'videoRetentionPurgeJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(149, 10, '活动日折扣额熔断', now(), now(), 'aicabinet', '',
 'CRON', '0 0/10 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'promotionDailyDiscountCircuitJob', '', 'SERIAL_EXECUTION', 900, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(150, 10, '异常卡SLA扫描', now(), now(), 'aicabinet', '',
 'CRON', '0 0/15 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'opsExceptionSlaJob', '', 'SERIAL_EXECUTION', 900, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(151, 10, '调拨在途超时异常扫描', now(), now(), 'aicabinet', '',
 'CRON', '0 12 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'transferInTransitOverdueJob', '', 'SERIAL_EXECUTION', 1200, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(152, 10, '库存/识别漂移监控', now(), now(), 'aicabinet', '',
 'CRON', '0 7 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'recognitionDriftMonitorJob', '', 'SERIAL_EXECUTION', 1200, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(153, 10, '供应商证照到期扫描', now(), now(), 'aicabinet', '',
 'CRON', '0 30 8 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'supplierCredentialAlertJob', '', 'SERIAL_EXECUTION', 1800, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(154, 10, '微信支付分查单对账', now(), now(), 'aicabinet', '',
 'CRON', '0 0/5 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'payscoreOrderReconcileJob', '', 'SERIAL_EXECUTION', 600, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(155, 10, '单柜P&L连续负月预警', now(), now(), 'aicabinet', '',
 'CRON', '0 30 2 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'cabinetMonthlyPnlNegativeStreakJob', '', 'SERIAL_EXECUTION', 1800, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(156, 10, '审批超时提醒扫描', now(), now(), 'aicabinet', '',
 'CRON', '0 17 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'approvalTimeoutScanJob', '', 'SERIAL_EXECUTION', 1200, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(157, 10, '柜机空单率监控', now(), now(), 'aicabinet', '',
 'CRON', '0 22 * * * ?', 'DO_NOTHING', 'FAILOVER',
 'emptyOrderRateMonitorJob', '', 'SERIAL_EXECUTION', 1200, 0, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0),
(158, 10, '前端异常聚合清理', now(), now(), 'aicabinet', '',
 'CRON', '0 30 4 * * ?', 'FIRE_ONCE_NOW', 'FAILOVER',
 'clientErrorReportCleanupJob', '', 'SERIAL_EXECUTION', 1800, 1, 'BEAN', '', 'GLUE代码初始化', now(), '', 1, 0, 0)
ON DUPLICATE KEY UPDATE
  `job_desc`=VALUES(`job_desc`),
  `schedule_conf`=VALUES(`schedule_conf`),
  `misfire_strategy`=VALUES(`misfire_strategy`),
  `executor_timeout`=VALUES(`executor_timeout`),
  `executor_handler`=VALUES(`executor_handler`),
  `executor_param`=VALUES(`executor_param`),
  `executor_route_strategy`=VALUES(`executor_route_strategy`),
  `executor_block_strategy`=VALUES(`executor_block_strategy`),
  `executor_fail_retry_count`=VALUES(`executor_fail_retry_count`),
  `update_time`=VALUES(`update_time`);
