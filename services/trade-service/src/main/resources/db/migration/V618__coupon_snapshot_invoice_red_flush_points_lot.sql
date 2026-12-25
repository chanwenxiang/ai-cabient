-- MIGRATION_KIND: backfill（券快照列+存量回填、发票红冲终态、积分批次账建表+存量 FIFO 回填）
-- MIGRATION_REVIEWED: yes（2026-12-24 第四轮审查 C7/C11/C12/C13 拍板修复）
-- LOCK_RISK: low（user_coupon/invoice_request 加可空列；member_points_lot 新表；
--             回填为单次 UPDATE/INSERT，user_coupon 与 member_points_log 均为业务小表；
--             重建 invoice status CHECK 需短暂 ACCESS EXCLUSIVE 于 invoice_request 小表）
-- ROLLING_COMPAT: breaking（DROP CONSTRAINT发票状态CHECK；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——删 user_coupon 快照列、invoice_request.red_flushed_at 并恢复旧 status CHECK
--           （须先处理 RED_FLUSHED 存量行）、DROP member_points_lot（批次账回落旧 EARN 面额口径，
--           不影响 member 余额真值）
-- TABLES: user_coupon（+6 快照列）, invoice_request（+1 列、status CHECK 扩展）,
--         member_points_lot（新建）
-- COMPETITOR_REF: CB-058,CB-105
--                 无竞品功能面对应，口径见 NOTES）
-- NOTES: C7 券定义编辑不追溯已发券——发券时快照面额/门槛/类型/折扣/有效天数/券名到 user_coupon，
--        核销/选券/展示/活动预算释放按快照，expire_at 本就是发放时快照；存量已发券回填当前定义值。
--        C11 部分退款开票双减修正（服务层：total_amount_cents 已是剩余应付，不再减 refunded_cents）；
--        红冲终态 RED_FLUSHED 不再占 uk_invoice_order_active 名额，剩余金额可重新申请开票。
--        C12 积分批次账 member_points_lot（获得批次/到期日/剩余）：消费 FIFO 冲批次剩余，
--        过期只扣到期批次剩余；存量按 EARN 流水回填，历史消费（member.used_points）按到期 FIFO
--        分摊到各批次（REDEEM_REFUND 退分行不建批次——它是 used 的逆转而非新获得，
--        计入会与 used 净额双计）；回填后 Σremaining 与 available 的差额补记不过期对账批次。
--        C13 券临期提醒汇总全部临期券、发送失败不标记（纯服务层，无 schema 变更）。

-- ── C7：user_coupon 发券快照 ─────────────────────────────────────────────
ALTER TABLE user_coupon
    ADD COLUMN IF NOT EXISTS snapshot_coupon_name VARCHAR(128),
    ADD COLUMN IF NOT EXISTS snapshot_coupon_type VARCHAR(32),
    ADD COLUMN IF NOT EXISTS snapshot_denomination_cents INT,
    ADD COLUMN IF NOT EXISTS snapshot_min_spend_cents INT,
    ADD COLUMN IF NOT EXISTS snapshot_discount_percent INT,
    ADD COLUMN IF NOT EXISTS snapshot_validity_days INT;

COMMENT ON COLUMN user_coupon.snapshot_coupon_name IS 'V618 发券时券名快照；定义编辑不追溯已发券';
COMMENT ON COLUMN user_coupon.snapshot_coupon_type IS 'V618 发券时券类型快照 AMOUNT_OFF/PERCENT_OFF';
COMMENT ON COLUMN user_coupon.snapshot_denomination_cents IS 'V618 发券时面额快照（分）；核销按此不按定义现值';
COMMENT ON COLUMN user_coupon.snapshot_min_spend_cents IS 'V618 发券时门槛快照（分）';
COMMENT ON COLUMN user_coupon.snapshot_discount_percent IS 'V618 发券时折扣百分比快照（PERCENT_OFF）';
COMMENT ON COLUMN user_coupon.snapshot_validity_days IS 'V618 发券时有效天数快照（expire_at 为其落点）';

-- 存量已发券回填当前定义值（仅快照为空的行，幂等）
UPDATE user_coupon uc
SET snapshot_coupon_name = d.coupon_name,
    snapshot_coupon_type = d.coupon_type,
    snapshot_denomination_cents = d.denomination_cents,
    snapshot_min_spend_cents = d.min_spend_cents,
    snapshot_discount_percent = d.discount_percent,
    snapshot_validity_days = d.validity_days
FROM coupon_definition d
WHERE d.coupon_def_id = uc.coupon_def_id
  AND uc.snapshot_coupon_type IS NULL;

-- ── C11：发票红冲终态 ────────────────────────────────────────────────────
ALTER TABLE invoice_request
    ADD COLUMN IF NOT EXISTS red_flushed_at TIMESTAMPTZ;

