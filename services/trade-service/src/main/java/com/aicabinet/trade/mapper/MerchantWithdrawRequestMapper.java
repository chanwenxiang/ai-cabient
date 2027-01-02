package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantWithdrawRequest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Mapper
public interface MerchantWithdrawRequestMapper extends BaseTradeMapper<MerchantWithdrawRequest> {

    default Optional<MerchantWithdrawRequest> findByRequestNo(String requestNo) {
        return Optional.ofNullable(selectOne(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getRequestNo, requestNo)));
    }

    /**
     * 按渠道幂等键反查单据（MA-407 确认模式回调入口）。
     *
     * <p>渠道回调只带 {@code out_bill_no}（= 我们的 idem_key），必须能单点反查，
     * 否则回调只能「收到但不知道是哪笔」。
     */
    default Optional<MerchantWithdrawRequest> findByIdemKey(String idemKey) {
        return Optional.ofNullable(selectOne(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getIdemKey, idemKey)));
    }

    /**
     * 抢「出款权」：把单据从指定状态<b>条件</b>迁移到 PAYING。
     *
     * <p>返回 1 才算拿到出款资格；返回 0 说明状态已被别的调用改走（并发重入 / 提现锁
     * 租约到期后的第二个请求），此时<b>绝不能</b>继续向渠道发起转账。
     *
     * <p>为什么不靠「先 findById 判状态再 updateById」：提现单没有 {@code @Version}，
     * 读-改-写之间存在窗口；提现锁租约 60s 且无看门狗，挂满 60s 后第二个请求能拿到锁。
     * 单条条件 UPDATE 由数据库的行锁保证原子，是这个窗口里唯一本地可控的闸门。
     */
    default int claimForPayout(long requestId, String fromStatus, Instant now) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getStatus, "PAYING")
                .set(MerchantWithdrawRequest::getUpdatedAt, now)
                .set(MerchantWithdrawRequest::getNextPayoutRetryAt, null)
                .set(MerchantWithdrawRequest::getLastPayoutBlockReason, null)
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .eq(MerchantWithdrawRequest::getStatus, fromStatus));
    }

    /**
     * 渠道终态落库的<b>汇聚点</b>（MA-407 确认模式回调 / 查单收口共用）。
     *
     * <p>🔴 必须条件 UPDATE（{@code WHERE status='PAYING'}）：定时清扫与渠道回调可能同时到，
     * 拿快照直接写会把「已 PAID」改回 FAILED 或反之。返回 0 行 = 已被别的调用推走，整条放弃。
     */
    default int finalizeIfPaying(long requestId, String toStatus, Instant now,
                                 String payoutRef, String payoutMessage) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getStatus, toStatus)
                .set(MerchantWithdrawRequest::getUpdatedAt, now)
                .set(MerchantWithdrawRequest::getPayoutRef, payoutRef)
                .set(MerchantWithdrawRequest::getPayoutMessage, payoutMessage)
                .set(MerchantWithdrawRequest::getNextPayoutRetryAt, null)
                .set(MerchantWithdrawRequest::getLastPayoutBlockReason, null)
                .set("PAID".equals(toStatus), MerchantWithdrawRequest::getPaidAt, now)
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .eq(MerchantWithdrawRequest::getStatus, "PAYING"));
    }

    /**
     * 2026-12-09 复审 #12：渠道落库（条件 UPDATE、幂等）。
     *
     * <p>原实现只在内存对象上 {@code setPayChannel}，{@code finalizeIfPaying} 不写该列，
     * 于是「这单实际走了 MOCK 还是真实转账」在库里答不出来（对账/审计只能翻 payout_message 猜）。
     * 单独一个方法而不是给 finalizeIfPaying 加参数：后者会波及全部打款测试桩。
     */
    default int markPayChannel(long requestId, String payChannel) {
        if (payChannel == null) {
            return 0;
        }
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getPayChannel, payChannel)
                .eq(MerchantWithdrawRequest::getRequestId, requestId));
    }

    /** 渠道已建单、等待用户确认：保持 PAYING，但显式清除自动重试登记。 */
    default int markAwaitingUserConfirm(long requestId, Instant now, String channel,
                                        String payoutRef, String payoutMessage) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getStatus, "PAYING")
                .set(MerchantWithdrawRequest::getUpdatedAt, now)
                .set(MerchantWithdrawRequest::getPayChannel, channel)
                .set(MerchantWithdrawRequest::getPayoutRef, payoutRef)
                .set(MerchantWithdrawRequest::getPayoutMessage, payoutMessage)
                .set(MerchantWithdrawRequest::getNextPayoutRetryAt, null)
                .set(MerchantWithdrawRequest::getLastPayoutBlockReason, null)
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .eq(MerchantWithdrawRequest::getStatus, "PAYING"));
    }

    /** 打款失败：备付不足登记下一小时重试，其余失败显式清空重试字段。 */
    default int markPayoutFailed(long requestId, Instant now, String payoutRef,
                                 String payoutMessage, String blockReason, Instant nextRetryAt) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getStatus, "FAILED")
                .set(MerchantWithdrawRequest::getUpdatedAt, now)
                .set(MerchantWithdrawRequest::getPayoutRef, payoutRef)
                .set(MerchantWithdrawRequest::getPayoutMessage, payoutMessage)
                .set(MerchantWithdrawRequest::getNextPayoutRetryAt, nextRetryAt)
                .set(MerchantWithdrawRequest::getLastPayoutBlockReason, blockReason)
                .setSql(blockReason != null,
                        "payout_retry_count = COALESCE(payout_retry_count, 0) + 1")
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .eq(MerchantWithdrawRequest::getStatus, "PAYING"));
    }

    /**
     * 2026-12-02（V543，二审 P2）：渠道**明确拒绝**标记——独立条件 UPDATE，不动既有失败落账签名
     * （避免为加一列波及全部打款测试桩）。仅对已 FAILED 的行生效，重复调用幂等。
     */
    default int markChannelRejected(long requestId) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getChannelRejected, Boolean.TRUE)
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .eq(MerchantWithdrawRequest::getStatus, "FAILED"));
    }

    default List<MerchantWithdrawRequest> findByMerchantIdOrderByCreatedAtDesc(String merchantId, int limit) {
        int lim = Math.min(Math.max(limit, 1), 50);
        return selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getMerchantId, merchantId)
                .orderByDesc(MerchantWithdrawRequest::getCreatedAt)
                .last("LIMIT " + lim));
    }

    default long sumAmountByMerchantSince(String merchantId, Instant since) {
        List<MerchantWithdrawRequest> rows = selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getMerchantId, merchantId)
                .ge(MerchantWithdrawRequest::getCreatedAt, since)
                .in(MerchantWithdrawRequest::getStatus, "PENDING_REVIEW", "APPROVED", "PAYING", "PAID"));
        long sum = 0;
        for (MerchantWithdrawRequest row : rows) {
            if (row.getAmountCents() != null) {
                sum += row.getAmountCents();
            }
        }
        return sum;
    }

    /**
     * ⑤ 渠道余额拆分：某商户某渠道的在途提现金额合计（分）。
     * 在途 = PENDING_REVIEW / APPROVED / PAYING + FAILED（只排除 channel_rejected = true，
     * 人工重试的 FAILED 也算在途——重试复用原账户打款）——与在途守卫
     * {@link #countInFlightByPayoutAccountId} 同一状态集合，两处必须同改。
     * 金额在 SQL SUM 下推聚合，不把明细行全量拉回 Java。
     */
    @Select("""
            SELECT COALESCE(SUM(amount_cents), 0)
              FROM merchant_withdraw_request
             WHERE merchant_id = #{merchantId}
               AND pay_channel = #{channel}
               AND (status IN ('PENDING_REVIEW', 'APPROVED', 'PAYING')
                    OR (status = 'FAILED'
                        AND (channel_rejected IS DISTINCT FROM TRUE)))
            """)
    Long sumInTransitByMerchantAndChannel(@Param("merchantId") String merchantId,
                                          @Param("channel") String channel);

    /**
     * ⑤ 在途守卫：引用该收款账户且处于在途口径的提现单数。
     *
     * <p>口径（复审①修复：FAILED 待重试纳入在途，只排除渠道明确拒绝）：
     * <ul>
     *   <li>PENDING_REVIEW / APPROVED / PAYING 全计（冻结中或待打款）；</li>
     *   <li>FAILED 一律计入，**只排除 channel_rejected = true**（渠道明确拒绝、
     *       不会再打款）——无论备付自动重试还是人工重试，重试都会复用同一
     *       payoutAccountId 重新打款，改账号/停用会改变重试打款目标或让重试失败，
     *       必须与守卫同拦。不按 last_payout_block_reason 过滤：该标记只在自动
     *       备付重试时写入，人工重试路径没有它，按它过滤会把人工重试的 FAILED
     *       漏出守卫。</li>
     * </ul>
     * 与 {@link #sumInTransitByMerchantAndChannel} 为同一状态集合，两处必须同改。
     * 谓词真值表由 {@code MerchantWithdrawInTransitPredicateTest} 钉住。
     */
    default long countInFlightByPayoutAccountId(long accountId) {
        return selectCount(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getPayoutAccountId, accountId)
                .and(w -> w.in(MerchantWithdrawRequest::getStatus, "PENDING_REVIEW", "APPROVED", "PAYING")
                        .or(w2 -> w2.eq(MerchantWithdrawRequest::getStatus, "FAILED")
                                .ne(MerchantWithdrawRequest::getChannelRejected, true))));
    }

    /**
     * 在途谓词真值源（复审①）：供 SQL/lambdaQuery 同口径引用与单测真值表钉住。
     * FAILED 只排除 channel_rejected=true（渠道明确拒绝、不再打款）；人工重试的
     * FAILED（无 last_payout_block_reason 登记）也算在途，改账号/停用同样拦截。
     */
    static boolean countsAsInTransit(String status, Boolean channelRejected) {
        if ("PENDING_REVIEW".equals(status) || "APPROVED".equals(status) || "PAYING".equals(status)) {
            return true;
        }
        return "FAILED".equals(status) && !Boolean.TRUE.equals(channelRejected);
    }

    /**
     * 指定收款账户在 since 之后已占用的当日额度（分）。
     *
     * <p>🔴 <b>口径必须与 {@link #sumAmountByMerchantSince} 完全一致</b>（含终态集合），
     * 否则会出现「商户维度拦得住、账户维度算少了」⇒ 绕过单用户单日限额。
     * 两处若要改，<b>必须同时改</b>。
     */
    default long sumAmountByPayeeSince(Long payoutAccountId, Instant since) {
        if (payoutAccountId == null) {
            return 0L;
        }
        List<MerchantWithdrawRequest> rows = selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getPayoutAccountId, payoutAccountId)
                .ge(MerchantWithdrawRequest::getCreatedAt, since)
                .in(MerchantWithdrawRequest::getStatus, "PENDING_REVIEW", "APPROVED", "PAYING", "PAID"));
        long sum = 0;
        for (MerchantWithdrawRequest row : rows) {
            if (row.getAmountCents() != null) {
                sum += row.getAmountCents();
            }
        }
        return sum;
    }

    /**
     * 指定打款通道当日已出/待出总额（分）—— 对应微信「单商户号单日最高转账额度」这个<b>共享池</b>。
     *
     * <p>🔴 这是<b>全平台跨商户</b>口径：微信的 5 万/日是<b>整个商户号共用</b>的，
     * 不是每个商户各一份。按商户各自统计会严重高估可用额度。
     *
     * <p>📌 若将来一个部署多套微信商户号，需把维度改成「按商户号分组」——
     * 现在单商户号部署，等价。
     */
    default long sumAmountByChannelSince(String channel, Instant since) {
        if (channel == null) {
            return 0L;
        }
        List<MerchantWithdrawRequest> rows = selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getPayChannel, channel)
                .ge(MerchantWithdrawRequest::getCreatedAt, since)
                .in(MerchantWithdrawRequest::getStatus, "PENDING_REVIEW", "APPROVED", "PAYING", "PAID"));
        long sum = 0;
        for (MerchantWithdrawRequest row : rows) {
            if (row.getAmountCents() != null) {
                sum += row.getAmountCents();
            }
        }
        return sum;
    }

    /**
     * CB-033 备付校验：指定通道「已过审未付清」的在途净额合计（分）——
     * 状态限 APPROVED（已审待打款）+ PAYING（打款中）+ 可重试 FAILED（不计入时两笔
     * 并发重试互不计对方可双双击穿备付；渠道明确拒绝不可重试、不计）；
     * PAID 已由平台资金池 PAYOUT 流水扣减、PENDING_REVIEW 未过审不构成付款义务，均不计。
     *
     * @param excludeRequestId 排除的提现单（校验某单时排除它自身，避免双计）
     */
    default long sumNetPendingByChannel(String channel, Long excludeRequestId) {
        return sumNetPendingByChannel(channel, excludeRequestId,
                Instant.now().minus(30, java.time.temporal.ChronoUnit.DAYS));
    }

    /**
     * 在途口径（2026-12-30 资金中危收口）：
     * <ul>
     *   <li>APPROVED/PAYING 全计（付款义务已成立/在途）；</li>
     *   <li>FAILED 只计已登记备付自动重试的（last_payout_block_reason 非空）——
     *       历史 FAILED（渠道拒绝/待人工取消）永久占在途会把备付可用算没，
     *       人工重试时 gate 会在渠道锁内重新校验，不靠这里预占；</li>
     *   <li>PAID 但资金池 PAYOUT 流水未登记（paidAt 在回溯窗内）计入——
     *       finalize 提交到 recordPayoutQuietly 落账之间、或登记失败时，
     *       台账余额尚未扣减，不计入等于备付虚高可双花。流水登记后自动退出。</li>
     * </ul>
     */
    default long sumNetPendingByChannel(String channel, Long excludeRequestId,
                                        Instant paidUnrecordedSince) {
        if (channel == null) {
            return 0L;
        }
        List<MerchantWithdrawRequest> rows = selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getPayChannel, channel)
                .in(MerchantWithdrawRequest::getStatus, "APPROVED", "PAYING", "FAILED", "PAID")
                .and(w -> w.ne(MerchantWithdrawRequest::getStatus, "PAID")
                        .or().ge(MerchantWithdrawRequest::getPaidAt, paidUnrecordedSince))
                .ne(excludeRequestId != null, MerchantWithdrawRequest::getRequestId, excludeRequestId));
        long sum = 0;
        for (MerchantWithdrawRequest row : rows) {
            if (row.getAmountCents() == null) {
                continue;
            }
            if ("FAILED".equals(row.getStatus())
                    && (Boolean.TRUE.equals(row.getChannelRejected())
                    || row.getLastPayoutBlockReason() == null
                    || row.getLastPayoutBlockReason().isBlank())) {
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

    /** 该提现单是否已登记平台资金池 PAYOUT 流水（ref 口径同 PlatformFundService）。 */
    @org.apache.ibatis.annotations.Select("""
            SELECT COUNT(1) FROM platform_fund_flow
            WHERE ref_type = 'MERCHANT_WITHDRAW' AND ref_id = CAST(#{requestId} AS TEXT)
            """)
    int countPlatformFundPayoutFlow(@org.apache.ibatis.annotations.Param("requestId") long requestId);

    /**
     * 打款前确定未出款的终态 CAS（快照账户删除/户名渠道不一致/停用等）：
     * APPROVED/FAILED → FAILED 并置 channel_rejected（快照不可变，同号重试无意义，
     * 引导取消后重新申请）。返回 1 才可释放 APPROVED 单的冻结（FAILED 已释放）。
     */
    default int failBeforePayout(long requestId, Instant now, String message) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getStatus, "FAILED")
                .set(MerchantWithdrawRequest::getPayoutMessage, message)
                .set(MerchantWithdrawRequest::getChannelRejected, Boolean.TRUE)
                .set(MerchantWithdrawRequest::getLastPayoutBlockReason, null)
                .set(MerchantWithdrawRequest::getNextPayoutRetryAt, null)
                .set(MerchantWithdrawRequest::getUpdatedAt, now)
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .in(MerchantWithdrawRequest::getStatus, "APPROVED", "FAILED"));
    }

    /**
     * V308：出款侧对账 —— 指定时间窗内某状态的提现单。
     *
     * <p>按 {@code paidAt}（出款时间）而非 {@code createdAt}（申请时间）过滤：
     * 申请与打款可能跨天（T+1 审核、人工复核），按申请时间会把昨天的单算进今天。
     *
     * @param status 终态过滤（如 {@code PAID}）；null/空表示不过滤
     */
    default List<MerchantWithdrawRequest> findByStatusAndPaidAtBetween(String status,
                                                                      Instant from, Instant to) {
        LambdaQueryWrapper<MerchantWithdrawRequest> q = Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .ge(MerchantWithdrawRequest::getPaidAt, from)
                .lt(MerchantWithdrawRequest::getPaidAt, to);
        if (status != null && !status.isBlank()) {
            q.eq(MerchantWithdrawRequest::getStatus, status);
        }
        return selectList(q.orderByAsc(MerchantWithdrawRequest::getPaidAt));
    }

