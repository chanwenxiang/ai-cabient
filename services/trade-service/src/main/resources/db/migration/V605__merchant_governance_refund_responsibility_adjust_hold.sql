-- MIGRATION_KIND: backfill
-- 种类说明：schema（含存量回填/配置写入，按 backfill 显式声明）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 商户治理拍板：退款/免单责任方 + 大额调账冻结待审 + 团队治理；存量默认 MERCHANT 零行为变化）
-- LOCK_RISK: low（ADD COLUMN 带常量默认值 PG11+ 不重写表；wallet_ledger.ref_id VARCHAR(64)->(128) 为扩宽不重写；新表/索引小表；审批定义种子 ON CONFLICT DO NOTHING）
-- ROLLBACK: 可逆——删除新增两列与两张新表、ref_id 缩回 64 前须先处理超长 ref 行；审批定义种子行可保留（与存量调账审批共用）
-- TABLES: dispute_ticket（+1 列）, cabinet_order（+1 列）, platform_refund_cost_ledger（新）, merchant_wallet_adjust_hold（新）, wallet_ledger（ref_id 扩宽）, approval_definition/approval_node（种子）
-- COMPETITOR_REF: CB-019,CB-086
-- NOTES: responsibility_party ∈ PLATFORM/MERCHANT/VENDOR/CONSUMER，默认 MERCHANT 与历史口径一致不回溯。
--        PLATFORM/VENDOR 不冲商户钱包，商户份额进 platform_refund_cost_ledger（金额=商户份额增量成本，非退款总额）。
--        cabinet_order.refund_responsibility_party 是「本轮退款」戳记：运营入口在渠道退款前落库，
--        续跑 finalize 重读订单行据此分账，避免续跑回落 MERCHANT 误冲商户。
--        大额调账阈值 system_config merchant.wallet.adjust.freeze_threshold_cents（分，代码默认 100000，0=不冻结）；
--        超阈值正调账入账即冻结、终审通过解冻、驳回反向冲正，负调账驳回补回。

ALTER TABLE dispute_ticket
    ADD COLUMN IF NOT EXISTS responsibility_party VARCHAR(16) NOT NULL DEFAULT 'MERCHANT';
ALTER TABLE cabinet_order
    ADD COLUMN IF NOT EXISTS refund_responsibility_party VARCHAR(16) NOT NULL DEFAULT 'MERCHANT';

ALTER TABLE dispute_ticket DROP CONSTRAINT IF EXISTS ck_dispute_ticket_responsibility_party;
ALTER TABLE dispute_ticket ADD CONSTRAINT ck_dispute_ticket_responsibility_party
    CHECK (responsibility_party IN ('PLATFORM', 'MERCHANT', 'VENDOR', 'CONSUMER'));
ALTER TABLE cabinet_order DROP CONSTRAINT IF EXISTS ck_cabinet_order_refund_responsibility_party;
ALTER TABLE cabinet_order ADD CONSTRAINT ck_cabinet_order_refund_responsibility_party
    CHECK (refund_responsibility_party IN ('PLATFORM', 'MERCHANT', 'VENDOR', 'CONSUMER'));

COMMENT ON COLUMN dispute_ticket.responsibility_party IS '争议裁决责任方 PLATFORM/MERCHANT/VENDOR/CONSUMER（默认商户；平台/厂商不冲商户钱包）';
COMMENT ON COLUMN cabinet_order.refund_responsibility_party IS '本轮退款责任方戳记（渠道退款前落库供续跑 finalize 读取；默认 MERCHANT）';

CREATE TABLE IF NOT EXISTS platform_refund_cost_ledger (
    id                   BIGSERIAL PRIMARY KEY,
    idempotency_key      VARCHAR(160) NOT NULL,
    order_id             VARCHAR(64)  NOT NULL,
    split_id             VARCHAR(64)  NOT NULL,
    merchant_id          VARCHAR(64)  NOT NULL,
    responsibility_party VARCHAR(16)  NOT NULL,
    refund_kind          VARCHAR(16)  NOT NULL,
    amount_cents         BIGINT       NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_platform_refund_cost_party CHECK (responsibility_party IN ('PLATFORM', 'VENDOR')),
    CONSTRAINT ck_platform_refund_cost_kind CHECK (refund_kind IN ('FULL', 'PARTIAL')),
    CONSTRAINT ck_platform_refund_cost_amount CHECK (amount_cents > 0)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_platform_refund_cost_idem
    ON platform_refund_cost_ledger (idempotency_key);
CREATE INDEX IF NOT EXISTS idx_platform_refund_cost_order
    ON platform_refund_cost_ledger (order_id);
CREATE INDEX IF NOT EXISTS idx_platform_refund_cost_merchant_created
    ON platform_refund_cost_ledger (merchant_id, created_at DESC);
COMMENT ON TABLE platform_refund_cost_ledger IS '平台退款成本台账：PLATFORM/VENDOR 责任时未冲商户的商户份额（增量成本，非退款总额）';

CREATE TABLE IF NOT EXISTS merchant_wallet_adjust_hold (
    request_no   VARCHAR(64) PRIMARY KEY,
    merchant_id  VARCHAR(64) NOT NULL,
    amount_cents BIGINT      NOT NULL,
    status       VARCHAR(16) NOT NULL DEFAULT 'HELD',
    operator_id  BIGINT,
    reviewer_id  BIGINT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_merchant_adjust_hold_status CHECK (status IN ('HELD', 'RELEASED', 'REVERSED')),
    CONSTRAINT ck_merchant_adjust_hold_amount CHECK (amount_cents <> 0)
);
CREATE INDEX IF NOT EXISTS idx_merchant_adjust_hold_merchant_status
    ON merchant_wallet_adjust_hold (merchant_id, status);
COMMENT ON TABLE merchant_wallet_adjust_hold IS '大额运营调账冻结待审单：request_no=调账幂等键=审批 bizId；HELD->RELEASED/REVERSED';

-- 调账冻结/解冻流水 ref_id = ADJUST_HOLD:{requestNo}，requestNo 最长 64 ⇒ 原列宽 64 不够，扩宽不截断
ALTER TABLE wallet_ledger ALTER COLUMN ref_id TYPE VARCHAR(128);

-- 大额调账改走 startRequired（fail-closed）：确保审批定义存在，否则冻结资金无人能审。
-- 已有定义（含运营自配节点）不覆盖；节点仅在 seq=1 缺失时补种子节点。
INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('MERCHANT_WALLET_ADJUST', '商户钱包调账审批', TRUE, TRUE,
        '大额调账冻结待审：终审通过解冻、驳回反向冲正（V605）')
ON CONFLICT (biz_type) DO NOTHING;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule)
SELECT d.def_id, 1, '调账审核', 'PERM', 'ops:merchant-withdraw:review', 'ANY'
FROM approval_definition d
WHERE d.biz_type = 'MERCHANT_WALLET_ADJUST'
  AND NOT EXISTS (
      SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1
  );
