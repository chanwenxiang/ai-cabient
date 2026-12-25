-- MIGRATION_KIND: backfill（审批引擎太严放宽：单人模式自批标记/金额分级列与节点门槛/失效补发与48h升级标记/配置与定义回填）
-- MIGRATION_REVIEWED: yes（2026-12-25 逐文件实质审查：加可空列+小表配置行+锚定定义更新，
--   均为低风险可重跑；金额分级/自批上限/禁自审口径与 ApprovalWorkflowService 一致）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS 可空/带默认布尔，PG11+ 无全表重写；定义/节点小表更新）
-- ROLLING_COMPAT: breaking（节点 min_amount_cents 一落地，仍在服务的旧副本不识别金额条件，
--   提现/退款仍走双节点（更严、无资金放宽）；新副本小额单节点须业务侧带金额发起才生效，
--   未带金额按最严双节点。商户调账 no_self 置 false 后旧副本仍按代码内资金集合禁自审，
--   新旧口径不一致但均不放宽资金。建议停机/低峰窗口执行，迁移前停旧副本）
-- ROLLBACK: 可逆——删除本次新增列/索引，节点 min_amount_cents 置 NULL，
--   MERCHANT_ONBOARD/WAREHOUSE_STOCKTAKE_DIFF 定义与配置行按需保留或删除（删定义前须无实例）
-- TABLES: approval_instance（+3列）, approval_node（+2列/分级门槛回填）, approval_task（+1列）,
--         approval_definition（进件/调账/盘点差异回填）, system_config（1行）, sys_dict_data（1行）,
--         scheduled_task（approval-timeout-scan 备注）
-- COMPETITOR_REF: N/A（内部审批职责分离与小团队单人模式收口，非业务功能面）
-- NOTES:
--   · 单人模式：可审批人数（排除申请人）=0 时超管可自批，强制二次确认+理由，
--     审计 SELF_APPROVED_SINGLE_MODE，实例 self_approved_single_mode 报表标记；
--     提现/余额退款自批上限 approval.self_approve.max_cents 默认 500000 分=¥5000。
--   · 金额分级：提现/线长提现/余额退款首节点 min_amount_cents=50001（>¥500 才走首节点），
--     小额（≤¥500，含当日累计防拆单后的分级判定金额）直达财务复核单节点；
--     仅当定义存在第二节点时才回填，避免单节点定义小额无节点可走。
--   · 商户进件纳入禁自审；商户调账为调账已执行后的纯知会，no_self 置 false 不阻断。
--   · 仓库盘点差异定义 WAREHOUSE_STOCKTAKE_DIFF 只配大额节点（>¥500 经理审核），
--     ≤¥500 带金额发起时引擎小额自过；仓库侧调用接入前该定义不产生实例。

ALTER TABLE approval_instance
    ADD COLUMN IF NOT EXISTS amount_cents BIGINT,
    ADD COLUMN IF NOT EXISTS effective_amount_cents BIGINT,
    ADD COLUMN IF NOT EXISTS self_approved_single_mode BOOLEAN NOT NULL DEFAULT false;

COMMENT ON COLUMN approval_instance.amount_cents IS '本单金额（整数分）；未登记为 NULL（分级走最严、提现类禁止单人自批）';
COMMENT ON COLUMN approval_instance.effective_amount_cents IS '分级判定金额（分）：提现/退款为当日同提交人同类型累计+本单（防拆单）';
COMMENT ON COLUMN approval_instance.self_approved_single_mode IS '报表标记：曾单人模式自批（SELF_APPROVED_SINGLE_MODE）';

ALTER TABLE approval_node
    ADD COLUMN IF NOT EXISTS min_amount_cents BIGINT,
    ADD COLUMN IF NOT EXISTS max_amount_cents BIGINT;

COMMENT ON COLUMN approval_node.min_amount_cents IS '金额条件（分）：分级判定金额低于此值跳过本节点；NULL=不限';
COMMENT ON COLUMN approval_node.max_amount_cents IS '金额条件（分）：分级判定金额高于此值跳过本节点；NULL=不限';

