-- MIGRATION_REVIEWED: yes（2026-12-23 审查：盘盈/仓库入库审批默认审批人从提交权限改为审批待办权限，避免单运营角色自提自审死锁）
-- LOCK_RISK: low（仅更新 approval_node 两条配置行）
-- ROLLBACK: 可逆——将 INVENTORY_ADJUSTMENT / WAREHOUSE_INBOUND 默认节点 assignee_value 还原为原提交权限
-- TABLES: approval_node（配置文件更新，不涉及业务表结构）
-- COMPETITOR_REF: CB-017, CB-091, CB-090
-- NOTES: 节点原挂 ops:replenishment:edit / ops:warehouse:edit（与提交权限相同），加上 no_self_approval
--        会在只有一名运营时提交即 409 空审批人；改为 ops:approval:list（与默认审批定义一致），
--        提交仍由业务编辑权限控制，审批由审批待办权限控制，实现 maker-checker 角色分离。

UPDATE approval_node n
SET assignee_type = 'PERM', assignee_value = 'ops:approval:list'
FROM approval_definition d
WHERE n.def_id = d.def_id
  AND d.biz_type IN ('INVENTORY_ADJUSTMENT', 'WAREHOUSE_INBOUND')
  AND n.assignee_value IN ('ops:replenishment:edit', 'ops:warehouse:edit');
