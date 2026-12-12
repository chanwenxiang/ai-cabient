-- MIGRATION_KIND: schema
-- LOCK_RISK: low（ADD COLUMN 无默认值不重写表；DROP/CREATE 唯一索引落在 payment_platform_bill_line，量级 = 当日渠道交易行数）
-- MIGRATION_REVIEWED: yes（只加列 + 换唯一键维度，不改任何金额/状态/既有列数据）
-- TABLES: payment_platform_bill_line (~当日渠道交易行数)
-- NOTES: ① 2026-12-12 复审：V561 的唯一键 (recon_id, platform_trade_no) 与微信账单口径冲突——
--           退款行的「微信订单号」沿用**原支付单号**（生产账单实证：11-24 支付行与 11-27 退款行
--           platform_trade_no 同为 4500000388202611246670898545），同一笔交易当日退款 ⇒ 两行同号
--           ⇒ 唯一键冲突 ⇒ doReconcile 整事务回滚、重跑必再失败（该日对账被永久阻断）；
--        ② 修法：加 platform_refund_no（微信「微信退款单号」；非退款行 NULL），唯一键改为
--           (recon_id, platform_trade_no, COALESCE(platform_refund_no, ''))；
--        ③ 新键比旧键**更宽**：此前能过的组合在新键下仍不冲突，存量行 platform_refund_no 为 NULL
--           ⇒ 判据与 V561 等价，不会让历史数据变红；
--        ④ 刻意不做自动 DELETE 去重——对账明细是证据，静默删行比建索引失败更危险（沿用 V561 口径）；
--           若新索引仍失败（存在同号且都无退款单号的两行），按 fail-closed 人工核对后重放。
--        ⑤ 支付宝解析器尚未映射退款单号列（置 NULL），其行为与 V561 保持一致，不在本迁移扩大范围。

ALTER TABLE payment_platform_bill_line
    ADD COLUMN IF NOT EXISTS platform_refund_no varchar;

COMMENT ON COLUMN payment_platform_bill_line.platform_refund_no IS
    '渠道退款单号（微信「微信退款单号」）；非退款行为 NULL。与 platform_trade_no 共同构成对账明细唯一键。';

DROP INDEX IF EXISTS ux_platform_bill_recon_trade;

CREATE UNIQUE INDEX IF NOT EXISTS ux_platform_bill_recon_trade_refund
    ON payment_platform_bill_line (recon_id, platform_trade_no, COALESCE(platform_refund_no, ''));

-- ROLLBACK（仅为回滚说明，不是本迁移执行语句）：
--   DROP INDEX IF EXISTS ux_platform_bill_recon_trade_refund;
--   CREATE UNIQUE INDEX IF NOT EXISTS ux_platform_bill_recon_trade
--       ON payment_platform_bill_line (recon_id, platform_trade_no);
--   ALTER TABLE payment_platform_bill_line DROP COLUMN IF EXISTS platform_refund_no;
--   回滚后「同一笔交易当日退款」会再次撞键（这正是本迁移要修的），故回滚前须确认无同日退款。
