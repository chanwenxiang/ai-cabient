-- MIGRATION_KIND: schema（device_sku_lot 全量效期索引补建，纯 additive，无数据写入）
-- MIGRATION_REVIEWED: yes（L-06 核查：V645 的 idx_device_sku_lot_device_expiry 与
--   V69 同名，V69 为部分索引 WHERE status='ON_SALE'，V645 的 CREATE INDEX IF NOT EXISTS
--   命中同名直接 no-op，全量索引从未建成；已发布迁移不改 checksum，本迁移换名补建）
-- LOCK_RISK: high（device_sku_lot 为热表；Flyway 社区版事务块内不能跑 CREATE INDEX CONCURRENTLY，
--   建索引持 SHARE 锁不阻塞读、短暂阻塞写，对齐 V645/V460 先例，生产建议低峰窗口）
-- ROLLING_COMPAT: compatible（旧副本不依赖新索引照常运行；新副本无索引亦可运行仅慢）
-- ROLLBACK: 可逆——DROP INDEX IF EXISTS idx_device_sku_lot_device_expiry_all 即可，
--   不影响数据与旧口径；V69 部分索引 idx_device_sku_lot_device_expiry 保留不动
-- TABLES: device_sku_lot（+1 全量索引）
-- COMPETITOR_REF: N/A（内部范围计数/趋势查询性能收口，非业务功能面，同 V645）
-- NOTES:
--   · 列序与 V645 原意图一致：(device_id, expiry_date)，覆盖含非 ON_SALE 状态的
--     范围计数/效期趋势查询；V69 部分索引继续服务 FEFO/预警的 ON_SALE 热路径，
--     两索引并存（部分索引更小，热路径优先命中）。
--   · 本迁移不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单
--     （该清单只登记状态 CHECK 定义迁移，同 V648 口径）。

CREATE INDEX IF NOT EXISTS idx_device_sku_lot_device_expiry_all
    ON device_sku_lot (device_id, expiry_date);
