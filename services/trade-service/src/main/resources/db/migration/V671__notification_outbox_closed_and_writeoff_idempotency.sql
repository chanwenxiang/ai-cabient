-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-30 运营/库存/设备面修复：高危4 消息 FAILED
--   关闭须同步停投 outbox，outbox 状态域扩 CLOSED 终态；低危 V667
--   chk_notification_log_status 此前 NOT VALID 无 VALIDATE，本迁移补验证；
--   低危商户报损无幂等键双击双单，inventory_adjustment 加 idempotency_key
--   与部分唯一索引。V665 孤儿权限已由并行 V670 修复，本迁移不重复）
-- LOCK_RISK: low（DROP/ADD CHECK NOT VALID 只取短暂锁；VALIDATE 取
--   SHARE UPDATE EXCLUSIVE 扫描校验不阻塞读写；ADD COLUMN 可空无默认值；
--   唯一索引为普通 CREATE INDEX，inventory_adjustment 为调整单量级表）
-- ROLLING_COMPAT: compatible（旧副本不写 CLOSED/idempotency_key；新代码部署
--   须迁移先行，否则关闭停投写 CLOSED 被旧 CHECK 拒、报损 insert 缺列）
-- ROLLBACK: 可逆——恢复 outbox 四值 CHECK（须先处置 CLOSED 行）、DROP
--   idempotency_key 列与唯一索引；VALIDATE 本身无回滚动作
-- TABLES: notification_dispatch_outbox（chk_notification_dispatch_outbox_status
--   值域扩 CLOSED）、notification_log（chk_notification_log_status VALIDATE）、
--   inventory_adjustment（ADD idempotency_key + 部分唯一索引）
-- COMPETITOR_REF: not-applicable（既有状态列扩值域与幂等列，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V670（V669/V670 为并行 lane 占用），
--     本脚本取 V671；提交前父代理再核最大号，若被占整体顺延并同步
--     status-check-inventory.json 的 migration 字段与代码注释。
--   · 字典族 notification_dispatch_outbox_status 同批登记 CLOSED
--     （shared-dict + SysDictBootstrap + status-check-inventory 三方对齐）。
--   · VALIDATE 若因存量脏状态失败，部署 fail-closed：先只读探针
--     SELECT status, count(*) FROM notification_log GROUP BY status；
--     SELECT status, count(*) FROM notification_dispatch_outbox GROUP BY status
--     核对脏值人工处置后再重跑，不得改已执行迁移。

ALTER TABLE notification_dispatch_outbox
  DROP CONSTRAINT IF EXISTS chk_notification_dispatch_outbox_status;

ALTER TABLE notification_dispatch_outbox
  ADD CONSTRAINT chk_notification_dispatch_outbox_status
  CHECK (status IN ('PENDING', 'FAILED', 'SENT', 'DEAD', 'CLOSED'))
  NOT VALID;

ALTER TABLE notification_dispatch_outbox
  VALIDATE CONSTRAINT chk_notification_dispatch_outbox_status;

ALTER TABLE notification_log
  VALIDATE CONSTRAINT chk_notification_log_status;

ALTER TABLE inventory_adjustment
  ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(64);

COMMENT ON COLUMN inventory_adjustment.idempotency_key IS
  '商户报损幂等键（V671，同提交人同键回放原单防双击双单）；NULL=旧客户端/非商户报损';

CREATE UNIQUE INDEX IF NOT EXISTS uk_inventory_adjustment_submitter_idempotency_sku
  ON inventory_adjustment (submitter_id, idempotency_key, sku_id)
  WHERE idempotency_key IS NOT NULL;
