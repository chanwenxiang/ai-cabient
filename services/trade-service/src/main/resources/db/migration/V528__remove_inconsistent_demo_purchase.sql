-- MIGRATION_KIND: backfill
-- COMPETITOR_REF: CB-009
-- MIGRATION_REVIEWED: yes（仅删除无收货分配/流水的 PO-DEMO-001 演示采购单，避免伪造收货来源）
-- LOCK_RISK: low（只命中固定演示 refNo，且必须无分配台账和收货流水）
-- TABLES: purchase_order_line, purchase_order

DELETE FROM purchase_order_line
WHERE purchase_order_id IN (
    SELECT po.purchase_order_id FROM purchase_order po
    WHERE po.ref_no = 'PO-DEMO-001'
      AND NOT EXISTS (SELECT 1 FROM purchase_receive_allocation a WHERE a.purchase_order_id = po.purchase_order_id)
      AND NOT EXISTS (
          SELECT 1 FROM warehouse_movement m
          WHERE m.ref_type = 'PURCHASE_ORDER' AND m.ref_id = po.purchase_order_id::text
      )
);

DELETE FROM purchase_order po
WHERE po.ref_no = 'PO-DEMO-001'
  AND NOT EXISTS (SELECT 1 FROM purchase_order_line WHERE purchase_order_id = po.purchase_order_id)
  AND NOT EXISTS (SELECT 1 FROM purchase_receive_allocation a WHERE a.purchase_order_id = po.purchase_order_id)
  AND NOT EXISTS (
      SELECT 1 FROM warehouse_movement m
      WHERE m.ref_type = 'PURCHASE_ORDER' AND m.ref_id = po.purchase_order_id::text
  );
