-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-30 资金高危1/6：①分账差额幂等键只按目标
--   金额，份额 100→80→100→80 第二轮撞第一轮键吞账，新增 adjustment_seq
--   作不可变轮次元素随 split 行同事务递增；②平台承担全额退款 split 落
--   VOIDED 后待结算聚合只认 LEDGER_ONLY/SETTLED，已入/补记钱包份额绕
--   T+1，新增 wallet_pending_settle_cents 记录该保留额供聚合扣减）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值，PG 11+ 不重写表；order_revenue_split
--   为订单量级表，只取短暂 ACCESS EXCLUSIVE）
-- ROLLING_COMPAT: compatible（新列默认 0；旧副本不写两列，差额键仍旧形态、
--   待结算聚合仍旧口径，部署须迁移先于新代码放量，否则新代码查列不存在）
-- ROLLBACK: 可逆——DROP 两列即回旧形态；已按新键落账的钱包流水/微信回退单
--   不受影响（键已落库），回滚后往返调整重新暴露撞键风险，须先停调整入口
-- TABLES: order_revenue_split（ADD adjustment_seq、wallet_pending_settle_cents）
-- COMPETITOR_REF: CB-085（分账回退腿/幂等口径；本迁移仅补轮次与待结算
--   记录列，无新业务能力面）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V663，本脚本取 V664；提交前父代理
--     再核最大号（并行 lane 可能占号），若被占则整体顺延并同步改本注释。
--   · 存量行两列默认 0：历史差额键无轮次后缀，新键带 :a<seq> 与历史键天然
--     不同域，不会与存量流水撞键；历史平台承担 VOIDED 行的保留额无法从
--     现有列可靠反推（与商户承担 VOIDED 不可区分），不回填，靠 settleAfter
--     自然到期，残留窗口见交付报告。

ALTER TABLE order_revenue_split
  ADD COLUMN IF NOT EXISTS adjustment_seq BIGINT NOT NULL DEFAULT 0;
ALTER TABLE order_revenue_split
  ADD COLUMN IF NOT EXISTS wallet_pending_settle_cents BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN order_revenue_split.adjustment_seq IS '差额调整轮次序号（幂等键不可变轮次元素，V664）';
COMMENT ON COLUMN order_revenue_split.wallet_pending_settle_cents IS '已入钱包但不由merchant_cents/状态表达的待结算额（分，平台承担保留/补记，V664）';
