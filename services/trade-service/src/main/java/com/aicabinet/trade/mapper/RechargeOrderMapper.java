package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.RechargeOrder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

@Mapper
public interface RechargeOrderMapper extends BaseTradeMapper<RechargeOrder> {

    RechargeOrder findByIdForUpdateRaw(@Param("orderId") String orderId);

    default Optional<RechargeOrder> findByIdForUpdate(String orderId) {
        return Optional.ofNullable(findByIdForUpdateRaw(orderId));
    }

    default Optional<RechargeOrder> findByIdempotencyKey(String idempotencyKey) {
    return Optional.ofNullable(selectOne(Wrappers.<RechargeOrder>lambdaQuery().eq(RechargeOrder::getIdempotencyKey, idempotencyKey)));
    }

        /**
         * 对账口径：窗口内曾支付成功的充值毛额（含事后退款成 REFUNDED 的单）。
         *
         * <p>R20-P2-7（2026-11-12）：{@code channel} 非空时按充值单渠道过滤。单渠道对账（微信/支付宝）
         * 必须带上，否则会把别家渠道的充值算进本账 ⇒ 假差异（可抵消真差异）。
         * {@code null} 表示不过滤，仅供 Mock 聚合账单（{@code MockPlatformBillProvider} 用三渠道拼账单）。
         */
        long sumPaidAmountBetween(@Param("start") Instant start, @Param("end") Instant end,
                                  @Param("channel") String channel);

        /**
         * D1 储值等级：该用户「累计净充值」（分）= 曾支付成功金额 − 已原路退回金额。
         *
         * <p>与 {@link #sumPaidAmountBetween} 同口径（含事后退款成 REFUNDED 的单），
         * 见 mapper XML 中的说明。无任何充值记录时返回 0。
         */
        long sumNetRechargeByUser(@Param("userId") Long userId);


        /** 对账口径：窗口内曾支付成功的充值单号；{@code channel} 语义同 {@link #sumPaidAmountBetween}。 */
        List<String> findPaidOrderIdsBetween(@Param("start") Instant start, @Param("end") Instant end,
                                             @Param("channel") String channel);


        List<RechargeOrder> findPaidBetween(@Param("start") Instant start, @Param("end") Instant end);


    default Page<RechargeOrder> search( @Param("status") String status, @Param("userId") Long userId, Pageable pageable) {
        return search(status, userId, null, pageable);
    }

    /** keyword：充值单号/外部单号/用户ID 包含匹配；通配符转义，手机号不参与。 */
    default Page<RechargeOrder> search(String status, Long userId, String keyword, Pageable pageable) {
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<RechargeOrder>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var q = Wrappers.<RechargeOrder>lambdaQuery()
                .eq(status != null && !status.isEmpty(), RechargeOrder::getStatus, status)
                .eq(userId != null, RechargeOrder::getUserId, userId)
                .orderByDesc(RechargeOrder::getCreatedAt);
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("order_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("wx_transaction_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("alipay_trade_no ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("wx_prepay_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("CAST(user_id AS TEXT) LIKE {0} ESCAPE '\\'", like));
        }
        var result = selectPage(mpPage, q);
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default List<RechargeOrder> findByCreatedAtAfter(Instant since) {
        return selectList(Wrappers.<RechargeOrder>lambdaQuery()
                .ge(RechargeOrder::getCreatedAt, since)
                .orderByAsc(RechargeOrder::getCreatedAt));
    }

    default List<RechargeOrder> findByStatusAndCreatedAtBefore(String status, Instant cutoff) {
        return findByStatusAndCreatedAtBefore(status, cutoff, 500);
    }

    default List<RechargeOrder> findByStatusAndCreatedAtBefore(String status, Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<RechargeOrder>lambdaQuery()
                .eq(RechargeOrder::getStatus, status)
                .lt(RechargeOrder::getCreatedAt, cutoff)
                .orderByAsc(RechargeOrder::getCreatedAt)
                .last("LIMIT " + lim));
    }

    /**
     * 轮转游标扫集：按 order_id 升序取「游标之后」的 limit 条（超时充值单自动取消用）。
     *
     * <p>为什么不能只按 created_at 取最旧 N 条：取消失败的单会一直留在 PENDING 里占队头，
     * 窗口被它们填满后，后面真正该取消的单永远扫不到，而任务仍记成功
     * （与 {@code CabinetOrderMapper#findByStatusAndCreatedAtBeforeAfterOrderId} 同型根因）。
     * 判据与轮转口径同该方法：order_id 是主键，天然全序。</p>
     */
    default List<RechargeOrder> findByStatusAndCreatedAtBeforeAfterOrderId(
            String status, Instant cutoff, String afterOrderId, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<RechargeOrder>lambdaQuery()
                .eq(RechargeOrder::getStatus, status)
                .lt(RechargeOrder::getCreatedAt, cutoff)
                .gt(afterOrderId != null && !afterOrderId.isBlank(), RechargeOrder::getOrderId, afterOrderId)
                .orderByAsc(RechargeOrder::getOrderId)
                .last("LIMIT " + lim));
    }

    /** 可原路退的已支付充值单（FIFO）。 */
    default List<RechargeOrder> findRefundablePaidByUser(Long userId) {
        return selectList(Wrappers.<RechargeOrder>lambdaQuery()
                .eq(RechargeOrder::getUserId, userId)
                .eq(RechargeOrder::getStatus, "PAID")
                .orderByAsc(RechargeOrder::getPaidAt)
                .orderByAsc(RechargeOrder::getCreatedAt));
    }

}
