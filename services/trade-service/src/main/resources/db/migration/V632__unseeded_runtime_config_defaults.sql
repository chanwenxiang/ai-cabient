-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-24 批次B收口：把仅代码默认值的 12 个配置键补种入 system_config，运营台可见可配）
-- LOCK_RISK: low（system_config 小表 ON CONFLICT DO NOTHING 单行插入，不改存量行）
-- ROLLBACK: 可逆——DELETE FROM system_config WHERE config_key IN (...12 键...)
-- TABLES: system_config（+12 行种子）
-- COMPETITOR_REF: N/A（内部配置默认值补种，无新业务能力面）
-- NOTES:
--   · 键此前只在 Java 侧有默认值、无 seed，参数配置页与功能开关注册表看不到/改不了；
--     默认值与读取侧代码回退值逐一对齐，ON CONFLICT DO NOTHING 不覆盖运营已改现值。
--   · 金额类：mileage_cents_per_km / settlement.anomaly.max_amount_cents 均为整数分。
INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES
('cabinet.pnl.mileage_cents_per_km', '0', '单柜月度P&L里程折算（分/公里；0=不计里程成本）', NOW()),
('dispute.appeal.window_days', '30', '争议申诉窗口天数（默认30）', NOW()),
('dispute.appeal.reopen_days', '7', '申诉成立后重开天数（默认7）', NOW()),
('marketing.invite.inviter_monthly_cap', '20', '邀请人每月邀请奖励上限（默认20）', NOW()),
('pay.channel.circuit_breaker.failure_threshold', '5', '支付渠道熔断连续失败阈值（默认5）', NOW()),
('pay.channel.circuit_breaker.cooldown_seconds', '60', '支付渠道熔断冷却秒数（默认60）', NOW()),
('refund.self.risk_window_days', '30', '消费者自助退款风控窗口天数（默认30）', NOW()),
('refund.self.risk_max_count', '5', '自助退款风控窗口内最大次数（默认5）', NOW()),
('refund.self.risk_max_ratio_percent', '30', '自助退款风控窗口内最大退款比例（默认30）', NOW()),
('settlement.anomaly.max_items', '10', '结算异常自动处置商品数上限（默认10）', NOW()),
('settlement.anomaly.max_amount_cents', '10000', '结算异常自动处置金额上限（分，默认10000）', NOW()),
('dispute.open_block_threshold', '2', '争议未结达阈值自动停售（默认2）', NOW())
ON CONFLICT (config_key) DO NOTHING;
