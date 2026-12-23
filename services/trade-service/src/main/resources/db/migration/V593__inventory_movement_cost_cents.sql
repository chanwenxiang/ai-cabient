-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-23 审查 S-07：盘盈成本按快照价入库存流水，仅新增可空列）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS 无默认值，PG 只改元数据）
-- ROLLBACK: 可逆——删除本次新增列 cost_cents（不影响存量列）
-- TABLES: inventory_movement（+1 列，ADD COLUMN 无默认值）
-- COMPETITOR_REF: CB-017
-- NOTES: S-07——盘盈调整单的 cost_cents 是提交时的单位成本快照（分/支），审批通过落 RESTOCK 流水
--        时未带金额。本列记录流水成本金额（分）：盘盈 = 单位成本快照 × 盘盈数量（与报损 cost_cents
--        同为金额口径），其余历史流水保持 NULL（不回溯编造）。

ALTER TABLE inventory_movement ADD COLUMN IF NOT EXISTS cost_cents INT;

COMMENT ON COLUMN inventory_movement.cost_cents IS '成本金额（分）：盘盈入库=调整单单位成本快照×数量，其余流水 NULL';
