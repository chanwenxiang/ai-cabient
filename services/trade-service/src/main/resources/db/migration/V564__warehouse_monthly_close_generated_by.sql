-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low
-- ROLLBACK: 可逆——ALTER TABLE warehouse_monthly_close DROP COLUMN IF EXISTS generated_by, DROP COLUMN IF EXISTS generated_by_name;
-- TABLES: warehouse_monthly_close（仓×月一张单，量级小；ADD COLUMN 无默认值时 PG 只改元数据）
-- COMPETITOR_REF: N/A（月结审批换人属内部复核流程约束，与 V549 盘点双人复核同族，无对外业务语义变更）
-- NOTES: 审计 2026-12 §11（权限缺陷 #2）——月结单无「生成人」，approve 只判状态：
--        同一账号可走完 生成→改数（updateLine）→审批→CLAIM 索赔 全程，差异金额定案后不可逆，
--        事后无法证明有没有第二人看过。本迁移补两列，让「谁生成」「谁审批」可追溯：
--          generated_by       生成人（insertSheet 写入；自动任务 operatorId=0）
--          generated_by_name  生成人显示名（与 approved_by_name 同款解析链路）
--        存量行两列为 NULL：语义是「历史单未留生成痕迹」，应用层按「允许他人审批」放行
--        （与 WarehouseStocktakeService 盘点换人 P1-29/V549 同口径），不回溯填充
--        （无真值可填，编造等于伪造审计痕迹）。
-- ADD COLUMN IF NOT EXISTS：V547 起的幂等约定，重跑安全。
ALTER TABLE warehouse_monthly_close ADD COLUMN IF NOT EXISTS generated_by BIGINT;
ALTER TABLE warehouse_monthly_close ADD COLUMN IF NOT EXISTS generated_by_name VARCHAR(64);

COMMENT ON COLUMN warehouse_monthly_close.generated_by IS '月结单生成人（V564 双人复核：审批人必须 ≠ 生成人；NULL=历史行未留痕）';
COMMENT ON COLUMN warehouse_monthly_close.generated_by_name IS '月结单生成人显示名';
