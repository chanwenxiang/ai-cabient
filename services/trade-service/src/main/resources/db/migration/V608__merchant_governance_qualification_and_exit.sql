-- MIGRATION_KIND: backfill
-- 种类说明：schema+data（含存量回填/配置写入，按 backfill 显式声明）
-- NUMBERING: 原 V604 与 device_lifecycle/invoice 两份撞号，2026-12-24 收口改 V608（V604 留给 device_lifecycle_task_due_recall）
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查第二轮拍板：商户退出四步清算 + 入驻资质审核状态机）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值，PG 11+ 只改元数据；存量 UPDATE 为全表小表更新；新表为空表建索引）
-- ROLLBACK: 可逆——删除 merchant 新增列与 merchant_debt_recovery 表；但已发生的退出冻结（status=INACTIVE）
--           与欠款追偿记录回滚后丢失，须先人工导出 merchant_debt_recovery 并恢复商户 status 再回滚。
-- COMPETITOR_REF: CB-007,CB-020
-- TABLES: merchant（+资质审核 5 列 + 退出清算 11 列）, merchant_debt_recovery（新表）
-- NOTES: 资质：qualification_status ∈ PENDING/APPROVED/REJECTED。存量商户一律置 PENDING，
--        qualification_grace_until = 迁移时点 + 30 天（宽限期内可提现并告警，见 WithdrawEligibilityService）；
--        迁移后新建商户 grace 为 NULL，无宽限，须审核通过后方可提现。
--        退出：exit_status ∈ NONE/EXIT_FROZEN/EXIT_OBSERVING/EXIT_SETTLED/EXIT_COMPLETED，
--        每步 CAS 推进（MerchantGovernanceService）；冻结步同时把 status 置 INACTIVE，
--        消费者开门校验（DeviceValidationService.ensureMerchantActiveForShopping）据此拒绝新开门。
--        净额 = 钱包 balance_cents（含 frozen，结算时 frozen 须为 0）+ HELD 押金 balance_cents 合计；
--        负净额在 merchant_debt_recovery 挂 OPEN 追偿记录，(merchant_id, source) 唯一保幂等。
--        金额一律整数分（*_cents）。

ALTER TABLE merchant
    ADD COLUMN IF NOT EXISTS qualification_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    ADD COLUMN IF NOT EXISTS qualification_reviewer_id BIGINT,
    ADD COLUMN IF NOT EXISTS qualification_reviewed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS qualification_reject_reason VARCHAR(512),
    ADD COLUMN IF NOT EXISTS qualification_grace_until TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS exit_status VARCHAR(32) NOT NULL DEFAULT 'NONE',
    ADD COLUMN IF NOT EXISTS exit_operator_id BIGINT,
    ADD COLUMN IF NOT EXISTS exit_frozen_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS exit_observation_ends_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS exit_settled_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS exit_completed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS exit_wallet_balance_cents BIGINT,
    ADD COLUMN IF NOT EXISTS exit_wallet_frozen_cents BIGINT,
    ADD COLUMN IF NOT EXISTS exit_deposit_balance_cents BIGINT,
    ADD COLUMN IF NOT EXISTS exit_net_cents BIGINT,
    ADD COLUMN IF NOT EXISTS exit_debt_cents BIGINT NOT NULL DEFAULT 0;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_merchant_qualification_status') THEN
        ALTER TABLE merchant
            ADD CONSTRAINT ck_merchant_qualification_status
            CHECK (qualification_status IN ('PENDING', 'APPROVED', 'REJECTED'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_merchant_exit_status') THEN
        ALTER TABLE merchant
            ADD CONSTRAINT ck_merchant_exit_status
            CHECK (exit_status IN ('NONE', 'EXIT_FROZEN', 'EXIT_OBSERVING', 'EXIT_SETTLED', 'EXIT_COMPLETED'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_merchant_exit_debt_nonneg') THEN
        ALTER TABLE merchant
            ADD CONSTRAINT ck_merchant_exit_debt_nonneg CHECK (exit_debt_cents >= 0);
    END IF;
END $$;

-- 存量商户：置待审 + 30 天宽限（宽限起算迁移时点）。仅回填 grace 为空的行，重复执行不顺延宽限。
UPDATE merchant
SET qualification_status = 'PENDING',
    qualification_grace_until = now() + INTERVAL '30 days'
WHERE qualification_grace_until IS NULL
  AND qualification_status = 'PENDING'
  AND qualification_reviewed_at IS NULL;

CREATE TABLE IF NOT EXISTS merchant_debt_recovery (
    debt_id BIGSERIAL PRIMARY KEY,
    merchant_id VARCHAR(64) NOT NULL,
    source VARCHAR(32) NOT NULL DEFAULT 'EXIT_SETTLEMENT',
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RECOVERED', 'WRITTEN_OFF')),
    net_cents BIGINT,
    wallet_balance_cents BIGINT,
    deposit_balance_cents BIGINT,
    created_by BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_merchant_debt_recovery_merchant_source UNIQUE (merchant_id, source)
);

CREATE INDEX IF NOT EXISTS idx_merchant_debt_recovery_status
    ON merchant_debt_recovery (status, merchant_id);
