-- MIGRATION_KIND: backfill（cabinet_order_line 新增品类快照列并回填存量行）
-- MIGRATION_REVIEWED: yes（2026-12-29 品类历史归属修复：销售报表品类维
--   此前按 sku_catalog.category 当前值归并，SKU 改品类后历史订单行随之
--   改归新品类，历史报表不可复现；商户维已按订单快照修，品类维缺订单行
--   快照列。本迁移加 category_snapshot 列，落单双写下单时品类，报表改读
--   快照、COALESCE 回退当前品类）
-- LOCK_RISK: medium（ADD COLUMN 可空无默认值仅改元数据、瞬时完成；随后
--   全表 UPDATE 回填持 cabinet_order_line 行锁并产生 WAL，订单行量大时
--   建议低峰部署。回填只写新增列，不阻塞读）
-- ROLLING_COMPAT: compatible（新列可空：旧副本不写该列、落单不受影响，
--   其新行 category_snapshot 为 NULL，报表 COALESCE 回退 sku_catalog
--   当前品类，与修复前口径一致；新副本读快照优先。滚动窗口内新旧副本
--   并存不报错，窗口期新行品类归属为当前品类口径，属可接受降级）
-- ROLLBACK: 可逆——ALTER TABLE cabinet_order_line DROP COLUMN IF EXISTS
--   category_snapshot；回滚后报表须同步回退到按当前品类归并的旧 SQL，
--   快照数据随列丢失（历史归属再次不可考），无金额/订单数据丢失
-- TABLES: cabinet_order_line（新增 1 列并回填）；sku_catalog（只读回填源）
-- COMPETITOR_REF: 不适用（订单行维度快照为内部报表归属建模，无竞品功能面对应）
-- NOTES:
--   · 号段：2026-12-29 落码时现有最大号 V661（批量退款 reasonCode 并行
--     lane 已占），本脚本取 V662；提交前父代理再核最大号，若被占则整体
--     顺延并同步改本注释与代码注释中的 V662 字样。
--   · 存量回填口径：历史真实品类不可考（此前无快照），回填为迁移时
--     sku_catalog.category 当前值，含已逻辑删除的目录行（下单时品类本应
--     被快照，目录后删不应让历史行落「未分类」）；目录行已物理缺失或
--     category 为空的行保持 NULL，报表回退后归「未分类」。回填后 SKU 再
--     改品类不再影响存量行归属。
--   · category_snapshot 存 category_code 字典原始值（与 sku_catalog.category
--     同域），报表字典翻标签逻辑不变；不快照 category_id（报表未用）。
--   · 金额列不动，仍为整数分；不改 status 值域/CHECK，不登记
--     check-status-enum-parity 迁移清单。

ALTER TABLE cabinet_order_line
    ADD COLUMN IF NOT EXISTS category_snapshot VARCHAR(128);

COMMENT ON COLUMN cabinet_order_line.category_snapshot IS
    '下单时 SKU 品类快照（category_code 原始值，V662）；NULL=存量未回填/目录缺失，报表回退当前品类';

UPDATE cabinet_order_line l
SET category_snapshot = cat.category
FROM sku_catalog cat
WHERE cat.sku_id = l.sku_id
  AND l.category_snapshot IS NULL
  AND cat.category IS NOT NULL
  AND TRIM(cat.category) <> '';
