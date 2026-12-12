-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low（删旧索引 + 建表达式唯一索引，均非 CONCURRENTLY；warehouse_stocktake_line 线上 2 行，
--   锁窗口毫秒级；不改任何列、不写任何数据）
-- ROLLBACK: 可逆——
--   DROP INDEX IF EXISTS ux_stocktake_line_stk_sku_batch_bin_coalesced;
--   CREATE UNIQUE INDEX IF NOT EXISTS ux_stocktake_line_stk_sku_batch_bin
--       ON warehouse_stocktake_line (stocktake_id, sku_id, batch_no, bin_id);
--   （回滚即退回 V556 口径：未分配货位（bin_id NULL）的行重新失去防重）
-- TABLES: warehouse_stocktake_line（线上 2 行，bin_id 全 NULL）
-- COMPETITOR_REF: N/A（数据库约束修复，无对外业务语义变更）
-- NOTES: V556 当初为修「同批次 货位行 + 未分配余量行 撞唯一键」把唯一键放宽成
--   (stocktake_id, sku_id, batch_no, bin_id)，但 PG 唯一索引里 NULL 互不相等 ⇒
--   bin_id 为 NULL（未分配货位）的行**完全没有防重**，V556 留下一个洞。本迁移补上这个洞。
--
--   ① 修法：表达式唯一索引把 NULL 归一成一个不可能与真实货位冲突的哨兵值：
--        (stocktake_id, sku_id, batch_no, COALESCE(bin_id, -1))
--      哨兵安全性：bin_id 是 warehouse_bin 的 BIGSERIAL 主键（V161），序列值恒为正，
--      真实货位不可能是 -1 ⇒ 归一不会把「未分配行」与某个真实货位行误判成同键。
--      建单侧不受影响（源码核实）：WarehouseStocktakeService.createLocked（:130-153）对每个
--      库存行按货位各建一行 + 至多一行 bin_id NULL 的余量行，而 warehouse_inventory 有
--      UNIQUE (warehouse_id, sku_id, batch_no)（V26）⇒ 同一盘点单内同 sku+批次至多一条
--      NULL 行，新索引不会拦正常建单；「货位行 + 未分配余量行」共存（V556 修的场景）依然成立。
--   ② 删旧索引 ux_stocktake_line_stk_sku_batch_bin：它对 NULL bin 行无效，留着只会让人
--      误以为已有防重；新索引对非空 bin 行完全覆盖其语义（列序不同但键集相同）。
--      **V524 的 uk_warehouse_stocktake_line_bin（部分索引，WHERE bin_id IS NOT NULL）保持不动**
--      ——它现在与新索引语义重叠，属冗余但无害，刻意不在本迁移里删（不碰其他迁移的对象）。
--   ③ batch_no 口径（刻意保守）：warehouse_stocktake_line.batch_no 是 NOT NULL（V160；
--      V405 只放宽了 purchase_order_line.batch_no）⇒ 本表不存在 NULL 批次行，故**不**引入
--      COALESCE(batch_no,'')。若未来把本表 batch_no 改成可空，NULL 批次行会再次失去防重，
--      那时是否用 COALESCE(batch_no,'') 归一属**待业务确认**（归一会把「空串批次」与
--      「NULL 批次」判成同键，改变索引语义），本迁移不预先决定。
--
--   🔴 前置重复扫描（上线前必须先跑，命中即中止、不得直接迁移；本文件不会执行它）：
--      SELECT stocktake_id, sku_id, batch_no, COALESCE(bin_id, -1) AS bin_key, count(*)
--      FROM warehouse_stocktake_line
--      GROUP BY 1, 2, 3, 4
--      HAVING count(*) > 1;
--      命中重复必须先清账再迁移。本次线上 2 行 bin_id 全为 NULL、预期无重复；但本次**未连服务器
--      实跑**，任何环境应用本迁移前都必须先跑这段扫描，命中即中止（建唯一索引遇到重复会直接失败，
--      fail-closed、可见，不会静默丢行；本迁移也刻意不做自动去重——盘点明细是账实证据）。

DROP INDEX IF EXISTS ux_stocktake_line_stk_sku_batch_bin;

CREATE UNIQUE INDEX IF NOT EXISTS ux_stocktake_line_stk_sku_batch_bin_coalesced
    ON warehouse_stocktake_line (stocktake_id, sku_id, batch_no, COALESCE(bin_id, -1));
