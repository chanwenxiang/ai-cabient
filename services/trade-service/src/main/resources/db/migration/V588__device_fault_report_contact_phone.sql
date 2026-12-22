-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-22 四端审查 C-12：报修联系方式结构化存储，仅新增可空列）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS 无默认值，PG 只改元数据）
-- ROLLBACK: 可逆——删除新增列 contact_phone（撤销本次新增，不影响存量列）
-- TABLES: device_fault_report（+1 列，ADD COLUMN 无默认值）
-- COMPETITOR_REF: N/A（内部报修工单联系方式字段，无对外业务语义变更）
-- NOTES: C-12（四端代码审查 2026-12-22）——报修页原先把手机号拼进 description 明码落库，
--        无法脱敏/结构化查询；改为独立 contact_phone 字段，存量行保持 NULL。

ALTER TABLE device_fault_report ADD COLUMN IF NOT EXISTS contact_phone VARCHAR(32);

COMMENT ON COLUMN device_fault_report.contact_phone IS '报修联系电话（C-12：与问题描述分离，便于脱敏展示与查询）';
