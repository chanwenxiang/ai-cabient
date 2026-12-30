-- MIGRATION_KIND: backfill（repair_ticket 加 source 列 + ops_permission 种子与角色授权延续，含 INSERT 种子）
-- MIGRATION_REVIEWED: yes（2026-12-30 商户维修申请链路：此前维修工单只有后台
--   创建入口，商户端无提交入口。商户申请落同一 repair_ticket 并以 source=MERCHANT
--   区分，运营在后台按来源筛选后沿用指派/状态流转；存量工单一律默认 OPS）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值，PG 11+ 不重写表，repair_ticket 为
--   工单量级表只取短暂 ACCESS EXCLUSIVE；权限种子为条件插入）
-- ROLLING_COMPAT: compatible（新列默认 OPS，旧副本不写 source、读侧忽略该列；
--   新代码部署须迁移先行，否则商户建单查/写 source 列不存在。回滚旧副本后
--   商户申请工单仍可在后台按普通工单处理，仅来源不可见）
-- ROLLBACK: 可逆——DROP source 列、删除 merchant:repair:view/request 权限及授权行
--   （代码须同步回滚，否则商户端接口因权限码无人持有而不可用；已落库的商户
--   申请工单本体保留）
-- TABLES: repair_ticket（ADD source）、ops_permission、ops_role_permission
-- COMPETITOR_REF: not-applicable（既有维修工单表加来源列 + 既有权限树新增商户
--   按钮码，非新建业务表；商户自助报修为既有工单流的入口补齐）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V664，本脚本取 V665；提交前父代理再核
--     最大号（并行 lane 可能占号），若被占则整体顺延并同步改本注释与代码注释。
--   · 不加 DB CHECK：source 值域（OPS/MERCHANT）由 service 层常量写入、商户
--     faultType 白名单在 service 层判定，避免 status-enum-parity 登记负担。
--   · 权限挂 merchant:devices:list 下（F 按钮，与 devices:detail/edit 同级，
--     现场作业包）；授权照 V624 延续模式：凡持有 merchant:devices:detail 的
--     角色自动获得两码——能看柜机详情的现场角色（商户管理员/店员/店长/补货员
--     等）即可查看并提交维修申请，财务/客服等无柜机详情权限的角色不授，
--     自定义角色同理自动跟随，不写死角色 id。

ALTER TABLE repair_ticket
  ADD COLUMN IF NOT EXISTS source VARCHAR(32) NOT NULL DEFAULT 'OPS';
COMMENT ON COLUMN repair_ticket.source IS '工单来源：OPS 平台创建（存量默认）/ MERCHANT 商户申请（V665）';

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant:devices:list'),
       'merchant:repair:view',
       '查看维修申请',
       'F',
       NULL,
       16,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:repair:view');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant:devices:list'),
       'merchant:repair:request',
       '提交维修申请',
       'F',
       NULL,
       17,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:repair:request');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code IN ('merchant:repair:view', 'merchant:repair:request')
WHERE p_source.perm_code = 'merchant:devices:detail'
ON CONFLICT DO NOTHING;
