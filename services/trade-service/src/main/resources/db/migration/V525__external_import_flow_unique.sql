-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-036
-- MIGRATION_REVIEWED: yes（同批次仓SKU操作类型唯一，兜底并发提交；既有重复须先人工核销）
-- LOCK_RISK: medium（唯一索引建立期间阻塞流水写入）
-- TABLES: external_channel_flow

CREATE UNIQUE INDEX IF NOT EXISTS uk_external_channel_flow_batch_agg
  ON external_channel_flow (batch_id, warehouse_id, sku_id, op_type);
