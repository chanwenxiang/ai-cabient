-- MIGRATION_KIND: backfill（仓库手工入库审批单建表 + WAREHOUSE_INBOUND 默认审批定义/字典项配置回填）
-- MIGRATION_REVIEWED: yes（2026-12-23 仓库其他入库/入库到货位改为审批后入库；同库存盘盈调整单口径 CB-017/CB-091/CB-090）
-- LOCK_RISK: low（仅新建表/索引与插入配置行，无大表改写）
-- ROLLBACK: 可逆——删除本次新建的 warehouse_inbound_adjustment 表及其索引，并移除本次新增的审批定义/节点/字典项配置行
-- TABLES: warehouse_inbound_adjustment（新建，业务表）, approval_definition/approval_node/sys_dict_data（各新增 1 行配置）
-- COMPETITOR_REF: CB-017, CB-091, CB-090
-- NOTES: 其他入库、入库到货位提交后只生成待审批单（PENDING），审批通过后才真正写仓库/货位库存；
--        驳回或未通过前库存不变，与盘盈调整单、采购入库同口径。

CREATE TABLE IF NOT EXISTS warehouse_inbound_adjustment (
    adjustment_id  BIGSERIAL PRIMARY KEY,
    doc_no         VARCHAR(64)  NOT NULL,
    kind           VARCHAR(32)  NOT NULL,
    warehouse_id   VARCHAR(64)  NOT NULL,
    bin_code       VARCHAR(64),
    request_id     VARCHAR(128),
    payload        TEXT         NOT NULL,
    payload_hash   VARCHAR(64)  NOT NULL,
    summary        TEXT,
    status         VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    submitter_id   BIGINT       NOT NULL,
    approver_id    BIGINT,
    approval_remark TEXT,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    finished_at    TIMESTAMPTZ
);

COMMENT ON TABLE warehouse_inbound_adjustment IS '仓库手工入库审批单：其他入库/入库到货位先落单，审批通过后才增加仓库/货位库存';
COMMENT ON COLUMN warehouse_inbound_adjustment.doc_no IS '审批单号，也是 approval_instance.biz_id（biz_type=WAREHOUSE_INBOUND）';
COMMENT ON COLUMN warehouse_inbound_adjustment.kind IS '入库类型：MANUAL_INBOUND=其他入库 / BIN_INBOUND=入库到货位';
COMMENT ON COLUMN warehouse_inbound_adjustment.payload IS '提交时的入库明细 JSON（审批通过后按此落账）';
COMMENT ON COLUMN warehouse_inbound_adjustment.payload_hash IS '明细 JSON 的 SHA-256；货位入库同仓同内容 PENDING 唯一约束用';
COMMENT ON COLUMN warehouse_inbound_adjustment.status IS 'PENDING / APPROVED / REJECTED';

CREATE UNIQUE INDEX IF NOT EXISTS uq_warehouse_inbound_adjustment_doc_no
    ON warehouse_inbound_adjustment (doc_no);
CREATE UNIQUE INDEX IF NOT EXISTS uq_warehouse_inbound_adjustment_request
    ON warehouse_inbound_adjustment (submitter_id, request_id)
    WHERE request_id IS NOT NULL;
-- 货位入库：同仓同内容只允许一张待审批单，DB 级防并发双单双倍入库
CREATE UNIQUE INDEX IF NOT EXISTS uq_warehouse_inbound_bin_pending
    ON warehouse_inbound_adjustment (kind, warehouse_id, payload_hash)
    WHERE kind = 'BIN_INBOUND' AND status = 'PENDING';
CREATE INDEX IF NOT EXISTS idx_warehouse_inbound_adjustment_warehouse_status
    ON warehouse_inbound_adjustment (warehouse_id, status);

INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('WAREHOUSE_INBOUND', '仓库手工入库审批', TRUE, TRUE,
        '其他入库/入库到货位：审批通过后才真正增加仓库/货位库存')
ON CONFLICT (biz_type) DO NOTHING;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule)
SELECT d.def_id, 1, '仓库入库审核', 'PERM', 'ops:warehouse:edit', 'ANY'
FROM approval_definition d
WHERE d.biz_type = 'WAREHOUSE_INBOUND'
  AND NOT EXISTS (
      SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1
  );

INSERT INTO sys_dict_data (dict_type, dict_value, dict_label, sort_order, status, remark)
SELECT 'approval_biz_type', 'WAREHOUSE_INBOUND', '仓库入库审批', 10, 'ACTIVE',
       'warehouse manual inbound approval'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_dict_data d
    WHERE d.dict_type = 'approval_biz_type' AND d.dict_value = 'WAREHOUSE_INBOUND'
);
