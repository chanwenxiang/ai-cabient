-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查第二轮拍板：生命周期前置检查/补货截止优先级/锁机原因枚举/商品召回；仅新增列与索引，存量行为零变化）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值 PG11+ 不重写表；索引为普通 CREATE INDEX，表量小可接受）
-- ROLLBACK: 可逆——删除本次新增列与索引（截止/优先级回落无 SLA、锁机原因回落自由文本、召回标记丢失不影响已停售状态）
-- TABLES: replenishment_task（+2 列 +1 索引）, device_info（+2 列）, sku_catalog（+2 列）
-- NOTES: due_at/priority 售空 HIGH 4h、低库存 NORMAL 24h（后台可配）；PENDING 过截止由
--        ReplenishmentTimeoutScheduler 终结释放自动补货防重。sales_lock_reason_code ∈
--        MAINTENANCE/OFFLINE/MANUAL/LIFECYCLE，消费者文案按枚举区分，维修可带预计恢复时间。
--        off_shelf_mode 默认 STOP_REPLENISH（停补卖完为止），RECALL 为召回立即停售+回收任务。
--        编号：落码时最大 V603，本批取 V604；并行批次可能占用，合并前复核。

ALTER TABLE replenishment_task
    ADD COLUMN IF NOT EXISTS due_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS priority VARCHAR(16) NOT NULL DEFAULT 'NORMAL';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_replenishment_task_priority') THEN
        ALTER TABLE replenishment_task
            ADD CONSTRAINT ck_replenishment_task_priority CHECK (priority IN ('HIGH', 'NORMAL'));
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_replenishment_task_pending_due
    ON replenishment_task (status, due_at);

ALTER TABLE device_info
    ADD COLUMN IF NOT EXISTS sales_lock_reason_code VARCHAR(32),
    ADD COLUMN IF NOT EXISTS sales_lock_expected_recovery_at TIMESTAMPTZ;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_device_info_sales_lock_reason_code') THEN
        ALTER TABLE device_info
            ADD CONSTRAINT ck_device_info_sales_lock_reason_code
            CHECK (sales_lock_reason_code IS NULL
                OR sales_lock_reason_code IN ('MAINTENANCE', 'OFFLINE', 'MANUAL', 'LIFECYCLE'));
    END IF;
END $$;

ALTER TABLE sku_catalog
    ADD COLUMN IF NOT EXISTS off_shelf_mode VARCHAR(16) NOT NULL DEFAULT 'STOP_REPLENISH',
    ADD COLUMN IF NOT EXISTS recalled_at TIMESTAMPTZ;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_sku_catalog_off_shelf_mode') THEN
        ALTER TABLE sku_catalog
            ADD CONSTRAINT ck_sku_catalog_off_shelf_mode
            CHECK (off_shelf_mode IN ('STOP_REPLENISH', 'RECALL'));
    END IF;
END $$;
