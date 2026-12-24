-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查第二轮拍板：储值等级防刷/过期券不恢复/积分限兑退分/营销频控）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值或可空，PG 11+ 只改元数据；单行模板 INSERT 幂等）
-- ROLLBACK: 可逆——删本次新增列与 coupon_expired_not_restored 模板行（权益回落 member_level、
--           兑换限兑与退分停用、营销频控计数失效，不影响已结算金额）
-- TABLES: member（+2 列）, user_coupon（+2 列）, points_redeem_item（+1 列）,
--         notification_log（+1 列）, notification_template（+1 行种子）
-- COMPETITOR_REF: N/A（既有表加列 + 站内信模板种子，无新建业务表）
-- NOTES: V607（2026-12-24 重分号落码）；benefit_level/benefit_frozen_until = 余额退款后权益冻结档与复核时点（下月1日）；
--        points_cost/points_refunded_at = 兑换扣分登记与过期退分 CAS 幂等闸；
--        per_user_limit 存量默认 3（0=不限，运营台可改）；notification_log.category
--        为模板类别快照，营销日上限按 IN_APP 行计数，历史行为 NULL 不计。

ALTER TABLE member
    ADD COLUMN IF NOT EXISTS benefit_level VARCHAR(32),
    ADD COLUMN IF NOT EXISTS benefit_frozen_until TIMESTAMPTZ;

COMMENT ON COLUMN member.benefit_level IS 'V607 权益冻结期实际生效等级（会员价/积分倍率）；NULL=未冻结按 member_level';
COMMENT ON COLUMN member.benefit_frozen_until IS 'V607 权益冻结复核时点（退款后下月1日00:00 Asia/Shanghai）；NULL=未冻结';

ALTER TABLE user_coupon
    ADD COLUMN IF NOT EXISTS points_cost INT,
    ADD COLUMN IF NOT EXISTS points_refunded_at TIMESTAMPTZ;

COMMENT ON COLUMN user_coupon.points_cost IS 'V607 积分兑换实际扣分；非兑换券 NULL，过期未用按此退回';
COMMENT ON COLUMN user_coupon.points_refunded_at IS 'V607 过期退积分完成时间（CAS 幂等闸）；NULL=未退';

CREATE INDEX IF NOT EXISTS idx_user_coupon_points_refund_pending
    ON user_coupon (expire_at)
    WHERE status = 'EXPIRED' AND points_cost > 0 AND points_refunded_at IS NULL;

ALTER TABLE points_redeem_item
    ADD COLUMN IF NOT EXISTS per_user_limit INT NOT NULL DEFAULT 3;

COMMENT ON COLUMN points_redeem_item.per_user_limit IS 'V607 每人限兑次数（历史累计）；0=不限，存量默认3';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_points_redeem_per_user_limit') THEN
        ALTER TABLE points_redeem_item
            ADD CONSTRAINT ck_points_redeem_per_user_limit CHECK (per_user_limit >= 0);
    END IF;
END $$;

ALTER TABLE notification_log
    ADD COLUMN IF NOT EXISTS category VARCHAR(32);

COMMENT ON COLUMN notification_log.category IS 'V607 模板类别快照（ORDER/COUPON/RECALL等）；营销频控按此计数，历史行 NULL';

CREATE INDEX IF NOT EXISTS idx_notification_log_marketing_count
    ON notification_log (user_id, created_at)
    WHERE channel = 'IN_APP' AND category IN ('RECALL', 'MARKETING');

INSERT INTO notification_template (template_code, template_name, channel, channels, title_template, body_template, audience, category, status)
VALUES ('coupon_expired_not_restored', '优惠券已过期未恢复', 'IN_APP', 'IN_APP',
        '优惠券已过期',
        '订单 {orderId} 全额退款后，您使用的「{couponName}」已过有效期，按规则不予恢复。如为积分兑换券，积分将退回账户。',
        'CONSUMER', 'COUPON', 'ACTIVE')
ON CONFLICT (template_code) DO NOTHING;