COMMENT ON COLUMN invoice_request.red_flushed_at IS 'V618 红冲完成时间；status=RED_FLUSHED 为终态，之后可按剩余金额重新申请开票';
COMMENT ON COLUMN invoice_request.status IS 'PENDING 已受理待开具 / ISSUED 开具已受理交付中 / DELIVERED 已交付 / REJECTED 已驳回 / RED_FLUSH_PENDING 待红冲 / RED_FLUSHED 已红冲终态';

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_invoice_request_status') THEN
        ALTER TABLE invoice_request DROP CONSTRAINT ck_invoice_request_status;
    END IF;
    ALTER TABLE invoice_request
        ADD CONSTRAINT ck_invoice_request_status
        CHECK (status IN ('PENDING', 'ISSUED', 'DELIVERED', 'REJECTED',
                          'RED_FLUSH_PENDING', 'RED_FLUSHED'));
END $$;

-- uk_invoice_order_active 谓词本就不含 RED_FLUSHED（V609 谓词为四活跃态），终态自动释放名额，无需重建。

-- ── C12：积分批次账 ──────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS member_points_lot (
    lot_id           BIGSERIAL PRIMARY KEY,
    member_id        BIGINT NOT NULL,
    earned_points    INT NOT NULL,
    remaining_points INT NOT NULL,
    source_type      VARCHAR(32),
    source_ref       VARCHAR(128),
    source_log_id    BIGINT,
    expire_at        TIMESTAMPTZ,
    expired_points   INT NOT NULL DEFAULT 0,
    expired_at       TIMESTAMPTZ,
    reminded_at      TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_member_points_lot_points
        CHECK (earned_points >= 0 AND remaining_points >= 0
               AND remaining_points <= earned_points AND expired_points >= 0)
);

COMMENT ON TABLE member_points_lot IS 'V618 积分批次账：获得批次/到期日/剩余；消费 FIFO 冲剩余，过期只扣到期批次';
COMMENT ON COLUMN member_points_lot.remaining_points IS '批次剩余积分；Σremaining 应等于 member.available_points';
COMMENT ON COLUMN member_points_lot.expire_at IS '批次到期日；NULL=不过期（退分/对账补记）';
COMMENT ON COLUMN member_points_lot.reminded_at IS '临期提醒发送成功时间；失败不置位可重试';

CREATE INDEX IF NOT EXISTS idx_member_points_lot_member_fifo
    ON member_points_lot (member_id, expire_at, created_at)
    WHERE remaining_points > 0;
CREATE INDEX IF NOT EXISTS idx_member_points_lot_due
    ON member_points_lot (expire_at)
    WHERE remaining_points > 0 AND expire_at IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_member_points_lot_source_log
    ON member_points_lot (source_log_id)
    WHERE source_log_id IS NOT NULL;

-- 存量回填：每条 EARN 流水一个批次，历史消费按到期 FIFO 分摊
WITH earn AS (
    SELECT l.id, l.member_id, l.points, l.source_type, l.source_id, l.expire_at,
           COALESCE(l.expired_points, 0) AS expired_points,
           l.expired_at, l.reminded_at, l.created_at,
           GREATEST(l.points - COALESCE(l.expired_points, 0), 0) AS capacity,
           COALESCE(SUM(GREATEST(l.points - COALESCE(l.expired_points, 0), 0)) OVER (
               PARTITION BY l.member_id
               ORDER BY l.expire_at NULLS LAST, l.created_at, l.id
               ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS prior_capacity
    FROM member_points_log l
    WHERE l.points_type = 'EARN'
      AND l.points > 0
      AND COALESCE(l.source_type, '') <> 'REDEEM_REFUND'
),
alloc AS (
    SELECT e.*,
           e.capacity - LEAST(e.capacity,
               GREATEST(COALESCE(m.used_points, 0) - e.prior_capacity, 0)) AS remaining
    FROM earn e
    LEFT JOIN member m ON m.member_id = e.member_id
)
INSERT INTO member_points_lot
    (member_id, earned_points, remaining_points, source_type, source_ref, source_log_id,
     expire_at, expired_points, expired_at, reminded_at, created_at, updated_at)
SELECT a.member_id, a.points, a.remaining, a.source_type, a.source_id, a.id,
       a.expire_at, a.expired_points, a.expired_at, a.reminded_at,
       COALESCE(a.created_at, NOW()), NOW()
FROM alloc a
WHERE NOT EXISTS (SELECT 1 FROM member_points_lot lot WHERE lot.source_log_id = a.id);

-- 对账补记：available 大于批次剩余之和（无 EARN 流水的历史余额等）补不过期批次，
-- 使 Σremaining = available；批次多于余额的漂移由运行时对账 FIFO 冲减，不在此臆造。
INSERT INTO member_points_lot
    (member_id, earned_points, remaining_points, source_type, source_ref, source_log_id,
     expire_at, expired_points, created_at, updated_at)
SELECT m.member_id, diff.diff, diff.diff, 'BACKFILL', NULL, NULL, NULL, 0, NOW(), NOW()
FROM member m
JOIN LATERAL (
    SELECT COALESCE(m.available_points, 0)
           - COALESCE((SELECT SUM(lot.remaining_points) FROM member_points_lot lot
                       WHERE lot.member_id = m.member_id), 0) AS diff
) diff ON diff.diff > 0
WHERE NOT EXISTS (SELECT 1 FROM member_points_lot lot
                  WHERE lot.member_id = m.member_id AND lot.source_type = 'BACKFILL');
