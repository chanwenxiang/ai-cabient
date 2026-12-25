-- MIGRATION_KIND: schema
-- 种类说明：feature（月结调整单待审批取消/作废：状态域扩 CANCELLED；部门软删 deleted_at）
-- MIGRATION_REVIEWED: yes（2026-12-25 删除/作废补齐：仅 MANUAL 人工单可取消，
--   REFUND/SUPPLEMENT 自动冲正单由服务层与触发器双重禁止取消；理由必填进双审计）
-- LOCK_RISK: low（小表改 CHECK 约束 + CREATE OR REPLACE 触发器函数，不改历史行）
-- ROLLING_COMPAT: breaking（状态 CHECK 扩 CANCELLED；尚无生产数据，
--   测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——CHECK 恢复三态（须先处理 CANCELLED 行）、DROP ops_department.deleted_at、触发器函数恢复
--   仅 APPROVED/REJECTED 终态版本（V529 原文）
-- TABLES: merchant_settlement_bill_adjustment (状态域 +CANCELLED), ops_department (+deleted_at)
-- COMPETITOR_REF: N/A（内部财务单据作废治理，无竞品功能面）
-- NOTES:
--   · CANCELLED 为终态：取消后不可再审批/再取消迁移（重复取消由服务层幂等返回，不落库）。
--   · 触发器仍禁止改业务字段与删除；PENDING 仅可迁往 APPROVED/REJECTED/CANCELLED，
--     且 CANCELLED 仅限 source_type='MANUAL'，自动冲正单不可取消。
--   · 汇总口径不变：仅 APPROVED 计入调整合计，CANCELLED 不计入也不计 pending。

DO $$
DECLARE
    c record;
BEGIN
    FOR c IN
        SELECT conname
          FROM pg_constraint
         WHERE conrelid = 'merchant_settlement_bill_adjustment'::regclass
           AND contype = 'c'
           AND pg_get_constraintdef(oid) LIKE '%status%'
           AND pg_get_constraintdef(oid) LIKE '%PENDING%'
    LOOP
        EXECUTE format('ALTER TABLE merchant_settlement_bill_adjustment DROP CONSTRAINT %I', c.conname);
    END LOOP;
END $$;

ALTER TABLE merchant_settlement_bill_adjustment
    ADD CONSTRAINT ck_settlement_bill_adjustment_status
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'));

CREATE OR REPLACE FUNCTION forbid_mutating_settlement_bill_adjustment() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'merchant_settlement_bill_adjustment is append-only';
    END IF;
    IF TG_OP = 'UPDATE' THEN
        -- IS DISTINCT FROM 全字段（2026-12-25 审查）：<> 对 NULL 比较结果为 NULL
        -- 不触发异常，可空业务字段（source_id/reason 等）可被改成/改自 NULL 绕过不可变约束。
        IF NEW.bill_no IS DISTINCT FROM OLD.bill_no
           OR NEW.merchant_id IS DISTINCT FROM OLD.merchant_id
           OR NEW.period_month IS DISTINCT FROM OLD.period_month
           OR NEW.adjustment_no IS DISTINCT FROM OLD.adjustment_no
           OR NEW.idempotency_key IS DISTINCT FROM OLD.idempotency_key
           OR NEW.source_type IS DISTINCT FROM OLD.source_type
           OR NEW.source_id IS DISTINCT FROM OLD.source_id
           OR NEW.gross_delta_cents IS DISTINCT FROM OLD.gross_delta_cents
           OR NEW.platform_delta_cents IS DISTINCT FROM OLD.platform_delta_cents
           OR NEW.merchant_delta_cents IS DISTINCT FROM OLD.merchant_delta_cents
           OR NEW.reason IS DISTINCT FROM OLD.reason
           OR NEW.requested_by IS DISTINCT FROM OLD.requested_by
           OR NEW.request_remark IS DISTINCT FROM OLD.request_remark
           OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
            RAISE EXCEPTION 'settlement bill adjustment business fields are immutable';
        END IF;
        IF OLD.status <> 'PENDING'
           OR NEW.status NOT IN ('APPROVED', 'REJECTED', 'CANCELLED')
           OR NEW.reviewed_by IS NULL OR NEW.reviewed_at IS NULL THEN
            RAISE EXCEPTION 'only a pending adjustment may be reviewed or cancelled once';
        END IF;
        IF NEW.status = 'CANCELLED' AND OLD.source_type IS DISTINCT FROM 'MANUAL' THEN
            RAISE EXCEPTION 'only a manual adjustment may be cancelled';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- 部门软删：deleted_at 非空=已删除（服务层同步 status=INACTIVE，状态域/字典族不扩 DELETED，
-- 避开 chk_ops_department_status 与 active_inactive_status 字典族三方对齐）。
ALTER TABLE ops_department
    ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;
