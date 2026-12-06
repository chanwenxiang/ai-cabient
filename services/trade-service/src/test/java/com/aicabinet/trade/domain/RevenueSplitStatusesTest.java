package com.aicabinet.trade.domain;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 收益口径状态集的回归钉（P1-38）。
 *
 * <p>这组断言的意义不在「常量长什么样」，而在<b>下一次有人改口径时必须显式改测试</b>：
 * 冲正态一旦回流进 {@link RevenueSplitStatuses#EARNED}，商户工作台「累计收益」会立刻重新虚高，
 * 而那正是 1050 vs 550（虚高 500 = 两张全额退款单）的成因。
 */
class RevenueSplitStatusesTest {

    @Test
    void earned_excludes_voided_and_reversed() {
        for (String s : List.of(RevenueSplitStatuses.VOIDED, RevenueSplitStatuses.REVERSED)) {
            assertFalse(RevenueSplitStatuses.EARNED.contains(s),
                    "冲正态 " + s + " 不得计入收益：金额列在冲正后仍保留原值（MA-487）");
        }
    }

    @Test
    void earned_excludes_failed_and_pending() {
        for (String s : List.of(RevenueSplitStatuses.FAILED,
                RevenueSplitStatuses.WECHAT_FAILED,
                RevenueSplitStatuses.PENDING)) {
            assertFalse(RevenueSplitStatuses.EARNED.contains(s),
                    "未到账态 " + s + " 不得计入收益");
        }
    }

    @Test
    void earned_contains_all_credited_states() {
        for (String s : List.of(RevenueSplitStatuses.ACCRUED,
                RevenueSplitStatuses.LEDGER_ONLY,
                RevenueSplitStatuses.WECHAT_SUBMITTED,
                RevenueSplitStatuses.SUBMITTED,
                RevenueSplitStatuses.SUCCESS,
                RevenueSplitStatuses.SETTLED)) {
            assertTrue(RevenueSplitStatuses.EARNED.contains(s),
                    "已产生分成的状态 " + s + " 必须计入收益");
        }
    }

    /** 两个集合必须互补不交：新增状态时必然触发一次分类，不允许静默漏进任何一侧。 */
    @Test
    void earned_and_not_earned_are_disjoint_and_cover_domain() {
        Set<String> earned = new HashSet<>(RevenueSplitStatuses.EARNED);
        Set<String> notEarned = new HashSet<>(RevenueSplitStatuses.NOT_EARNED);

        assertEquals(RevenueSplitStatuses.EARNED.size(), earned.size(), "EARNED 有重复项");
        assertEquals(RevenueSplitStatuses.NOT_EARNED.size(), notEarned.size(), "NOT_EARNED 有重复项");

        Set<String> overlap = new HashSet<>(earned);
        overlap.retainAll(notEarned);
        assertTrue(overlap.isEmpty(), "两集合不得重叠：" + overlap);

        Set<String> union = new HashSet<>(earned);
        union.addAll(notEarned);
        assertEquals(11, union.size(),
                "状态域应为 11 个：新增状态必须同时登记到 EARNED 或 NOT_EARNED，实际 " + union);
    }

    /**
     * §10#67（2026-12-06）：已入账 / 待结算 / 失败三个口径互斥不交。
     * LEDGER_ONLY 曾同时被日账单算「已入账」、商户端算「待结算」——收口后它只属于
     * {@link RevenueSplitStatuses#MERCHANT_CREDITED}，改口径必须显式改本测试。
     */
    @Test
    void credited_pending_failed_are_disjoint_and_ledger_only_is_credited() {
        Set<String> credited = new HashSet<>(RevenueSplitStatuses.MERCHANT_CREDITED);
        Set<String> pending = new HashSet<>(RevenueSplitStatuses.PENDING_SETTLE);
        Set<String> failed = new HashSet<>(RevenueSplitStatuses.FAILED_SETTLE);

        assertTrue(credited.contains(RevenueSplitStatuses.LEDGER_ONLY),
                "LEDGER_ONLY = 仅记账已入钱包（V382），必须算「已入账」");
        assertFalse(pending.contains(RevenueSplitStatuses.LEDGER_ONLY),
                "LEDGER_ONLY 不得再算「待结算」——与资金日账单口径相反（§10#67 主缺陷）");
        assertFalse(pending.contains(RevenueSplitStatuses.SETTLED),
                "SETTLED 已入账，不得算「待结算」");

        Set<String> overlap = new HashSet<>(credited);
        overlap.retainAll(pending);
        assertTrue(overlap.isEmpty(), "已入账与待结算不得重叠：" + overlap);
        overlap = new HashSet<>(pending);
        overlap.retainAll(failed);
        assertTrue(overlap.isEmpty(), "待结算与失败不得重叠：" + overlap);
        overlap = new HashSet<>(credited);
        overlap.retainAll(failed);
        assertTrue(overlap.isEmpty(), "已入账与失败不得重叠：" + overlap);
    }
}