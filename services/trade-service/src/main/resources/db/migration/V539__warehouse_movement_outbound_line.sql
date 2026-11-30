-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-009, CB-016
-- MIGRATION_REVIEWED: yes（出库流水持久化行身份，跨期作废才能精确归属到原柜机）
-- LOCK_RISK: low（仅加可空列，不回填历史行；新写入由应用层携带 outbound_line_id）
-- TABLES: warehouse_movement
-- NOTES: 历史 OUTBOUND_SHIP/OUTBOUND_CANCEL 只有 outboundId+sku+batch，月结下钻在多设备同键时
--         只能按数量分摊；本期作废上期发运行时会把作废量错分到另一台柜机。新增 outbound_line_id
--         作为精确归属分量；历史 NULL 继续走既有数量分摊，新流水写死对应 warehouse_outbound_line.line_id。

ALTER TABLE warehouse_movement
    ADD COLUMN IF NOT EXISTS outbound_line_id BIGINT;

COMMENT ON COLUMN warehouse_movement.outbound_line_id IS
    '出库流水对应的 warehouse_outbound_line.line_id；NULL=历史流水或无行身份，月结按数量兜底分摊';
