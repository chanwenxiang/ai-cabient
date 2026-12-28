-- MIGRATION_KIND: schema（platform_fund_flow PAYOUT 部分唯一索引改复合口径，纯 DDL，无数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-28 财务结算审查：V509 的唯一索引只按 ref_id，商户提现与
--   线长提现单号各自独立自增，同号时后一笔 PAYOUT 流水被唯一键拒绝/被查重吞掉，资金池
--   余额不扣、流水不记。改为 (ref_type, ref_id) 复合唯一，与 PlatformFundFlowService.recordOnce
--   的查重口径一致；ref_type 用 COALESCE 归一，历史 NULL ref_type 行仍按 ref_id 去重，
--   不因 NULL 不参与唯一比较而放行重复扣账）
-- LOCK_RISK: low（platform_fund_flow 台账表行数小；DROP+CREATE INDEX 持短暂锁，不扫业务行）
-- ROLLING_COMPAT: compatible（只放宽同号不同 ref_type 的打款登记；旧副本按 ref_id 查重的
--   吞单行为在滚动窗口内仍在，部署后恢复复合口径）
-- ROLLBACK: 可逆——DROP INDEX uq_platform_fund_payout_ref 后按 V509 口径重建 (ref_id) 部分
--   唯一索引；回滚前须确认不存在同 ref_id 不同 ref_type 的 PAYOUT 行，否则旧索引建不回
-- TABLES: platform_fund_flow（重建 1 个部分唯一索引）
-- COMPETITOR_REF: CB-020（对账结算账单状态口径；本迁移仅修唯一键作用域，无新业务能力面）
-- NOTES:
--   · 号段：V654 已被并行开票 lane 占用（invoice_withdrawn_status_check），本脚本取 V655；
--     提交前父代理再核最大号，若 V655 亦被占则整体顺延并同步改本注释。
--   · 不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单（同 V652/V653 口径）。

DROP INDEX IF EXISTS uq_platform_fund_payout_ref;

CREATE UNIQUE INDEX IF NOT EXISTS uq_platform_fund_payout_ref
    ON platform_fund_flow (COALESCE(ref_type, ''), ref_id)
    WHERE flow_type = 'PAYOUT' AND ref_id IS NOT NULL;
