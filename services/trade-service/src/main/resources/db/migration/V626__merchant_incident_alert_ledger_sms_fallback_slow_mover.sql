-- COMPETITOR_REF: CB-077,CB-102
-- MIGRATION_KIND: backfill
-- 种类说明：feature（第六轮路A：离线/停售告警必达台账 + 短信兜底配置 + 滞销阈值）（含存量回填/配置写入，按 backfill 显式声明）
-- MIGRATION_REVIEWED: yes（2026-12-24：边沿标记改发送成功后落、失败 PENDING 补报；
--           未确认 45 分钟短信兜底（钳制 30..60）、每事件上限 2 轮/间隔 120 分钟、
--           复用短信全局日配额；商户确认后停兜底；滞销覆盖阈值默认 30 天）
-- LOCK_RISK: low（仅 CREATE TABLE IF NOT EXISTS 新表与新表索引、system_config 条件插入新键）
-- ROLLBACK: 可逆——DROP merchant_incident_alert、删除本批 system_config 新键行；
--           回滚后告警回到旧边沿标记行为（代码须同步回滚，否则台账缺失走直发降级）
-- TABLES: merchant_incident_alert（新表）, system_config (+6 键)
-- NOTES:
--   · 编号：任务指定 V623 起，落码时 V623/V624/V625 均被并行批次占用，取 V626；合并前复核。
--   · merchant.incident.sms_template_code 默认空：须运营在阿里云申请通知模板
--     （变量 device/title/detail/time）后填入才真发兜底短信；未填时只留痕不假装送达。
--   · 滞销待办/柜间对比为代码计算（无表变更）：柜×SKU 覆盖天数 vs 剩余保质期，
--     对比接口 GET /api/v2/merchant/analytics/device-compare。

CREATE TABLE IF NOT EXISTS merchant_incident_alert (
    id               BIGSERIAL PRIMARY KEY,
    device_id        VARCHAR(64) NOT NULL,
    alert_type       VARCHAR(32) NOT NULL,
    status           VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    title            VARCHAR(128),
    detail           VARCHAR(512),
    first_seen_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_attempt_at  TIMESTAMPTZ,
    attempt_count    INTEGER NOT NULL DEFAULT 0,
    ops_sent_at      TIMESTAMPTZ,
    merchant_sent_at TIMESTAMPTZ,
    acked_at         TIMESTAMPTZ,
    acked_by_user_id BIGINT,
    last_sms_at      TIMESTAMPTZ,
    sms_count        INTEGER NOT NULL DEFAULT 0,
    resolved_at      TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_merchant_incident_alert_status
        CHECK (status IN ('PENDING', 'SENT', 'ACKED', 'RESOLVED')),
    CONSTRAINT ck_merchant_incident_alert_type
        CHECK (alert_type IN ('DEVICE_OFFLINE', 'SALES_LOCKED'))
);

-- 同柜同类型至多一行活跃：并发重复上报 ON CONFLICT 静默，状态推进全走 CAS。
CREATE UNIQUE INDEX IF NOT EXISTS uk_merchant_incident_alert_active
    ON merchant_incident_alert (device_id, alert_type)
    WHERE status IN ('PENDING', 'SENT', 'ACKED');

CREATE INDEX IF NOT EXISTS idx_merchant_incident_alert_unacked
    ON merchant_incident_alert (first_seen_at)
    WHERE status IN ('PENDING', 'SENT') AND acked_at IS NULL;

COMMENT ON TABLE merchant_incident_alert IS
    '商户P0事件告警台账(V626)：离线/停售 PENDING补报→SENT待确认→ACKED停兜底→RESOLVED结案';
COMMENT ON COLUMN merchant_incident_alert.first_seen_at IS '事件首次发现时刻，短信兜底计时锚点';
COMMENT ON COLUMN merchant_incident_alert.sms_count IS '已发兜底短信轮数（每轮至多5个收件人），上限见 merchant.incident.sms_max_per_incident';

INSERT INTO system_config (config_key, config_value, description, updated_at) VALUES
  ('merchant.incident.sms_fallback_minutes', '45', 'P0告警(离线/停售)未确认短信兜底延迟分钟(默认45,读侧钳制30..60,0=关闭兜底)', NOW()),
  ('merchant.incident.sms_interval_minutes', '120', '同一P0事件两轮兜底短信最小间隔分钟(默认120,防刷屏控成本)', NOW()),
  ('merchant.incident.sms_max_per_incident', '2', '同一P0事件兜底短信上限轮数(默认2,商户确认后立即停)', NOW()),
  ('merchant.incident.sms_enabled', 'true', 'P0兜底短信总开关(默认开,仍须配模板码与阿里云通道才真发)', NOW()),
  ('merchant.incident.sms_template_code', '', 'P0兜底短信阿里云通知模板CODE(变量device/title/detail/time,空=不发只留痕)', NOW()),
  ('merchant.slow_mover.cover_days_threshold', '30', '滞销待办覆盖天数阈值(柜xSKU,默认30,0=关闭阈值腿,效期腿不受影响)', NOW())
ON CONFLICT (config_key) DO NOTHING;
