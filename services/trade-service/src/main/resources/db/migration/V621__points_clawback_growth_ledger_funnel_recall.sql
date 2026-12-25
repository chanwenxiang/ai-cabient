-- MIGRATION_KIND: backfill
-- 种类说明：schema（积分待扣/兑换批次溯源/增长成本台账/召回对照组骨架）（含存量回填/配置写入，按 backfill 显式声明）
-- MIGRATION_REVIEWED: yes（2026-12-24 第五轮路C拍板：积分封堵负债+增长台账+漏斗召回骨架）
-- LOCK_RISK: low（既有表加可空/常量默认值列；新表新建；user_coupon status CHECK 若存在则重建含 FROZEN，
--             需短暂 ACCESS EXCLUSIVE 于 user_coupon 业务小表）
-- ROLLING_COMPAT: breaking（动态DROP CONSTRAINT用户券CHECK；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——DROP 本次新表、删 member.pending_clawback_points 与 user_coupon 冻结列；
--           已冻结券须先人工处置（status=FROZEN 行回 UNUSED 或 EXPIRED）再回滚状态口径。
--           待扣积分回滚即放弃追回（负债消失），须运营确认。
-- TABLES: member（+1 列）, user_coupon（+2 列）,
--         points_redeem_lot_allocation（新建）, growth_cost_ledger（新建）,
--         growth_cost_share_config（新建）, recall_batch（新建）, recall_target（新建）
-- COMPETITOR_REF: CB-058,CB-081
-- NOTES: ①退款追回积分不足记 member.pending_clawback_points 待扣，后续得积分先抵扣（不许负 available，
--        保 POINTS_IDENTITY 与批次 Σremaining=available 不变量）。
--        ②points_redeem_lot_allocation 记录兑换时 FIFO 实际扣的批次（lot/量/原到期日）：
--        兑换券过期退分按原批次到期日恢复（不再永久）；原单退款可溯源冻结该单积分兑出的未用券
--        （status=FROZEN，核销/选券只认 UNUSED 故自动不可用，过期退分 CAS 只认 EXPIRED 故不退分再铸）。
--        ③growth_cost_ledger 只记账不改账：platform_bps 默认 0（商户全担，与现行口径一致）；
--        活动/券 cost_bearer=PLATFORM 时按 10000 记（维持 V601 现状）。金额整数分。
--        ④recall_batch/recall_target：10% 哈希对照组（不发券只记录）+ 30 天冷却。

-- ── ① 积分待扣 ───────────────────────────────────────────────────────────
ALTER TABLE member
    ADD COLUMN IF NOT EXISTS pending_clawback_points INT NOT NULL DEFAULT 0;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_member_pending_clawback') THEN
        ALTER TABLE member ADD CONSTRAINT ck_member_pending_clawback
            CHECK (pending_clawback_points >= 0);
    END IF;
END $$;

COMMENT ON COLUMN member.pending_clawback_points IS 'V621 退款追回不足的待扣积分；后续得积分先抵扣，available 永不为负';

-- ── ② 兑换批次溯源 + 券冻结 ──────────────────────────────────────────────
ALTER TABLE user_coupon
    ADD COLUMN IF NOT EXISTS frozen_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS frozen_source_order_id VARCHAR(64);

COMMENT ON COLUMN user_coupon.frozen_at IS 'V621 冻结时间（原单退款冻结该单积分兑出的未用券）；status=FROZEN 不可核销';
COMMENT ON COLUMN user_coupon.frozen_source_order_id IS 'V621 触发冻结的原订单号';

-- status 若有 CHECK 约束且不含 FROZEN，重建之（只动含 status 的 CHECK）
DO $$
DECLARE r RECORD;
BEGIN
    FOR r IN
        SELECT conname FROM pg_constraint
        WHERE conrelid = 'user_coupon'::regclass AND contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%status%'
          AND pg_get_constraintdef(oid) NOT LIKE '%FROZEN%'
    LOOP
        EXECUTE format('ALTER TABLE user_coupon DROP CONSTRAINT %I', r.conname);
        ALTER TABLE user_coupon ADD CONSTRAINT ck_user_coupon_status
            CHECK (status IN ('UNUSED', 'USED', 'EXPIRED', 'FROZEN'));
        EXIT;
    END LOOP;
END $$;

CREATE TABLE IF NOT EXISTS points_redeem_lot_allocation (
    allocation_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    coupon_id     BIGINT NOT NULL,
    member_id     BIGINT NOT NULL,
    lot_id        BIGINT,
    points        INT NOT NULL,
    lot_expire_at TIMESTAMPTZ,
    lot_source_ref VARCHAR(128),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_points_redeem_alloc_points CHECK (points > 0)
);

