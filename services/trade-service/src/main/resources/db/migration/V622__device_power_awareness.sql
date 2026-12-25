-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-24 将邑审查 P1-2 电源感知：新增供电状态列 + 锁因枚举扩 POWER；
--        将邑心跳/状态上报无电源字段，存量行恒 NULL，行为零变化——无信号绝不触发停售/拦截）
-- LOCK_RISK: low（ADD COLUMN 可空无默认值不重写表；CHECK 约束替换为短暂 ACCESS EXCLUSIVE，表量小）
-- ROLLING_COMPAT: breaking（DROP CONSTRAINT停售原因码CHECK；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——删除本次新增列并把 sales_lock_reason_code 约束收回 V604 四值
--        （回滚前须先把 POWER 锁行改判或解锁，否则约束重建失败）
-- TABLES: device_info（+4 列，扩 1 CHECK）
-- COMPETITOR_REF: not-applicable（设备供电状态为自有运维字段，非新建业务表；无竞品对照项）
-- NOTES: power_supply_status ∈ MAINS/BATTERY，NULL=从未收到电源信号（将邑现役恒 NULL）。
--        power_outage_since 仅首次断供上报写入、恢复市电清空，是电池将尽（约半小时续航，
--        估算剩余 <10 分钟拦截新开门）的估算锚点。判据见 DevicePowerService，
--        现场断电手动流程见 docs/ops/power-outage-runbook.md。
--        编号：落码时最大 V621，本批取 V622；并行批次可能占用，合并前复核。

ALTER TABLE device_info
    ADD COLUMN IF NOT EXISTS power_supply_status VARCHAR(16),
    ADD COLUMN IF NOT EXISTS power_outage_since TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS power_reported_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS battery_level_percent INTEGER;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_device_info_power_supply_status') THEN
        ALTER TABLE device_info
            ADD CONSTRAINT ck_device_info_power_supply_status
            CHECK (power_supply_status IS NULL OR power_supply_status IN ('MAINS', 'BATTERY'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_device_info_battery_level_percent') THEN
        ALTER TABLE device_info
            ADD CONSTRAINT ck_device_info_battery_level_percent
            CHECK (battery_level_percent IS NULL
                OR (battery_level_percent >= 0 AND battery_level_percent <= 100));
    END IF;
END $$;

-- 锁因枚举扩 POWER（电源自动停售）；V604 约束存在则替换，不存在则新建。
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_device_info_sales_lock_reason_code') THEN
        ALTER TABLE device_info DROP CONSTRAINT ck_device_info_sales_lock_reason_code;
    END IF;
    ALTER TABLE device_info
        ADD CONSTRAINT ck_device_info_sales_lock_reason_code
        CHECK (sales_lock_reason_code IS NULL
            OR sales_lock_reason_code IN ('MAINTENANCE', 'OFFLINE', 'MANUAL', 'LIFECYCLE', 'POWER'));
END $$;

COMMENT ON COLUMN device_info.power_supply_status IS '供电状态 MAINS/BATTERY；NULL=无电源信号（将邑现役恒NULL，不触发停售）';
COMMENT ON COLUMN device_info.power_outage_since IS '市电断供起始时刻（首次上报写入，恢复清空）';
COMMENT ON COLUMN device_info.battery_level_percent IS '备用电池电量百分比0-100，NULL=未知';
