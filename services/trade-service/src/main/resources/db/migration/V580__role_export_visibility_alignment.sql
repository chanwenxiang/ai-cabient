-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（按角色职责补 2 个导出码：活动效果分析 V167 已授 operator 查看，仓库近效期/仓储归 replenisher）
-- LOCK_RISK: low（仅 ops_role_permission 条件授权，幂等）
-- TABLES: ops_role_permission
-- NOTES:
--   ① ops:report:export → operator（V167 把 ops:marketing-roi:view 给了 admin+operator；页面有导出按钮却只有超管持码）。
--   ② ops:warehouse:export → replenisher（DEMO_ACCOUNTS 定义其为「后台调度/仓库」，V118 起持仓库查看）。
--   财务的 ops:warehouse:list 来自 V248（采购审批第二节点）仅查看，不扩导出；viewer 不授导出（V178）。

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'operator'
  AND p.perm_code = 'ops:report:export'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'replenisher'
  AND p.perm_code = 'ops:warehouse:export'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code IN ('ops:report:export', 'ops:warehouse:export')
ON CONFLICT DO NOTHING;
