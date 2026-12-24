-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-24 批次C拓扑 per-device 第一步：仅新增可空列，存量行为零变化）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS 无默认值，PG 只改元数据）
-- ROLLBACK: 可逆——删除本次新增列 topology_json/topology_version（不影响存量列）
-- TABLES: jiangyi_device（+2 列，ADD COLUMN 无默认值）
-- COMPETITOR_REF: N/A——将邑厂商协议的每机硬件档案（getDetail 拓扑），非竞品功能对标项
-- NOTES: 此前 gateway deviceInfo/getDetail 对全舰队回同一台实测柜的硬编码拓扑
--        （doorNum/locks/usbNum*/modelNum），固件拿它当门锁/摄像头驱动用。拓扑在厂商
--        后台本就是可改的每机配置。本列存运营逐台建档的拓扑 JSON（结构与校验见
--        JiangyiTopologyService 白名单）；NULL = 未建档，gateway 回退保守缺省（现硬编码值），
--        存量设备行为不变。topology_version 每次建档更新 +1，供下发对账/灰度识别。

ALTER TABLE jiangyi_device ADD COLUMN IF NOT EXISTS topology_json TEXT;
ALTER TABLE jiangyi_device ADD COLUMN IF NOT EXISTS topology_version INT;

COMMENT ON COLUMN jiangyi_device.topology_json IS '每机硬件拓扑 JSON（getDetail 下发档案：doorNum/locks/usbNumLu/Lb/Ru/Rb/modelNum 等白名单字段），NULL=未建档回退缺省';
COMMENT ON COLUMN jiangyi_device.topology_version IS '拓扑建档版本，每次更新 +1，NULL=从未建档';
