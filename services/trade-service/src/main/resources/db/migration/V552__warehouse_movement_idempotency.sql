-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low-to-medium（CREATE UNIQUE INDEX 需全表验证扫描；warehouse_movement 当前体量小
--   （dev/UAT 均为个位数行）。生产应用前必须先跑下方「前置重复扫描」，命中重复先清账再迁移
--   ——同 V550 的前置巡检纪律。ADD COLUMN 仅元数据变更，无重写。）
-- ROLLBACK: 可逆——DROP INDEX IF EXISTS uk_wh_movement_ref_business;
--   ALTER TABLE warehouse_movement DROP COLUMN IF EXISTS idempotency_key;
-- TABLES: warehouse_movement
-- COMPETITOR_REF: N/A（仓库流水防重，无对外业务语义变更）
-- NOTES: §11#80（CODE_REVIEW_2026-12，2026-12-06）——warehouse_movement 无幂等键：
--   V34 建表无任何唯一约束，WarehouseService.recordWarehouseMovement 无防重，
--   三个库存原语（收货 receivePurchaseStock / 盘点过账 adjustStocktake / 批次变动 binStockChange，
--   报告定位 WarehouseService.java:292/356/423/1754）重放即重复记账；而
--   「期初+Σ流水=余额」巡检因两侧同步重复而恒自洽，无法发现。
--
--   本迁移做两件事：
--   1) 加 idempotency_key VARCHAR(128)（可空，历史行 NULL）——应用层显式幂等键载体，
--      语义对齐 payment_operation.idempotency_key（V34）。
--      🔴 应用层防重（写键 + ON CONFLICT DO NOTHING / 查重早退）**等主会话接入**：
--      WarehouseService / WarehouseStocktakeService / InventoryOpsService 本批禁改
--      （主会话并行区）。接入前本列恒为 NULL，防重仅靠下方唯一索引兜底重放。
--   2) 业务组合部分唯一索引（仅对 ref_id 非空 = 可归因重放生效）：
--        (ref_type, ref_id, bin_id, sku_id, batch_no, movement_type)
--      ⚠️ 已知语义边界：batch_no 可空，PG 唯一索引 NULL ≠ NULL ⇒ batch_no 为 NULL 的
--      同键重放不会被本索引拦住（与 V524 uk_warehouse_stocktake_line_bin 的 NULL 处理
--      同口径）；若要覆盖 NULL 批次，改用 COALESCE(batch_no,'') 表达式索引，
--      需业务确认后另批落地。
--
--   前置重复扫描（生产应用本迁移前必跑，命中即先清账再迁移）：
--      SELECT ref_type, ref_id, bin_id, sku_id, batch_no, movement_type, count(*)
--      FROM warehouse_movement WHERE ref_id IS NOT NULL
--      GROUP BY 1,2,3,4,5,6 HAVING count(*) > 1;

ALTER TABLE warehouse_movement
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(128);

COMMENT ON COLUMN warehouse_movement.idempotency_key IS
    '库存流水幂等键（§11#80）：库存原语重放防重的显式载体；NULL=历史行或应用层尚未接入';

CREATE UNIQUE INDEX IF NOT EXISTS uk_wh_movement_ref_business
    ON warehouse_movement (ref_type, ref_id, bin_id, sku_id, batch_no, movement_type)
    WHERE ref_id IS NOT NULL;
