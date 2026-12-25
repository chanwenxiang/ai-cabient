-- MIGRATION_KIND: backfill（盘亏分级审批：inventory_adjustment 扩列/放宽 delta 约束 + INVENTORY_LOSS_ADJUSTMENT 审批定义/字典配置回填 + approval-timeout-scan 定时任务种子）
-- MIGRATION_REVIEWED: yes（2026-12-24 用户拍板：盘亏单笔成本>20000分或同操作人单日累计>50000分走审批、责任方必填、审批节点 SLA 24h 超时提醒升级；对照 CB-017/CB-091/CB-090）
-- LOCK_RISK: low（加可空列/索引与插入配置行；放宽 CHECK 约束需短暂 ACCESS EXCLUSIVE，表为调整单小表）
-- ROLLING_COMPAT: breaking（动态DROP CONSTRAINT删delta>0 CHECK；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——删除本次新增列/索引/约束恢复 delta>0（须先处理存量盘亏行），并移除本次新增审批定义/节点/字典/定时任务配置行
-- TABLES: inventory_adjustment（扩列）, approval_definition/approval_node/sys_dict_data/scheduled_task（各新增配置行）
-- COMPETITOR_REF: CB-017, CB-091, CB-090
-- NOTES: 盘亏与盘盈共用 inventory_adjustment（delta 负=盘亏）；超阈值盘亏先落 PENDING 调整单，
--        审批通过才扣库存并写 inventory_write_off；责任方 UNDETERMINED=待认定。
--        approval-timeout-scan 默认启用（只建 APPROVAL_TIMEOUT 提醒卡，不动业务数据）。

ALTER TABLE inventory_adjustment
    ADD COLUMN IF NOT EXISTS responsible_party VARCHAR(32),
    ADD COLUMN IF NOT EXISTS reason_category   VARCHAR(32),
    ADD COLUMN IF NOT EXISTS write_off_reason  VARCHAR(32),
    ADD COLUMN IF NOT EXISTS claim_no          VARCHAR(64),
    ADD COLUMN IF NOT EXISTS claim_amount_cents BIGINT;

COMMENT ON COLUMN inventory_adjustment.delta IS '调整数量：正=盘盈，负=盘亏（恒非 0）';
COMMENT ON COLUMN inventory_adjustment.responsible_party IS '盘亏责任方 MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED（待认定），盘亏必填';
COMMENT ON COLUMN inventory_adjustment.reason_category IS '盘亏原因分类（WriteOffReasonCategory），落账写入 inventory_write_off';
COMMENT ON COLUMN inventory_adjustment.write_off_reason IS '盘亏报损原因码 EXPIRED/DAMAGED/THEFT/OTHER，落账写入 inventory_write_off.reason';
COMMENT ON COLUMN inventory_adjustment.claim_amount_cents IS '索赔金额（分），落账写入 inventory_write_off';

-- 放宽 V589 的 delta>0 检查为 delta<>0（约束名不写死，按定义匹配删除）
DO $loss_delta_check$
DECLARE
    c record;
BEGIN
    FOR c IN
        SELECT conname FROM pg_constraint
        WHERE conrelid = 'inventory_adjustment'::regclass
          AND contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%delta > 0%'
    LOOP
        EXECUTE format('ALTER TABLE inventory_adjustment DROP CONSTRAINT %I', c.conname);
    END LOOP;
END
$loss_delta_check$;

DO $loss_delta_nonzero$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'inventory_adjustment'::regclass
          AND conname = 'ck_inventory_adjustment_delta_nonzero'
    ) THEN
        ALTER TABLE inventory_adjustment
            ADD CONSTRAINT ck_inventory_adjustment_delta_nonzero CHECK (delta <> 0);
    END IF;
END
$loss_delta_nonzero$;

-- 单日累计防拆单查询（操作人 + 状态 + 时间）
CREATE INDEX IF NOT EXISTS idx_inventory_adjustment_submitter_created
    ON inventory_adjustment (submitter_id, created_at);

INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('INVENTORY_LOSS_ADJUSTMENT', '库存盘亏报损审批', TRUE, TRUE,
        '盘亏单笔成本>20000分或同操作人单日累计>50000分：审批通过后才扣库存并写报损台账')
ON CONFLICT (biz_type) DO NOTHING;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule)
SELECT d.def_id, 1, '盘亏报损审核', 'PERM', 'ops:replenishment:edit', 'ANY'
FROM approval_definition d
WHERE d.biz_type = 'INVENTORY_LOSS_ADJUSTMENT'
  AND NOT EXISTS (
      SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1
  );

INSERT INTO sys_dict_data (dict_type, dict_value, dict_label, sort_order, status, remark)
SELECT 'approval_biz_type', 'INVENTORY_LOSS_ADJUSTMENT', '库存盘亏报损', 10, 'ACTIVE',
       'cabinet inventory loss write-off approval'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_dict_data d
    WHERE d.dict_type = 'approval_biz_type' AND d.dict_value = 'INVENTORY_LOSS_ADJUSTMENT'
);

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('approval-timeout-scan', '审批超时提醒扫描', 'OPS', '每 60 分钟', TRUE,
 '审批节点 SLA 24h：超时落 APPROVAL_TIMEOUT 异常卡（同节点去重），48h 升 HIGH、72h 升 CRITICAL，节点处理后自动关卡；覆盖全部审批类型')
ON CONFLICT (task_key) DO NOTHING;
