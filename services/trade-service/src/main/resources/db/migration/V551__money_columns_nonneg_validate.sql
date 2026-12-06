-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: medium
-- ROLLBACK: 无需回滚——VALIDATE 只是把已存在约束从「新写入受检」升级为「全表受检」，
--   不改语义；万一卡住可 cancel 后重跑。
-- TABLES: 同 V550 的 12 张资金表
-- COMPETITOR_REF: N/A
-- LOCK_RISK 说明：VALIDATE CONSTRAINT 拿 ShareUpdateExclusive（不阻塞读写），
--   但要对全表扫描——wallet_ledger/payment_operation 生产随运营增长，须低峰执行；
--   失败（存量仍有负值）会整条迁移报错 fail-loud，不会静默跳过。
-- NOTES: §04#7 第二步。V550 用 NOT VALID 加约束（新写入当场受检、存量不扫描）；
--   本迁移对同一批约束做 VALIDATE，把「存量负值」也纳入 DB 层防线。
--   ⚠️ 上线前置：重跑 scripts/money-col-negative-scan.mjs，22 列负值必须为 0；非 0 先清账。

ALTER TABLE wallet_account            VALIDATE CONSTRAINT ck_wallet_account_balance_nonneg;
ALTER TABLE wallet_account            VALIDATE CONSTRAINT ck_wallet_account_frozen_nonneg;
ALTER TABLE wallet_ledger             VALIDATE CONSTRAINT ck_wallet_ledger_bafter_nonneg;
ALTER TABLE platform_fund_account     VALIDATE CONSTRAINT ck_pf_account_balance_nonneg;
ALTER TABLE platform_fund_flow        VALIDATE CONSTRAINT ck_pf_flow_bafter_nonneg;
ALTER TABLE payment_operation         VALIDATE CONSTRAINT ck_payop_amount_nonneg;
ALTER TABLE payment_operation         VALIDATE CONSTRAINT ck_payop_bbefore_nonneg;
ALTER TABLE payment_operation         VALIDATE CONSTRAINT ck_payop_bafter_nonneg;
ALTER TABLE merchant_settlement_bill  VALIDATE CONSTRAINT ck_msb_gross_nonneg;
ALTER TABLE merchant_settlement_bill  VALIDATE CONSTRAINT ck_msb_merchant_nonneg;
ALTER TABLE merchant_settlement_bill  VALIDATE CONSTRAINT ck_msb_pending_nonneg;
ALTER TABLE merchant_settlement_bill  VALIDATE CONSTRAINT ck_msb_platform_nonneg;
ALTER TABLE merchant_settlement_bill  VALIDATE CONSTRAINT ck_msb_settled_nonneg;
ALTER TABLE merchant_fee_ledger       VALIDATE CONSTRAINT ck_mfl_amount_nonneg;
ALTER TABLE commission_clawback       VALIDATE CONSTRAINT ck_clawback_amount_nonneg;
ALTER TABLE commission_clawback       VALIDATE CONSTRAINT ck_clawback_gmv_nonneg;
ALTER TABLE line_commission_daily     VALIDATE CONSTRAINT ck_lcd_commission_nonneg;
ALTER TABLE line_commission_daily     VALIDATE CONSTRAINT ck_lcd_gmv_nonneg;
ALTER TABLE staff_commission_daily    VALIDATE CONSTRAINT ck_scd_commission_nonneg;
ALTER TABLE staff_commission_daily    VALIDATE CONSTRAINT ck_scd_gmv_nonneg;
ALTER TABLE balance_refund_request    VALIDATE CONSTRAINT ck_brr_amount_nonneg;
ALTER TABLE balance_refund_allocation VALIDATE CONSTRAINT ck_bra_amount_nonneg;
