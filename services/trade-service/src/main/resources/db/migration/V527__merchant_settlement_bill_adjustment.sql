-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-020
-- MIGRATION_REVIEWED: yes（不可变调整单引用原 CONFIRMED 月结；审批前不计入汇总）
-- LOCK_RISK: low（新建表/索引/触发器与审批种子，不修改历史月结行）
-- TABLES: merchant_settlement_bill_adjustment, merchant_settlement_bill_adjustment_audit, approval_definition, approval_node
-- NOTES: 正负金额均以分为单位；业务字段与删除由数据库触发器禁止，审批仅允许 PENDING 到终态。

CREATE TABLE merchant_settlement_bill_adjustment (
    adjustment_id BIGSERIAL PRIMARY KEY,
    bill_no VARCHAR(64) NOT NULL,
    merchant_id VARCHAR(64) NOT NULL,
    period_month DATE NOT NULL,
    adjustment_no VARCHAR(64) NOT NULL UNIQUE,
    idempotency_key VARCHAR(160) NOT NULL,
    source_type VARCHAR(32) NOT NULL,
    source_id VARCHAR(160) NOT NULL,
    gross_delta_cents BIGINT NOT NULL,
    platform_delta_cents BIGINT NOT NULL,
    merchant_delta_cents BIGINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    requested_by BIGINT,
    request_remark VARCHAR(500),
    reviewed_by BIGINT,
    review_remark VARCHAR(500),
    reviewed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    FOREIGN KEY (merchant_id, period_month)
        REFERENCES merchant_settlement_bill(merchant_id, period_month),
    UNIQUE (merchant_id, idempotency_key),
    CHECK (gross_delta_cents = platform_delta_cents + merchant_delta_cents),
    CHECK (gross_delta_cents <> 0 OR platform_delta_cents <> 0 OR merchant_delta_cents <> 0),
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED'))
);

CREATE INDEX idx_settlement_bill_adjustment_bill
    ON merchant_settlement_bill_adjustment (bill_no, created_at);
CREATE INDEX idx_settlement_bill_adjustment_summary
    ON merchant_settlement_bill_adjustment (merchant_id, period_month, status);

CREATE TABLE merchant_settlement_bill_adjustment_audit (
    audit_id BIGSERIAL PRIMARY KEY,
    adjustment_id BIGINT NOT NULL REFERENCES merchant_settlement_bill_adjustment(adjustment_id),
    action VARCHAR(32) NOT NULL,
    operator_id BIGINT,
    detail VARCHAR(1000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_settlement_bill_adjustment_audit
    ON merchant_settlement_bill_adjustment_audit (adjustment_id, audit_id);

CREATE FUNCTION forbid_mutating_settlement_bill_adjustment() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'merchant_settlement_bill_adjustment is append-only';
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF NEW.bill_no <> OLD.bill_no OR NEW.merchant_id <> OLD.merchant_id
           OR NEW.period_month <> OLD.period_month OR NEW.adjustment_no <> OLD.adjustment_no
           OR NEW.idempotency_key <> OLD.idempotency_key OR NEW.source_type <> OLD.source_type
           OR NEW.source_id <> OLD.source_id OR NEW.gross_delta_cents <> OLD.gross_delta_cents
           OR NEW.platform_delta_cents <> OLD.platform_delta_cents
           OR NEW.merchant_delta_cents <> OLD.merchant_delta_cents OR NEW.reason <> OLD.reason
           OR NEW.requested_by IS DISTINCT FROM OLD.requested_by
           OR NEW.request_remark IS DISTINCT FROM OLD.request_remark
           OR NEW.created_at <> OLD.created_at THEN
            RAISE EXCEPTION 'settlement bill adjustment business fields are immutable';
        END IF;
        IF OLD.status <> 'PENDING' OR NEW.status NOT IN ('APPROVED', 'REJECTED')
           OR NEW.reviewed_by IS NULL OR NEW.reviewed_at IS NULL THEN
            RAISE EXCEPTION 'only a pending adjustment may be reviewed once';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_settlement_bill_adjustment_immutable
BEFORE UPDATE OR DELETE ON merchant_settlement_bill_adjustment
FOR EACH ROW EXECUTE FUNCTION forbid_mutating_settlement_bill_adjustment();

CREATE FUNCTION forbid_mutating_settlement_bill_adjustment_audit() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'merchant_settlement_bill_adjustment_audit is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_settlement_bill_adjustment_audit_append_only
BEFORE UPDATE OR DELETE ON merchant_settlement_bill_adjustment_audit
FOR EACH ROW EXECUTE FUNCTION forbid_mutating_settlement_bill_adjustment_audit();

INSERT INTO approval_definition (biz_type, def_name, enabled, remark)
VALUES ('SETTLEMENT_BILL_ADJUSTMENT', '月结调整单审批', TRUE,
        '财务审核后纳入原 CONFIRMED 月结汇总，原账单与调整业务字段不可变')
ON CONFLICT (biz_type) DO UPDATE SET enabled = TRUE;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule)
SELECT d.def_id, 1, '财务复核', 'PERM', 'ops:merchant-withdraw:review', 'ANY'
FROM approval_definition d
WHERE d.biz_type = 'SETTLEMENT_BILL_ADJUSTMENT'
  AND NOT EXISTS (SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1);

COMMENT ON TABLE merchant_settlement_bill_adjustment IS 'MA-487：已确认商户月结的不可变调整/冲正单，审批通过才计入汇总';
COMMENT ON TABLE merchant_settlement_bill_adjustment_audit IS 'MA-487：调整单追加式审计，不允许更新或删除';
