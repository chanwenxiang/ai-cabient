-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low（删旧索引 + 建部分唯一索引，均非 CONCURRENTLY；warehouse_movement 线上 5 行，
--   锁窗口毫秒级；不改任何列、不写任何数据）
-- ROLLBACK: 可逆——
--   DROP INDEX IF EXISTS uk_wh_movement_idempotency_key;
--   CREATE UNIQUE INDEX IF NOT EXISTS uk_wh_movement_ref_business
--       ON warehouse_movement (ref_type, ref_id, bin_id, sku_id, batch_no, movement_type)
--       WHERE ref_id IS NOT NULL;
--   （回滚即恢复 V552 的业务组合索引，同货位同 sku+批次的第二次合法入库/移库会再次撞键 500）
-- TABLES: warehouse_movement（线上 5 行；idempotency_key 存量全 NULL）
-- COMPETITOR_REF: N/A（数据库约束修复，无对外业务语义变更）
-- NOTES: V552 的业务组合唯一索引 uk_wh_movement_ref_business 会**阻断合法的重复库存操作**，
--   且对主流路径根本不生效。本迁移只做两件事：删掉它，换成只对显式幂等键生效的唯一索引。
--
--   ① 为什么必须删（写入侧源码核实）：
--      · WarehouseBinService.inboundToBin（:170-172）→ WarehouseService.binStockChange
--        传 refType="BIN_INBOUND"、refId=String.valueOf(bin.getBinId()) ⇒ 流水的 ref_id 是
--        **本货位号**、bin_id 也是本货位、movement_type=BIN_STOCK。同一货位同 sku+批次的
--        第二次合法入库，六元组完全相同 ⇒ 撞唯一键 ⇒ 500。
--      · WarehouseBinService.moveBetweenBins（:219-222 → saveBinMovement:227-239）写两条：
--        refType="BIN_MOVE"，BIN_MOVE_OUT（bin=源、ref_id=对端 binId）/ BIN_MOVE_IN
--        （bin=目标、ref_id=源 binId）⇒ 同两货位间同 sku+批次的第二次移库同样撞键 500。
--      · 采购收货 / 出库 / 盘点等主流路径 bin_id 为 NULL，而 PG 唯一索引里 NULL 互不相等
--        ⇒ 该索引对它们**完全不生效**；V552 注释声称的「接入前靠它兜底重放」并没有落地。
--      结论：它只会在货位路径上误伤合法操作，在主流路径上又拦不住重放，两头都不成立。
--
--   ② 防重语义收口到应用层幂等键（语义对齐 payment_operation.idempotency_key）：
--      新索引只对 idempotency_key 非空的行生效，存量行（全 NULL）不受影响，迁移不会因存量数据失败。
--      🔴 **应用层写键仍待接入**：WarehouseMovement 实体没有 idempotencyKey 字段、
--      WarehouseService.recordWarehouseMovement（:1772-1785）也没写该列 ⇒ 本迁移上线后
--      该列恒为 NULL、新索引暂时空转，**不要把它当成"防重已落地"**。接入（写键 +
--      查重早退 / ON CONFLICT DO NOTHING）由后续批次完成；接入前重放防重能力弱于现状，
--      这是为解除误伤合法操作而付的代价，需与接入批次一起排期。
--      ⚠️ 口径提醒：本索引只排除 NULL，**不排除空串**（与 V208 supplier_payment 的
--      `IS NOT NULL AND <> ''` 不同口径）；应用层接入时要么不写该列（NULL），要么写非空键，
--      写空串会被当成一个真实幂等键而互相冲突 —— 如需与 V208 同口径，请业务确认后另批调整。
--
--   前置重复扫描（上线前必须先跑，命中即中止、不得直接迁移；本文件不会执行它）：
--      SELECT idempotency_key, count(*)
--      FROM warehouse_movement
--      WHERE idempotency_key IS NOT NULL
--      GROUP BY 1 HAVING count(*) > 1;
--   结论：新索引只管 idempotency_key 非空的行，线上 5 行该列全为 NULL ⇒ 预期 0 行、无冲突；
--   删索引本身不受数据影响（删索引不校验数据）。但该扫描是**上线前置动作**，本次未连服务器
--   实跑，任何环境应用本迁移前都必须先跑一遍，命中重复先清账再迁移。

DROP INDEX IF EXISTS uk_wh_movement_ref_business;

CREATE UNIQUE INDEX IF NOT EXISTS uk_wh_movement_idempotency_key
    ON warehouse_movement (idempotency_key)
    WHERE idempotency_key IS NOT NULL;
