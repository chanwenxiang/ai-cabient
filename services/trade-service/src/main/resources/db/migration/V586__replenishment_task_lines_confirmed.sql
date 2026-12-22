-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-22 四端审查 R-04：补货清单确认留痕，仅新增可空列）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS 无默认值，PG 只改元数据）
-- ROLLBACK: 可逆——删除新增列 lines_confirmed_at（撤销本次新增，不影响存量列）
-- TABLES: replenishment_task（+1 列，ADD COLUMN 无默认值）
-- COMPETITOR_REF: N/A（内部补货作业留痕字段，无对外业务语义变更）
-- NOTES: R-04（四端代码审查 2026-12-22）——商户端「确认商品与数量」只是前端内存门闩，
--        完成接口不校验清单已核对，跳过核对直接调 complete 会按计划量入柜。
--        本迁移记录确认清单时刻；存量行保持 NULL（语义=历史任务未留痕，不回溯编造）。

ALTER TABLE replenishment_task ADD COLUMN IF NOT EXISTS lines_confirmed_at TIMESTAMPTZ;

COMMENT ON COLUMN replenishment_task.lines_confirmed_at IS '补货清单确认时刻（R-04：商户确认商品与数量后写入，完成前必须非空）';