/**
     * 到期且明确因备付不足失败的提现单（重试次数未达上限）；每轮最多 100 单，避免长任务。
     *
     * <p>🔴 2026-12-10 #14：通道过滤从硬编码 {@code WECHAT} 放开为 {@code WECHAT/ALIPAY}。
     * 原实现只扫微信单，而 {@code PlatformFundService.gatePayout} 对**所有通道**都会在余额不足时
     * 拦截并登记 {@code last_payout_block_reason} ⇒ 支付宝单被拦后既不被重试捞起、也不会被
     * {@link #findFundingRetryExhausted} 收尾：停在 APPROVED/FAILED + 冻结，无终态、无自动解冻。
     * 只放开到已有出款通道（{@code AlipayPayoutChannel} 已存在），不放开未知值以免反复抛错。</p>
     */
    default List<MerchantWithdrawRequest> findFundingRetryCandidates(Instant now, int maxRetries) {
        return selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .in(MerchantWithdrawRequest::getPayChannel, "WECHAT", "ALIPAY")
                .in(MerchantWithdrawRequest::getStatus, "APPROVED", "FAILED")
                .isNotNull(MerchantWithdrawRequest::getLastPayoutBlockReason)
                // 渠道已明确拒绝的单同号重试必撞终态拒绝，不进自动重试（NULL 按未拒绝）
                .and(w -> w.isNull(MerchantWithdrawRequest::getChannelRejected)
                        .or().eq(MerchantWithdrawRequest::getChannelRejected, Boolean.FALSE))
                // NULL 计数按 0：历史行 NULL 时 lt 永不命中，单据既不重试也不收尾卡死
                .and(w -> w.isNull(MerchantWithdrawRequest::getPayoutRetryCount)
                        .or().lt(MerchantWithdrawRequest::getPayoutRetryCount, maxRetries))
                .le(MerchantWithdrawRequest::getNextPayoutRetryAt, now)
                .orderByAsc(MerchantWithdrawRequest::getNextPayoutRetryAt)
                .last("LIMIT 100"));
    }

