-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low
-- ROLLBACK: 可逆——ALTER TABLE ... DROP CONSTRAINT ck_*_nonneg（逐条，见下表清单）
-- TABLES: wallet_account, wallet_ledger, platform_fund_account, platform_fund_flow,
--         payment_operation, merchant_settlement_bill, merchant_fee_ledger,
--         commission_clawback, line_commission_daily, staff_commission_daily,
--         balance_refund_request, balance_refund_allocation
-- COMPETITOR_REF: N/A（数据库完整性约束，无对外业务语义变更）
-- LOCK_RISK 说明：ADD CONSTRAINT ... NOT VALID 不做全表扫描（只改元数据 + 拿短锁），
--   存量行不受检；新写入立即受检。VALIDATE 单独放 V551（ShareUpdateExclusive 锁，低峰跑）。
-- NOTES: §04#7（CODE_REVIEW_2026-12，2026-12-06）——116 个金额列缺 >= 0 约束，只收口 3 处
--   （V461）。资金列「负值」最早只能在巡检发现（PLATFORM_FUND_IDENTITY 巡检专门单列负余额），
--   而 DB 层一条 CHECK 就能在写入当场拒绝。本迁移给核心资金域 22 个**恒正**列补
--   CHECK (col >= 0) NOT VALID：
--     wallet_account(balance_cents,frozen_cents)、wallet_ledger(balance_after)、
--     platform_fund_account(balance_cents)、platform_fund_flow(balance_after_cents)、
--     payment_operation(amount_cents,balance_before_cents,balance_after_cents)、
--     merchant_settlement_bill(gross/merchant/pending/platform/settled_cents)、
--     merchant_fee_ledger(amount_cents)、commission_clawback(clawback/refund_gmv_cents)、
--     line_commission_daily(commission/gmv_cents)、staff_commission_daily(commission/gmv_cents)、
--     balance_refund_request(amount_cents)、balance_refund_allocation(amount_cents)。
--
--   🔴 刻意**不加**约束的列（2026-12-06 dev 实测巡检 scripts/money-col-negative-scan.mjs）：
--     wallet_ledger.amount_cents（20 条负值——流水带方向：支出记负，Σ流水=余额恒等式依赖它）；
--     platform_fund_flow.amount_cents（RECHARGE +/SWEEP −/ADJUST ±/PAYOUT −，同为方向语义）；
--     merchant_settlement_bill_adjustment.*_delta_cents（调整单可正可负）；
--     payment_operation.charge_cents（67/67 全 NULL，列未启用——加了也是空转，等启用时随业务迁移一起补）。
--   前置巡检结论：本轮 22 列在 dev 库 0 负值（生产上线前需重跑同一巡检，见
--   scripts/money-col-negative-scan.mjs，负值非零必须先清账再执行）。
-- 幂等性说明：PG 不支持 ADD CONSTRAINT IF NOT EXISTS；V__ 迁移由 Flyway 保证只执行一次，
--   无需语句级幂等。重放整库时 Flyway schema history 会跳过已应用迁移。

ALTER TABLE wallet_account            ADD CONSTRAINT ck_wallet_account_balance_nonneg CHECK (balance_cents >= 0) NOT VALID;
ALTER TABLE wallet_account            ADD CONSTRAINT ck_wallet_account_frozen_nonneg  CHECK (frozen_cents  >= 0) NOT VALID;
ALTER TABLE wallet_ledger             ADD CONSTRAINT ck_wallet_ledger_bafter_nonneg   CHECK (balance_after >= 0) NOT VALID;
ALTER TABLE platform_fund_account     ADD CONSTRAINT ck_pf_account_balance_nonneg     CHECK (balance_cents >= 0) NOT VALID;
ALTER TABLE platform_fund_flow        ADD CONSTRAINT ck_pf_flow_bafter_nonneg         CHECK (balance_after_cents >= 0) NOT VALID;
ALTER TABLE payment_operation         ADD CONSTRAINT ck_payop_amount_nonneg           CHECK (amount_cents >= 0) NOT VALID;
ALTER TABLE payment_operation         ADD CONSTRAINT ck_payop_bbefore_nonneg          CHECK (balance_before_cents >= 0) NOT VALID;
ALTER TABLE payment_operation         ADD CONSTRAINT ck_payop_bafter_nonneg           CHECK (balance_after_cents >= 0) NOT VALID;
ALTER TABLE merchant_settlement_bill  ADD CONSTRAINT ck_msb_gross_nonneg              CHECK (gross_cents >= 0) NOT VALID;
ALTER TABLE merchant_settlement_bill  ADD CONSTRAINT ck_msb_merchant_nonneg           CHECK (merchant_cents >= 0) NOT VALID;
ALTER TABLE merchant_settlement_bill  ADD CONSTRAINT ck_msb_pending_nonneg            CHECK (pending_cents >= 0) NOT VALID;
ALTER TABLE merchant_settlement_bill  ADD CONSTRAINT ck_msb_platform_nonneg           CHECK (platform_cents >= 0) NOT VALID;
ALTER TABLE merchant_settlement_bill  ADD CONSTRAINT ck_msb_settled_nonneg            CHECK (settled_cents >= 0) NOT VALID;
ALTER TABLE merchant_fee_ledger       ADD CONSTRAINT ck_mfl_amount_nonneg             CHECK (amount_cents >= 0) NOT VALID;
ALTER TABLE commission_clawback       ADD CONSTRAINT ck_clawback_amount_nonneg        CHECK (clawback_cents >= 0) NOT VALID;
ALTER TABLE commission_clawback       ADD CONSTRAINT ck_clawback_gmv_nonneg           CHECK (refund_gmv_cents >= 0) NOT VALID;
ALTER TABLE line_commission_daily     ADD CONSTRAINT ck_lcd_commission_nonneg         CHECK (commission_cents >= 0) NOT VALID;
ALTER TABLE line_commission_daily     ADD CONSTRAINT ck_lcd_gmv_nonneg                CHECK (gmv_cents >= 0) NOT VALID;
ALTER TABLE staff_commission_daily    ADD CONSTRAINT ck_scd_commission_nonneg         CHECK (commission_cents >= 0) NOT VALID;
ALTER TABLE staff_commission_daily    ADD CONSTRAINT ck_scd_gmv_nonneg                CHECK (gmv_cents >= 0) NOT VALID;
ALTER TABLE balance_refund_request    ADD CONSTRAINT ck_brr_amount_nonneg             CHECK (amount_cents >= 0) NOT VALID;
ALTER TABLE balance_refund_allocation ADD CONSTRAINT ck_bra_amount_nonneg             CHECK (amount_cents >= 0) NOT VALID;
