-- MIGRATION_KIND: schema
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 前端错误上报后端端点：仅新增聚合表，存量行为零变化）
-- LOCK_RISK: low（CREATE TABLE IF NOT EXISTS 新表，无存量表锁；索引建在新表上）
-- ROLLBACK: 可逆——DROP TABLE client_error_report（仅前端异常聚合样本，无业务事实）
-- TABLES: client_error_report（新增）
-- COMPETITOR_REF: CB-077
-- NOTES: 前端 shared-uni/error-report.ts 契约 POST /api/client-errors（无鉴权、不带 token）。
--        按 (app, fingerprint) 聚合 upsert：同指纹只保留一行样本 + 累计次数 + 首末见时间，
--        防匿名端点被刷爆表；样本字段入表前经服务端二次脱敏与截断（不信任前端脱敏）。
--        保留期由 ClientErrorReportCleanupScheduler 每日清理 last_seen_at 超 90 天的行。

CREATE TABLE IF NOT EXISTS client_error_report (
    id            BIGSERIAL PRIMARY KEY,
    app           VARCHAR(32)  NOT NULL,
    fingerprint   VARCHAR(64)  NOT NULL,
    kind          VARCHAR(32)  NOT NULL,
    name          VARCHAR(100) NOT NULL,
    message       VARCHAR(500) NOT NULL,
    stack_sample  VARCHAR(4000),
    route         VARCHAR(200),
    info          VARCHAR(200),
    release       VARCHAR(64),
    total_count   BIGINT       NOT NULL DEFAULT 0,
    first_seen_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_seen_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_client_error_report_app_fp UNIQUE (app, fingerprint),
    CONSTRAINT ck_client_error_report_total_count CHECK (total_count >= 0)
);

CREATE INDEX IF NOT EXISTS idx_client_error_report_last_seen
    ON client_error_report (last_seen_at);

COMMENT ON TABLE client_error_report IS '前端异常聚合：POST /api/client-errors 按 (app,fingerprint) upsert，样本二次脱敏，90 天保留期清理';
COMMENT ON COLUMN client_error_report.fingerprint IS '前端去重指纹（kind+name+message首行+stack首帧短哈希），仅聚合键非安全用途';
COMMENT ON COLUMN client_error_report.total_count IS '累计发生次数（含前端去重窗口内 count）';