/** 备付重试已达上限的单（转人工收尾用，WA-034）；每轮最多 50 单。通道口径同 {@link #findFundingRetryCandidates}（#14：含 ALIPAY）。 */
    default List<MerchantWithdrawRequest> findFundingRetryExhausted(int maxRetries) {
        return selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .in(MerchantWithdrawRequest::getPayChannel, "WECHAT", "ALIPAY")
                .in(MerchantWithdrawRequest::getStatus, "APPROVED", "FAILED")
                .isNotNull(MerchantWithdrawRequest::getLastPayoutBlockReason)
                .ge(MerchantWithdrawRequest::getPayoutRetryCount, maxRetries)
                .orderByAsc(MerchantWithdrawRequest::getRequestId)
                .last("LIMIT 50"));
    }

    /** 备付不足跳过打款：保留原状态与冻结，只登记下一小时自动重试。 */
    default int markFundingBlocked(long requestId, String reason, Instant nextRetryAt, Instant now) {
        return markFundingBlocked(requestId, reason, nextRetryAt, now, true);
    }

    /**
     * @param countAsAutoRetry 仅自动重试路径计入重试计数；人工点打款被 gate 拦下
     *                         不得消耗自动重试额度（否则人工多点几次就触发超限收尾解冻）。
     */
    default int markFundingBlocked(long requestId, String reason, Instant nextRetryAt, Instant now,
                                   boolean countAsAutoRetry) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getLastPayoutBlockReason, reason)
                .set(MerchantWithdrawRequest::getNextPayoutRetryAt, nextRetryAt)
                // COALESCE：历史行 payout_retry_count 为 NULL 时 NULL+1 仍为 NULL，
                // 重试扫描的 lt/ge 比较永远不命中，单据既不重试也不收尾。
                .setSql(countAsAutoRetry,
                        "payout_retry_count = COALESCE(payout_retry_count, 0) + 1")
                .setSql(!countAsAutoRetry,
                        "payout_retry_count = COALESCE(payout_retry_count, 0)")
                .set(MerchantWithdrawRequest::getUpdatedAt, now)
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .in(MerchantWithdrawRequest::getStatus, "APPROVED", "FAILED"));
    }

    /**
     * WA-034：备付自动重试超限的单走标准失败收尾——终态化并清空重试登记。
     *
     * <p>🔴 绝不能复用 {@link #markPayoutFailed} 做这件事：它的 WHERE 限 {@code status='PAYING'}，
     * 而超限单状态是 APPROVED/FAILED ⇒ 永远 0 行 ⇒ 释放冻结/商户通知全被吞掉（WA-034 假修复）。
     * 本方法条件 UPDATE（WHERE status IN ('APPROVED','FAILED')）由数据库行锁保证原子，
     * 返回 1 = 拿到收尾权（可安全释放冻结 + 发通知）；返回 0 = 并发方已收尾，整条跳过。
     *
     * <p>🔴 绝不动 {@code WHERE status='PAYING'} 语义——{@code finalizePayout} 的
     * 「PAYING 才能落终态」双释放防护依赖它，两个 CAS 的状态集合必须互斥。
     */
    default int markFundingRetryExhausted(long requestId, Instant now, String payoutMessage) {
        return update(null, Wrappers.<MerchantWithdrawRequest>lambdaUpdate()
                .set(MerchantWithdrawRequest::getStatus, "FAILED")
                .set(MerchantWithdrawRequest::getPayoutMessage, payoutMessage)
                .set(MerchantWithdrawRequest::getLastPayoutBlockReason, null)
                .set(MerchantWithdrawRequest::getNextPayoutRetryAt, null)
                .set(MerchantWithdrawRequest::getUpdatedAt, now)
                .eq(MerchantWithdrawRequest::getRequestId, requestId)
                .in(MerchantWithdrawRequest::getStatus, "APPROVED", "FAILED"));
    }

    /** 指定状态且 updatedAt 早于 cutoff 的提现单（打款超时扫描用，H38）。 */    default List<MerchantWithdrawRequest> findByStatusAndUpdatedAtBefore(String status, Instant cutoff) {
        return selectList(Wrappers.<MerchantWithdrawRequest>lambdaQuery()
                .eq(MerchantWithdrawRequest::getStatus, status)
                .lt(MerchantWithdrawRequest::getUpdatedAt, cutoff)
                .orderByAsc(MerchantWithdrawRequest::getUpdatedAt)
                .last("LIMIT 100"));
    }
}
