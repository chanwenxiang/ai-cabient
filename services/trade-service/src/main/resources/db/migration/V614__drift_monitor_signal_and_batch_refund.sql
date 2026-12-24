-- MIGRATION_KIND: backfill（新表 inventory_drift_signal / batch_refund / batch_refund_item + scheduled_task 种子）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 漂移监控与批量退款：扣减不足409信号落库、SKU×柜日级告警、运营批量退款通道）
-- LOCK_RISK: low（仅 CREATE TABLE IF NOT EXISTS 新表与新表索引、scheduled_task 单行种子，无存量表改动）
-- ROLLBACK: 可逆——DROP 三张新表并删除 recognition-drift-monitor 任务种子行；信号/批次为监控与操作记录，删除不丢资金账（退款真值在 cabinet_order/payment_operation/refund_flow）
-- COMPETITOR_REF: CB-006,CB-019
-- TABLES: inventory_drift_signal, batch_refund, batch_refund_item, scheduled_task（+1 行）
-- NOTES:
--   · 编号收口（2026-12-24）：原 V613，因 V611 撞号顺延改 V614（V611 payscore / V612 recognition_raw / V613 supplier / V614 本批 / V615 video）。
--   · inventory_drift_signal 记录识别扣减库存不足 409（独立事务落库，结算回滚不丢）；
--     dedup_key 唯一（refId+sku），无 ref 时为 NULL 可多行。历史 409 无信号不可追溯。
--   · batch_refund(_item) 为批量退款批次与逐单明细：client_batch_id 唯一防重复建批，
--     (batch_id, order_id) 唯一防同批重复单；金额均为分（*_cents）。
--   · 阈值/上限走配置项（aicabinet.drift-monitor.* / aicabinet.batch-refund.*），本迁移不落配置行；
--     权限复用 ops:dispute（报表）与 ops:order:refund（批量退款），不新增权限点。

CREATE TABLE IF NOT EXISTS inventory_drift_signal (
    signal_id   BIGSERIAL PRIMARY KEY,
    device_id   VARCHAR(64) NOT NULL,
    sku_id      VARCHAR(64),
    signal_type VARCHAR(32) NOT NULL,
    ref_id      VARCHAR(128),
    detail      VARCHAR(500),
    dedup_key   VARCHAR(256) UNIQUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_drift_signal_device_time
    ON inventory_drift_signal (device_id, signal_type, created_at);
CREATE INDEX IF NOT EXISTS idx_drift_signal_device_sku_time
    ON inventory_drift_signal (device_id, sku_id, created_at);

CREATE TABLE IF NOT EXISTS batch_refund (
    batch_id             VARCHAR(64) PRIMARY KEY,
    client_batch_id      VARCHAR(128) NOT NULL UNIQUE,
    device_id            VARCHAR(64) NOT NULL,
    window_from          TIMESTAMPTZ NOT NULL,
    window_to            TIMESTAMPTZ NOT NULL,
    reason               VARCHAR(256) NOT NULL,
    restore_inventory    BOOLEAN,
    responsibility_party VARCHAR(16) NOT NULL DEFAULT 'MERCHANT',
    status               VARCHAR(32) NOT NULL,
    total_orders         INT NOT NULL DEFAULT 0,
    total_amount_cents   BIGINT NOT NULL DEFAULT 0,
    refunded_cents       BIGINT NOT NULL DEFAULT 0,
    success_count        INT NOT NULL DEFAULT 0,
    failure_count        INT NOT NULL DEFAULT 0,
    operator_id          BIGINT,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    executed_at          TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS batch_refund_item (
    item_id       BIGSERIAL PRIMARY KEY,
    batch_id      VARCHAR(64) NOT NULL REFERENCES batch_refund (batch_id),
    order_id      VARCHAR(64) NOT NULL,
    amount_cents  BIGINT NOT NULL DEFAULT 0,
    refunded_cents BIGINT NOT NULL DEFAULT 0,
    status        VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    error_message VARCHAR(500),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (batch_id, order_id)
);
CREATE INDEX IF NOT EXISTS idx_batch_refund_item_batch
    ON batch_refund_item (batch_id, status);

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, remark) VALUES
('recognition-drift-monitor', '库存/识别漂移监控', 'TRADE', '每 60 分钟',
 '柜级漂移率（空单/争议/已退款）与扣减不足409信号、SKU×柜争议/退款率日级聚合，超阈值（样本下限防误报）报 INVENTORY_DRIFT_DEVICE / RECOGNITION_SKU_DRIFT 异常卡；纯告警不动库存/资金')
ON CONFLICT (task_key) DO NOTHING;
