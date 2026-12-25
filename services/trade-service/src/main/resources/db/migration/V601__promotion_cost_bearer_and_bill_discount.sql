-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查拍板：促销成本承担方字段 + 月结让利展示行；仅新增列，存量行为零变化）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值，PG 11+ 只改元数据不重写表；CHECK 为新增约束需校验存量行，默认值 MERCHANT/0 恒满足）
-- ROLLING_COMPAT: breaking（DROP CONSTRAINT成本承担CHECK后重建；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——删除本次新增 5 列（承担方回落运营约定、月结让利行消失，不影响分账/实付金额列）
-- TABLES: promotion_activity（+1 列）, coupon_definition（+1 列）, merchant_settlement_bill（+3 列）
-- COMPETITOR_REF: CB-082（活动投放范围）/ CB-020（月结对账单）
-- NOTES: cost_bearer ∈ PLATFORM/MERCHANT，默认 MERCHANT 与历史口径一致（存量活动/券让利由商户承担，
--        不回溯改判）。PLATFORM 只允许投自营柜（device_info.coop_mode='SELF'），由
--        PromotionCostBearerGuard 在创建/编辑/启用时校验，DB CHECK 只兜底取值集合。
--        月结三列为展示快照（整数分）：当期活动优惠+券抵扣合计及按承担方拆分，
--        重建时由 MerchantSettlementBillService 汇总落字段，不参与分账计算。

ALTER TABLE promotion_activity
    ADD COLUMN IF NOT EXISTS cost_bearer VARCHAR(16) NOT NULL DEFAULT 'MERCHANT';
ALTER TABLE coupon_definition
    ADD COLUMN IF NOT EXISTS cost_bearer VARCHAR(16) NOT NULL DEFAULT 'MERCHANT';

ALTER TABLE promotion_activity
    DROP CONSTRAINT IF EXISTS ck_promotion_activity_cost_bearer;
ALTER TABLE promotion_activity
    ADD CONSTRAINT ck_promotion_activity_cost_bearer
        CHECK (cost_bearer IN ('PLATFORM', 'MERCHANT'));
ALTER TABLE coupon_definition
    DROP CONSTRAINT IF EXISTS ck_coupon_definition_cost_bearer;
ALTER TABLE coupon_definition
    ADD CONSTRAINT ck_coupon_definition_cost_bearer
        CHECK (cost_bearer IN ('PLATFORM', 'MERCHANT'));

ALTER TABLE merchant_settlement_bill
    ADD COLUMN IF NOT EXISTS promotion_discount_cents BIGINT NOT NULL DEFAULT 0;
ALTER TABLE merchant_settlement_bill
    ADD COLUMN IF NOT EXISTS platform_promotion_discount_cents BIGINT NOT NULL DEFAULT 0;
ALTER TABLE merchant_settlement_bill
    ADD COLUMN IF NOT EXISTS merchant_promotion_discount_cents BIGINT NOT NULL DEFAULT 0;

COMMENT ON COLUMN promotion_activity.cost_bearer IS '促销成本承担方 PLATFORM/MERCHANT（默认商户承担；平台承担只投自营柜）';
COMMENT ON COLUMN coupon_definition.cost_bearer IS '促销成本承担方 PLATFORM/MERCHANT（默认商户承担；平台承担只投自营柜）';
COMMENT ON COLUMN merchant_settlement_bill.promotion_discount_cents IS '当期促销让利合计（分，活动优惠+券抵扣，仅展示不另扣）';
COMMENT ON COLUMN merchant_settlement_bill.platform_promotion_discount_cents IS '让利中平台承担份额（分）';
COMMENT ON COLUMN merchant_settlement_bill.merchant_promotion_discount_cents IS '让利中商户承担份额（分）=合计-平台份额';
