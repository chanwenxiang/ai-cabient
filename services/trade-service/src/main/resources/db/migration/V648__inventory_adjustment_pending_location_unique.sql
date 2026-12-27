-- MIGRATION_KIND: schema（inventory_adjustment 待审批唯一索引补 NULL 盲区，无数据写入）
-- MIGRATION_REVIEWED: yes（残留补修：V589 唯一索引 (device_id, sku_id) WHERE status='PENDING'
--   在 V637 把 device_id 放宽可空、新增 warehouse_id 后，仓库单 device_id=NULL，
--   PostgreSQL 视 NULL 互不相等，同仓同 SKU 可落多张待审批单，索引不去重；
--   应用层已加仓库×SKU 锁 + findPendingByWarehouseIdAndSkuId 显式查，本迁移补 DB 兜底）
-- LOCK_RISK: low（inventory_adjustment 为小表；CREATE UNIQUE INDEX 持 SHARE 锁，
--   阻塞写不阻塞读，Flyway 社区版事务块内不能跑 CONCURRENTLY，对齐 V645 先例）
-- ROLLING_COMPAT: breaking（唯一性收紧：旧副本并发重复提交仓库待审批单将由落单变为
--   唯一键冲突；且存量若已有重复待审批单，本迁移前置检查会直接失败阻断部署。
--   尚无生产，测试服停机/低峰窗口执行，迁移前停旧副本/停写，并先跑下方重复探针清理）
-- ROLLBACK: 可逆——DROP INDEX uk_inventory_adjustment_pending_location_sku，并按 V589
--   定义重建 uk_inventory_adjustment_pending_sku (device_id, sku_id) WHERE status='PENDING'
--   （回滚后仓库单重新失去 DB 去重，仅剩应用层锁+显式查）
-- TABLES: inventory_adjustment（+1 表达式唯一索引，-1 冗余旧唯一索引；无列/数据变更）
-- COMPETITOR_REF: CB-017, CB-091, CB-090（沿用 V589 库存盘盈调整审批对标；
--   本迁移仅补同一审批单唯一性兜底，无新业务能力面）
-- NOTES:
--   · 列核实：device_id VARCHAR(64)（V589 建 NOT NULL，V637 放宽可空）、
--     warehouse_id VARCHAR(64) 可空（V637 新增）、sku_id VARCHAR(64) NOT NULL、
--     status VARCHAR(16)；ck_inventory_adjustment_location 保证 device/warehouse
--     恰好一边非空。故 COALESCE(device_id,'') / COALESCE(warehouse_id,'') 把
--     NULL 归一为 '' 后，设备单键为 (device,'',sku)、仓库单键为 ('',warehouse,sku)，
--     两类位置互不碰撞，同位置同 SKU 待审批单全局唯一（盘盈/盘亏/仓库报损同口径，
--     与 V589 设备侧原语义一致）。sku_id 非空无需归一。
--   · 存量重复处理：迁移内不删、不作废、不改状态任何业务单（保留哪张属业务决定，
--     不猜语义）。前置 DO 块先查重复组，存在即 RAISE EXCEPTION 列明位置/SKU/单号
--     并中止迁移（事务回滚，旧索引原样保留）；人工审批/撤回多余单至每组仅剩一张后，
--     flyway repair 再重跑。部署前探针（应返回 0 行）：
--       SELECT COALESCE(device_id,'') AS device_id,
--              COALESCE(warehouse_id,'') AS warehouse_id, sku_id,
--              count(*), string_agg(doc_no, ',' ORDER BY adjustment_id) AS doc_nos
--         FROM inventory_adjustment WHERE status = 'PENDING'
--        GROUP BY 1, 2, 3 HAVING count(*) > 1;
--   · 旧索引 uk_inventory_adjustment_pending_sku 删除评估：新索引在位置约束下严格
--     强于旧索引（同设备同 SKU 待审批必同键 (device,'',sku)），旧索引只剩写放大与
--     口径混淆，故建新后删旧；应用层无 ON CONFLICT 引用旧索引名（MyBatis-Plus
--     insert + 锁内显式查），唯一键冲突形态不变。
--   · 应用层仓库×SKU 锁 + 显式查保留：给并发提交友好的 CONFLICT 提示并串行化
--     「查待审批 → 落单/即时扣减」，本索引是绕过锁/直写库时的最后兜底。
--   · 本迁移不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单
--     （该清单只登记状态 CHECK 定义迁移）。

-- ── 前置检查：存量重复待审批单 fail-closed，人工清理后重跑（不自动处置业务单） ──
DO $pending_dup_check$
DECLARE
    dup_groups BIGINT;
    dup_detail TEXT;
BEGIN
    SELECT count(*),
           string_agg(
               'device=' || device_key || ' warehouse=' || warehouse_key
                   || ' sku=' || sku_id || ' doc_nos=' || doc_nos,
               '; ' ORDER BY device_key, warehouse_key, sku_id)
      INTO dup_groups, dup_detail
      FROM (
               SELECT COALESCE(device_id, '') AS device_key,
                      COALESCE(warehouse_id, '') AS warehouse_key,
                      sku_id,
                      string_agg(doc_no, ',' ORDER BY adjustment_id) AS doc_nos
                 FROM inventory_adjustment
                WHERE status = 'PENDING'
                GROUP BY COALESCE(device_id, ''), COALESCE(warehouse_id, ''), sku_id
               HAVING count(*) > 1
           ) dup;
    IF dup_groups > 0 THEN
        RAISE EXCEPTION
            'V648 前置检查失败：inventory_adjustment 存在 % 组重复待审批单（同位置同 SKU 多张 PENDING）：%。迁移不自动删除/作废业务单，请人工审批或撤回多余单据至每组仅剩一张后，flyway repair 再重跑本迁移。',
            dup_groups, dup_detail;
    END IF;
END
$pending_dup_check$;

-- ── 表达式唯一索引：NULL 归一后设备单与仓库单同口径去重 ─────────────────────
CREATE UNIQUE INDEX IF NOT EXISTS uk_inventory_adjustment_pending_location_sku
    ON inventory_adjustment (COALESCE(device_id, ''), COALESCE(warehouse_id, ''), sku_id)
    WHERE status = 'PENDING';

-- 旧索引已被新索引严格覆盖（见 NOTES），删除避免写放大与双口径混淆
DROP INDEX IF EXISTS uk_inventory_adjustment_pending_sku;
