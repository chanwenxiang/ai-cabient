-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-25 用户拍板金额阈值太严放宽推荐全做：客服动钱
--   单笔 ¥50→¥100、日 ¥500→¥1000、PLATFORM ≤¥30 免审记台账、赔付三级压两级对齐 ¥100；
--   核销/盘亏放宽档 ¥500/¥2000（EXPIRED 有批次证据/盘亏/破损），THEFT/OTHER 维持严档
--   ¥200/¥500；仓库报损对齐设备侧分级审批；盘盈/仓库入库小额成本 ≤¥200 免审自审留痕
--   + 日累计 ¥500 防拆；值班表为空 P0 回落超管手机号）
-- LOCK_RISK: low（system_config 小表锚定 UPDATE/种子 INSERT；inventory_adjustment 与
--   warehouse_inbound_adjustment 加可空列、device_id 放宽 NOT NULL，小表短锁）
-- ROLLING_COMPAT: breaking（仓库报损待审批单为新形态：旧副本 review 仓库单会按 deviceId
--   走范围闸失败，滚动期新单可能无人能批；且客服/盘亏阈值放宽被旧副本即时读配置生效、
--   与旧代码回落默认不一致。尚无生产，测试服停机/低峰窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——锚定现值 10000/100000/10000 改回 5000/50000/2000（仅当仍为本迁移
--   写入值时）；新增配置行可删（删后回落代码新默认）；新增列可删（须先处理存量仓库
--   报损待审批行），device_id 恢复 NOT NULL 前须清理 warehouse_id 非空行
-- TABLES: system_config（cs.money.*、compensation.approval.*、inventory.loss.*、
--   inventory.gain.*、warehouse.inbound.*、ops.alert.super_admin_phone），
--   inventory_adjustment（+warehouse_id/bin_id，device_id 放宽），
--   warehouse_inbound_adjustment（+total_cost_cents）
-- COMPETITOR_REF: N/A（内部资金/库存审批阈值放宽，无新业务能力面）
-- NOTES:
--   · 锚定旧种子值更新：仅现值恰为旧默认才改，运营已改成其它值（有意配置）不覆盖。
--   · 新键一律 INSERT ON CONFLICT DO NOTHING 补种，不覆盖任何现值；读取侧代码默认同值。
--   · 金额一律整数分。赔付 supervisor_max 键保留兼容，两级分级后不再切第三级。

-- ── 客服动钱额度放宽（锚定旧种子 5000/50000） ─────────────────────────────
UPDATE system_config
   SET config_value = '10000',
       description = '客服动钱单笔免审批额度（分，默认10000=¥100）',
       updated_at = NOW()
 WHERE config_key = 'cs.money.single_limit_cents'
   AND trim(config_value) = '5000';

UPDATE system_config
   SET config_value = '100000',
       description = '客服动钱单日累计免审批额度（分，默认100000=¥1000，Asia/Shanghai 自然日）',
       updated_at = NOW()
 WHERE config_key = 'cs.money.daily_limit_cents'
   AND trim(config_value) = '50000';

-- ── 赔付审批三级压两级：自批上限对齐客服单笔 ¥100（锚定旧种子 2000） ───────
UPDATE system_config
   SET config_value = '10000',
       description = '客服赔付审批分级（两级）：客服自批上限（分，含，默认10000=¥100，与客服动钱单笔额度对齐），超出主管/经理批',
       updated_at = NOW()
 WHERE config_key = 'compensation.approval.auto_max_cents'
   AND trim(config_value) = '2000';

UPDATE system_config
   SET description = '客服赔付审批分级：存量兼容键（两级分级后不再切分第三级，超出自批上限统一主管/经理批）',
       updated_at = NOW()
 WHERE config_key = 'compensation.approval.supervisor_max_cents'
   AND trim(config_value) = '20000';

