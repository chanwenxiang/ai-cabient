-- MIGRATION_KIND: schema（user_feedback 加提交幂等键列 + 部分唯一索引，纯 additive，无数据写入）
-- MIGRATION_REVIEWED: yes（消费者反馈提交幂等：前端 feedback.vue 重试复用 idempotencyKey，
--   后端 SubmitFeedbackRequest 此前未消费导致超时重试重复落库；补列 + (user_id, idempotency_key)
--   部分唯一索引兜底，重复提交返回既有记录不重复建档）
-- LOCK_RISK: low（user_feedback 表；ADD COLUMN 可空无默认值不重写；CREATE UNIQUE INDEX 持 SHARE
--   锁阻塞写不阻塞读，Flyway 社区版事务块内不能 CONCURRENTLY，对齐 V652 先例）
-- ROLLING_COMPAT: compatible（旧客户端不传 idempotencyKey 恒 NULL 不受部分唯一索引约束；
--   旧副本收到新客户端未知字段忽略，滚动窗口内幂等退化为旧行为，部署后恢复）
-- ROLLBACK: 可逆——DROP INDEX uk_user_feedback_user_idempotency_key 后 DROP COLUMN idempotency_key；
--   回滚后仅重试去重消失，不影响既有反馈数据
-- TABLES: user_feedback（+1 可空列 +1 部分唯一索引）
-- COMPETITOR_REF: CB-053, CB-033（重试复用同一请求键的官方幂等口径；本迁移仅补客户端重试去重，
--   无新业务能力面）
-- NOTES:
--   · idempotency_key 上限 64 字符，应用层 @Size(max=64) 先行 400 拦截；空白归一为 NULL。
--   · 部分唯一索引 WHERE idempotency_key IS NOT NULL：旧客户端无键恒 NULL，互不碰撞；
--     同用户同键并发由索引兜底，服务层捕获 DuplicateKey 回读既有记录（幂等返回）。
--   · 不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单（同 V652 口径）。

ALTER TABLE user_feedback
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uk_user_feedback_user_idempotency_key
    ON user_feedback (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
