-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-088
-- MIGRATION_REVIEWED: yes（WA-052：邀请人奖励券按「邀请人-被邀请人」对幂等；历史行 source_ref 为 NULL，不受新约束影响）
-- LOCK_RISK: low（user_coupon 加一列可空 VARCHAR + 局部唯一索引；索引仅覆盖 source_ref 非空的行，热表扫描面小）
-- TABLES: user_coupon
-- NOTES: user_coupon 新增 source_ref（发券来源幂等引用；NULL = 非幂等发券路径，语义不变）。
--        局部唯一索引 (user_id, source_ref) WHERE source_ref IS NOT NULL 钉住「同一邀请人
--        因同一被邀请人至多一张邀请奖励券」：发券事务先提交、外层 invite_settled_at 因回滚
--        丢失时，下一次结算按 source_ref 查重返回已有券 id，不再重复发券。
--        迁移前已发出的邀请奖励券没有 source_ref，无法回溯补标记（历史重放至多补发一张，
--        与修复前行为一致，不会无限重复）。

ALTER TABLE user_coupon ADD COLUMN IF NOT EXISTS source_ref VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uk_user_coupon_user_source_ref
    ON user_coupon (user_id, source_ref)
    WHERE source_ref IS NOT NULL;
