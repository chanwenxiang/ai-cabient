-- MIGRATION_KIND: schema（第15轮范围计数/趋势查询支撑索引，纯 additive）
-- MIGRATION_REVIEWED: yes（第15轮逐文件审查：仅 CREATE INDEX IF NOT EXISTS，无数据写入）
-- LOCK_RISK: high（shopping_session / dispute_ticket 为热表；Flyway 社区版事务块内不能跑 CREATE INDEX CONCURRENTLY）
-- ROLLING_COMPAT: compatible（旧副本不依赖新索引照常运行；新副本无索引亦可运行仅慢）
-- ROLLBACK: 可逆——DROP INDEX IF EXISTS 即可，不影响数据与旧口径
-- TABLES: shopping_session, dispute_ticket, device_sku_lot, ops_exception（各 +1 索引）
-- COMPETITOR_REF: N/A（内部报表范围计数与趋势查询性能收口，非业务功能面）
-- NOTES: shopping_session / dispute_ticket 建索引持 SHARE 锁（不阻塞读、短暂阻塞写，对齐 V460 先例）。
--   · 非并发建索引原因与预案同 V460：Flyway 社区版事务内不支持 CONCURRENTLY；
--     生产建议低峰窗口执行，或先手工 CREATE INDEX CONCURRENTLY 同名索引后 flyway repair。
--   · 第15轮范围计数补齐后，工作台/看板对域受限账号走设备范围下推计数；
--     运营趋势会话取数同样下推范围。无索引时这些计数随表增长退化为全表扫描，
--     与同屏已下推计数一起拖慢看板。
--   · 索引列序按等值列在前、范围列在后：状态等值 + 时间/效期范围 + 设备范围。

CREATE INDEX IF NOT EXISTS idx_shopping_session_state_updated_device
    ON shopping_session (state, updated_at, device_id);

CREATE INDEX IF NOT EXISTS idx_dispute_ticket_status_sla_due
    ON dispute_ticket (status, sla_due_at);

CREATE INDEX IF NOT EXISTS idx_device_sku_lot_device_expiry
    ON device_sku_lot (device_id, expiry_date);

CREATE INDEX IF NOT EXISTS idx_ops_exception_status_device
    ON ops_exception (status, device_id);
