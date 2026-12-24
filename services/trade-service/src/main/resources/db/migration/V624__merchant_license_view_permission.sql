-- MIGRATION_KIND: backfill（ops_permission 种子 + 角色授权延续）
-- MIGRATION_REVIEWED: yes（2026-12-24 安全修复路1：营业执照图此前任意运营会话可按自增 fileId
--        枚举查看全部商户资质图，现收口为「权限码 ops:merchant:license:view + 商户范围」
--        或所属商户本人/上传者，无权一律 404 防枚举，访问落审计）
-- LOCK_RISK: low（仅 ops_permission / ops_role_permission 条件插入）
-- ROLLBACK: 可逆——删除 ops:merchant:license:view 权限及授权行（回滚代码后该码无人消费）
-- TABLES: ops_permission, ops_role_permission
-- COMPETITOR_REF: not-applicable（既有权限树新增查看权限码，非新建业务表）
-- NOTES: 权限挂 ops:merchant:list 下；持 list（viewer 除外，对齐 V610）/ edit /
--        governance:edit 的角色延续授权——edit 是上传与编辑表单预览的既有入口，
--        governance:edit 是资质审核入口，两者都必须能看图；admin 兜底授权。
--        商户本人不靠本码：靠 ops_user_merchant 绑定范围判定（PrivateMediaAccessService）。
--        编号：落码时最大 V623（并行路3占用），本批取 V624；合并前复核。

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:merchant:list'),
       'ops:merchant:license:view',
       '商户营业执照查看',
       'F',
       NULL,
       41,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:merchant:license:view');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_role r ON r.role_id = rp.role_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:merchant:license:view'
WHERE p_source.perm_code IN ('ops:merchant:list', 'ops:merchant:edit', 'ops:merchant:governance:edit')
  AND r.role_key <> 'viewer'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code = 'ops:merchant:license:view'
ON CONFLICT DO NOTHING;
