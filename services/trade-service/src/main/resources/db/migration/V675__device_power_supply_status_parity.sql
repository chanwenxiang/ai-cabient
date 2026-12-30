-- MIGRATION_KIND: schema（device_info.power_supply_status CHECK 前向重建登记）
-- MIGRATION_REVIEWED: yes（2026-12-30 收口 lane B：V622 的
--   ck_device_info_power_supply_status 藏在 DO $$ 块内且为
--   CHECK (power_supply_status IS NULL OR power_supply_status IN (...)) 形态，
--   check-status-enum-parity 的 extractChecks 解析不到 ⇒ R9b 判该状态列无
--   CHECK、三方对齐全盲。同值域 NOT VALID 前向重建为可解析形态并登记
--   inventory + 字典族 device_power_supply_status，不改已执行 V622；
--   CHECK (col IN (...)) 对 NULL 恒放行，与原 IS NULL OR 语义等价）
-- LOCK_RISK: low（DROP/ADD CHECK NOT VALID 不扫存量，只取短暂锁）
-- ROLLING_COMPAT: compatible（值域与 DevicePowerService 写入 MAINS/BATTERY
--   一致，NULL=无电源信号语义不变，旧副本写入不受影响）
-- ROLLBACK: 可逆——恢复 V622 的 DO $$ 形态约束即回原状
-- TABLES: device_info（ck_device_info_power_supply_status）
-- COMPETITOR_REF: not-applicable（既有状态列约束重建登记，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V674，本脚本取 V675；提交前再核最大号，
--     若被占整体顺延并同步 check-status-enum-parity MIGRATIONS 与
--     status-check-inventory.json 的 migration 字段。
--   · 字典族 device_power_supply_status 同批登记 shared-dict +
--     SysDictBootstrap + status-check-inventory 三方对齐。
--   · 存量脏值探针（部署前只读）：SELECT power_supply_status, count(*)
--     FROM device_info GROUP BY power_supply_status。

ALTER TABLE device_info
  DROP CONSTRAINT IF EXISTS ck_device_info_power_supply_status;

ALTER TABLE device_info
  ADD CONSTRAINT ck_device_info_power_supply_status
  CHECK (power_supply_status IN ('MAINS', 'BATTERY'))
  NOT VALID;
