-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low
-- ROLLBACK: 可逆——ALTER TABLE warehouse_stocktake DROP COLUMN completed_by, approved_by, approved_at
-- TABLES: warehouse_stocktake（盘点单，按仓×月一单，量级小；ADD COLUMN 无默认值时 PG 只改元数据）
-- COMPETITOR_REF: N/A（内部复核流程约束，无对外业务语义变更）
-- NOTES: P1-29（CODE_REVIEW_2026-12 §11.1）——盘点可自审自批：「完成」与「过账」合并成一个动作，
--        同一账号可走完全程，且 domain 无 approved_by，事后无法证明有没有第二人看过。
--        本迁移补三列，让「谁完成录入」「谁复核过账」可追溯：
--          completed_by  录入完成人（doComplete 写入）
--          approved_by   复核过账人（doAdjust 写入；与 completed_by 必须不同人）
--          approved_at   过账时刻
--        存量行三列为 NULL：语义是「历史单未留复核痕迹」，应用层按「允许他人补过账」处理，
--        不回溯填充（无真值可填，编造等于伪造审计痕迹）。
-- ADD COLUMN IF NOT EXISTS：V547 起的幂等约定，重跑安全。
ALTER TABLE warehouse_stocktake ADD COLUMN IF NOT EXISTS completed_by BIGINT;
ALTER TABLE warehouse_stocktake ADD COLUMN IF NOT EXISTS approved_by BIGINT;
ALTER TABLE warehouse_stocktake ADD COLUMN IF NOT EXISTS approved_at TIMESTAMPTZ;

COMMENT ON COLUMN warehouse_stocktake.completed_by IS '盘点录入完成人（P1-29 双人复核）';
COMMENT ON COLUMN warehouse_stocktake.approved_by IS '盘点复核过账人（必须 ≠ completed_by）';
COMMENT ON COLUMN warehouse_stocktake.approved_at IS '盘点过账时刻';
