-- MIGRATION_KIND: backfill（新表+加列+存量调拨在途回填+scheduled_task 种子）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 第四轮 C9 盘盈效期 / C10 调拨在途资产账）
-- COMPETITOR_REF: CB-009
-- LOCK_RISK: low（inventory_adjustment/warehouse_transfer_line 加可空/默认列；新表；回填仅 SHIPPED/RECEIVED 调拨行，量级小）
-- ROLLBACK: DROP TABLE warehouse_transfer_in_transit；ALTER TABLE warehouse_transfer_line DROP COLUMN returned_qty；
--           ALTER TABLE inventory_adjustment DROP COLUMN production_date, DROP COLUMN expiry_date, DROP COLUMN expiry_verified_at；
--           删除 transfer-in-transit-overdue 种子行。已入 BLOCKED 的盘盈批次不回滚（食品安全语义）。
-- TABLES: inventory_adjustment (+3列), warehouse_transfer_line (+returned_qty), warehouse_transfer_in_transit (new), scheduled_task (+1)
-- NOTES:
--   · C9：盘盈实际生产/到期日随调整单落账；未录入/已过期审批后入 BLOCKED 待核批次，
--     核实实际效期后放行。禁止 today+shelfLife 伪造新鲜效期。
--   · C10：发运扣调出仓后货物占用转入 warehouse_transfer_in_transit，收货/损耗/退回逐笔结清，
--     支持部分收货（剩余继续在途）；发运+72h 未结清由定时扫描落异常卡。
--   · 存量回填：已发运/已收货调拨行按行字段生成在途账（RECEIVED 视为结清），幂等 ON CONFLICT。

ALTER TABLE inventory_adjustment
    ADD COLUMN IF NOT EXISTS production_date DATE,
    ADD COLUMN IF NOT EXISTS expiry_date DATE,
    ADD COLUMN IF NOT EXISTS expiry_verified_at TIMESTAMPTZ;

COMMENT ON COLUMN inventory_adjustment.production_date IS 'V617 C9 盘盈实物实际生产日期；null=未录入';
COMMENT ON COLUMN inventory_adjustment.expiry_date IS 'V617 C9 盘盈实物实际到期日期；null=未录入，审批后入 BLOCKED 待核，禁止伪造新鲜效期';
COMMENT ON COLUMN inventory_adjustment.expiry_verified_at IS 'V617 C9 效期核实放行时刻';

ALTER TABLE warehouse_transfer_line
    ADD COLUMN IF NOT EXISTS returned_qty INTEGER NOT NULL DEFAULT 0;

ALTER TABLE warehouse_transfer_line
    DROP CONSTRAINT IF EXISTS chk_wh_transfer_returned_nonneg;
ALTER TABLE warehouse_transfer_line
    ADD CONSTRAINT chk_wh_transfer_returned_nonneg CHECK (returned_qty >= 0);

-- 部分收货后 received+loss+returned 不得超过发运量（差额即在途）
ALTER TABLE warehouse_transfer_line
    DROP CONSTRAINT IF EXISTS chk_wh_transfer_loss;
ALTER TABLE warehouse_transfer_line
    ADD CONSTRAINT chk_wh_transfer_loss
        CHECK (received_qty + loss_qty + returned_qty <= quantity);

COMMENT ON COLUMN warehouse_transfer_line.returned_qty IS 'V617 C10 累计退回调出仓数量；quantity-received-loss-returned=在途量';

CREATE TABLE IF NOT EXISTS warehouse_transfer_in_transit (
    transit_id        BIGSERIAL PRIMARY KEY,
    transfer_id       BIGINT NOT NULL,
    line_id           BIGINT NOT NULL,
    from_warehouse_id VARCHAR(64) NOT NULL,
    to_warehouse_id   VARCHAR(64) NOT NULL,
    sku_id            VARCHAR(64) NOT NULL,
    batch_no          VARCHAR(128) NOT NULL DEFAULT '',
    expiry_date       DATE,
    shipped_qty       INTEGER NOT NULL,
    received_qty      INTEGER NOT NULL DEFAULT 0,
    loss_qty          INTEGER NOT NULL DEFAULT 0,
    returned_qty      INTEGER NOT NULL DEFAULT 0,
    status            VARCHAR(32) NOT NULL DEFAULT 'IN_TRANSIT',
    shipped_at        TIMESTAMPTZ NOT NULL,
    due_at            TIMESTAMPTZ NOT NULL,
    last_received_at  TIMESTAMPTZ,
    overdue_alerted_at TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_wh_transfer_in_transit_line UNIQUE (line_id),
    CONSTRAINT chk_wh_transfer_in_transit_qty CHECK (
        shipped_qty >= 0 AND received_qty >= 0 AND loss_qty >= 0 AND returned_qty >= 0
        AND received_qty + loss_qty + returned_qty <= shipped_qty)
);

CREATE INDEX IF NOT EXISTS idx_wh_transfer_in_transit_overdue
    ON warehouse_transfer_in_transit (due_at)
    WHERE status IN ('IN_TRANSIT', 'PARTIALLY_RECEIVED');
CREATE INDEX IF NOT EXISTS idx_wh_transfer_in_transit_transfer
    ON warehouse_transfer_in_transit (transfer_id);

COMMENT ON TABLE warehouse_transfer_in_transit IS 'V617 C10 调拨在途资产账：发出扣减后占用在此，收货/损耗/退回结清；shipped=received+loss+returned+在途';

-- 存量回填：已发运未收（在途）与已收货（结清）调拨行生成账行，幂等。
INSERT INTO warehouse_transfer_in_transit (
    transfer_id, line_id, from_warehouse_id, to_warehouse_id, sku_id, batch_no, expiry_date,
    shipped_qty, received_qty, loss_qty, returned_qty, status, shipped_at, due_at, created_at, updated_at)
SELECT o.transfer_id, l.line_id, o.from_warehouse_id, o.to_warehouse_id, l.sku_id,
       COALESCE(l.batch_no, ''), l.expiry_date,
       l.quantity, l.received_qty, l.loss_qty, l.returned_qty,
       CASE WHEN l.received_qty + l.loss_qty + l.returned_qty >= l.quantity
            THEN CASE WHEN l.received_qty > 0 THEN 'RECEIVED' ELSE 'CLOSED' END
            WHEN l.received_qty + l.loss_qty + l.returned_qty > 0 THEN 'PARTIALLY_RECEIVED'
            ELSE 'IN_TRANSIT' END,
       COALESCE(o.shipped_at, o.created_at, NOW()),
       COALESCE(o.shipped_at, o.created_at, NOW()) + INTERVAL '72 hours',
       NOW(), NOW()
FROM warehouse_transfer_order o
JOIN warehouse_transfer_line l ON l.transfer_id = o.transfer_id
WHERE o.status IN ('SHIPPED', 'PARTIALLY_RECEIVED', 'RECEIVED')
ON CONFLICT (line_id) DO NOTHING;

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('transfer-in-transit-overdue', '调拨在途超时异常扫描', 'WAREHOUSE', '每小时', TRUE,
 'V617 C10：发运超72h仍有在途量的调拨单落异常卡 TRANSFER_IN_TRANSIT_OVERDUE（按单去重）')
ON CONFLICT (task_key) DO NOTHING;
