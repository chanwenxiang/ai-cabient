-- MIGRATION_KIND: schema（warehouse 新增经营模式/归属商户/线长 3 列，纯 DDL，无数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-29 外部82条 3-2 残留：仓库盘亏责任方口径为
--   直营线长承担 / 非自营商户承担，但 warehouse 无直营属性、merchant_id 与线长绑定，
--   后端只能认运营显式申报、未申报记 UNDETERMINED。本迁移补主数据判据：
--   operation_mode=DIRECT（直营，line_leader_user_id 为承担线长）/
--   NON_DIRECT（非自营，merchant_id 为承担商户）；存量行三列皆 null=未配置，
--   不回填猜测——运营在后台「仓库概览」编辑弹窗逐仓配置后，盘亏过账自动判定，
--   未配置仓仍走显式申报，未申报仍记 UNDETERMINED 待判定）
-- LOCK_RISK: low（warehouse 加 3 个可空列，PostgreSQL 不重写表，短暂元数据锁）
-- ROLLING_COMPAT: compatible（新列可空；旧副本忽略新列，盘亏仍走显式申报/UNDETERMINED）
-- ROLLBACK: 可逆——删除新增 3 列；删列后已配置的经营模式/线长/商户绑定丢失，
--   盘亏责任方回到显式申报口径，历史 write_off 台账不受影响
-- TABLES: warehouse（新增 3 列）
-- COMPETITOR_REF: 不适用（内部仓库主数据补判据列，无竞品功能面对应；非新业务能力）
-- NOTES:
--   · 号段：V657 已被 merchant_notification_read 占用，本脚本取 V658；
--     并行 lane 可能同时取号，提交前父代理再核最大号，若 V658 被占则整体顺延并同步改本注释。
--   · operation_mode 值域由服务层写入校验（DIRECT/NON_DIRECT，含与 merchant_id/
--     line_leader_user_id 的互斥必填），不加 DB CHECK：状态列 CHECK 须登记
--     check-status-enum-parity 三方对齐（字典族+inventory），本列为经营模式判据非状态机，
--     通用数据管理通道已对三列做写保护，唯一写入口是仓库编辑接口。
--   · merchant_id / line_leader_user_id 不设 FK：与 warehouse.manager_user_id 同口径
--     （取证/判据列，存在性由服务层写入时校验），避免商户/账号清理路径耦合。

ALTER TABLE warehouse ADD COLUMN IF NOT EXISTS operation_mode VARCHAR(32);
ALTER TABLE warehouse ADD COLUMN IF NOT EXISTS merchant_id VARCHAR(64);
ALTER TABLE warehouse ADD COLUMN IF NOT EXISTS line_leader_user_id BIGINT;

COMMENT ON COLUMN warehouse.operation_mode IS
    '经营模式：DIRECT=直营（盘亏线长承担）/ NON_DIRECT=非自营（盘亏商户承担）；null=未配置，盘亏走显式申报';
COMMENT ON COLUMN warehouse.merchant_id IS
    '非自营仓归属商户 merchant.merchant_id（operation_mode=NON_DIRECT 时必填，盘亏承担商户）';
COMMENT ON COLUMN warehouse.line_leader_user_id IS
    '直营仓线长 user_info.user_id（operation_mode=DIRECT 时必填，盘亏承担线长）';
