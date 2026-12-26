-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（外部审查 H-03/H-04 核实属实：两状态列 VARCHAR(16) 写不进代码已在写的长状态值）
-- LOCK_RISK: low（两张小表 ALTER COLUMN TYPE 放宽 VARCHAR 长度为元数据变更不重写表；
--            DROP/ADD CHECK ... NOT VALID 只取短暂 ACCESS EXCLUSIVE 且不扫存量行）
-- ROLLING_COMPAT: breaking（含 ALTER COLUMN TYPE 与约束 DROP 后重建；尚无生产数据，
--                 测试服可停机窗口执行，迁移前停旧副本/停写。旧副本写 PARTIALLY_RECEIVED /
--                 BREAK_GLASS_PENDING 本就会被旧列宽与旧 CHECK 拒绝回滚，本迁移是修复而非收窄）
-- ROLLBACK: 可逆——先处置 PARTIALLY_RECEIVED / BREAK_GLASS_PENDING 行（结清或撤回），
--           再恢复 VARCHAR(16) 与旧 CHECK（调拨四态 / 配置复核六态中的旧列宽形态）
-- TABLES: warehouse_transfer_order (status VARCHAR(16)->(32), CHECK 补 PARTIALLY_RECEIVED),
--         system_config_change_request (status VARCHAR(16)->(32), CHECK 值域不变仅扩列宽)
-- COMPETITOR_REF: CB-009（仓储调拨与损耗）, CB-021（后台审计与双人复核）
-- NOTES:
--   · H-03：V193 建 warehouse_transfer_order.status VARCHAR(16) 且 CHECK 仅
--     DRAFT/SHIPPED/RECEIVED/CANCELLED；V617 部分收货后 WarehouseTransferService
--     写 18 字符 PARTIALLY_RECEIVED，超列宽且越 CHECK，部分收货事务整体回滚
--     （在途账表 status 已是 VARCHAR(32)，唯独调拨单头漏扩）。
--   · H-04：V620 建 system_config_change_request.status VARCHAR(16)；V639 把 CHECK
--     扩到含 19 字符 BREAK_GLASS_PENDING 却未扩列宽，破窗申请写不进。
--   · 两列统一扩到 VARCHAR(32) 与在途账表对齐；CHECK 以 NOT VALID 重建（不扫存量、
--     仍约束新写入），并纳入 check-status-enum-parity 三方对齐
--     （warehouse_transfer_status / system_config_change_status 字典族同步新增）。

ALTER TABLE warehouse_transfer_order
    ALTER COLUMN status TYPE VARCHAR(32);
ALTER TABLE warehouse_transfer_order DROP CONSTRAINT IF EXISTS chk_wh_transfer_status;
ALTER TABLE warehouse_transfer_order
  ADD CONSTRAINT chk_wh_transfer_status
  CHECK (status IN ('DRAFT', 'SHIPPED', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CANCELLED'))
  NOT VALID;

COMMENT ON COLUMN warehouse_transfer_order.status IS
    '调拨单状态：DRAFT 草稿 / SHIPPED 已发运 / PARTIALLY_RECEIVED 部分收货（剩余在途）/ RECEIVED 已收货 / CANCELLED 已取消（V647 扩列宽并补 CHECK）';

ALTER TABLE system_config_change_request
    ALTER COLUMN status TYPE VARCHAR(32);
ALTER TABLE system_config_change_request DROP CONSTRAINT IF EXISTS ck_sys_cfg_change_status;
ALTER TABLE system_config_change_request
  ADD CONSTRAINT ck_sys_cfg_change_status
  CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED',
                    'WITHDRAWN', 'BREAK_GLASS_PENDING'))
  NOT VALID;

COMMENT ON COLUMN system_config_change_request.status IS
    '危险配置复核单状态：PENDING 待复核 / APPROVED 已批准 / REJECTED 已驳回 / EXPIRED 已过期 / WITHDRAWN 已撤回 / BREAK_GLASS_PENDING 破窗待生效（V647 扩列宽）';
