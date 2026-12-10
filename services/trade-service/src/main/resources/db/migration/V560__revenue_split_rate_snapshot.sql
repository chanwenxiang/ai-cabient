-- COMPETITOR_REF: —
-- MIGRATION_KIND: backfill
-- LOCK_RISK: low（仅 ADD COLUMN IF NOT EXISTS（无默认值，不重写表）+ COMMENT；回填按 gross_cents>0 逐行计算，表量级为分账行）
-- MIGRATION_REVIEWED: yes（只加列与反推回填，不改任何金额列；可重放）
-- TABLES: order_revenue_split (~与订单量级同阶；本迁移只加列 + 按 gross_cents 逐行回填，不改既有列)
-- NOTES: ① 只做 ADD COLUMN + COMMENT + 反推回填，不改金额/状态列，回滚仅需 DROP COLUMN；
--        ② 回填只对 rate_bps IS NULL 的行生效（幂等可重放），公式 ROUND(platform_cents*10000/gross_cents)；
--        ③ gross_cents = 0 的行置 0 —— 该类行本就未抽成，重算走「平台不抽成」分支，语义一致；
--        ④ 「配置优先」口径不变：新行仍按当前配置算，只是把本次用到的费率落库，供退款/改单/补结重算复用，
--           避免历史低费率订单退款时被按今天的费率回溯抽成。
--
-- 2026-12-10：分账行固化「当时生效的平台费率」—— docs/TRADE_FINANCE_REVIEW_2026-12-09.md #3 方案 A。
--
-- 背景：退款 / 改单重算此前走 RevenueSplitService.resolvePlatformRateBps(merchant)，读的是
-- **当前**系统配置费率。2026-12-07「配置优先」拍板后，历史按 0%/低费率成交的订单一旦部分退款，
-- 会被按今天的费率回溯抽成 —— 同一笔钱在资金日账单与月结单上出现两个数，且库里没有痕迹可查。
--
-- 本迁移：
--   ① 新增 rate_bps（bps，10000 = 100%）；
--   ② 用存量 gross_cents / platform_cents 反推回填 —— 分账行本身就存了总额与平台抽成，
--      反推出的就是**当时真实生效**的费率，不需要猜，也不引入任何新事实；
--   ③ gross_cents = 0 的行没有抽成，rate_bps 置 0（后续重算走「平台不抽成」分支）。
--
-- 🔴 「配置优先」口径不变：生成/重算时仍按当前配置算，算完把本次用到的费率写到本列。
-- 🔴 回填幂等（只填 rate_bps IS NULL 的行），可重放；不改任何金额列、不动状态列。

ALTER TABLE order_revenue_split
    ADD COLUMN IF NOT EXISTS rate_bps integer;

COMMENT ON COLUMN order_revenue_split.rate_bps IS
    '本行生成/重算时生效的平台抽成费率（bps，10000=100%）。NULL = 迁移前未知，重算时回落当前配置。';

UPDATE order_revenue_split
SET rate_bps = CASE
        WHEN gross_cents > 0 THEN CAST(ROUND(platform_cents * 10000.0 / gross_cents) AS integer)
        ELSE 0
    END
WHERE rate_bps IS NULL;

-- ROLLBACK（仅为回滚说明，不是本迁移执行语句）：
--   ALTER TABLE order_revenue_split DROP COLUMN IF EXISTS rate_bps;
--   回滚不影响已发生的资金事实：金额列从未被本迁移改写。