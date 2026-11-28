-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-036
-- MIGRATION_REVIEWED: yes（手工入库请求键幂等；历史单据 request_id 为空不参与唯一约束）
-- LOCK_RISK: low（仅新增可空列和部分唯一索引）
-- TABLES: warehouse_inbound

ALTER TABLE warehouse_inbound
  ADD COLUMN IF NOT EXISTS request_id VARCHAR(128),
  ADD COLUMN IF NOT EXISTS request_payload TEXT;

CREATE UNIQUE INDEX IF NOT EXISTS uk_warehouse_inbound_request
  ON warehouse_inbound (warehouse_id, operator_id, request_id)
  WHERE request_id IS NOT NULL AND request_id <> '';
