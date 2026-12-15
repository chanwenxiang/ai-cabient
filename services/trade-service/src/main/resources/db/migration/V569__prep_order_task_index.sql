-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low（prep_order 2026-12-14 新建、量级小；建普通 B-tree 部分索引，不写数据、不改列）
-- ROLLBACK: 可逆——DROP INDEX IF EXISTS idx_prep_order_task;
--   （回滚只影响性能：终态回写与存量回填退化为全表扫，语义不变）
-- TABLES: prep_order（加 task_id 部分索引）
-- COMPETITOR_REF: CB-104
-- NOTES: 2026-12-15 第二轮代码审查（P1 收口的配套）：`markPrepOrderCompleted` 的回写条件
--   与 V568 的存量回填都是 `WHERE task_id = ?`，而 V567/V568 只建了 (device_id,status)、
--   同柜唯一 DRAFT、明细 (prep_order_id) 三个索引 ⇒ 每完成一次补货任务就是一次全表扫；
--   prep_order 在 retention-registry 里是「永不清理」，表只会越扫越贵。
--   建部分索引（只索引非空 task_id）：定稿前 task_id 全为 NULL 的行不占索引空间。

CREATE INDEX IF NOT EXISTS idx_prep_order_task
    ON prep_order (task_id)
    WHERE task_id IS NOT NULL;
