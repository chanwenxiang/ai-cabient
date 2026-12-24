-- MIGRATION_KIND: backfill（device_sku_inventory 新增两列标记 + scheduled_task 单行种子）
-- MIGRATION_REVIEWED: yes（2026-12-24 业务规则拍板：过期下架 SLA 48h 分级升级、
--        无批次账本效期品宽限期满自动停售、柜机空单率监控告警）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS 可空列无表重写；单行 INSERT ... ON CONFLICT DO NOTHING；
--        部分索引仅覆盖已停售行）
-- ROLLBACK: 可逆——DROP 两列标记与部分索引，并删除 empty-order-rate-monitor 任务登记行；
--        标记列仅为巡检状态，无业务事实，删除不丢账
-- TABLES: device_sku_inventory（新增 expiry_untracked_first_seen_at / expiry_sale_blocked_at 两列）,
--        scheduled_task（+1 行 empty-order-rate-monitor）
-- COMPETITOR_REF: CB-009,CB-091
-- NOTES:
--   · 无批次账本效期品（有货+配保质期+无 device_sku_lot 行）此前仅 EXPIRY_UNTRACKED_SKU
--     LOW 提示不自动停售。expiry_untracked_first_seen_at 为首次发现时刻（宽限起算点，
--     默认 7 天，aicabinet.expiry.untracked-grace-days）；期满仍无账本置
--     expiry_sale_blocked_at 自动停售（柜+SKU 粒度：消费者列表隐藏 + 订单扣减入口拒绝）。
--     批次账本补建/库存归零/保质期配置移除后巡检自动清除两标记恢复可售。
--   · 停售粒度选 device_sku_inventory 而非 sku_catalog.status：后者为全局上下架，
--     会误停其它柜机同 SKU 的正常批次销售；device_slot.enabled 对 BOUND 柜无货道行不成立。
--   · empty-order-rate-monitor 为纯告警任务（不动库存/资金），种子默认启用
--     （enabled 取列默认，同 V570 先例）；运营台可随时停用。
--   · 下架任务 SLA 分级（48h HIGH / 96h CRITICAL）与空单率阈值（默认 >30%、
--     样本下限 10 单）均为配置项，本迁移不落配置行。

ALTER TABLE device_sku_inventory
    ADD COLUMN IF NOT EXISTS expiry_untracked_first_seen_at TIMESTAMPTZ;
ALTER TABLE device_sku_inventory
    ADD COLUMN IF NOT EXISTS expiry_sale_blocked_at TIMESTAMPTZ;

COMMENT ON COLUMN device_sku_inventory.expiry_untracked_first_seen_at IS
    '无批次账本效期品首次发现时刻（宽限起算点）；NULL=未发现或已恢复（账本补建/归零后清除）';
COMMENT ON COLUMN device_sku_inventory.expiry_sale_blocked_at IS
    '无批次账本效期品自动停售时刻（宽限期满置位，柜+SKU 粒度）；NULL=可售，账本补建/归零后清除';

CREATE INDEX IF NOT EXISTS idx_device_sku_inventory_expiry_blocked
    ON device_sku_inventory (device_id, sku_id)
    WHERE expiry_sale_blocked_at IS NOT NULL;

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, remark) VALUES
('empty-order-rate-monitor', '柜机空单率监控', 'TRADE', '每 60 分钟',
 '按柜按日统计空单率（COMPLETED 非补货会话中关联 0 元无行订单占比），超阈值（默认 >30% 且样本≥10 单）报 DEVICE_EMPTY_ORDER_RATE 异常卡（同柜同日一张，≥50% 升 CRITICAL）；纯告警不动库存/资金')
ON CONFLICT (task_key) DO NOTHING;
