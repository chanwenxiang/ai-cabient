-- MIGRATION_KIND: backfill（scheduled_task 单行种子，默认停用）
-- COMPETITOR_REF: CB-009,CB-091
-- MIGRATION_REVIEWED: yes（2026-12-15 N-001 落地：新增 Spring 常驻任务的登记行，默认停用；
--        只加任务行，不改任何业务数据）
-- LOCK_RISK: low（单行 INSERT ... ON CONFLICT DO NOTHING）
-- TABLES: scheduled_task (+1)
-- NOTES: N-001（测试计划 §21）过期批次自动报废 + 下架任务超期/无批次效期告警。
--   · ExpiryAutoWriteOffScheduler 的 tryBegin("expiry-auto-writeoff") 需要登记行，
--     否则运营台看不到、不能启停、执行记录无处落（同 V536/V542/V570）。
--   · 默认停用（enabled = FALSE）：本任务会改动库存真值并写 inventory_write_off，
--     属「无人开启就会自己动库存」的路径，沿用 V376 / DC-29 口径，由运营台手动开启；
--     开启后每小时运行一轮（@Scheduled），开启前请先在测试/预发验证一轮。
--   · 候选条件：已过期 + BLOCKED + quantity > 0，且下架任务已 RESOLVED 或 OPEN 超 N 天
--     （aicabinet.expiry.auto-writeoff.open-pull-off-days 默认 7 天）；
--     幂等键 EXPIRY_WRITEOFF:<lotId> 落 inventory_movement.ref_id，与人工 writeOff 共用原语。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('expiry-auto-writeoff', '过期批次自动报废', 'WAREHOUSE', '每 60 分钟', FALSE,
 'N-001：对「已过期 + BLOCKED + 有库存 + 下架任务已 RESOLVED 或超 N 天」的批次自动生成 inventory_write_off(EXPIRED) 与 inventory_movement（幂等键 EXPIRY_WRITEOFF:<lotId>，与人工 writeOff 共用同一原语）；并报 OPEN 下架任务超时（PULL_OFF_TASK_OVERDUE）与无批次账本效期提示（EXPIRY_UNTRACKED_SKU）。默认停用，运营台手动开启')
ON CONFLICT (task_key) DO NOTHING;

-- 零残留断言：默认停用必须真的关上（fail-loud，防「写了迁移却没生效」）
DO $expiry_auto_writeoff_off$
DECLARE
    n bigint;
BEGIN
    SELECT count(*) INTO n FROM scheduled_task
    WHERE task_key = 'expiry-auto-writeoff' AND enabled;
    IF n > 0 THEN
        RAISE EXCEPTION 'V573 断言失败：expiry-auto-writeoff 仍处于 enabled=TRUE（必须默认停用）';
    END IF;
END
$expiry_auto_writeoff_off$;
