-- MIGRATION_KIND: feature
-- COMPETITOR_REF: CB-106
-- MIGRATION_REVIEWED: yes（2026-12-16 券/活动新增线长投放范围；仅 coupon_definition 加可空数组并替换范围 CHECK）
-- LOCK_RISK: low（加可空列不重写存量；CHECK 使用 NOT VALID，不扫描全表，仅短暂 ACCESS EXCLUSIVE）
-- TABLES: coupon_definition (~数千行)
-- NOTES: scope_manager_ids 仅在 scope_type=LINE_MANAGER 时使用，元素为 line_manager.manager_id；
--   不建数组外键、不保存柜机快照。运行时按 line_device ACTIVE + line_manager ACTIVE 实时判定。
--   活动线长范围复用 promotion_activity.rule_config.lineManagerIds，不改活动表。

ALTER TABLE coupon_definition
    ADD COLUMN IF NOT EXISTS scope_manager_ids BIGINT[];

ALTER TABLE coupon_definition
    DROP CONSTRAINT IF EXISTS ck_coupon_scope_type;

ALTER TABLE coupon_definition
    ADD CONSTRAINT ck_coupon_scope_type CHECK (
        scope_type IS NULL OR scope_type IN (
            'ALL'
            ,'DEVICE'
            ,'MERCHANT'
            ,'LINE_MANAGER'
        )
    ) NOT VALID;

COMMENT ON COLUMN coupon_definition.scope_manager_ids IS
    'CB-106：scope_type=LINE_MANAGER 时生效的线长 ID 集合；按 line_device 当前 ACTIVE 绑定实时匹配。';
