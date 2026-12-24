-- MIGRATION_KIND: schema
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 P2 识别/开门通知 durable outbox：仅新增表，存量行为零变化）
-- LOCK_RISK: low（CREATE TABLE IF NOT EXISTS 新表，无存量表锁；索引建在新表上）
-- ROLLBACK: 可逆——DROP TABLE device_event_outbox（未投递行随表删除，回滚前先确认无 PENDING/DEAD 待处置）
-- TABLES: device_event_outbox（新增）
-- COMPETITOR_REF: CB-006
-- NOTES: 此前 jiangyi-gateway 转发识别结果（edge-results）/开门失败（open-failed）到 trade
--        失败时只记日志并对设备回 200，识别数据靠 300s CLOSE watchdog 转 DISPUTED 兜底
--        （数据本身丢失、必走人工），开门失败靠 watchdog 重发超时通知（成因丢失）。
--        本表承接转发失败的事件：gateway 入队（trade 不可达时先暂存 Redis、恢复后补入队），
--        trade 定时投递（指数退避），超限转 DEAD + 运营异常卡/告警。
--        biz_key 为不可变业务元素构成的幂等键（RECOGNITION:{sessionId}:{items哈希} /
--        OPEN_FAILED:{sessionId}:{pullFailed}），唯一索引 + ON CONFLICT DO NOTHING 防重复入队。
--        payload_json 为投递原文（识别=VisionRecognitionResultDto JSON，开门失败=通知参数 JSON），
--        投递走既有 VisionResultIngestService / SessionOpenService，结算语义不变。

CREATE TABLE IF NOT EXISTS device_event_outbox (
    id            BIGSERIAL PRIMARY KEY,
    event_type    VARCHAR(32)  NOT NULL,
    biz_key       VARCHAR(160) NOT NULL,
    session_id    VARCHAR(64),
    device_id     VARCHAR(64),
    payload_json  TEXT         NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    retry_count   INT          NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error    TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    sent_at       TIMESTAMPTZ,
    dead_alerted_at TIMESTAMPTZ,
    CONSTRAINT uk_device_event_outbox_biz_key UNIQUE (biz_key),
    CONSTRAINT ck_device_event_outbox_status CHECK (status IN ('PENDING', 'FAILED', 'SENT', 'DEAD')),
    CONSTRAINT ck_device_event_outbox_event_type CHECK (event_type IN ('RECOGNITION', 'OPEN_FAILED'))
);

CREATE INDEX IF NOT EXISTS idx_device_event_outbox_due
    ON device_event_outbox (next_retry_at, id)
    WHERE status IN ('PENDING', 'FAILED');

CREATE INDEX IF NOT EXISTS idx_device_event_outbox_dead_unalerted
    ON device_event_outbox (id)
    WHERE status = 'DEAD' AND dead_alerted_at IS NULL;

COMMENT ON TABLE device_event_outbox IS '设备事件 durable outbox：gateway 转发识别/开门失败到 trade 失败时入队，trade 定时重试投递，超限 DEAD+运营告警';
COMMENT ON COLUMN device_event_outbox.biz_key IS '幂等业务键（不可变元素）：RECOGNITION:{sessionId}:{items哈希16} / OPEN_FAILED:{sessionId}:{pullFailed}';
COMMENT ON COLUMN device_event_outbox.payload_json IS '投递原文 JSON：RECOGNITION=VisionRecognitionResultDto，OPEN_FAILED={sessionId,reason,deviceId,pullFailed}';
COMMENT ON COLUMN device_event_outbox.status IS 'PENDING/FAILED=待投递，SENT=已投递（含下游幂等已处理），DEAD=超限死信待运营处置';
COMMENT ON COLUMN device_event_outbox.dead_alerted_at IS 'DEAD 上报运营卡时刻，上报成功才 CAS 写；NULL=尚未提醒（调度重扫重试）';
