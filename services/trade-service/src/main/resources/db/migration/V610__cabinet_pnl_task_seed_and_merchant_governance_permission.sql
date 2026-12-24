-- MIGRATION_KIND: backfill（scheduled_task 种子 + ops_permission 种子）
-- MIGRATION_REVIEWED: yes（2026-12-24 迁移收口：单柜P&L预警任务种子此前只在 CabinetMonthlyPnlScheduler 类注释；商户治理写权限 ops:merchant:governance:edit 此前只有超管通配）
-- LOCK_RISK: low（仅 scheduled_task / ops_permission / ops_role_permission 条件插入）
-- ROLLBACK: 可逆——删除 cabinet-monthly-pnl-negative-streak 种子行与 ops:merchant:governance:edit 权限及授权行
-- TABLES: scheduled_task, ops_permission, ops_role_permission
-- NOTES: 权限挂 ops:merchant:list 下；持 list 的非只读角色延续授权（viewer 除外，对齐 V579），admin 兜底授权。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('cabinet-monthly-pnl-negative-streak', '单柜P&L连续负月预警', 'FINANCE', '每日 02:30（Asia/Shanghai）', TRUE,
 '单柜月度P&L连续3月为负落运营异常卡（CABINET_PNL_NEGATIVE_3M，同柜去重、恢复自动关卡）；只读聚合+异常卡，不动资金/库存')
ON CONFLICT (task_key) DO NOTHING;

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:merchant:list'),
       'ops:merchant:governance:edit',
       '商户治理（资质审核/退出清算）',
       'F',
       NULL,
       40,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:merchant:governance:edit');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_role r ON r.role_id = rp.role_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:merchant:governance:edit'
WHERE p_source.perm_code = 'ops:merchant:list'
  AND r.role_key <> 'viewer'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code = 'ops:merchant:governance:edit'
ON CONFLICT DO NOTHING;
