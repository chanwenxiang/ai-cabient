-- MIGRATION_KIND: schema（device_fault_report 加状态闭环列 + 本人列表索引）
-- MIGRATION_REVIEWED: yes（2026-12-30 消费者残留闭环：报修此前只有提交、无状态字段，
--   消费者查不到进度、不能撤回、运营在异常中心结案后也无结果回流。加 status/
--   exception_id/handled_at/handle_note：提交时关联去重后的 DEVICE_FAULT 异常卡，
--   运营领取/结案同步回流报修行并站内信通知报修人；存量行默认 PENDING，
--   exception_id 为空的存量行不回流、消费者仍可撤回）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值，PG 11+ 不重写表；报修为低量表，
--   索引为普通 CREATE INDEX，短暂锁写）
-- ROLLING_COMPAT: compatible（新列有默认值，旧副本不写 status/exception_id、
--   读侧忽略；新代码部署须迁移先行，否则报修查/写新列不存在。回滚旧副本后
--   报修提交仍走异常中心，仅消费者进度/撤回不可用）
-- ROLLBACK: 可逆——DROP INDEX 与四列（代码须同步回滚，否则新代码查列不存在；
--   已落库的报修本体与异常卡保留）
-- TABLES: device_fault_report（ADD status/exception_id/handled_at/handle_note + 索引）
-- COMPETITOR_REF: not-applicable（既有报修表补状态列，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V665，本脚本取 V666；提交前父代理再核
--     最大号（并行 lane 可能占号），若被占则整体顺延并同步改本注释与代码注释。
--   · 不加 DB CHECK：status 值域（PENDING/PROCESSING/HANDLED/WITHDRAWN）由
--     DeviceFaultReportService 常量写入、CAS 更新守卫，避免 status-enum-parity
--     登记负担（同 V665 口径）；字典 device_fault_report_status 同批登记
--     shared-dict + SysDictBootstrap。
--   · exception_id 不加外键：异常卡可能被归档清理，报修行须保留结果快照
--     （handle_note/handled_at），外键会把清理路径卡死。

ALTER TABLE device_fault_report
  ADD COLUMN IF NOT EXISTS status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
  ADD COLUMN IF NOT EXISTS exception_id VARCHAR(64),
  ADD COLUMN IF NOT EXISTS handled_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS handle_note VARCHAR(512);
COMMENT ON COLUMN device_fault_report.status IS '报修状态：PENDING 待处理/PROCESSING 处理中/HANDLED 已处理/WITHDRAWN 已撤回（V666）';
COMMENT ON COLUMN device_fault_report.exception_id IS '关联的 DEVICE_FAULT 异常卡 id（去重后同一柜机多条报修共用一张卡，V666）';
COMMENT ON COLUMN device_fault_report.handle_note IS '运营结案结果说明快照（异常 resolution 截断 512，V666）';

CREATE INDEX IF NOT EXISTS idx_device_fault_report_user
  ON device_fault_report (user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_device_fault_report_exception
  ON device_fault_report (exception_id) WHERE exception_id IS NOT NULL;
