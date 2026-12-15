-- MIGRATION_KIND: schema（cabinet_order 加两列催缴动作标记；不建索引）
-- MIGRATION_REVIEWED: yes（2026-12-15 第五轮复核拍板：催缴动作幂等改用落库标记，替代进程内游标）
-- LOCK_RISK: low（ADD COLUMN 无默认值 = 只改目录元数据，不重写表、不取长锁；本迁移**不建索引**——
--   V460 已有 idx_cabinet_order_status_created (status, created_at)，动作带扫描已由它收窄，
--   标记列只是残差过滤；真要补部分索引应另起一条 CONCURRENTLY 迁移，不在本条里冒锁风险）
-- ROLLBACK: 可逆——
--   ALTER TABLE cabinet_order DROP COLUMN IF EXISTS dun_sms_at;
--   ALTER TABLE cabinet_order DROP COLUMN IF EXISTS call_todo_at;
--   （回滚即回到「每轮整带重扫 + 下游 24h 节流 / 待办 OPEN 去重」的旧行为，不动任何业务数据）
-- TABLES: cabinet_order（改：加 dun_sms_at / call_todo_at 两列，均可空）
-- COMPETITOR_REF: CB-003
-- NOTES: 催缴两档（短信 [delay, delay+60min)、电话待办 (callAfter, callAfter+60min]）原先靠
--   进程内游标保证「带内同一张单只处理一次」：重启即整带回放、多实例各扫一遍，且游标推进时机
--   一旦放在取数阶段就会把「进了切片但动作失败」的单永久漏掉（at-most-once）。
--   现改为落库标记：扫集条件加 dun_sms_at IS NULL / call_todo_at IS NULL，动作**成功**才 CAS 打标
--   （UPDATE … WHERE order_id=? AND 标记 IS NULL，0 行=别的实例已打，幂等），失败不打标 ⇒
--   下一轮随窗口重扫重试（至少一次）。历史 PENDING 单标记为 NULL 属预期：仍落在动作带内的会被正常处理一次。
--   不回填、不改业务数据；两列与订单状态机正交（打标不改 status / updated_at）。

ALTER TABLE cabinet_order
    ADD COLUMN IF NOT EXISTS dun_sms_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS call_todo_at TIMESTAMPTZ;

COMMENT ON COLUMN cabinet_order.dun_sms_at IS '催缴短信档已处理时刻（V572）：通知链路走通才写；NULL=未处理，失败不写以便下一轮重试';
COMMENT ON COLUMN cabinet_order.call_todo_at IS '人工电话催收待办已创建时刻（V572）：建卡成功才写；NULL=未处理，失败不写以便下一轮重试';
