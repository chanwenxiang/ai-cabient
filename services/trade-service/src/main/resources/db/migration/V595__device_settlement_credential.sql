-- MIGRATION_KIND: schema
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 P2 结算端点一机一密兼容层：全新独立表，存量行为零变化）
-- LOCK_RISK: low（CREATE TABLE IF NOT EXISTS 新表，无存量行锁/回填）
-- ROLLBACK: 可逆——DROP TABLE device_settlement_credential（兼容层回退共享 key 不依赖本表数据；已签发凭据随表删除失效）
-- TABLES: device_settlement_credential（全新独立表，0 行起；设备数级~百级）
-- COMPETITOR_REF: CB-046
-- NOTES: 结算驱动型内部端点（/internal/v1/vision/edge-results、
--        /internal/v1/sessions/door-event、/internal/v1/sessions/gravity-deltas）
--        此前只认 fleet 共享 INTERNAL_API_KEY + 来源 CIDR，靠 body deviceId 与会话
--        绑定兜底——任一持共享 key 的调用方可冒充任意柜机驱动结算。本表存单机结算
--        凭据：明文 secret 仅签发响应一次性返回，表里只存随机盐 +
--        sha256(salt:secret)，绝不存明文。校验优先单机凭据、未带时回退共享 key 并
--        告警（SettlementDeviceCredentialInterceptor），存量调用方零改动逐机迁移。
--        与 V367 device_http_credential 拆表拆 secret：作用域隔离（设备面 secret
--        泄露不能驱动结算，结算 secret 轮换不打断 OTA/screen-content/ad-play）。
--        表结构对齐 V367，差异=多 secret_salt 列（盐+哈希，防预计算）。

CREATE TABLE IF NOT EXISTS device_settlement_credential (
    device_id      character varying(32) PRIMARY KEY,
    secret_salt    character varying(64) NOT NULL DEFAULT '',
    secret_hash    character varying(64) NOT NULL DEFAULT '',
    status         character varying(16) NOT NULL DEFAULT 'ACTIVE',
    issued_by      bigint,
    issued_at      timestamp with time zone NOT NULL DEFAULT NOW(),
    rotated_at     timestamp with time zone,
    revoked_at     timestamp with time zone,
    revoke_reason  character varying(256),
    CONSTRAINT ck_device_settlement_credential_status CHECK (status IN ('ACTIVE', 'REVOKED'))
);

CREATE INDEX IF NOT EXISTS idx_device_settlement_credential_status
    ON device_settlement_credential (status);

COMMENT ON TABLE device_settlement_credential IS '设备结算凭据（P2 一机一密兼容层）：edge-results/door-event/gravity-deltas 单机凭据；明文仅签发响应一次性返回，本表只存盐+sha256(salt:secret)';
COMMENT ON COLUMN device_settlement_credential.secret_salt IS '随机盐 hex（16 字节），吊销时与 secret_hash 一并清空';
COMMENT ON COLUMN device_settlement_credential.secret_hash IS 'sha256(secret_salt:secret) hex，绝不存明文 secret';
