package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.LineWithdrawRequest;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Mapper
public interface LineWithdrawRequestMapper extends BaseTradeMapper<LineWithdrawRequest> {

    default Optional<LineWithdrawRequest> findByIdemKey(String idemKey) {
        return Optional.ofNullable(selectOne(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getIdemKey, idemKey)));
    }

    /** 确认收款模式：保持 PAYING 只回写渠道信息；0 行=并发已落终态，不得再存票据。 */
    default int markAwaitingUserConfirm(long requestId, Instant now, String payChannel,
                                        String payoutRef, String payoutMessage) {
        return update(null, Wrappers.<LineWithdrawRequest>lambdaUpdate()
                .set(LineWithdrawRequest::getUpdatedAt, now)
                .set(payChannel != null, LineWithdrawRequest::getPayChannel, payChannel)
                .set(LineWithdrawRequest::getPayoutRef, payoutRef)
                .set(LineWithdrawRequest::getPayoutMessage, payoutMessage)
                .eq(LineWithdrawRequest::getRequestId, requestId)
                .eq(LineWithdrawRequest::getStatus, "PAYING"));
    }

    default Optional<LineWithdrawRequest> findByRequestNo(String requestNo) {
        return Optional.ofNullable(selectOne(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getRequestNo, requestNo)));
    }

    /**
     * 抢「出款权」：把单据从指定状态<b>条件</b>迁移到 PAYING（与
     * {@link MerchantWithdrawRequestMapper#claimForPayout} 同形，2026-10-21 镜像）。
     *
     * <p>返回 1 才算拿到出款资格；返回 0 说明状态已被别的调用改走（并发重入 / 提现锁
     * 租约到期后的第二个请求），此时<b>绝不能</b>继续向渠道发起转账。
     *
     * <p>线长单同样没有 {@code @Version}，「先 findById 判状态再 updateById」在读-改-写之间
     * 有丢失更新窗口；提现锁租约 60s 且无看门狗，挂满 60s 后第二个请求能拿到锁。
     * 单条条件 UPDATE 由数据库行锁保证原子，是这个窗口里唯一本地可控的闸门。
     */
    default int claimForPayout(long requestId, String fromStatus, Instant now) {
        return update(null, Wrappers.<LineWithdrawRequest>lambdaUpdate()
                .set(LineWithdrawRequest::getStatus, "PAYING")
                .set(LineWithdrawRequest::getUpdatedAt, now)
                .eq(LineWithdrawRequest::getRequestId, requestId)
                .eq(LineWithdrawRequest::getStatus, fromStatus));
    }

    /** 渠道终态与立即打款结果共用的条件 UPDATE；0 行表示已有并发方落终态。 */
    default int finalizeIfPaying(long requestId, String toStatus, Instant now, String payChannel,
                                 String payoutRef, String payoutMessage) {
        return update(null, Wrappers.<LineWithdrawRequest>lambdaUpdate()
                .set(LineWithdrawRequest::getStatus, toStatus)
                .set(LineWithdrawRequest::getUpdatedAt, now)
                // 2026-12-09 复审 #12：只在拿到渠道时覆盖。原实现无条件 set，
                // 失败分支传 null 会把申请时快照的渠道擦掉，运营台与按渠道统计出现空值。
                .set(payChannel != null, LineWithdrawRequest::getPayChannel, payChannel)
                .set(LineWithdrawRequest::getPayoutRef, payoutRef)
                .set(LineWithdrawRequest::getPayoutMessage, payoutMessage)
                .set("PAID".equals(toStatus), LineWithdrawRequest::getPaidAt, now)
                .eq(LineWithdrawRequest::getRequestId, requestId)
                .eq(LineWithdrawRequest::getStatus, "PAYING"));
    }

    /**
     * 2026-12-02（V543，二审 P2）：渠道**明确拒绝**标记——独立条件 UPDATE，仅对已 FAILED 的行生效。
     */
    default int markChannelRejected(long requestId) {
        return update(null, Wrappers.<LineWithdrawRequest>lambdaUpdate()
                .set(LineWithdrawRequest::getChannelRejected, Boolean.TRUE)
                .eq(LineWithdrawRequest::getRequestId, requestId)
                .eq(LineWithdrawRequest::getStatus, "FAILED"));
    }

    default List<LineWithdrawRequest> findByManagerIdOrderByCreatedAtDesc(Long managerId, int limit) {
        int lim = Math.min(Math.max(limit, 1), 50);
        return selectList(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getManagerId, managerId)
                .orderByDesc(LineWithdrawRequest::getCreatedAt)
                .last("LIMIT " + lim));
    }

    default long sumAmountByManagerSince(Long managerId, Instant since) {
        List<LineWithdrawRequest> rows = selectList(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getManagerId, managerId)
                .ge(LineWithdrawRequest::getCreatedAt, since)
                .in(LineWithdrawRequest::getStatus, "PENDING_REVIEW", "APPROVED", "PAYING", "PAID"));
        long sum = 0;
        for (LineWithdrawRequest row : rows) {
            if (row.getAmountCents() != null) {
                sum += row.getAmountCents();
            }
        }
        return sum;
    }

    /**
     * V308：指定打款通道当日已出/待出总额（分）—— <b>线长侧部分</b>。
     *
     * <p>🔴 <b>本方法只算线长侧</b>，商户侧在
     * {@link MerchantWithdrawRequestMapper#sumAmountByChannelSince}。
     * 两者<b>必须相加</b>才是渠道共享池的总额（微信的 5 万/日限的是整个商户号，
     * 商户提现与线长提现共用），聚合由
     * {@link com.aicabinet.trade.service.PayoutAccountService#sumPaidAmountByChannelSince} 收口。
     *
     * <p>口径（非终态集合 + {@code createdAt} 当日）必须与商户侧<b>完全一致</b>，
     * 否则两侧相加会算错。
     */
    default long sumAmountByChannelSince(String channel, Instant since) {
        if (channel == null) {
            return 0L;
        }
        List<LineWithdrawRequest> rows = selectList(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getPayChannel, channel)
                .ge(LineWithdrawRequest::getCreatedAt, since)
                .in(LineWithdrawRequest::getStatus, "PENDING_REVIEW", "APPROVED", "PAYING", "PAID"));
        long sum = 0L;
        for (LineWithdrawRequest row : rows) {
            if (row.getAmountCents() != null) {
                sum += row.getAmountCents();
            }
        }
        return sum;
    }

    /**
     * V308：指定收款账户当日已占用额度（分）。
     *
     * <p>⚠️ 线长账户与商户账户<b>可能指向同一人</b>（运营配错），
     * 只按主体统计会漏算 ⇒ 绕过微信「单收款人单日 ¥2000」。故按 {@code payout_account_id} 聚合。
     */
    default long sumAmountByPayeeSince(Long payoutAccountId, Instant since) {
        if (payoutAccountId == null) {
            return 0L;
        }
        List<LineWithdrawRequest> rows = selectList(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getPayoutAccountId, payoutAccountId)
                .ge(LineWithdrawRequest::getCreatedAt, since)
                .in(LineWithdrawRequest::getStatus, "PENDING_REVIEW", "APPROVED", "PAYING", "PAID"));
        long sum = 0L;
        for (LineWithdrawRequest row : rows) {
            if (row.getAmountCents() != null) {
                sum += row.getAmountCents();
            }
        }
        return sum;
    }

    /**
     * 2026-12-09 复审 #15：线长侧「已过审未付清」在途净额（分）。
     *
     * <p>口径必须与 {@link MerchantWithdrawRequestMapper#sumNetPendingByChannel} 完全一致
     * （APPROVED + PAYING + 可重试 FAILED；净额 = 金额 − 手续费。FAILED 不计入时两笔
     * 并发重试互不计对方，备付只够一笔也双双放行；渠道明确拒绝不可重试、不计）。
     * 否则平台资金池的「在途待付」会只算商户侧，
     * 线长出款在渠道里扣了钱、台账却不知道 ⇒ 备付校验放行、渠道 NOT_ENOUGH。
     */
    default long sumNetPendingByChannel(String channel, Long excludeRequestId) {
        if (channel == null) {
            return 0L;
        }
        // 与商户侧同口径：APPROVED/PAYING 全计；FAILED 不计（线长侧无备付自动
        // 重试登记，历史 FAILED 永久占在途会把备付算没，人工重试时 gate 在
        // 渠道锁内重新校验）；PAID 但资金池流水未登记的计入，防登记窗口虚高。
        Instant paidUnrecordedSince = Instant.now()
                .minus(30, java.time.temporal.ChronoUnit.DAYS);
        List<LineWithdrawRequest> rows = selectList(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getPayChannel, channel)
                .in(LineWithdrawRequest::getStatus, "APPROVED", "PAYING", "PAID")
                .and(w -> w.ne(LineWithdrawRequest::getStatus, "PAID")
                        .or().ge(LineWithdrawRequest::getPaidAt, paidUnrecordedSince))
                .ne(excludeRequestId != null, LineWithdrawRequest::getRequestId, excludeRequestId));
        long sum = 0L;
        for (LineWithdrawRequest row : rows) {
            if (row.getAmountCents() == null) {
                continue;
            }
            if ("PAID".equals(row.getStatus())
                    && (row.getPaidAt() == null || row.getPaidAt().isBefore(paidUnrecordedSince)
                    || countPlatformFundPayoutFlow(row.getRequestId()) > 0)) {
                continue;
            }
            long fee = row.getFeeCents() == null ? 0L : row.getFeeCents();
            sum += Math.max(0L, row.getAmountCents() - fee);
        }
        return sum;
    }

    /** 该线长提现单是否已登记平台资金池 PAYOUT 流水（ref 口径同 PlatformFundService）。 */
    @org.apache.ibatis.annotations.Select("""
            SELECT COUNT(1) FROM platform_fund_flow
            WHERE ref_type = 'LINE_WITHDRAW' AND ref_id = CAST(#{requestId} AS TEXT)
            """)
    int countPlatformFundPayoutFlow(@org.apache.ibatis.annotations.Param("requestId") long requestId);

    /** 打款前确定未出款终态 CAS（同商户侧 failBeforePayout）。 */
    default int failBeforePayout(long requestId, Instant now, String message) {
        return update(null, Wrappers.<LineWithdrawRequest>lambdaUpdate()
                .set(LineWithdrawRequest::getStatus, "FAILED")
                .set(LineWithdrawRequest::getPayoutMessage, message)
                .set(LineWithdrawRequest::getChannelRejected, Boolean.TRUE)
                .set(LineWithdrawRequest::getUpdatedAt, now)
                .eq(LineWithdrawRequest::getRequestId, requestId)
                .in(LineWithdrawRequest::getStatus, "APPROVED", "FAILED"));
    }

    /**
     * V308：出款侧对账 —— 指定时间窗内某状态的提现单。
     *
     * <p>按 {@code paidAt}（出款时间）而非 {@code createdAt}：申请与打款常跨天。
     */
    default List<LineWithdrawRequest> findByStatusAndPaidAtBetween(String status,
                                                                   Instant from, Instant to) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LineWithdrawRequest> q =
                Wrappers.<LineWithdrawRequest>lambdaQuery()
                        .ge(LineWithdrawRequest::getPaidAt, from)
                        .lt(LineWithdrawRequest::getPaidAt, to);
        if (status != null && !status.isBlank()) {
            q.eq(LineWithdrawRequest::getStatus, status);
        }
        return selectList(q.orderByAsc(LineWithdrawRequest::getPaidAt));
    }

    /** 指定状态且 updatedAt 早于 cutoff 的提现单（打款超时扫描用，H38）。 */
    default List<LineWithdrawRequest> findByStatusAndUpdatedAtBefore(String status, Instant cutoff) {
        return selectList(Wrappers.<LineWithdrawRequest>lambdaQuery()
                .eq(LineWithdrawRequest::getStatus, status)
                .lt(LineWithdrawRequest::getUpdatedAt, cutoff)
                .orderByAsc(LineWithdrawRequest::getUpdatedAt)
                .last("LIMIT 100"));
    }
}
