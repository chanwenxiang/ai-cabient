-- MIGRATION_KIND: backfill（scheduled_task 种子补齐 5 行）
-- MIGRATION_REVIEWED: yes（2026-12-24 落码自审 A3：13 个新调度器接线，
--        其中 5 个此前无 scheduled_task 登记行——运营台不可见、不能启停、
--        finish() 执行记录被静默丢弃；其余 8 个种子已在 V599/V600/V610/V611/
--        V614/V615/V617/V619 落库）
-- LOCK_RISK: low（5 行 INSERT ... ON CONFLICT DO NOTHING）
-- ROLLBACK: 可逆——删除本批 5 行种子（任务随即回到运营台不可见状态，不丢业务账）
-- TABLES: scheduled_task (+5)
-- COMPETITOR_REF: not-applicable（内部定时任务登记行，无竞品功能面）
-- NOTES:
--   · 编号说明：本迁移原拟 V628，与 V628__config_guard_dual_review_expiry_and_v606_reseed
--     撞号，2026-12-24 收口改 V629（配置迁移保留 V628）；代码注释引用已同步。
--   · enabled 显式写 TRUE：scheduled_task.enabled 列默认 TRUE（V152），
--     V599 empty-order-rate-monitor / V614 recognition-drift-monitor 种子未写
--     enabled 列，经核实靠列默认值即为启用，不存在「默认停用监控永不跑」；
--     本批显式写明，避免再靠默认值推断。
--   · 12 个任务 XXL 托管（KEYS/handler/cron/阈值/注册表/种子/XXL 排期七处），
--     device-event-outbox-retry 为 15 秒 outbox，Spring 常驻四处接线。
--   · XXL 排期行在 infra/xxl-job/seed_aicabinet_jobs.sql（id 147-158），
--     已有调度库须按该文件头命令重跑导入，否则 XXL 启用后托管任务让位无触发。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('merchant-incident-alert-retry', '商户P0事件告警补报', 'OPS', '每 5 分钟', TRUE,
 'V626：重试未送达的离线/停售P0告警，未确认超阈走短信兜底；台账CAS认领防重发'),
('ops-exception-sla', '异常卡SLA扫描', 'OPS', '每 15 分钟', TRUE,
 'V620：异常卡临期提醒/超时升级/周期催办/积压告警/低级摘要，只动异常卡与告警'),
('supplier-credential-alert', '供应商证照到期扫描', 'WAREHOUSE', '每日 08:30（Asia/Shanghai）', TRUE,
 'V613：供应商证照到期前30天/宽限期内/已失效落异常卡（dedup去重），纯告警'),
('client-error-report-cleanup', '前端异常聚合清理', 'SYSTEM', '每日 04:30（Asia/Shanghai）', TRUE,
 'V597：删 last_seen_at 超90天的前端异常聚合行，保留期清理'),
('device-event-outbox-retry', '设备事件outbox投递', 'SYSTEM', '每 15 秒', TRUE,
 'V596：设备事件outbox定时投递（Spring常驻，fixedDelay退避）；识别类须赶在gateway CLOSE watchdog前送达')
ON CONFLICT (task_key) DO NOTHING;

-- 零残留断言：5 行必须都在且启用（fail-loud，防「写了迁移却没生效」）
DO $scheduled_task_seed_gap_20261224$
DECLARE
    n bigint;
BEGIN
    SELECT count(*) INTO n FROM scheduled_task
    WHERE task_key IN ('merchant-incident-alert-retry', 'ops-exception-sla',
                       'supplier-credential-alert', 'client-error-report-cleanup',
                       'device-event-outbox-retry')
      AND enabled;
    IF n <> 5 THEN
        RAISE EXCEPTION 'V629 断言失败：本批 5 个任务种子启用行数=%（期望 5）', n;
    END IF;
END
$scheduled_task_seed_gap_20261224$;