ALTER TABLE approval_task
    ADD COLUMN IF NOT EXISTS escalated_at TIMESTAMPTZ;

COMMENT ON COLUMN approval_task.escalated_at IS '48h超时已升级通知超管时间；防周期扫描重复通知';

CREATE INDEX IF NOT EXISTS idx_approval_instance_biz_submitter_created
    ON approval_instance (biz_type, submitter_id, created_at);

CREATE INDEX IF NOT EXISTS idx_approval_task_status_created
    ON approval_task (status, created_at);

-- 单人自批上限配置（缺行补种，不覆盖运营现值）
INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES ('approval.self_approve.max_cents', '500000',
        '单人模式自批上限（分，默认500000=¥5000；提现/余额退款类适用，上限型键0/负数回落默认）', NOW())
ON CONFLICT (config_key) DO NOTHING;

-- 商户进件纳入禁自审（定义缺失时补建，节点由运营配置/存量种子负责）
INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('MERCHANT_ONBOARD', '商户进件审批', TRUE, TRUE, '进件提交 -> 总部/财务审核后生效（禁自审，超管可转派）')
ON CONFLICT (biz_type) DO UPDATE SET no_self_approval = TRUE;

-- 商户调账纯知会不阻断（调账已执行，财务知会确认；提交人可确认知会）
UPDATE approval_definition
   SET no_self_approval = FALSE,
       remark = '纯知会（调账已执行，不阻断；财务确认知会）'
 WHERE biz_type = 'MERCHANT_WALLET_ADJUST';

-- 提现/余额退款金额分级：大额（>¥500）双节点，小额直达财务复核单节点
UPDATE approval_node n
   SET min_amount_cents = 50001
  FROM approval_definition d
 WHERE n.def_id = d.def_id
   AND d.biz_type IN ('MERCHANT_WITHDRAW', 'LINE_WITHDRAW', 'BALANCE_REFUND')
   AND n.seq = 1
   AND n.min_amount_cents IS NULL
   AND EXISTS (SELECT 1 FROM approval_node n2 WHERE n2.def_id = d.def_id AND n2.seq = 2);

-- 仓库盘点差异：≤¥500 自过（无适用节点），>¥500 经理审核（禁自审）
INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('WAREHOUSE_STOCKTAKE_DIFF', '仓库盘点差异审批', TRUE, TRUE,
        '盘点差异金额>¥500 经理审核；≤¥500 带金额发起小额自过（禁自审）')
ON CONFLICT (biz_type) DO UPDATE SET no_self_approval = TRUE;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule, min_amount_cents)
SELECT d.def_id, 1, '经理审核', 'DEPT', 'MANAGER', 'ANY', 50001
FROM approval_definition d
WHERE d.biz_type = 'WAREHOUSE_STOCKTAKE_DIFF'
  AND NOT EXISTS (SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1);

INSERT INTO sys_dict_data (dict_type, dict_value, dict_label, sort_order, status, remark)
SELECT 'approval_biz_type', 'WAREHOUSE_STOCKTAKE_DIFF', '仓库盘点差异', 11, 'ACTIVE',
       'warehouse stocktake diff approval'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_dict_data d
    WHERE d.dict_type = 'approval_biz_type' AND d.dict_value = 'WAREHOUSE_STOCKTAKE_DIFF'
);

-- 超时扫描任务备注同步（同轮做失效指派补发与48h升级通知超管）
UPDATE scheduled_task
   SET remark = '审批节点 SLA 24h：超时落 APPROVAL_TIMEOUT 异常卡（同节点去重），48h 升 HIGH 并通知超管督办/转派，72h 升 CRITICAL；同轮扫描指派人失效待办补发（审计留痕）；节点处理后自动关卡；覆盖全部审批类型'
 WHERE task_key = 'approval-timeout-scan';
