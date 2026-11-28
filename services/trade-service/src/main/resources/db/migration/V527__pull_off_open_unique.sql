-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-036
-- MIGRATION_REVIEWED: yes（同批次仅允许一条 OPEN 下架任务，历史重复先人工收口）
-- LOCK_RISK: medium（唯一索引建立期间阻塞下架任务写入）
-- TABLES: pull_off_task

CREATE UNIQUE INDEX IF NOT EXISTS uk_pull_off_task_lot_open
  ON pull_off_task (lot_id)
  WHERE status = 'OPEN' AND lot_id IS NOT NULL;
