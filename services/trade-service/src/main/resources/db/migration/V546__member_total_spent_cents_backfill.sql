-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low
-- TABLES: user_info
-- COMPETITOR_REF: N/A（内部一致性回填，无对外业务语义变更；竞品对照见 docs/COMPETITOR_BENCHMARK.md 的会员等级条目）
-- NOTES: P1-7 —— 两套真相的回填。member.total_spent 是 DECIMAL(12,2)「元」且**在用**
--        （MemberService.onOrderPaid 累加、calculateMemberLevel 判等级），
--        user_info.total_spent_cents 是 BIGINT「分」但**业务代码从未写过**（报告 §03 P1-7:
--        「Java 侧零引用」）⇒ 两列必然不等，而 DataConsistencyService 里 total_spent 出现 0 次，
--        没有任何巡检会发现这件事。
--
--        本迁移只做「把已存在的分列对齐到元列」，不做单位切换、不改任何读侧口径 ——
--        单位收敛（下线 DECIMAL）需要双写过渡期，不在此迁移内。
--
--        幂等：只在两侧不等时更新，重跑无副作用。
--        慢查询风险：单表全量 UPDATE，行数为会员数（演示级/万级），可接受。
--        ROLLBACK: 本迁移只回填派生列，回滚 = 把 user_info.total_spent_cents 置回 0 即可
--        （该列此前从未被业务写过，0 是它的历史真实值）。不需要 DROP 任何东西。

-- ==== 1. 回填：user_info.total_spent_cents := round(member.total_spent * 100) ====
-- 只处理两边都有行的 user_id；member.total_spent 为 NULL 视作 0。
UPDATE user_info u
SET total_spent_cents = round(COALESCE(m.total_spent, 0) * 100)::bigint
FROM member m
WHERE m.user_id = u.user_id
  AND u.total_spent_cents IS DISTINCT FROM round(COALESCE(m.total_spent, 0) * 100)::bigint;

-- ==== 2. 断言：回填后两侧必须逐行相等；不等即当场失败（fail-loud，不静默带病上线）====
DO $p1_7_backfill_assert$
DECLARE
    n bigint;
BEGIN
    SELECT count(*) INTO n
    FROM member m
    JOIN user_info u ON u.user_id = m.user_id
    WHERE u.total_spent_cents IS DISTINCT FROM round(COALESCE(m.total_spent, 0) * 100)::bigint;

    IF n > 0 THEN
        RAISE EXCEPTION
            'V546 会员累计消费回填后仍有 % 行不等（member.total_spent*100 <> user_info.total_spent_cents）——'
            '拒绝带病上线。排查：两侧谁的累加路径漂了？', n;
    END IF;

    -- 单边行（只在 member 或只在 user_info）不参与回填，但要记数量，避免被当成「全对齐」。
    SELECT count(*) INTO n FROM member m
    WHERE m.user_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM user_info u WHERE u.user_id = m.user_id);
    IF n > 0 THEN
        RAISE NOTICE 'V546: % 个 member 有 user_id 但无对应 user_info 行（未参与回填，需人工核查）', n;
    END IF;
END
$p1_7_backfill_assert$;