COMMENT ON TABLE points_redeem_lot_allocation IS 'V621 兑换扣分批次溯源：退分按原到期日恢复、原单退款溯源冻结未用券';
CREATE INDEX IF NOT EXISTS idx_points_redeem_alloc_coupon
    ON points_redeem_lot_allocation (coupon_id);
CREATE INDEX IF NOT EXISTS idx_points_redeem_alloc_source_ref
    ON points_redeem_lot_allocation (lot_source_ref, member_id);

-- ── ③ 增长成本台账 ───────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS growth_cost_share_config (
    source_type  VARCHAR(32) PRIMARY KEY,
    platform_bps INT NOT NULL DEFAULT 0,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_growth_cost_share_bps CHECK (platform_bps BETWEEN 0 AND 10000)
);

COMMENT ON TABLE growth_cost_share_config IS 'V621 增长成本平台承担比例（bps）；默认 0=商户全担，保持现行账目只记账';

INSERT INTO growth_cost_share_config (source_type, platform_bps) VALUES
    ('PROMOTION_ACTIVITY', 0), ('MEMBER_DISCOUNT', 0), ('POINTS_REDEEM_COUPON', 0),
    ('INVITE', 0), ('RECALL', 0)
ON CONFLICT (source_type) DO NOTHING;

CREATE TABLE IF NOT EXISTS growth_cost_ledger (
    ledger_id       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source_type     VARCHAR(32) NOT NULL,
    source_ref      VARCHAR(128) NOT NULL,
    order_id        VARCHAR(64),
    user_id         BIGINT,
    merchant_id     VARCHAR(64),
    device_id       VARCHAR(64),
    coupon_id       BIGINT,
    activity_id     BIGINT,
    total_cents     BIGINT NOT NULL,
    platform_cents  BIGINT NOT NULL,
    merchant_cents  BIGINT NOT NULL,
    platform_bps    INT NOT NULL DEFAULT 0,
    occurred_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_growth_cost_ledger_amounts
        CHECK (total_cents >= 0 AND platform_cents >= 0 AND merchant_cents >= 0
               AND platform_cents + merchant_cents = total_cents
               AND platform_bps BETWEEN 0 AND 10000),
    CONSTRAINT ck_growth_cost_ledger_source_type
        CHECK (source_type IN ('PROMOTION_ACTIVITY', 'MEMBER_DISCOUNT',
                               'POINTS_REDEEM_COUPON', 'INVITE', 'RECALL'))
);

COMMENT ON TABLE growth_cost_ledger IS 'V621 增长成本台账（只记账不改分账/月结）：活动/会员折扣/积分兑换/邀请/召回成本按平台/商户拆分';
CREATE UNIQUE INDEX IF NOT EXISTS uk_growth_cost_ledger_order_source
    ON growth_cost_ledger (order_id, source_type, source_ref)
    WHERE order_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_growth_cost_ledger_merchant_time
    ON growth_cost_ledger (merchant_id, occurred_at);
CREATE INDEX IF NOT EXISTS idx_growth_cost_ledger_time
    ON growth_cost_ledger (occurred_at);

-- ── ④ 召回对照组 ─────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS recall_batch (
    batch_id       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operator_id    BIGINT,
    coupon_def_id  BIGINT NOT NULL,
    request_id     VARCHAR(128),
    dormant_days   INT,
    target_count   INT NOT NULL DEFAULT 0,
    treatment_count INT NOT NULL DEFAULT 0,
    control_count  INT NOT NULL DEFAULT 0,
    cooldown_skipped_count INT NOT NULL DEFAULT 0,
    issued_count   INT NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE recall_batch IS 'V621 沉睡召回批次（对照组实验骨架）';

CREATE TABLE IF NOT EXISTS recall_target (
    target_id    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    batch_id     BIGINT NOT NULL REFERENCES recall_batch (batch_id),
    user_id      BIGINT NOT NULL,
    group_type   VARCHAR(16) NOT NULL,
    status       VARCHAR(32) NOT NULL,
    coupon_id    BIGINT,
    notified_at  TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_recall_target_group CHECK (group_type IN ('TREATMENT', 'CONTROL')),
    CONSTRAINT ck_recall_target_status
        CHECK (status IN ('ISSUED', 'CONTROL_HELD', 'SKIPPED_COOLDOWN'))
);

COMMENT ON TABLE recall_target IS 'V621 召回目标：CONTROL 对照组不发券只记录；SKIPPED_COOLDOWN 为 30 天冷却拦截';
CREATE UNIQUE INDEX IF NOT EXISTS uk_recall_target_batch_user
    ON recall_target (batch_id, user_id);
CREATE INDEX IF NOT EXISTS idx_recall_target_user_time
    ON recall_target (user_id, created_at DESC);
