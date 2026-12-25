-- MIGRATION_KIND: backfill
-- 种类说明：schema（支付分完结对账 + 服务商模式分账指令骨架）（含存量回填/配置写入，按 backfill 显式声明）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 第三轮P0：完结超时落UNKNOWN查单补偿；货属商户、平台供柜收费，
--   资金模式改微信支付服务商+特约商户，开关默认关、关时现行账本模式不变）
-- LOCK_RISK: low（payscore_order 加列带默认；新表 provider_profit_sharing_instruction）
-- ROLLBACK: 可逆——删新表与 payscore_order 三列；scheduled_task 种子行删除
-- COMPETITOR_REF: CB-020,CB-064
-- TABLES: payscore_order, provider_profit_sharing_instruction, scheduled_task
-- NOTES: 子商户号复用 merchant_payment_onboarding.external_mch_id（channel=WECHAT,status=ACTIVE），不新增列。

ALTER TABLE payscore_order ADD COLUMN IF NOT EXISTS reconcile_attempts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE payscore_order ADD COLUMN IF NOT EXISTS last_reconcile_at TIMESTAMPTZ;
ALTER TABLE payscore_order ADD COLUMN IF NOT EXISTS unknown_since TIMESTAMPTZ;
COMMENT ON COLUMN payscore_order.reconcile_attempts IS '支付分查单对账尝试次数（UNKNOWN/USER_PAYING 超时补偿）';
COMMENT ON COLUMN payscore_order.last_reconcile_at IS '最近一次查单对账时间';
COMMENT ON COLUMN payscore_order.unknown_since IS '完结结果未知（UNKNOWN）起始时间，查单确认后清空语义由状态迁移表达';

CREATE TABLE IF NOT EXISTS provider_profit_sharing_instruction (
    instruction_id      VARCHAR(64) PRIMARY KEY,
    order_id            VARCHAR(64) NOT NULL UNIQUE,
    merchant_id         VARCHAR(64) NOT NULL,
    sub_mch_id          VARCHAR(32) NOT NULL,
    total_amount_cents  INTEGER NOT NULL,
    platform_fee_cents  INTEGER NOT NULL,
    fee_bps             INTEGER NOT NULL,
    mode                VARCHAR(24) NOT NULL,
    status              VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    refund_return_cents INTEGER NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_provider_ps_mode CHECK (mode IN ('PROFIT_SHARING','LEASE_BILL')),
    CONSTRAINT ck_provider_ps_status CHECK (status IN ('PENDING','SUBMITTED','RETURN_PENDING','RETURNED','FAILED')),
    CONSTRAINT ck_provider_ps_amounts CHECK (total_amount_cents >= 0 AND platform_fee_cents >= 0
        AND platform_fee_cents <= total_amount_cents AND refund_return_cents >= 0)
);
COMMENT ON TABLE provider_profit_sharing_instruction IS '服务商模式分账指令：用户付款进商户子商户号，平台柜费分账抽取(<=30%)或租赁账单标记';

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('payscore-order-reconcile', '微信支付分查单对账', 'FINANCE', '每5分钟', TRUE,
 'UNKNOWN/USER_PAYING 超时支付分单查单补偿：DONE补流水分账、未完结转欠款催缴；与回调双通道幂等')
ON CONFLICT (task_key) DO NOTHING;
