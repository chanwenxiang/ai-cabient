-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-009
-- MIGRATION_REVIEWED: yes（库存数量不得为负；应用层 Math.addExact 负责把溢出转 400，数据库约束兜底）
-- LOCK_RISK: low（NOT VALID 约束只拦截新写入，不回扫历史行）
-- TABLES: warehouse_inventory, warehouse_bin_stock
-- NOTES: 修复手工/货位入库 int 溢出可写入负库存。应用层先做 Math.addExact 并返回 400；
--         数据库追加 quantity >= 0 的 NOT VALID CHECK，既有历史行不阻塞升级，新写入双重兜底。

ALTER TABLE warehouse_inventory
    ADD CONSTRAINT chk_warehouse_inventory_quantity_nonnegative
    CHECK (quantity >= 0) NOT VALID;

ALTER TABLE warehouse_bin_stock
    ADD CONSTRAINT chk_warehouse_bin_stock_quantity_nonnegative
    CHECK (quantity >= 0) NOT VALID;

COMMENT ON COLUMN warehouse_inventory.quantity IS '仓库批次库存数量（分拣/仓储单位件数），不得为负';
COMMENT ON COLUMN warehouse_bin_stock.quantity IS '货位库存数量，不得为负';
