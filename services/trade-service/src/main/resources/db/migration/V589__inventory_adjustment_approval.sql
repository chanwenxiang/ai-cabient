-- MIGRATION_KIND: backfill（库存盘盈调整单建表 + INVENTORY_ADJUSTMENT 默认审批定义/字典项配置回填）
-- MIGRATION_REVIEWED: yes（2026-12-23 混合模式落地：盘点盘盈/后台正向调库必须提交调整单并经审批；对照 CB-017/CB-091/CB-090）
-- LOCK_RISK: low（仅新建表/索引与插入配置行，无大表改写）
-- ROLLBACK: 可逆——删除本次新建的 inventory_adjustment 表及其索引，并移除本次新增的审批定义/节点/字典项配置行
-- TABLES: inventory_adjustment（新建，业务表）, approval_definition/approval_node/sys_dict_data（各新增 1 行配置）
-- COMPETITOR_REF: CB-017, CB-091, CB-090
-- NOTES: 混合模式——采购/调拨入库、原单退款回库可售；盘点盘盈、后台正向调库必须提交盘盈调整单，
--        经审批通过后才生成盘盈凭据批次并入可售库存；盘亏/减库存仍即时走 FEFO 报损。

CREATE TABLE IF NOT EXISTS inventory_adjustment (
    adjustment_id   BIGSERIAL PRIMARY KEY,
    doc_no          VARCHAR(64)  NOT NULL,
    device_id       VARCHAR(64)  NOT NULL,
    sku_id          VARCHAR(64)  NOT NULL,
    quantity_before INT          NOT NULL CHECK (quantity_before >= 0),
    counted_quantity INT         NOT NULL CHECK (counted_quantity >= 0),
    delta           INT          NOT NULL CHECK (delta > 0),
    source          VARCHAR(32)  NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    reason          TEXT,
    evidence_url    TEXT,
    cost_cents      INT,
    batch_no        VARCHAR(64),
    submitter_id    BIGINT       NOT NULL,
    approver_id     BIGINT,
    approval_remark TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    finished_at     TIMESTAMPTZ,
    CONSTRAINT uq_inventory_adjustment_doc_sku UNIQUE (doc_no, sku_id)
);

COMMENT ON TABLE inventory_adjustment IS '库存盘盈调整单：盘点盘盈/后台正向调库先落单，审批通过后生成盘盈凭据批次入可售库存';
COMMENT ON COLUMN inventory_adjustment.doc_no IS '调整单号，也是 approval_instance.biz_id（biz_type=INVENTORY_ADJUSTMENT）';
COMMENT ON COLUMN inventory_adjustment.delta IS '本次申请增加的库存数量（恒 > 0；盘亏/减库存不走本表）';
COMMENT ON COLUMN inventory_adjustment.source IS '来源：MERCHANT_STOCKTAKE / OPS_STOCKTAKE / ADMIN_INVENTORY';
COMMENT ON COLUMN inventory_adjustment.status IS 'PENDING / APPROVED / REJECTED';
COMMENT ON COLUMN inventory_adjustment.cost_cents IS '提交时快照的商品单位成本（分）';
COMMENT ON COLUMN inventory_adjustment.batch_no IS '审批通过后生成的盘盈凭据批次号';

CREATE INDEX IF NOT EXISTS idx_inventory_adjustment_doc_no
    ON inventory_adjustment (doc_no);
CREATE INDEX IF NOT EXISTS idx_inventory_adjustment_device_sku_status
    ON inventory_adjustment (device_id, sku_id, status);
-- 同一柜×商品同时只允许一张待审批盘盈调整单，防止重复提交叠加盘盈
CREATE UNIQUE INDEX IF NOT EXISTS uk_inventory_adjustment_pending_sku
    ON inventory_adjustment (device_id, sku_id)
    WHERE status = 'PENDING';

INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('INVENTORY_ADJUSTMENT', '库存盘盈调整审批', TRUE, TRUE,
        '盘点盘盈/后台正向调库：审批通过后生成盘盈凭据并入可售库存')
ON CONFLICT (biz_type) DO NOTHING;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule)
SELECT d.def_id, 1, '库存调整审核', 'PERM', 'ops:replenishment:edit', 'ANY'
FROM approval_definition d
WHERE d.biz_type = 'INVENTORY_ADJUSTMENT'
  AND NOT EXISTS (
      SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1
  );

INSERT INTO sys_dict_data (dict_type, dict_value, dict_label, sort_order, status, remark)
SELECT 'approval_biz_type', 'INVENTORY_ADJUSTMENT', '库存盘盈调整', 9, 'ACTIVE',
       'cabinet inventory gain adjustment'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_dict_data d
    WHERE d.dict_type = 'approval_biz_type' AND d.dict_value = 'INVENTORY_ADJUSTMENT'
);
