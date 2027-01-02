-- MIGRATION_KIND: schema（inventory_adjustment 增加盘盈待核效期标记列 + 回填存量 BLOCKED 盘盈行 + 部分索引）
-- MIGRATION_REVIEWED: yes（盘点闭环补充小批：盘盈审批/免审后入 BLOCKED 待核效期与直接可售此前只能靠
--   批次状态反推，后台「已批盘盈待核效期」列表把已可售小额免审行也当成待核；本迁移补显式判据列，
--   旧行按 device_sku_lot.status='BLOCKED' 精确回填，不猜测）
-- LOCK_RISK: low（inventory_adjustment 为中小表；ADD COLUMN 带常量默认值在 PG11+ 不重写表；
--   回填仅扫描已批盘盈行并按 (device_id,sku_id,batch_no) 关联批次表，量级小；建部分索引持 SHARE 锁）
-- ROLLING_COMPAT: compatible（新列有默认值 FALSE，旧副本忽略该列照常读写；新副本写该列不影响旧副本；
--   回填只更新存量已批盘盈行标记，不改数量/状态/金额；滚动窗口内新副本写入的标记旧副本不读，部署后恢复）
-- ROLLBACK: 可逆——删除部分索引 idx_inventory_adjustment_expiry_pending，
--   再移除 inventory_adjustment 新增列 expiry_pending_verify；
--   回滚后后台待核效期列表退回按「已批且未核验」粗判（会把已可售行误列，不影响库存与批次状态）
-- TABLES: inventory_adjustment（+1 列 +1 部分索引）
-- COMPETITOR_REF: CB-009, CB-017, CB-091（沿用盘点差异/损耗对象化与效期核实口径；本迁移只补显式判据列，
--   无新业务能力面）
-- NOTES:
--   · expiry_pending_verify=true 仅表示「盘盈已审批/免审落批次，但批次因未录效期或效期不可售而入 BLOCKED，
--     待运营核实实际效期后放行」；放行时置 FALSE 并写 expiry_verified_at。
--   · 存量回填只认批次表实际 BLOCKED 状态，避免把已可售的小额免审盘盈误标为待核。
--   · 本迁移不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单。

ALTER TABLE inventory_adjustment
    ADD COLUMN IF NOT EXISTS expiry_pending_verify BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN inventory_adjustment.expiry_pending_verify IS
    'V690 盘盈待核效期标记：true=已批盘盈批次因未录/不可售效期入 BLOCKED，待核实实际效期放行；放行后置 FALSE';

UPDATE inventory_adjustment ia
SET expiry_pending_verify = TRUE
WHERE ia.status = 'APPROVED'
  AND ia.delta > 0
  AND ia.expiry_verified_at IS NULL
  AND ia.batch_no IS NOT NULL
  AND ia.device_id IS NOT NULL
  AND EXISTS (
      SELECT 1 FROM device_sku_lot l
      WHERE l.device_id = ia.device_id
        AND l.sku_id = ia.sku_id
        AND l.batch_no = ia.batch_no
        AND l.status = 'BLOCKED'
  );

CREATE INDEX IF NOT EXISTS idx_inventory_adjustment_expiry_pending
    ON inventory_adjustment (adjustment_id)
    WHERE expiry_pending_verify = TRUE;
