-- MIGRATION_KIND: backfill（微信客服衔接：客服消息推送落库表）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 用户确认微信客服已开通；订单/争议详情加
--        open-type=contact 入口，session-from 只带订单/争议非敏感标识；后端回调骨架
--        fail-closed：wechat.kf.enabled/callback-token 未配置时 503 不启用，验签失败 403，
--        安全模式加密推送待 EncodingAESKey 解密实现、当前 501 明确拒绝）
-- LOCK_RISK: low（新建一张小表 + 两个索引，不改既有表）
-- ROLLBACK: 可逆——DROP TABLE wechat_kf_message（回滚代码后回调端点随之移除）
-- TABLES: wechat_kf_message（新建）
-- COMPETITOR_REF: CB-039
--                 本表承接微信消息推送落库，按 session_from 关联订单/争议上下文）
-- NOTES:
--   · 只存必要字段（openid/类型/内容/session_from），不存原始报文。
--   · dedupe_key 唯一索引防微信重推重复落行。
--   · 编号：落码时最大 V626（并行路已占），本批取 V627；合并前复核撞号。

CREATE TABLE IF NOT EXISTS wechat_kf_message (
    id             BIGSERIAL PRIMARY KEY,
    dedupe_key     VARCHAR(64)  NOT NULL,
    openid         VARCHAR(256) NOT NULL,
    msg_type       VARCHAR(32)  NOT NULL,
    event          VARCHAR(64),
    content        VARCHAR(2048),
    media_id       VARCHAR(256),
    session_from   VARCHAR(256),
    msg_id         VARCHAR(64),
    wx_create_time BIGINT,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
COMMENT ON TABLE wechat_kf_message IS '微信小程序客服消息推送落库：验签通过的明文消息/进入会话事件，session_from 含订单/争议非敏感标识';
CREATE UNIQUE INDEX IF NOT EXISTS uk_wechat_kf_message_dedupe
    ON wechat_kf_message (dedupe_key);
CREATE INDEX IF NOT EXISTS idx_wechat_kf_message_session_from
    ON wechat_kf_message (session_from, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_wechat_kf_message_openid
    ON wechat_kf_message (openid, created_at DESC);
