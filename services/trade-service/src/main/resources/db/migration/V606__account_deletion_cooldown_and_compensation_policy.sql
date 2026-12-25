-- MIGRATION_KIND: backfill
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查第二轮 #10/#13 拍板：客服赔付标准表 + 注销重注册新人冷却 180 天）
-- LOCK_RISK: low（新建小表 + 索引；system_config 单行种子 ON CONFLICT DO NOTHING 幂等）
-- ROLLBACK: 可逆——DROP TABLE account_deletion_record 并删除本次 compensation.*/account.delete.* 配置行
--           （冷却判定与赔付试算回落代码默认值，注销/邀请主链不受影响）
-- TABLES: account_deletion_record（新建）, system_config（+9 行种子）
-- COMPETITOR_REF: CB-059
-- NOTES: account_deletion_record 只存标识 SHA-256 哈希（identity_type=PHONE/WX_OPENID），不存明文
--        手机号/openid；用途仅为冷却期新人权益判定。赔付标准全部落 system_config，运营台可调，
--        读取/试算见 CompensationPolicyService；金额一律整数分。

CREATE TABLE IF NOT EXISTS account_deletion_record (
    record_id     BIGSERIAL PRIMARY KEY,
    user_id       BIGINT,
    identity_type VARCHAR(16) NOT NULL,
    identity_hash VARCHAR(64) NOT NULL,
    deleted_at    TIMESTAMPTZ NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_account_deletion_record_type CHECK (identity_type IN ('PHONE', 'WX_OPENID'))
);

CREATE INDEX IF NOT EXISTS idx_account_deletion_record_identity
    ON account_deletion_record (identity_type, identity_hash, deleted_at DESC);

INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES
('account.delete.newcomer_cooldown_days', '180', '注销后重注册新人冷却天数：期内同一手机号/微信不视为新人（不享新人/邀请权益）', NOW()),
('compensation.mischarge.full_refund', 'true', '客服赔付标准：误扣是否全额退', NOW()),
('compensation.mischarge.coupon_cents', '500', '客服赔付标准：误扣补偿券面额（分）', NOW()),
('compensation.expired_item.multiplier', '3', '客服赔付标准：过期品退一赔倍数（赔付部分=商品价×倍数）', NOW()),
('compensation.expired_item.cap_cents', '100000', '客服赔付标准：过期品赔付部分上限（分）', NOW()),
('compensation.dispute_overdue.hours', '72', '客服赔付标准：争议超该小时未结触发补偿', NOW()),
('compensation.dispute_overdue.coupon_cents', '500', '客服赔付标准：争议超时未结补偿券面额（分）', NOW()),
('compensation.approval.auto_max_cents', '2000', '客服赔付审批分级：客服自批上限（分，含）', NOW()),
('compensation.approval.supervisor_max_cents', '20000', '客服赔付审批分级：主管审批上限（分，含），超出经理/财务批', NOW())
ON CONFLICT (config_key) DO NOTHING;
