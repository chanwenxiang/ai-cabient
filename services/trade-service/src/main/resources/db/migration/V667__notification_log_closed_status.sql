-- MIGRATION_KIND: schema（notification_log 状态值域扩 CLOSED）
-- MIGRATION_REVIEWED: yes（2026-12-30 后台残留闭环：消息记录 FAILED 此前无重试/关闭动作，
--   失败行永远挂在列表里无法处置。重试走 outbox 回置重投；确认不再投递的失败行由运营
--   关闭为 CLOSED（CAS 仅 FAILED→CLOSED，原因进审计），故 CHECK 值域须扩 CLOSED。
--   字典 notification_log_status 同批登记 shared-dict + SysDictBootstrap，
--   notification_biz_type 补 MERCHANT_QUALIFICATION（资质审核结果通知商户全团队））
-- LOCK_RISK: low（DROP/ADD CHECK 只取短暂锁，NOT VALID 不扫存量，同 V513 形态）
-- ROLLING_COMPAT: compatible（旧副本不写 CLOSED、读侧未知状态走兜底标签；
--   新代码部署须迁移先行，否则关闭动作写 CLOSED 被旧 CHECK 拒）
-- ROLLBACK: 可逆——恢复 V513 的两值 CHECK（须先把 CLOSED 行处置/改回 FAILED，
--   否则 NOT VALID 形态虽不扫存量，后续 VALIDATE 会失败）
-- TABLES: notification_log（chk_notification_log_status 值域扩 CLOSED）
-- COMPETITOR_REF: not-applicable（既有状态约束扩值，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V666，本脚本取 V667；提交前父代理再核
--     最大号（并行 lane 可能占号），若被占则整体顺延并同步改本注释与代码注释。
--   · status 列宽 VARCHAR 足够容纳 CLOSED（6 字符），无需改列。

ALTER TABLE notification_log
  DROP CONSTRAINT IF EXISTS chk_notification_log_status;

ALTER TABLE notification_log
  ADD CONSTRAINT chk_notification_log_status
  CHECK (status IN ('SENT', 'FAILED', 'CLOSED'))
  NOT VALID;
