-- MIGRATION_KIND: feature
-- COMPETITOR_REF: CB-105
-- MIGRATION_REVIEWED: yes（2026-12-15 N-002 落地：平台券成本台账全新表，只新建表与索引，不触碰存量表）
-- LOCK_RISK: low（全新表 + 新表索引，无存量表锁）
-- TABLES: platform_coupon_cost_ledger (new, 0)
-- NOTES: N-002（测试计划 §21）平台券成本台账（只记账，不动分账/月结/微信分账金额）：
--   · 口径（2026-12-15 用户拍板）：平台券只投自营柜机；自营订单用券后，分账/月结继续按
--     券后实付（coupon_discount_cents 已在订单侧），平台把券抵扣额记作平台券成本/营销费用；
--     非自营柜机券/活动由商户自行承担，不进本台账；历史订单不回溯补录。
--   · 一行一单（uk order_id）：occurred_at 取订单成交时点（订单 created_at，按 Asia/Shanghai 归日），
--     original_cost_cents=首次入账成本（订单券抵扣），current_cost_cents=当前剩余成本
--     （部分退按订单比例摊缩减，全额退归零），refunded_cost_cents=已冲回成本（original−current，下限 0）。
--   · 幂等：实收确认/回调重投按 order_id ON CONFLICT DO NOTHING；表名以 _ledger 结尾，
--     自动落入 AdminDataManageService 的删除保护与写保护（不可经通用数据通道直改）。
--   · 不动 CommissionBaseCalc / RevenueSplitService / 钱包 / 微信分账 / 月结任何现有口径。

CREATE TABLE platform_coupon_cost_ledger (
    id                  BIGSERIAL    PRIMARY KEY,
    order_id            VARCHAR(64)  NOT NULL,
    user_coupon_id      BIGINT       NULL,
    coupon_def_id       BIGINT       NULL,
    activity_id         BIGINT       NULL,
    device_id           VARCHAR(64)  NULL,
    merchant_id         VARCHAR(64)  NULL,
    coop_mode           VARCHAR(16)  NOT NULL DEFAULT 'SELF',
    cost_type           VARCHAR(32)  NOT NULL DEFAULT 'PLATFORM_COUPON',
    original_cost_cents INTEGER      NOT NULL,
    current_cost_cents  INTEGER      NOT NULL,
    refunded_cost_cents INTEGER      NOT NULL DEFAULT 0,
    occurred_at         TIMESTAMPTZ  NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_platform_coupon_cost_order UNIQUE (order_id)
);

COMMENT ON TABLE platform_coupon_cost_ledger IS '平台券成本台账（N-002）：仅自营柜机平台券订单入账，只记账不改分账/月结';
COMMENT ON COLUMN platform_coupon_cost_ledger.order_id IS '订单号（唯一：一行一单，重投/重写入幂等）';
COMMENT ON COLUMN platform_coupon_cost_ledger.user_coupon_id IS '用户券实例 ID（cabinet_order.coupon_id 快照）';
COMMENT ON COLUMN platform_coupon_cost_ledger.coupon_def_id IS '券定义 ID（下单时快照，防后续改券影响历史）';
COMMENT ON COLUMN platform_coupon_cost_ledger.activity_id IS '所属活动 ID（券定义 activity_id 快照，可空）';
COMMENT ON COLUMN platform_coupon_cost_ledger.device_id IS '柜机 ID';
COMMENT ON COLUMN platform_coupon_cost_ledger.merchant_id IS '商户 ID（柜机归属快照）';
COMMENT ON COLUMN platform_coupon_cost_ledger.coop_mode IS '柜机合作模式快照：SELF 自营（仅自营入账）';
COMMENT ON COLUMN platform_coupon_cost_ledger.cost_type IS '成本类型：PLATFORM_COUPON 平台券成本/营销费用';
COMMENT ON COLUMN platform_coupon_cost_ledger.original_cost_cents IS '首次入账平台券成本（分）';
COMMENT ON COLUMN platform_coupon_cost_ledger.current_cost_cents IS '当前剩余平台券成本（分）：部分退比例摊缩减、全额退归零';
COMMENT ON COLUMN platform_coupon_cost_ledger.refunded_cost_cents IS '已冲回成本（分）= max(original − current, 0)';
COMMENT ON COLUMN platform_coupon_cost_ledger.occurred_at IS '成本发生时点（取订单成交时点 created_at，按 Asia/Shanghai 归日统计）';
COMMENT ON COLUMN platform_coupon_cost_ledger.created_at IS '台账入账时间';
COMMENT ON COLUMN platform_coupon_cost_ledger.updated_at IS '最近一次成本同步时间';

CREATE INDEX idx_platform_coupon_cost_occurred ON platform_coupon_cost_ledger (occurred_at);
CREATE INDEX idx_platform_coupon_cost_activity ON platform_coupon_cost_ledger (activity_id, occurred_at);
CREATE INDEX idx_platform_coupon_cost_coupon_def ON platform_coupon_cost_ledger (coupon_def_id, occurred_at);
CREATE INDEX idx_platform_coupon_cost_device ON platform_coupon_cost_ledger (device_id, occurred_at);
CREATE INDEX idx_platform_coupon_cost_merchant ON platform_coupon_cost_ledger (merchant_id, occurred_at);
