-- MIGRATION_KIND: backfill
-- 种类说明：schema（含存量回填/配置写入，按 backfill 显式声明）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 业务规则落码：欠款还清改衰减 1 档，新增历史累计列）
-- LOCK_RISK: low（ADD COLUMN 带默认值，PG 快速加列；回填 UPDATE 仅 unpaid_dunning_record 小表）
-- ROLLBACK: 可逆——DROP COLUMN lifetime_unpaid_count（仅运营画像计数，无业务事实丢失）
-- TABLES: unpaid_dunning_record（加列）
-- COMPETITOR_REF: N/A——欠款阶梯内部计数口径，非竞品功能对标项（阶梯范式依据见 UnpaidDunningService CB-011）
-- NOTES: 原 onUnpaidCleared 直接清零，反复逃单不可见；改衰减后 unpaid_count 为当前阶梯计数，
--        lifetime_unpaid_count 只增不减。存量回填以当前 unpaid_count 为下限（历史已清零部分无法恢复）。

ALTER TABLE unpaid_dunning_record
    ADD COLUMN IF NOT EXISTS lifetime_unpaid_count INTEGER NOT NULL DEFAULT 0;

UPDATE unpaid_dunning_record
   SET lifetime_unpaid_count = GREATEST(lifetime_unpaid_count, COALESCE(unpaid_count, 0))
 WHERE lifetime_unpaid_count < COALESCE(unpaid_count, 0);

COMMENT ON COLUMN unpaid_dunning_record.lifetime_unpaid_count IS '历史累计欠款次数（只增不减，还清仅衰减 unpaid_count）';
