-- MIGRATION_KIND: backfill（order_revenue_split 增加延迟冲正金额并按钱包流水重建历史值）
-- COMPETITOR_REF: CB-040, CB-020
-- MIGRATION_REVIEWED: yes（退款必冲；延迟金额必须独立持久，不能只留在 failure_reason 文案）
-- LOCK_RISK: low（加可空列后回填有限分账行；生产按 order_revenue_split 行量评估）
-- TABLES: order_revenue_split
-- NOTES: WA-061 残留：部分退撞提现冻结时原实现只写 failure_reason，随后仍下调 merchant_cents；
--         后续全退只冲剩余 merchant_cents，已延迟的部分永久漏冲。新增 wallet_reversal_pending_cents
--         保存尚未冲回金额，全退按 merchant_cents + pending 一次性冲正。旧文案中的“待冲回=N分”
--         在部分退路径记录的是旧 merchant_cents，不是本次 delta，不能直接解析回填；历史行按
--         wallet_ledger 的 SPLIT_* 流水净额与当前 merchant_cents 重建，无流水时保持 0 转人工。

ALTER TABLE order_revenue_split
    ADD COLUMN IF NOT EXISTS wallet_reversal_pending_cents BIGINT NOT NULL DEFAULT 0;

WITH split_wallet AS (
    SELECT s.split_id,
           s.merchant_id,
           s.status,
           s.merchant_cents,
           COALESCE(SUM(l.amount_cents), 0) AS wallet_net_cents
      FROM order_revenue_split s
      LEFT JOIN wallet_ledger l
        ON l.domain = 'MERCHANT'
       AND l.owner_id = s.merchant_id
       AND l.entry_type IN ('SPLIT_CREDIT', 'SPLIT_PARTIAL_CREDIT',
                            'SPLIT_PARTIAL_REVERSE', 'SPLIT_REVERSE')
       AND (l.ref_id = s.split_id OR l.ref_id LIKE s.split_id || ':g%')
     WHERE s.failure_reason LIKE '%待冲回=%分%'
     GROUP BY s.split_id, s.merchant_id, s.status, s.merchant_cents
)
UPDATE order_revenue_split s
   SET wallet_reversal_pending_cents = CASE
       WHEN s.status IN ('VOIDED', 'REVERSED') THEN GREATEST(0, sw.wallet_net_cents)
       ELSE GREATEST(0, sw.wallet_net_cents - s.merchant_cents)
   END
  FROM split_wallet sw
 WHERE s.split_id = sw.split_id;

ALTER TABLE order_revenue_split
    ADD CONSTRAINT chk_order_revenue_split_pending_reversal_nonnegative
    CHECK (wallet_reversal_pending_cents >= 0) NOT VALID;

COMMENT ON COLUMN order_revenue_split.wallet_reversal_pending_cents IS
    '因提现冻结延迟、尚未从商户钱包冲回的分账金额（分）；全退冲正额=merchant_cents+此列';
