-- MIGRATION_KIND: schema+backfill（approval_definition 加 no_self_approval 列 + 回填已知资金类定义）
-- COMPETITOR_REF: N/A（审批流职责分离内部加固，非业务功能）
-- MIGRATION_REVIEWED: pending（待人工复核；ALTER 加列带默认值、回填按 biz_type 白名单，均为低风险可重跑）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS ... DEFAULT false：PG11+ 无全表重写；回填单表小行数）
-- TABLES: approval_definition (+1 列，回填若干行)
-- NOTES: 审查 N2（2026-12-18）。createTasksForNode 原按 bizType 硬编码 MONEY_BIZ_TYPES 特判资金类
--   「空审批人节点禁止回退提交人自审」。R9 允许运营零代码新建审批定义，硬编码集合天然会漏新资金流程，
--   故把「禁止自审」升级为定义级开关 no_self_approval：每个定义显式声明，createTasksForNode 读该列
--   或命中 MONEY_BIZ_TYPES（过渡兜底）。回填先把已知资金类定义置 true，避免部署后这些流程短暂失去保护。

ALTER TABLE approval_definition
    ADD COLUMN IF NOT EXISTS no_self_approval BOOLEAN NOT NULL DEFAULT false;

COMMENT ON COLUMN approval_definition.no_self_approval IS '禁止提交人自审：true=资金/承诺类，空审批人节点 fail-closed 不回退提交人';

-- 回填已知资金/承诺类定义（与 ApprovalWorkflowService.MONEY_BIZ_TYPES 对齐；无对应定义的行自然 no-op）
UPDATE approval_definition
   SET no_self_approval = true
 WHERE biz_type IN (
    'BALANCE_REFUND',
    'MERCHANT_WITHDRAW',
    'LINE_WITHDRAW',
    'MERCHANT_WALLET_ADJUST',
    'SETTLEMENT_BILL_ADJUSTMENT',
    'PURCHASE_ORDER'
 );
