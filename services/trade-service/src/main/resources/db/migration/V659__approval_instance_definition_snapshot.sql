-- MIGRATION_KIND: backfill（approval_instance 新增 definition_snapshot_json 列
--   + 回填存量在途 PENDING 实例的定义快照，含数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-29 外部82条 8-3 全量快照：此前在途实例
--   推进/驳回/补发重读现行 approval_definition/approval_node，定义热改
--   （增删/重排节点、改指派/会签规则/金额门槛、开关禁自审）会改变在途单
--   流程甚至跳过复核节点；上一轮仅以「有在途单拒绝改节点」fail-closed
--   拦截兜底，管理员在途期无法调整流程。改为发起时把定义字段+全部节点
--   全量快照进实例行，在途只读快照、热改只影响新单。本迁移回填存量
--   PENDING 实例：以迁移时现行定义冻结（发起时原定义已不可考，冻结于
--   迁移时刻严格优于继续跟随热改）；定义缺失/无节点的在途单留 null，
--   代码回退现行定义兼容且改定义对其保留拦截）
-- LOCK_RISK: low（approval_instance 加可空 TEXT 列，PostgreSQL 不重写表；
--   回填仅命中 PENDING 且快照为 null 的在途行，行数预期极少，行锁随
--   Flyway 事务释放；不建索引）
-- ROLLING_COMPAT: compatible（新列可空；旧副本忽略新列、推进仍读现行定义，
--   与迁移前行为一致。滚动窗口内旧副本新建的实例无快照，代码按存量兼容
--   回退现行定义且改定义拦截覆盖之；但管理员在旧副本未排空前热改定义，
--   旧副本推进的在途单仍会跟随新定义——热改前应确认旧副本已排空）
-- ROLLBACK: 可逆——删除新增列 definition_snapshot_json（ADD COLUMN 逆向
--   操作）；回滚后在途单推进回到读现行定义口径，无资金数据丢失
-- TABLES: approval_instance（新增 1 列 + 回填 PENDING 行），
--   approval_definition / approval_node（只读快照来源）
-- COMPETITOR_REF: 不适用（审批流版本冻结为内部职责分离/流程完整性建模，
--   无竞品功能面对应；非新业务能力）
-- NOTES:
--   · 号段：V657 已被 merchant_notification_read、V658 已被
--     warehouse_operation_mode_loss_responsibility 占用，本脚本取 V659；
--     并行 lane 可能同时取号，提交前父代理再核最大号，若 V659 被占则
--     整体顺延并同步改本注释与代码注释中的 V659 字样。
--   · 快照 JSON 结构与 ApprovalWorkflowService.encodeDefinitionSnapshot
--     严格一致（version=1）：{version,defId,bizType,defName,enabled,
--     noSelfApproval,remark,nodes:[{nodeId,seq,nodeName,assigneeType,
--     assigneeValue,passRule,minAmountCents,maxAmountCents}]}，金额整数分，
--     节点按 seq 升序。改结构须升 version 并同步此处回填口径。
--   · 回填锚定 status='PENDING' AND definition_snapshot_json IS NULL，
--     重放幂等；终态实例不回填（推进已结束，历史展示回退现行定义/任务
--     行节点名）；REJECTED 待重提实例不回填（重提时按现行定义重新快照）。
--   · 不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单
--     （同 V652/V653/V656/V657 口径）。

ALTER TABLE approval_instance
    ADD COLUMN IF NOT EXISTS definition_snapshot_json TEXT;

UPDATE approval_instance i
SET definition_snapshot_json = (
    SELECT jsonb_build_object(
               'version', 1,
               'defId', d.def_id,
               'bizType', d.biz_type,
               'defName', d.def_name,
               'enabled', d.enabled,
               'noSelfApproval', d.no_self_approval,
               'remark', d.remark,
               'nodes', COALESCE((
                   SELECT jsonb_agg(
                              jsonb_build_object(
                                  'nodeId', n.node_id,
                                  'seq', n.seq,
                                  'nodeName', n.node_name,
                                  'assigneeType', n.assignee_type,
                                  'assigneeValue', n.assignee_value,
                                  'passRule', n.pass_rule,
                                  'minAmountCents', n.min_amount_cents,
                                  'maxAmountCents', n.max_amount_cents)
                              ORDER BY n.seq)
                   FROM approval_node n
                   WHERE n.def_id = d.def_id), '[]'::jsonb)
           )::text
    FROM approval_definition d
    WHERE d.def_id = i.def_id
)
WHERE i.status = 'PENDING'
  AND i.definition_snapshot_json IS NULL
  AND EXISTS (SELECT 1 FROM approval_node n WHERE n.def_id = i.def_id);

COMMENT ON COLUMN approval_instance.definition_snapshot_json IS
    '发起时审批定义全量快照 JSON（version=1，定义字段+全部节点，8-3）；在途推进/驳回/补发只读快照，null=存量实例回退现行定义';
