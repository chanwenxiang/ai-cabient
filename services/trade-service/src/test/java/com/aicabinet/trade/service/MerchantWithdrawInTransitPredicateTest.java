package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 复审①：FAILED 在途谓词回归钉。
 *
 * <p>口径：FAILED 只排除 channel_rejected=true（渠道明确拒绝、不再打款）；
 * <b>人工重试的 FAILED（无 last_payout_block_reason 登记）也算在途</b>——
 * 重试复用同一 payoutAccountId 重新打款，改账号/停用必须同拦。
 *
 * <p>两层钉法：
 * <ol>
 *   <li>{@link #inTransitPredicate_truthTable()}：静态谓词真值表（行为级）；</li>
 *   <li>{@link #mapperSql_predicates_mustMatchReviewScope()}：直接断言 Mapper 源码里的
 *       SQL/lambdaQuery 谓词形态（防手滑把 blockReason 条件加回去或漏掉 channelRejected）。</li>
 * </ol>
 */
class MerchantWithdrawInTransitPredicateTest {

    private static final Path MAPPER_SRC = Path.of(
            "src/main/java/com/aicabinet/trade/mapper/MerchantWithdrawRequestMapper.java");

    @Test
    @DisplayName("在途谓词真值表：人工重试 FAILED（无 blockReason）也算在途")
    void inTransitPredicate_truthTable() {
        // 非终态三态全算在途
        assertTrue(MerchantWithdrawRequestMapper.countsAsInTransit("PENDING_REVIEW", null));
        assertTrue(MerchantWithdrawRequestMapper.countsAsInTransit("APPROVED", false));
        assertTrue(MerchantWithdrawRequestMapper.countsAsInTransit("PAYING", null));
        // FAILED：只看 channelRejected —— 人工重试（channelRejected=null/false）算在途
        assertTrue(MerchantWithdrawRequestMapper.countsAsInTransit("FAILED", null),
                "人工重试的 FAILED（channel_rejected 未登记）必须算在途");
        assertTrue(MerchantWithdrawRequestMapper.countsAsInTransit("FAILED", false),
                "自动/人工重试的 FAILED（channel_rejected=false）必须算在途");
        // 渠道明确拒绝的 FAILED 不算在途（不会再打款，不锁账户）
        assertFalse(MerchantWithdrawRequestMapper.countsAsInTransit("FAILED", true),
                "渠道明确拒绝的 FAILED 不占在途守卫");
        // 其他终态不算
        assertFalse(MerchantWithdrawRequestMapper.countsAsInTransit("PAID", null));
        assertFalse(MerchantWithdrawRequestMapper.countsAsInTransit("CANCELLED", null));
        assertFalse(MerchantWithdrawRequestMapper.countsAsInTransit(null, null));
        // 谓词不得依赖 last_payout_block_reason（签名里没有该参数，编译层保证）
    }

    @Test
    @DisplayName("Mapper SQL/lambda 谓词形态：FAILED 只排除 channelRejected，禁 blockReason 过滤")
    void mapperSql_predicates_mustMatchReviewScope() throws Exception {
        String src = Files.readString(MAPPER_SRC);

        // countInFlightByPayoutAccountId（lambdaQuery 谓词）
        int cntStart = src.indexOf("default long countInFlightByPayoutAccountId");
        assertTrue(cntStart > 0, "countInFlightByPayoutAccountId 方法必须存在");
        int cntEnd = src.indexOf("static boolean countsAsInTransit", cntStart);
        String cntBlock = src.substring(cntStart, cntEnd > 0 ? cntEnd : cntStart + 2000);
        assertTrue(cntBlock.contains("\"FAILED\""), "countInFlight 谓词必须含 FAILED");
        assertTrue(cntBlock.contains("getChannelRejected, true"), "countInFlight 谓词必须排除 channelRejected=true");
        assertFalse(cntBlock.contains("getLastPayoutBlockReason"),
                "复审①：countInFlight 谓词禁止按 last_payout_block_reason 过滤（会把人工重试 FAILED 漏出守卫）");

        // sumInTransitByMerchantAndChannel（@Select SQL 谓词）
        int sqlStart = src.indexOf("SELECT COALESCE(SUM(amount_cents), 0)");
        assertTrue(sqlStart > 0, "sumInTransit SQL 必须存在");
        int sqlEnd = src.indexOf("\"\"\")", sqlStart);
        String sql = src.substring(sqlStart, sqlEnd);
        assertTrue(sql.contains("status = 'FAILED'"), "sumInTransit SQL 必须含 FAILED");
        assertTrue(sql.contains("channel_rejected IS DISTINCT FROM TRUE"),
                "sumInTransit SQL 必须排除 channel_rejected=true");
        assertFalse(sql.contains("last_payout_block_reason"),
                "复审①：sumInTransit SQL 禁止按 last_payout_block_reason 过滤");
        // 两处口径注释互相引用，防止只改一处
        assertTrue(src.contains("两处必须同改"), "守卫与渠道在途口径注释必须互相引用");
    }
}
