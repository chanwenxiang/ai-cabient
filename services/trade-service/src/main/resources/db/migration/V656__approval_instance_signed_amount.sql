-- MIGRATION_KIND: schema（approval_instance 新增 signed_amount_cents 列，纯 DDL，无数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-28 审查 Nit：调账类审批展示方向此前靠解析标题
--   带符号金额反推，标题文案改动（加后缀/括号/空格）即解析失败、负向调账静默显成正向。
--   新增显式带符号金额列：发起侧登记方向，amount_cents/effective 仍存绝对值分级口径不变；
--   存量行 signed 为 null，展示回退标题解析兜底，不回填猜测）
-- LOCK_RISK: low（approval_instance 加可空列，PostgreSQL 不重写表，短暂元数据锁）
-- ROLLING_COMPAT: compatible（新列可空；旧副本忽略新列，调账展示仍走标题解析兜底）
-- ROLLBACK: 可逆——回滚即删除新增列 signed_amount_cents（ADD COLUMN 逆向操作）；
--   删列后新单方向登记丢失，展示回退标题解析
-- TABLES: approval_instance（新增 1 列）
-- COMPETITOR_REF: CB-020（对账结算账单状态口径；本迁移仅修审批展示方向登记，无新业务能力面）
-- NOTES:
--   · 号段：V655 已被 platform_fund_payout_ref_type_scope 占用，本脚本取 V656；
--     提交前父代理再核最大号，若 V656 亦被占则整体顺延并同步改本注释。
--   · 不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单（同 V652/V653 口径）。

ALTER TABLE approval_instance ADD COLUMN IF NOT EXISTS signed_amount_cents BIGINT;

COMMENT ON COLUMN approval_instance.signed_amount_cents IS
    '调账类带符号金额（分，负数=扣减）；仅 MERCHANT_WALLET_ADJUST/SETTLEMENT_BILL_ADJUSTMENT 登记，存量为 null 时展示回退标题解析';
