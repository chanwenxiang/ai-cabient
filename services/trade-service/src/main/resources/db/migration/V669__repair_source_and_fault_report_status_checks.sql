-- MIGRATION_KIND: schema（repair_ticket.source 与 device_fault_report.status 补 CHECK）
-- MIGRATION_REVIEWED: yes（2026-12-30 中危 57：V665/V666 新状态域故意不加 CHECK
--   绕过 status-enum-parity 登记，值域只靠 service 常量；本迁移前向补 NOT VALID
--   CHECK 并登记 inventory + 字典族三方对齐，不改已执行 V665/V666）
-- LOCK_RISK: low（DROP/ADD CHECK NOT VALID 不扫存量，只取短暂锁）
-- ROLLING_COMPAT: compatible（值域与现有 service 写入一致，旧副本写入不受影响）
-- ROLLBACK: 可逆——DROP 两条 CHECK 即回 V665/V666 形态
-- TABLES: repair_ticket（chk_repair_ticket_source）、device_fault_report（chk_device_fault_report_status）
-- COMPETITOR_REF: not-applicable（既有状态列补约束，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V668，本脚本取 V669；提交前再核最大号。
--   · 字典族 repair_ticket_source / device_fault_report_status 已在 shared-dict
--     与 SysDictBootstrap 登记，本迁移同批登记 status-check-inventory。
--   · 存量脏值探针（部署前只读）：SELECT source, count(*) FROM repair_ticket
--     GROUP BY source；SELECT status, count(*) FROM device_fault_report GROUP BY status。

ALTER TABLE repair_ticket
  DROP CONSTRAINT IF EXISTS chk_repair_ticket_source;

ALTER TABLE repair_ticket
  ADD CONSTRAINT chk_repair_ticket_source
  CHECK (source IN ('OPS', 'MERCHANT'))
  NOT VALID;

ALTER TABLE device_fault_report
  DROP CONSTRAINT IF EXISTS chk_device_fault_report_status;

ALTER TABLE device_fault_report
  ADD CONSTRAINT chk_device_fault_report_status
  CHECK (status IN ('PENDING', 'PROCESSING', 'HANDLED', 'WITHDRAWN'))
  NOT VALID;
