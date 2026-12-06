-- MIGRATION_KIND: fix
-- MIGRATION_REVIEWED: 2026-12-06
-- LOCK_RISK: SHARE UPDATE EXCLUSIVE（DROP CONSTRAINT 元数据级，不扫全表）
-- ROLLBACK: ALTER TABLE wallet_account ADD CONSTRAINT ck_wallet_account_balance_nonneg CHECK (balance_cents >= 0) NOT VALID
-- TABLES: wallet_account
-- COMPETITOR_REF: N/A
-- NOTES: §04#7 修正——V550 给 wallet_account.balance_cents 加的 CHECK(>=0) 语义错误。
--   欠费（arrears）域 wallet_account.balance **业务上允许负值**：负余额=欠费，是
--   WalletArrearsLock 锁柜机制的触发条件（WalletArrearsLockSqlIT/ WalletArrearsSqlIT
--   造数直接 INSERT 负余额，CI integration 9 例被 CHECK 拒即暴露）。V550 巡检时 dev 库
--   恰好 0 负值，「数据恒正」被误判成「语义恒正」（铁律 12：像 bug 先假设刻意设计，
--   「数据没有」不等于「语义禁止」）。其余 21 列的 CHECK 语义不受影响，保留。
--   V551 的 VALIDATE 同步失效于本列（约束已删，validate 无对象可校）。

ALTER TABLE wallet_account DROP CONSTRAINT IF EXISTS ck_wallet_account_balance_nonneg;

-- wallet_ledger.balance_after 同类语义错误：欠费场景流水余额同样可以为负
-- （余额转负那一刻的 ledger 行 balance_after<0，WalletArrears IT 造数 SPLIT_REVERSE
--   -10000 即被拒）。流水列本身（amount_cents）方向语义 V550 已排除，此处只撤余额列。
ALTER TABLE wallet_ledger DROP CONSTRAINT IF EXISTS ck_wallet_ledger_balance_after_nonneg;

