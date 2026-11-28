-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-091
-- MIGRATION_REVIEWED: yes（货位全链路位置账；历史 NULL 只读，新过账必须显式货位）
-- LOCK_RISK: low（仅新增可空列与索引，不回写历史行）
-- TABLES: purchase_return_line, warehouse_transfer_line, warehouse_stocktake_line, warehouse_movement, inventory_write_off
-- NOTES: 退货/调拨/盘点/报损记录来源或目标货位，库存流水保留货位痕迹。

ALTER TABLE purchase_return_line
  ADD COLUMN IF NOT EXISTS source_allocation_id BIGINT REFERENCES purchase_receive_allocation(allocation_id),
  ADD COLUMN IF NOT EXISTS source_bin_id BIGINT REFERENCES warehouse_bin(bin_id);

ALTER TABLE warehouse_transfer_line
  ADD COLUMN IF NOT EXISTS from_bin_id BIGINT REFERENCES warehouse_bin(bin_id),
  ADD COLUMN IF NOT EXISTS to_bin_id BIGINT REFERENCES warehouse_bin(bin_id);

ALTER TABLE warehouse_stocktake_line
  ADD COLUMN IF NOT EXISTS bin_id BIGINT REFERENCES warehouse_bin(bin_id);

CREATE UNIQUE INDEX IF NOT EXISTS uk_warehouse_stocktake_line_bin
  ON warehouse_stocktake_line (stocktake_id, bin_id, sku_id, batch_no)
  WHERE bin_id IS NOT NULL;

ALTER TABLE warehouse_movement
  ADD COLUMN IF NOT EXISTS bin_id BIGINT REFERENCES warehouse_bin(bin_id);

ALTER TABLE inventory_write_off
  ADD COLUMN IF NOT EXISTS bin_id BIGINT REFERENCES warehouse_bin(bin_id);
