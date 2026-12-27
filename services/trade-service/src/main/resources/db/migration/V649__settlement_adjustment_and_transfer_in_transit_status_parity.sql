-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（外部审查 L-15 核实：V640 调整单状态 CHECK 未 NOT VALID 且未登记
--   check-status-enum-parity；V617 在途账表 status 根本无 CHECK。已发布迁移不改 checksum，
--   本迁移前向重建/新增 NOT VALID 并登记三方对齐）
-- LOCK_RISK: low（两张小表 DROP/ADD CHECK ... NOT VALID 只取短暂 ACCESS EXCLUSIVE，
--   不扫存量行；新写入即受约束，存量脏值靠部署前探针 + 后续 VALIDATE 运维动作）
-- ROLLING_COMPAT: breaking（约束 DROP 后重建；尚无生产数据，测试服可停机窗口执行，
--   迁移前停旧副本/停写。调整单值域与 V640 完全一致、在途账值域与代码写点完全一致，
--   旧副本合法写入不受影响）
-- ROLLBACK: 可逆——调整单 CHECK 恢复 V640 形态（同值域、无 NOT VALID）；
--   DROP CONSTRAINT chk_wh_transfer_in_transit_status 恢复在途账无状态 CHECK 形态
-- TABLES: merchant_settlement_bill_adjustment (状态 CHECK 同值域 NOT VALID 重建),
--         warehouse_transfer_in_transit (新增状态 CHECK NOT VALID)
-- COMPETITOR_REF: CB-020（月结调整单）, CB-009（仓储调拨在途）
-- NOTES:
--   · L-15 逐条处置（已发布迁移一律不改，避免 Flyway checksum 漂移）：
--     - V617 数量类 CHECK（returned_qty>=0 / received+loss+returned<=quantity /
--       在途账数量恒等式）非状态域、门禁 extractChecks 只认 CHECK (col IN (...))，
--       且已 validated；前向重建为 NOT VALID 只会降 convalidated、无收益，不动。
--       但 V617 新表 warehouse_transfer_in_transit.status 无 CHECK 是真缺口，本迁移补。
--     - V628/V639 的 ck_sys_cfg_change_status 已被 V647 以 NOT VALID 重建并登记
--       inventory（system_config_change_status 族），前向已收口，不重复登记旧文件
--       （旧文件含 DML/非 schema 头，登记进门禁清单反而假红）。
--     - V630 金额类 CHECK（fee_bps 区间 / refund_return 上限）同 V617 数量类：
--       非状态域、已 validated，不动。
--     - V640 ck_settlement_bill_adjustment_status 值域正确但未 NOT VALID、未登记，
--       本迁移同名同值域 NOT VALID 重建后登记（同 V634/V643/V647 先例）。
--   · 在途账值域写点穷举：WarehouseTransferService 发运写 IN_TRANSIT、
--     syncInTransitLedger 写 PARTIALLY_RECEIVED/RECEIVED/CLOSED，V617 回填同四值，
--     DDL DEFAULT 'IN_TRANSIT' 在域内。调整单写点：PENDING 建单、APPROVED/REJECTED
--     审批、CANCELLED 取消（MerchantSettlementBillAdjustmentService），DEFAULT 'PENDING'。
--   · 部署前脏值探针（应返回 0 行；非 0 先处置再考虑 VALIDATE，迁移内不 VALIDATE）：
--       SELECT status, count(*) FROM merchant_settlement_bill_adjustment
--        WHERE status NOT IN ('PENDING','APPROVED','REJECTED','CANCELLED') GROUP BY 1;
--       SELECT status, count(*) FROM warehouse_transfer_in_transit
--        WHERE status NOT IN ('IN_TRANSIT','PARTIALLY_RECEIVED','RECEIVED','CLOSED')
--        GROUP BY 1;

ALTER TABLE merchant_settlement_bill_adjustment
    DROP CONSTRAINT IF EXISTS ck_settlement_bill_adjustment_status;
ALTER TABLE merchant_settlement_bill_adjustment
  ADD CONSTRAINT ck_settlement_bill_adjustment_status
  CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'))
  NOT VALID;

COMMENT ON COLUMN merchant_settlement_bill_adjustment.status IS
    '月结调整单状态：PENDING 待审批 / APPROVED 已通过 / REJECTED 已驳回 / CANCELLED 已取消（V649 NOT VALID 重建并纳入状态门禁）';

ALTER TABLE warehouse_transfer_in_transit
    DROP CONSTRAINT IF EXISTS chk_wh_transfer_in_transit_status;
ALTER TABLE warehouse_transfer_in_transit
  ADD CONSTRAINT chk_wh_transfer_in_transit_status
  CHECK (status IN ('IN_TRANSIT', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CLOSED'))
  NOT VALID;

COMMENT ON COLUMN warehouse_transfer_in_transit.status IS
    '调拨在途账状态：IN_TRANSIT 在途 / PARTIALLY_RECEIVED 部分收货 / RECEIVED 已收货 / CLOSED 已结清（损耗/退回结清，V649 补 CHECK 并纳入状态门禁）';
