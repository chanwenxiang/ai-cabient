-- MIGRATION_KIND: schema（服务商分账退款回退事件幂等 + 渠道提交失败留痕）
-- MIGRATION_REVIEWED: yes（2026-12-24 高危1修复：渠道调用移出事务 afterCommit；
--   markRefundReturn 此前无退款事件幂等键，重放重复累加 refund_return_cents；
--   fee_bps 此前未夹取上限，>10000 时 platform_fee_cents 超总额撞 V611 CHECK）
-- LOCK_RISK: low（新表 + 指令表加两列带默认空；新增 CHECK 仅校验既有行，
--   指令表为 V611 新骨架、开关默认关，既有行应满足 fee_bps<=10000 且
--   refund_return_cents<=platform_fee_cents——累加逻辑此前已封顶）
-- ROLLING_COMPAT: breaking（CHECK收紧/幂等约束；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——删新表 provider_profit_sharing_refund_event、指令表两列与两 CHECK
-- TABLES: provider_profit_sharing_instruction, provider_profit_sharing_refund_event
-- COMPETITOR_REF: CB-089
--   口径对齐微信支付服务商分账回退须以回退单号幂等）
-- NOTES: 编号 V630 = 现有最大 V629 + 1（2026-12-24 落码前复查）。
--   金额一律整数分。退款事件以 (instruction_id, refund_event_id) 唯一，
--   写入走 INSERT ... ON CONFLICT DO NOTHING，0 行即重放、不再累加。

ALTER TABLE provider_profit_sharing_instruction
    ADD COLUMN IF NOT EXISTS last_error VARCHAR(512);
ALTER TABLE provider_profit_sharing_instruction
    ADD COLUMN IF NOT EXISTS channel_ref VARCHAR(128);
COMMENT ON COLUMN provider_profit_sharing_instruction.last_error IS '最近一次渠道提交/回退失败原因（afterCommit 调用失败留痕，状态停 PENDING/FAILED/RETURN_PENDING 可重试，成功后清空）';
COMMENT ON COLUMN provider_profit_sharing_instruction.channel_ref IS '渠道返回单号（分账提交或分账回退，成功后回写）';

ALTER TABLE provider_profit_sharing_instruction
    ADD CONSTRAINT ck_provider_ps_fee_bps CHECK (fee_bps >= 0 AND fee_bps <= 10000);
ALTER TABLE provider_profit_sharing_instruction
    ADD CONSTRAINT ck_provider_ps_refund_return_cap
        CHECK (refund_return_cents <= platform_fee_cents);

CREATE TABLE IF NOT EXISTS provider_profit_sharing_refund_event (
    instruction_id       VARCHAR(64) NOT NULL
        REFERENCES provider_profit_sharing_instruction (instruction_id),
    refund_event_id      VARCHAR(128) NOT NULL,
    order_id             VARCHAR(64) NOT NULL,
    refund_cents         INTEGER NOT NULL,
    applied_return_cents INTEGER NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (instruction_id, refund_event_id),
    CONSTRAINT ck_provider_ps_refund_event_amounts
        CHECK (refund_cents > 0 AND applied_return_cents >= 0)
);
COMMENT ON TABLE provider_profit_sharing_refund_event IS '服务商分账退款回退事件幂等台账：同一退款事件（refundId/退款流水号）只累加一次 refund_return_cents';
COMMENT ON COLUMN provider_profit_sharing_refund_event.applied_return_cents IS '本事件实际累加的回退分（封顶 platform_fee_cents 后的增量）';
