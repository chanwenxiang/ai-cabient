-- 2026-12-08 真机验收实锤（4.8 盘点 API 测试）：同批次「货位分配（bin 行）+ 未分配余量（bin_id NULL 行）」
-- 是 createLocked 的正常产物（inventory 有量而 bin_stock 只覆盖部分时，余量落一条 bin_id NULL 行），
-- 但旧唯一键 (stocktake_id, sku_id, batch_no) 不含 bin_id ⇒ 两行必然撞键，商户端建盘点单 409 不可用。
-- 新唯一键补 bin_id：PG 唯一索引对 NULL 不去重 ⇒ NULL（未分配）与货位行共存；
-- 同 (stocktake, sku, batch, bin) 的真重复仍被拒。存量无重复行（已核验）。
-- 旧唯一键 (stocktake_id, sku_id, batch_no) 是**唯一约束**（不是裸索引）：
-- PG 拒绝 DROP INDEX（"cannot drop index ... because constraint ... depends on it"），
-- 必须先 DROP CONSTRAINT（约束同名），约束自带的索引随之消失；两步都用 IF EXISTS 保幂等。
ALTER TABLE warehouse_stocktake_line
    DROP CONSTRAINT IF EXISTS warehouse_stocktake_line_stocktake_id_sku_id_batch_no_key;
DROP INDEX IF EXISTS warehouse_stocktake_line_stocktake_id_sku_id_batch_no_key;
CREATE UNIQUE INDEX ux_stocktake_line_stk_sku_batch_bin
    ON warehouse_stocktake_line (stocktake_id, sku_id, batch_no, bin_id);
