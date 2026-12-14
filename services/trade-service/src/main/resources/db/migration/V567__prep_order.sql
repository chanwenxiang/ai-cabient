-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low（新建两张空表 + 索引，不触碰存量表；无数据回填）
-- ROLLBACK: 可逆——
--   DROP TABLE IF EXISTS prep_order_item;
--   DROP TABLE IF EXISTS prep_order;
--   （撤销即回到「确认生成直接建补货任务」的旧行为，已锁定的备货单记录一并丢失，
--     回滚前需先确认没有依赖 prep_order 的外发单据）
-- TABLES: prep_order（新）、prep_order_item（新）
-- COMPETITOR_REF: CB-104
-- NOTES: 2026-12-14 用户拍板「完整对齐竞品 + 锁定才建任务」。
--   旧行为：备货单「确认生成」直接调 selfInitiateTask 建补货任务/出库，没有单据实体
--   ⇒ 生成后只能跳「补货任务」，无法改量、撤销、打印，商户以为「备货变成了补货」。
--   新模型：生成 = 落一张 DRAFT 备货单（可改量/加品/移除）；锁定（LOCKED）时才建任务与出库；
--   撤销（CANCELLED）用于整单作废。明细保存生成时的库存/容量/建议值快照，
--   并带 device_sku_inventory.last_restock_qty 作为「上次配货后库存」（CB-051 同口径）。
--   同柜只允许一张 DRAFT：部分唯一索引兜住并发「一键生成」重复落单。

CREATE TABLE IF NOT EXISTS prep_order (
    prep_order_id   BIGSERIAL PRIMARY KEY,
    device_id       VARCHAR(64)  NOT NULL,
    merchant_id     VARCHAR(64),
    status          VARCHAR(16)  NOT NULL DEFAULT 'DRAFT',
    generated_by    BIGINT,
    generated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    locked_by       BIGINT,
    locked_at       TIMESTAMPTZ,
    cancelled_by    BIGINT,
    cancelled_at    TIMESTAMPTZ,
    task_id         BIGINT,
    outbound_id     BIGINT,
    remark          VARCHAR(255)
);

COMMENT ON TABLE prep_order IS '商户备货单（CB-104）：DRAFT 可改量，LOCKED 才生成补货任务与出库，CANCELLED 整单作废';
COMMENT ON COLUMN prep_order.status IS 'DRAFT=待锁定 / LOCKED=已锁定 / CANCELLED=已撤销';
COMMENT ON COLUMN prep_order.task_id IS '锁定后生成的补货任务 ID（未锁定为 NULL）';
COMMENT ON COLUMN prep_order.outbound_id IS '锁定后生成的出库单 ID（分仓无库存时可能为 NULL）';

CREATE INDEX IF NOT EXISTS idx_prep_order_device_status
    ON prep_order (device_id, status);

-- 同柜只允许一张待锁定备货单：并发「一键生成」时第二张撞键，由应用层回读复用
CREATE UNIQUE INDEX IF NOT EXISTS uk_prep_order_device_draft
    ON prep_order (device_id)
    WHERE status = 'DRAFT';

CREATE TABLE IF NOT EXISTS prep_order_item (
    item_id           BIGSERIAL PRIMARY KEY,
    prep_order_id     BIGINT       NOT NULL,
    sku_id            VARCHAR(64)  NOT NULL,
    current_qty       INT          NOT NULL DEFAULT 0,
    last_restock_qty  INT,
    capacity          INT          NOT NULL DEFAULT 0,
    suggest_qty       INT          NOT NULL DEFAULT 0,
    confirm_qty       INT          NOT NULL DEFAULT 0,
    checked           BOOLEAN      NOT NULL DEFAULT FALSE,
    pack_qty          INT          NOT NULL DEFAULT 1,
    unit              VARCHAR(16),
    CONSTRAINT uk_prep_order_item_sku UNIQUE (prep_order_id, sku_id)
);

COMMENT ON TABLE prep_order_item IS '备货单明细（CB-104）：保存生成时的库存/容量/建议值快照与商户确认值';
COMMENT ON COLUMN prep_order_item.last_restock_qty IS '上次配货后库存（device_sku_inventory.last_restock_qty 快照，CB-051）';
COMMENT ON COLUMN prep_order_item.checked IS '是否已人工核对（竞品「未核对」标签）';

CREATE INDEX IF NOT EXISTS idx_prep_order_item_order
    ON prep_order_item (prep_order_id);