-- ── 新增阈值/回落配置种子（DO NOTHING，不覆盖人工现值） ───────────────────
INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES
('cs.money.single_limit_cents', '10000', '客服动钱单笔免审批额度（分，默认10000=¥100）', NOW()),
('cs.money.daily_limit_cents', '100000', '客服动钱单日累计免审批额度（分，默认100000=¥1000，Asia/Shanghai 自然日）', NOW()),
('cs.money.platform_exempt_max_cents', '3000', '客服动钱平台担责小额免审上限（分，默认3000=¥30；≤此额免审批但记台账，单笔/日累计额度仍约束）', NOW()),
('compensation.approval.auto_max_cents', '10000', '客服赔付审批分级（两级）：客服自批上限（分，含，默认10000=¥100），超出主管/经理批', NOW()),
('inventory.loss.single_threshold_cents', '50000', '盘亏/核销放宽档单笔审批阈值（分，默认50000=¥500；盘亏/破损/过期带批次证据，超过须审批）', NOW()),
('inventory.loss.daily_threshold_cents', '200000', '盘亏/核销放宽档同操作人单日累计审批阈值（分，默认200000=¥2000）', NOW()),
('inventory.loss.strict_single_threshold_cents', '20000', '盘亏/核销严档单笔审批阈值（分，默认20000=¥200；THEFT/OTHER/无批次证据过期）', NOW()),
('inventory.loss.strict_daily_threshold_cents', '50000', '盘亏/核销严档同操作人单日累计审批阈值（分，默认50000=¥500）', NOW()),
('inventory.gain.auto_approve_max_cents', '20000', '盘盈小额免审单笔总成本上限（分，默认20000=¥200；免审自审留痕，成本未知不免审）', NOW()),
('inventory.gain.auto_approve_daily_max_cents', '50000', '盘盈免审同提交人单日累计上限（分，默认50000=¥500，防拆单）', NOW()),
('warehouse.inbound.auto_approve_max_cents', '20000', '仓库入库小额免审单笔总成本上限（分，默认20000=¥200；免审自审留痕，成本未知不免审）', NOW()),
('warehouse.inbound.auto_approve_daily_max_cents', '50000', '仓库入库免审同提交人单日累计上限（分，默认50000=¥500，防拆单）', NOW()),
('ops.alert.super_admin_phone', '', 'P0告警回落超管手机号：值班表（ops.alert.oncall_roster）为空或无人当班时电话打此号；留空则不升级，请在运营台填写', NOW())
ON CONFLICT (config_key) DO NOTHING;

-- ── 仓库报损待审批单与设备侧同表（device/warehouse 恰好一边非空） ─────────
ALTER TABLE inventory_adjustment
    ADD COLUMN IF NOT EXISTS warehouse_id VARCHAR(64),
    ADD COLUMN IF NOT EXISTS bin_id BIGINT;

ALTER TABLE inventory_adjustment ALTER COLUMN device_id DROP NOT NULL;

DO $adjustment_location$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'inventory_adjustment'::regclass
          AND conname = 'ck_inventory_adjustment_location'
    ) THEN
        ALTER TABLE inventory_adjustment
            ADD CONSTRAINT ck_inventory_adjustment_location
            CHECK ((device_id IS NOT NULL) <> (warehouse_id IS NOT NULL));
    END IF;
END
$adjustment_location$;

COMMENT ON COLUMN inventory_adjustment.warehouse_id IS '仓库侧报损待审批单的仓库ID（与device_id恰好一边非空）';
COMMENT ON COLUMN inventory_adjustment.bin_id IS '仓库侧报损货位ID（可空）';

-- ── 仓库入库总成本快照（小额免审判定与日累计防拆） ────────────────────────
ALTER TABLE warehouse_inbound_adjustment
    ADD COLUMN IF NOT EXISTS total_cost_cents BIGINT;

COMMENT ON COLUMN warehouse_inbound_adjustment.total_cost_cents IS '入库总成本快照（分，单位成本×数量；成本未知为NULL，不参与小额免审）';

-- ── 盘亏审批定义说明同步新阈值（锚定旧文案） ──────────────────────────────
UPDATE approval_definition
   SET remark = '盘亏/仓库报损按原因分级：放宽档单笔成本>50000分或单日累计>200000分、严档>20000/50000分须审批，批准后才扣库存并写报损台账'
 WHERE biz_type = 'INVENTORY_LOSS_ADJUSTMENT'
   AND remark = '盘亏单笔成本>20000分或同操作人单日累计>50000分：审批通过后才扣库存并写报损台账';
