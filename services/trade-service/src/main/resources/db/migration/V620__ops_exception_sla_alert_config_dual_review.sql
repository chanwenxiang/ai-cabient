-- MIGRATION_KIND: backfill
-- 种类说明：feature（第五轮审查 路B：异常卡告警/SLA + 危险配置双人复核 + 脱敏）（含存量回填/配置写入，按 backfill 显式声明）
-- MIGRATION_REVIEWED: yes（2026-12-24 路B 拍板范围；指标口径为纯查询/代码修正，无 schema）
-- LOCK_RISK: low（ops_exception 加带默认值/可空列，PG 11+ 仅改元数据；新建小表 system_config_change_request）
-- ROLLBACK: 可逆——DROP 新增列与 system_config_change_request 表；已升级 severity 不回滚（处置事实）
-- TABLES: ops_exception (+8 columns), system_config_change_request (新建), system_config (seed <=6 rows)
-- COMPETITOR_REF: CB-102
--                 竞品文档 CB 结论为同行无双人复核公开证据，本次为审查拍板的安全加固）
-- NOTES:
--   · occurrence_count/last_seen_at：去重命中不再静默丢弃，计数+最近出现时间可查刷屏源。
--   · sla_started_at 为 SLA 起点（首次建卡）；超时升级只升 severity，不重置起点/截止，保留违约事实。
--   · system_config_change_request：危险键变更先落待复核（申请人/原因/旧值/新值/预览快照），
--     另一管理员批准才由 SystemConfigService.applyApprovedChange 生效，申请人不能自批。
--     old/new 存原值（与 system_config 同级），列表/预览展示脱敏，批准以 new_value 原值生效。

ALTER TABLE ops_exception
    ADD COLUMN IF NOT EXISTS occurrence_count INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS last_seen_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS sla_started_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS last_alerted_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS sla_reminder_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS sla_escalated_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS last_reminded_at TIMESTAMPTZ;

UPDATE ops_exception
   SET last_seen_at = COALESCE(last_seen_at, created_at),
       sla_started_at = COALESCE(sla_started_at, created_at)
 WHERE last_seen_at IS NULL OR sla_started_at IS NULL;

COMMENT ON COLUMN ops_exception.occurrence_count IS '去重命中累计次数（含首次建卡=1）';
COMMENT ON COLUMN ops_exception.last_seen_at IS '最近一次同 dedup_key 上报时间';
COMMENT ON COLUMN ops_exception.sla_started_at IS 'SLA 起点（首次建卡时间，升级不重置）';
COMMENT ON COLUMN ops_exception.last_alerted_at IS '建卡/升级/摘要告警最近发送标记时间';
COMMENT ON COLUMN ops_exception.sla_reminder_at IS '临期提醒已发送时间（只发一次）';
COMMENT ON COLUMN ops_exception.sla_escalated_at IS '超时升级已执行时间（只升一级、只升一次）';
COMMENT ON COLUMN ops_exception.last_reminded_at IS '超时周期催办最近发送时间';

CREATE INDEX IF NOT EXISTS idx_ops_exception_open_sla
    ON ops_exception (sla_due_at)
    WHERE status IN ('OPEN', 'PROCESSING');

CREATE TABLE IF NOT EXISTS system_config_change_request (
    request_id       BIGSERIAL PRIMARY KEY,
    config_key       VARCHAR(128) NOT NULL,
    action           VARCHAR(16) NOT NULL DEFAULT 'UPSERT',
    old_value        TEXT,
    new_value        TEXT,
    description      VARCHAR(256),
    reason           VARCHAR(512),
    preview_snapshot TEXT,
    requester_id     BIGINT NOT NULL,
    status           VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    reviewer_id      BIGINT,
    review_note      VARCHAR(512),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    reviewed_at      TIMESTAMPTZ,
    CONSTRAINT ck_sys_cfg_change_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    CONSTRAINT ck_sys_cfg_change_action CHECK (action IN ('UPSERT', 'DELETE')),
    CONSTRAINT ck_sys_cfg_change_no_self_review
        CHECK (reviewer_id IS NULL OR reviewer_id <> requester_id)
);

COMMENT ON TABLE system_config_change_request IS '危险配置双人复核待审单：批准前不生效，申请人不能自批（DB CHECK 兜底）';

CREATE INDEX IF NOT EXISTS idx_sys_cfg_change_pending
    ON system_config_change_request (status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_sys_cfg_change_key
    ON system_config_change_request (config_key, created_at DESC);

INSERT INTO system_config (config_key, config_value, description, updated_at) VALUES
    ('ops.exception.alert.enabled', 'true', '异常卡建卡告警总开关', NOW()),
    ('ops.exception.alert.low_severity_mode', 'DIGEST', 'MEDIUM/LOW 告警模式：DIGEST 摘要/OFF 不发/IMMEDIATE 即时', NOW()),
    ('ops.exception.sla.reminder_minutes', '60', '异常卡 SLA 临期提醒提前分钟数', NOW()),
    ('ops.exception.sla.remind_interval_hours', '4', '异常卡超时周期催办间隔小时数', NOW()),
    ('ops.exception.backlog.threshold', '100', '未关闭异常卡积压告警阈值（0=关闭）', NOW()),
    ('ops.config.dual_review.enabled', 'true', '危险配置双人复核开关（关闭本身需复核）', NOW())
ON CONFLICT (config_key) DO NOTHING;
