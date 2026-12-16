-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-15 审查 P1-1：运营台三个资金写动作此前无幂等键，
--        网关 5xx / 浏览器超时后原样重试即重复记账）
-- LOCK_RISK: medium（建 partial unique index 需扫描 platform_fund_flow；存量 ref_type='OPS_MANUAL'
--        的行数为 0（新 refType 本批才引入），重复即当场失败，不做静默去重）
-- ROLLBACK: 可逆——DROP INDEX IF EXISTS uq_platform_fund_manual_ref;
-- TABLES: platform_fund_flow（存量 OPS_MANUAL 行 0 条；其余 flow_type 不受本索引约束）
-- COMPETITOR_REF: CB-089
-- NOTES: CB-089 口径「键必填且不截断、同键同参回放、异单异额 409」。
--   运营台「充值 / 归集 / 调账」三个写动作原先经 PlatformFundService.manualFlow 传
--   refType=null、refId=null 落流水，PlatformFundFlowService.recordOnce 的查重分支
--   （`refId != null && !refId.isBlank()`）被整段跳过 ⇒ 超时重试 = 第二笔真实记账，
--   且两笔在审计里都合法。V509 只给 PAYOUT / WECHAT_FUND_BILL 建了 partial unique，
--   手动流水不在其内。
--   本迁移给手动流水补 (ref_type, ref_id) partial unique，与 V509 同构：
--   只对 ref_type='OPS_MANUAL' 且 ref_id 非空的行生效，其余 flow_type 完全不受影响。
--   🔴 应用层写键与查重同批接入（PlatformFundService.manualFlow + recordOnce 分支），
--   不是「先建索引等以后接」——本批即闭环。
--   前置重复扫描（任何环境应用本迁移前必须先跑，命中即中止）：
--      SELECT ref_type, ref_id, count(*) FROM platform_fund_flow
--      WHERE ref_type = 'OPS_MANUAL' AND ref_id IS NOT NULL
--      GROUP BY 1, 2 HAVING count(*) > 1;
--   预期 0 行：OPS_MANUAL 是本批新引入的 refType，存量流水不会命中。

CREATE UNIQUE INDEX IF NOT EXISTS uq_platform_fund_manual_ref
    ON platform_fund_flow (ref_type, ref_id)
    WHERE ref_type IS NOT NULL AND ref_type = 'OPS_MANUAL' AND ref_id IS NOT NULL;

COMMENT ON INDEX uq_platform_fund_manual_ref IS
    '运营台手动资金流水幂等兜底（CB-089）：同 (ref_type=OPS_MANUAL, ref_id=requestNo) 只允许一条，'
    '超时重试由唯一键挡成回放而非第二笔记账';
