-- MIGRATION_KIND: backfill（device_sku_inventory 加商户端下架标记列 + 商户定价上下架权限种子，含 INSERT 种子）
-- MIGRATION_REVIEWED: yes（2026-12-31 商户端商品下架/上架：定价页此前只有查价/改价，
--   商户无法下架本店商品。方案：在既有柜×商品台账行上加「下架标记」三列
--   （off_shelf_at / off_shelf_scope / off_shelf_by_user_id），不改 sku_catalog.status
--   ——商品档案是全平台共享的，改它会影响其他商户；也不删库存行——删行会丢账面库存与
--   原售价，且后台单柜下架本来只在账面=0 时才允许删。下架只置标记：账面数量、覆盖价、
--   批次账本全部原样保留，上架清标记即恢复原量原价。）
-- LOCK_RISK: low（device_sku_inventory 加可空列不重写表，PG 11+ 只改元数据取短暂
--   ACCESS EXCLUSIVE；部分索引只覆盖 off_shelf_at IS NOT NULL 的行，量极小；
--   权限种子为条件插入）
-- ROLLING_COMPAT: compatible（新列全部可空、默认 NULL=在售；旧副本不写也不读这些列，
--   读面照旧展示在售。新代码部署须迁移先行，否则商户下架接口查/写 off_shelf_* 列报
--   列不存在。回滚旧副本后已下架行会重新出现在消费者目录——回滚前先把下架行清标记）
-- ROLLBACK: 可逆——DROP 三列与部分索引、删除 merchant:pricing:off-shelf /
--   merchant:pricing:on-shelf 权限及授权行（代码须同步回滚，否则前端权限码成幽灵码；
--   下架前状态不可还原：已清标记的行即恢复在售）
-- TABLES: device_sku_inventory（ADD off_shelf_at / off_shelf_scope / off_shelf_by_user_id）,
--   ops_permission、ops_role_permission（权限种子与授权）
-- COMPETITOR_REF: not-applicable（既有柜×商品台账行加下架标记列与商户权限码种子，非新建业务表）
-- NOTES:
--   · 号段：2026-12-31 落码时现有最大号 V676，本脚本取 V677；提交前再核最大号，
--     若被并行 lane 占用整体顺延并同步改本注释与代码注释。
--   · 语义：off_shelf_at IS NULL = 在售；非 NULL = 已下架。
--     off_shelf_scope：CABINET=单柜下架（只影响本柜）/ STORE=全店下架（该商户全部柜机）。
--     全店上架只清 scope=STORE 的行，单柜下架的柜不会被一并复活；单柜上架清该行（任意 scope）。
--   · 不加 DB CHECK：scope 值域由 service 层常量写入（CABINET/STORE），与既有
--     expiry_sale_blocked_at 等标记列同口径，避免 status-enum-parity 登记负担。
--   · 授权面：只授商户管理员/店主类角色（role_key = merchant / merchant_admin），
--     店员、店长、财务、补货员等低权限角色一律不默认授予（商户可在角色管理自行分配）。
--   · 幂等：ADD COLUMN IF NOT EXISTS / CREATE INDEX IF NOT EXISTS /
--     WHERE NOT EXISTS + ON CONFLICT DO NOTHING，重复执行无副作用。
--   · 验证（部署后只读探针）：
--     SELECT column_name FROM information_schema.columns
--     WHERE table_name = 'device_sku_inventory'
--       AND column_name IN ('off_shelf_at', 'off_shelf_scope', 'off_shelf_by_user_id');
--     预期 3 行。
--     SELECT r.role_key, p.perm_code FROM ops_role_permission rp
--     JOIN ops_role r ON r.role_id = rp.role_id
--     JOIN ops_permission p ON p.permission_id = rp.permission_id
--     WHERE p.perm_code IN ('merchant:pricing:off-shelf', 'merchant:pricing:on-shelf')
--     ORDER BY r.role_key, p.perm_code;
--     预期仅 merchant / merchant_admin（存量异名行，如有）各两行。

ALTER TABLE device_sku_inventory
  ADD COLUMN IF NOT EXISTS off_shelf_at TIMESTAMPTZ;
ALTER TABLE device_sku_inventory
  ADD COLUMN IF NOT EXISTS off_shelf_scope VARCHAR(16);
ALTER TABLE device_sku_inventory
  ADD COLUMN IF NOT EXISTS off_shelf_by_user_id BIGINT;

COMMENT ON COLUMN device_sku_inventory.off_shelf_at IS
  '商户端下架时刻（V677）；NULL=在售。下架只置标记，不清账面数量/覆盖价/批次账本，上架清标记即恢复原量原价';
COMMENT ON COLUMN device_sku_inventory.off_shelf_scope IS
  '下架范围（V677）：CABINET=单柜下架 / STORE=全店下架；全店上架只恢复 STORE 行，不复活此前单柜下架的柜';
COMMENT ON COLUMN device_sku_inventory.off_shelf_by_user_id IS
  '商户端下架操作人 user_id（V677）；审计明细里另有商户/柜机清单/库存快照';

CREATE INDEX IF NOT EXISTS idx_device_sku_inventory_off_shelf
  ON device_sku_inventory (device_id) WHERE off_shelf_at IS NOT NULL;

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant:pricing:view'),
       'merchant:pricing:off-shelf',
       '商品下架',
       'F',
       NULL,
       22,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:pricing:off-shelf');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant:pricing:view'),
       'merchant:pricing:on-shelf',
       '商品上架',
       'F',
       NULL,
       23,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:pricing:on-shelf');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key IN ('merchant', 'merchant_admin')
  AND p.perm_code IN ('merchant:pricing:off-shelf', 'merchant:pricing:on-shelf')
ON CONFLICT DO NOTHING;
