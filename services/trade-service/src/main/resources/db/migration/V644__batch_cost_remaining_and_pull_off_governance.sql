-- MIGRATION_KIND: backfill（批次实际成本余额列 + 下架治理列 + 报损成本可空，含幂等审批/字典配置回填）
-- MIGRATION_REVIEWED: yes（第10轮批次3逐文件审查：均为可空加列/放宽非空，低风险可重跑）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS 可空列，PG11+ 无全表重写；放宽非空仅改目录）
-- ROLLING_COMPAT: compatible（纯 additive：旧副本不读新列照常运行；新副本读新列，
--   须先执行本迁移再部署新副本。成本余额列 NULL=未知，旧副本写入的库存行保持未知语义，
--   不假 0；报损 cost_cents 放宽可空后旧副本仍写整数不受影响）
-- ROLLBACK: 可逆——新列保留不读即可回到旧口径；报损成本列保留可空不影响旧写入
-- TABLES: warehouse_inbound_line（+1列）, warehouse_inventory（+1列）,
--         device_sku_lot（+1列）, replenishment_task_line（+3列）, inventory_adjustment（+1列）,
--         inventory_write_off（cost_cents 放宽可空）,
--         approval_definition/approval_node/sys_dict_data（PULL_OFF 审批种子，幂等插入）
-- COMPETITOR_REF: N/A（内部库存成本口径与下架治理收口，非业务功能面）
-- NOTES:
--   · 批次实际成本：采购收货总成本（整数分）落 warehouse_inbound_line.total_cost_cents，
--     仓库/柜机批次行以 cost_remaining_cents 携带剩余成本，扣减按整数分精确分摊余数不丢；
--     NULL=成本未知（存量行/手工入库），估值显式未知、审批走严档，禁止回退售价或记 0。
--   · 下架治理：replenishment_task_line 记录责任方与库存去向（RETURN_WAREHOUSE 退仓 /
--     WRITE_OFF 报损）及退仓目标仓，下架不再无声消失。

ALTER TABLE warehouse_inbound_line
    ADD COLUMN IF NOT EXISTS total_cost_cents BIGINT;

COMMENT ON COLUMN warehouse_inbound_line.total_cost_cents IS '本行入库总成本（整数分，批次实际成本）；NULL=未知（手工入库/存量行）';

ALTER TABLE warehouse_inventory
    ADD COLUMN IF NOT EXISTS cost_remaining_cents BIGINT;

COMMENT ON COLUMN warehouse_inventory.cost_remaining_cents IS '该批次剩余库存成本（整数分）；NULL=未知，禁止按 0 估值';

ALTER TABLE device_sku_lot
    ADD COLUMN IF NOT EXISTS cost_remaining_cents BIGINT;

COMMENT ON COLUMN device_sku_lot.cost_remaining_cents IS '该批次剩余库存成本（整数分）；NULL=未知，禁止按 0 估值';

ALTER TABLE replenishment_task_line
    ADD COLUMN IF NOT EXISTS responsible_party VARCHAR(32),
    ADD COLUMN IF NOT EXISTS disposition VARCHAR(32),
    ADD COLUMN IF NOT EXISTS return_warehouse_id VARCHAR(64);

COMMENT ON COLUMN replenishment_task_line.responsible_party IS '下架责任方（MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED）；仅 PULL_OFF 行';
COMMENT ON COLUMN replenishment_task_line.disposition IS '下架库存去向：RETURN_WAREHOUSE 退仓 / WRITE_OFF 报损；仅 PULL_OFF 行';
COMMENT ON COLUMN replenishment_task_line.return_warehouse_id IS '下架退仓目标仓；disposition=RETURN_WAREHOUSE 时必填';

ALTER TABLE inventory_adjustment
    ADD COLUMN IF NOT EXISTS total_cost_cents BIGINT;

COMMENT ON COLUMN inventory_adjustment.total_cost_cents IS '本行调整总成本（整数分，批次实际成本精确分摊）；NULL=未知，cost_cents 为单位快照';

ALTER TABLE inventory_write_off
    ALTER COLUMN cost_cents DROP NOT NULL;

COMMENT ON COLUMN inventory_write_off.cost_cents IS '报损成本（整数分）；NULL=成本未知（显式标记，不假 0）';

-- 下架治理审批（与报损严档单笔阈值 ¥200 对齐：成本 >¥200 或成本未知走经理审批，
-- ≤¥200 带金额发起小额自过；禁自审，超管可转派）
INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('PULL_OFF', '柜机下架审批', TRUE, TRUE,
        '下架成本>¥200 或成本未知经理审核；≤¥200 带金额发起小额自过（禁自审）')
ON CONFLICT (biz_type) DO UPDATE SET no_self_approval = TRUE;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule, min_amount_cents)
SELECT d.def_id, 1, '经理审核', 'DEPT', 'MANAGER', 'ANY', 20001
FROM approval_definition d
WHERE d.biz_type = 'PULL_OFF'
  AND NOT EXISTS (SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1);

INSERT INTO sys_dict_data (dict_type, dict_value, dict_label, sort_order, status, remark)
SELECT 'approval_biz_type', 'PULL_OFF', '柜机下架', 12, 'ACTIVE',
       'device pull-off governance approval'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_dict_data d
    WHERE d.dict_type = 'approval_biz_type' AND d.dict_value = 'PULL_OFF'
);
