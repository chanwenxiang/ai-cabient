-- MIGRATION_KIND: backfill（幂等写入 system_config 默认配置键 ops.log_retention.sms_code_days）
-- MIGRATION_REVIEWED: yes（第19轮 A 面短信验证码留存配置种子：单行 INSERT ON CONFLICT DO NOTHING，不改存量配置值）
-- LOCK_RISK: low（system_config 小表单行幂等 INSERT，行级短锁，无表结构变更）
-- ROLLING_COMPAT: compatible（旧副本不读该键；新副本未读到种子时回落代码默认 30 天，语义一致）
-- ROLLBACK: 可逆——删除 config_key='ops.log_retention.sms_code_days' 行即可回落代码默认 30 天
-- TABLES: system_config（+1 配置键默认值）
-- COMPETITOR_REF: CB-102（短信验证码用途与生命周期口径）
-- NOTES:
--   · GrowthLogArchiveScheduler 按 ops.log_retention.sms_code_days（默认 30 天，0=不清理）
--     分批清理 sms_verification_code 超期行；本种子仅在键缺席时补齐运营台默认配置。
INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES ('ops.log_retention.sms_code_days', '30', '短信验证码日志保留天数（删超期行，0=不清理；GrowthLogArchiveScheduler 读取）', NOW())
ON CONFLICT (config_key) DO NOTHING;
