-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查拍板：开门价格快照 + 预授权分档；仅新增列，存量行为零变化）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值，PG 11+ 只改元数据不重写表；CHECK 默认值 STANDARD 恒满足）
-- ROLLBACK: 可逆——删除本次新增 2 列（快照回落现价、档位回落现行预授权链，不影响已结算金额列）
-- TABLES: shopping_session（+1 列）, device_info（+1 列）
-- NOTES: price_snapshot_json 为开门时柜内目录价快照 {skuId: 单价分}，结算以此为目录价基数，
--        商户中途改价不影响在途会话；空=存量会话回落现价并告警计数。
--        preauth_tier ∈ STANDARD/HIGH，默认 STANDARD（饮料零食，现行预授权链不变）；
--        HIGH 为高价品类柜，冻结下限 10000 分（¥100），全局关闭预授权（0）仍压倒档位。
--        编号：原与并行批次同为 V602 撞号，2026-12-24 改为 V603（V602 留给 unpaid_auto_collected_template）。

ALTER TABLE shopping_session
    ADD COLUMN IF NOT EXISTS price_snapshot_json TEXT;

ALTER TABLE device_info
    ADD COLUMN IF NOT EXISTS preauth_tier VARCHAR(16) NOT NULL DEFAULT 'STANDARD';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_device_info_preauth_tier') THEN
        ALTER TABLE device_info
            ADD CONSTRAINT ck_device_info_preauth_tier CHECK (preauth_tier IN ('STANDARD', 'HIGH'));
    END IF;
END $$;
