package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PaymentOperation;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.springframework.data.domain.Page;
import java.util.List;
import org.springframework.data.domain.Pageable;

@Mapper
public interface PaymentOperationMapper extends BaseTradeMapper<PaymentOperation> {

    default Optional<PaymentOperation> findByIdempotencyKey(String idempotencyKey) {
    return Optional.ofNullable(selectOne(Wrappers.<PaymentOperation>lambdaQuery().eq(PaymentOperation::getIdempotencyKey, idempotencyKey)));
    }

    /**
     * 幂等键前缀查询（复审③④）：订单纠错额外退款「同 clientRequestNo 续退剩余」时，
     * 渠道退款键按剩余金额派生为 {@code baseKey + ":RM" + remaining}，对账需把本 intent
     * 全部派生键流水合计——固定键集（基键+腿键）枚举不了 RM 派生键，用前缀查询兜全。
     */
    default java.util.List<PaymentOperation> findByIdempotencyKeyStartingWith(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return java.util.List.of();
        }
        return selectList(Wrappers.<PaymentOperation>lambdaQuery()
                .likeRight(PaymentOperation::getIdempotencyKey, prefix));
    }

    default Optional<PaymentOperation> findByIdempotencyKeyForUpdate(String idempotencyKey) {
        return Optional.ofNullable(selectOne(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getIdempotencyKey, idempotencyKey)
                .last("FOR UPDATE")));
    }

    /**
     * 微信退款待确认/待补跑：PROCESSING 查渠道；COMPLETED 且上下文未收尾则只补本地下游；
     * 另保留存量 COMPLETED+PROCESSING 标记用于发现迟到的 ABNORMAL。
     */
    @org.apache.ibatis.annotations.Select("""
            SELECT * FROM payment_operation
            WHERE channel = 'WECHAT'
              AND gateway_trade_no IS NOT NULL AND gateway_trade_no <> ''
              AND (
                status = 'REFUND_PROCESSING'
                OR (status = 'COMPLETED' AND reason LIKE '%[refund:PROCESSING]%')
                OR (status = 'REFUND_FAILED' AND operation_type = 'RECHARGE_REFUND'
                    AND refund_context_json ->> 'localStatus' IN ('PENDING', 'CHANNEL_FAILED'))
                OR (status = 'COMPLETED' AND refund_context_json IS NOT NULL AND (
                  (operation_type = 'REFUND' AND refund_context_json ->> 'downstreamStatus' = 'PENDING')
                  OR (operation_type = 'RECHARGE_REFUND'
                      AND refund_context_json ->> 'localStatus' IN ('PENDING', 'CHANNEL_FINALIZED'))
                ))
              )
            ORDER BY created_at ASC
            LIMIT 50
            """)
    List<PaymentOperation> findWechatRefundsAwaitingConfirmation();

    /** JSONB 上下文 CAS：只有状态与旧 JSON 都没变时才写，避免并发扫描覆盖终态。 */
    @org.apache.ibatis.annotations.Update("""
            UPDATE payment_operation
            SET refund_context_json = CAST(#{nextJson} AS jsonb), updated_at = now()
            WHERE operation_id = #{operationId}
              AND status = #{expectedStatus}
              AND refund_context_json = CAST(#{priorJson} AS jsonb)
            """)
    int updateRefundContextJson(@Param("operationId") String operationId,
                                @Param("expectedStatus") String expectedStatus,
                                @Param("priorJson") String priorJson,
                                @Param("nextJson") String nextJson);

    /** 存量 COMPLETED 只把渠道标记改成 ABNORMAL，绝不改资金状态/金额。 */
    default int markLegacyRefundAbnormal(String operationId, String priorReason, String nextReason) {
        return update(null, Wrappers.<PaymentOperation>lambdaUpdate()
                .eq(PaymentOperation::getOperationId, operationId)
                .eq(PaymentOperation::getStatus, "COMPLETED")
                .eq(PaymentOperation::getReason, priorReason)
                .set(PaymentOperation::getReason, nextReason)
                .set(PaymentOperation::getUpdatedAt, java.time.Instant.now()));
    }

    default int touchProcessingRefund(String operationId, String priorReason, String nextReason) {
        return update(null, Wrappers.<PaymentOperation>lambdaUpdate()
                .eq(PaymentOperation::getOperationId, operationId)
                .eq(PaymentOperation::getStatus, "REFUND_PROCESSING")
                .eq(PaymentOperation::getReason, priorReason)
                .set(PaymentOperation::getReason, nextReason)
                .set(PaymentOperation::getUpdatedAt, java.time.Instant.now()));
    }

    default int finishProcessingRefund(String operationId, String priorReason, String nextReason,
                                       String status) {
        return transitionRefundStatus(operationId, "REFUND_PROCESSING", priorReason, nextReason, status);
    }

    /**
     * 退款流水状态 CAS（期望状态 + 期望 reason 双条件）：历史 REFUND_FAILED 基键行重试成功时
     * 必须能转 COMPLETED，否则 recordOperation 按幂等键查重直接返回、行永不完成，
     * 调用方每次重试都重复累加订单 refundedCents。0 行 = 并发已推进，调用方重读判定。
     */
    default int transitionRefundStatus(String operationId, String expectedStatus, String priorReason,
                                       String nextReason, String status) {
        var wrapper = Wrappers.<PaymentOperation>lambdaUpdate()
                .eq(PaymentOperation::getOperationId, operationId)
                .eq(PaymentOperation::getStatus, expectedStatus);
        if (priorReason == null) {
            wrapper.isNull(PaymentOperation::getReason);
        } else {
            wrapper.eq(PaymentOperation::getReason, priorReason);
        }
        return update(null, wrapper
                .set(PaymentOperation::getStatus, status)
                .set(PaymentOperation::getReason, nextReason)
                .set(PaymentOperation::getUpdatedAt, java.time.Instant.now()));
    }

    default int finalizeInitiatedRefundTrace(String refundIdemKey) {
        return update(null, Wrappers.<PaymentOperation>lambdaUpdate()
                .eq(PaymentOperation::getIdempotencyKey, "REFUND:INIT:" + refundIdemKey)
                .eq(PaymentOperation::getStatus, "REFUND_INITIATED")
                .set(PaymentOperation::getStatus, "FINALIZED")
                .set(PaymentOperation::getUpdatedAt, java.time.Instant.now()));
    }

    default Page<PaymentOperation> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<PaymentOperation>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<PaymentOperation>lambdaQuery().eq(PaymentOperation::getUserId, userId).orderByDesc(PaymentOperation::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /**
     * 纯冻结/释放类型：只改账户 {@code frozen_cents}，可用余额前后一致（before == after），
     * 对用户不构成「余额变动」，因此不进「余额明细」。
     * <p>与 {@code BalanceLedgerService#holdSignedAmount}、前端 {@code isHoldType} 必须保持一致；
     * 由 {@code scripts/check-balance-hold-types.mjs} 三处互比，禁止只改本清单。</p>
     */
    java.util.List<String> HOLD_OPERATION_TYPES = java.util.List.of(
            "PREAUTH_FREEZE", "PREAUTH_RELEASE", "BALANCE_REFUND_FREEZE", "BALANCE_REFUND_RELEASE");

    /**
     * 余额明细可见流水：在 {@link #findByUserIdOrderByCreatedAtDesc} 基础上剔除纯冻结/释放流水。
     * <p>过滤必须落在 SQL：明细分页取 20 条，若在内存里剔除，整页可能被 19 条冻结/释放占满，
     * 表现为「页内几乎空白 + total 与实际不符 + 加载更多点不动」。逐笔留痕不丢——
     * {@code payment_operation} 仍有全量行（运营/审计侧），会话级冻结另有
     * {@code consumer_preauth_hold} 逐会话一行。</p>
     */
    default Page<PaymentOperation> findVisibleByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable) {
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<PaymentOperation>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var result = selectPage(mpPage, Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getUserId, userId)
                .notIn(PaymentOperation::getOperationType, HOLD_OPERATION_TYPES)
                // MA-025：余额明细只收「真的动过余额」的流水。微信支付分/微信通道扣款全程不碰钱包，
                // 其 balance_before/after 落 NULL；这类行混进来后，`BalanceLedgerService.toDto` 的
                // null→0 兜底会在页面上显示成「购物扣款 −¥2.43 · 余额 ¥0.00」，而同页可用余额没动
                // ⇒ 消费者读成「余额被扣到 0」。判据取「有没有余额快照」而不是 channel，
                // 这样将来「微信单退到余额」这类 channel=WECHAT 但确实动了余额的行仍会正常出现。
                .isNotNull(PaymentOperation::getBalanceAfterCents)
                .orderByDesc(PaymentOperation::getCreatedAt));
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default long countRefundsSince(Long userId, java.time.Instant since) {
        Long n = selectCount(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getUserId, userId)
                .eq(PaymentOperation::getOperationType, "REFUND")
                .ge(PaymentOperation::getCreatedAt, since));
        return n == null ? 0L : n;
    }

    /** 自助退款风控：窗口内已完成退款合计（分）。 */
    @Select("""
            SELECT COALESCE(SUM(amount_cents), 0) FROM payment_operation
            WHERE user_id = #{userId} AND operation_type = 'REFUND'
              AND status = 'COMPLETED' AND created_at >= #{since}
            """)
    long sumCompletedRefundCentsSince(@Param("userId") Long userId,
                                      @Param("since") java.time.Instant since);

    /** 自助退款风控：窗口内已完成消费扣款合计（分），口径同 chargedCompletedCents。 */
    @Select("""
            SELECT COALESCE(SUM(amount_cents), 0) FROM payment_operation
            WHERE user_id = #{userId}
              AND operation_type IN ('CHARGE', 'ADJUST_CHARGE', 'PREAUTH_CAPTURE')
              AND status = 'COMPLETED' AND created_at >= #{since}
            """)
    long sumCompletedChargeCentsSince(@Param("userId") Long userId,
                                      @Param("since") java.time.Instant since);

    /** 购物单 CHARGE/ADJUST_CHARGE 流水中的网关交易号（legacy 订单 pay_trade_no 为空时用于退款回填）。 */
    default Optional<String> findLatestGatewayTradeNoForCharge(String orderId, String channel) {
        if (orderId == null || orderId.isBlank() || channel == null || channel.isBlank()) {
            return Optional.empty();
        }
        String normalizedChannel = channel.trim().toUpperCase();
        return selectList(Wrappers.<PaymentOperation>lambdaQuery()
                        .eq(PaymentOperation::getOrderId, orderId)
                        .eq(PaymentOperation::getStatus, "COMPLETED")
                        .in(PaymentOperation::getOperationType, "CHARGE", "ADJUST_CHARGE")
                        .isNotNull(PaymentOperation::getGatewayTradeNo)
                        .ne(PaymentOperation::getGatewayTradeNo, "")
                        .orderByDesc(PaymentOperation::getCreatedAt)
                        .last("LIMIT 20"))
                .stream()
                .filter(op -> op.getChannel() != null
                        && normalizedChannel.equals(op.getChannel().trim().toUpperCase()))
                .map(PaymentOperation::getGatewayTradeNo)
                .filter(s -> s != null && !s.isBlank())
                .findFirst();
    }

    /** 购物单最新 CHARGE/ADJUST_CHARGE 操作号（legacy 订单 payment_operation_id 为空时回填）。 */
    default Optional<String> findLatestChargeOperationId(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return Optional.empty();
        }
        return selectList(Wrappers.<PaymentOperation>lambdaQuery()
                        .eq(PaymentOperation::getOrderId, orderId)
                        .eq(PaymentOperation::getStatus, "COMPLETED")
                        .in(PaymentOperation::getOperationType, "CHARGE", "ADJUST_CHARGE")
                        .orderByDesc(PaymentOperation::getCreatedAt)
                        .last("LIMIT 1"))
                .stream()
                .map(PaymentOperation::getOperationId)
                .filter(s -> s != null && !s.isBlank())
                .findFirst();
    }

    /** 充值入账流水 gateway_trade_no（idempotency=recharge-credit:{orderId}）。 */
    default Optional<String> findRechargeCreditGatewayTradeNo(String rechargeOrderId) {
        if (rechargeOrderId == null || rechargeOrderId.isBlank()) {
            return Optional.empty();
        }
        return findByIdempotencyKey("recharge-credit:" + rechargeOrderId.trim())
                .map(PaymentOperation::getGatewayTradeNo)
                .filter(s -> s != null && !s.isBlank());
    }

    /**
     * 净额口径的已完成流水行（审计 F-10，2026-10-17）：清单必须与下面三个 switch 一致——
     * 漏 {@code PREAUTH_CAPTURE} 会让开门预授权冲抵行查不出来，于是
     * {@code OrderPaymentService#applyBalanceCharge} 的补扣净额与
     * {@code UnpaidOrderService#markPaid} 的「已付护栏」对冲抵部分失明（按全额重复扣）。
     * 由 {@code PaymentOperationNetCompletedFilterTest} 捕获本 wrapper 钉住。
     */
    default java.util.List<PaymentOperation> findCompletedPaymentOpsByOrderId(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return java.util.List.of();
        }
        return selectList(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getOrderId, orderId)
                .eq(PaymentOperation::getStatus, "COMPLETED")
                .in(PaymentOperation::getOperationType,
                        "CHARGE", "ADJUST_CHARGE", "REFUND", "PREAUTH_CAPTURE"));
    }

    /** C-03：订单列表整页批量取已完成流水（过滤口径与单笔方法逐字一致，避免 N+1）。 */
    default java.util.List<PaymentOperation> findCompletedPaymentOpsByOrderIds(
            java.util.Collection<String> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return java.util.List.of();
        }
        return selectList(Wrappers.<PaymentOperation>lambdaQuery()
                .in(PaymentOperation::getOrderId, orderIds)
                .eq(PaymentOperation::getStatus, "COMPLETED")
                .in(PaymentOperation::getOperationType,
                        "CHARGE", "ADJUST_CHARGE", "REFUND", "PREAUTH_CAPTURE"));
    }

    /** 已完成 CHARGE/ADJUST_CHARGE/PREAUTH_CAPTURE 减 REFUND 的净入账（分）。 */
    default int netCompletedCents(String orderId) {
        int net = 0;
        for (PaymentOperation op : findCompletedPaymentOpsByOrderId(orderId)) {
            net += switch (op.getOperationType()) {
                // F1-A：PREAUTH_CAPTURE 行已挂 orderId（冲抵流水），计入净额——
                // 否则 markPaid 的补扣净额护栏对 F1 竞态单失明（冲抵部分被按全额重复扣）
                case "CHARGE", "ADJUST_CHARGE", "PREAUTH_CAPTURE" -> op.getAmountCents();
                case "REFUND" -> -op.getAmountCents();
                default -> 0;
            };
        }
        return net;
    }

    /**
     * 已完成扣款合计（分），不含退款：COMPLETED 的 CHARGE/ADJUST_CHARGE/PREAUTH_CAPTURE 之和。
     *
     * <p>与 V384 回填（原样求和）唯一的差异：本方法逐行 {@code Math.max(0, …)}。只影响历史上的
     * 负入账行——现网写入口 {@code OrderPaymentService#applyPaymentDelta} 把负差额转 {@code refundOrder}
     * （写 REFUND 行），不产生负入账行。负行会让本方法偏大，冻结因此只会多不会少；
     * 不要为了「和回填逐字一致」去掉 clamp（V384 已应用不可改，且换方向会改佣金基数）。
     */
    default int chargedCompletedCents(String orderId) {
        int charged = 0;
        for (PaymentOperation op : findCompletedPaymentOpsByOrderId(orderId)) {
            if ("CHARGE".equals(op.getOperationType())
                    || "ADJUST_CHARGE".equals(op.getOperationType())
                    || "PREAUTH_CAPTURE".equals(op.getOperationType())) {
                charged += Math.max(0, op.getAmountCents());
            }
        }
        return charged;
    }

    /** 已完成退款合计（分）。 */
    default int refundedCompletedCents(String orderId) {
        int refunded = 0;
        for (PaymentOperation op : findCompletedPaymentOpsByOrderId(orderId)) {
            if ("REFUND".equals(op.getOperationType())) {
                refunded += Math.max(0, op.getAmountCents());
            }
        }
        return refunded;
    }

    /**
     * 对账口径：已完成流水的净现金流入（购物 CHARGE/ADJUST + 充值 RECHARGE − 各类 REFUND）。
     */
    @Select("""
            SELECT COALESCE(SUM(CASE
              WHEN operation_type IN ('CHARGE', 'ADJUST_CHARGE', 'PREAUTH_CAPTURE', 'RECHARGE') THEN amount_cents
              WHEN operation_type IN ('REFUND', 'RECHARGE_REFUND') THEN -amount_cents
              ELSE 0 END), 0)
            FROM payment_operation
            WHERE status = 'COMPLETED'
              AND created_at >= #{start} AND created_at < #{end}
              AND UPPER(channel) = UPPER(#{channel})
            """)
    long sumNetCashflowBetween(@Param("start") java.time.Instant start,
                               @Param("end") java.time.Instant end,
                               @Param("channel") String channel);

    /** 日×渠道手续费账本净支出：CHANNEL_FEE 减 CHANNEL_FEE_REVERSAL。 */
    @Select("""
            SELECT COALESCE(SUM(CASE
              WHEN operation_type = 'CHANNEL_FEE' THEN amount_cents
              WHEN operation_type = 'CHANNEL_FEE_REVERSAL' THEN -amount_cents
              ELSE 0 END), 0)
            FROM payment_operation
            WHERE status = 'COMPLETED'
              AND created_at >= #{start} AND created_at < #{end}
              AND UPPER(channel) = UPPER(#{channel})
            """)
    long sumChannelFeeBetween(@Param("start") java.time.Instant start,
                              @Param("end") java.time.Instant end,
                              @Param("channel") String channel);

    /**
     * 日渠道费差额写入的事务锁：同一 date + channel 串行化，锁住后再读汇总和插差额行。
     * 必须由调用方事务包裹；xact 锁随提交/回滚自动释放，不引入手工解锁。
     */
    @Select("SELECT pg_advisory_xact_lock(hashtextextended(concat(#{date}, ':', #{channel}), 0))")
    String lockChannelFeeDay(@Param("date") String date, @Param("channel") String channel);

    /**
     * 窗口内网关渠道（WECHAT/ALIPAY/MOCK）已完成充值退款合计（正数）。
     * 与 Mock/通道账单负向退款对齐。
     */
    @Select("""
            SELECT COALESCE(SUM(amount_cents), 0)
            FROM payment_operation
            WHERE status = 'COMPLETED'
              AND operation_type = 'RECHARGE_REFUND'
              AND created_at >= #{start} AND created_at < #{end}
              AND UPPER(channel) IN ('WECHAT', 'ALIPAY', 'MOCK')
            """)
    long sumGatewayRechargeRefundBetween(@Param("start") java.time.Instant start,
                                         @Param("end") java.time.Instant end);

    /** 指定渠道窗口内已完成充值退款合计（正数）。 */
    @Select("""
            SELECT COALESCE(SUM(amount_cents), 0)
            FROM payment_operation
            WHERE status = 'COMPLETED'
              AND operation_type = 'RECHARGE_REFUND'
              AND created_at >= #{start} AND created_at < #{end}
              AND UPPER(channel) = UPPER(#{channel})
            """)
    long sumRechargeRefundByChannel(@Param("start") java.time.Instant start,
                                    @Param("end") java.time.Instant end,
                                    @Param("channel") String channel);

    /** 对账匹配：窗口内已完成充值退款对应的原充值单号（支持跨期退款）。 */
    @org.apache.ibatis.annotations.Select("""
            SELECT DISTINCT COALESCE(
                NULLIF(refund_context_json ->> 'rechargeOrderId', ''),
                substring(reason from '#([^#]+)$')
            )
            FROM payment_operation
            WHERE status = 'COMPLETED'
              AND operation_type = 'RECHARGE_REFUND'
              AND created_at >= #{start} AND created_at < #{end}
              AND (CAST(#{channel} AS TEXT) IS NULL OR UPPER(channel) = UPPER(CAST(#{channel} AS TEXT)))
            """)
    java.util.List<String> findRechargeRefundOrderIdsBetween(
            @Param("start") java.time.Instant start,
            @Param("end") java.time.Instant end,
            @Param("channel") String channel);

    /** 对账匹配：窗口内有购物入账流水的订单号（不含充值）。 */
    @Select("""
            SELECT DISTINCT order_id FROM payment_operation
            WHERE status = 'COMPLETED'
              AND created_at >= #{start} AND created_at < #{end}
              AND UPPER(channel) = UPPER(#{channel})
              AND order_id IS NOT NULL
              AND operation_type IN ('CHARGE', 'ADJUST_CHARGE', 'PREAUTH_CAPTURE', 'REFUND')
            """)
    java.util.List<String> findDistinctCabinetOrderIdsBetween(@Param("start") java.time.Instant start,
                                                             @Param("end") java.time.Instant end,
                                                             @Param("channel") String channel);

    /**
     * 对账逐单净额（分）：购物 CHARGE/ADJUST_CHARGE 为正、REFUND 为负，
     * RECHARGE_REFUND 按原充值单号为负。channel=null 为 Mock 聚合口径
     * （WECHAT/ALIPAY/MOCK）。充值毛额不在本表（BALANCE 入账），由调用方
     * 按充值单另行叠加。逐单勾稽用，防总额抵消假 MATCHED。
     */
    default java.util.Map<String, Long> sumReconNetByOrderBetween(
            java.time.Instant start, java.time.Instant end, String channel) {
        var q = Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getStatus, "COMPLETED")
                .in(PaymentOperation::getOperationType,
                        "CHARGE", "ADJUST_CHARGE", "PREAUTH_CAPTURE", "REFUND", "RECHARGE_REFUND")
                .ge(PaymentOperation::getCreatedAt, start)
                .lt(PaymentOperation::getCreatedAt, end);
        if (channel == null) {
            q.in(PaymentOperation::getChannel, "WECHAT", "ALIPAY", "MOCK");
        } else {
            q.apply("UPPER(channel) = UPPER({0})", channel);
        }
        java.util.Map<String, Long> byOrder = new java.util.HashMap<>();
        for (PaymentOperation op : selectList(q)) {
            String orderId = op.getOrderId();
            long signed = switch (op.getOperationType()) {
                case "CHARGE", "ADJUST_CHARGE", "PREAUTH_CAPTURE" -> (long) op.getAmountCents();
                case "REFUND", "RECHARGE_REFUND" -> -(long) op.getAmountCents();
                default -> 0L;
            };
            if ("RECHARGE_REFUND".equals(op.getOperationType())) {
                String rechargeOrderId = rechargeOrderIdOf(op);
                if (rechargeOrderId != null) {
                    orderId = rechargeOrderId;
                }
            }
            if (orderId == null || orderId.isBlank() || signed == 0L) {
                continue;
            }
            byOrder.merge(orderId.trim(), signed, Long::sum);
        }
        return byOrder;
    }

    /** 充值退款原单号：优先 refund_context_json.rechargeOrderId，回落 reason 尾部 #单号。 */
    private static String rechargeOrderIdOf(PaymentOperation op) {
        String ctx = op.getRefundContextJson();
        if (ctx != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"rechargeOrderId\"\\s*:\\s*\"([^\"]+)\"").matcher(ctx);
            if (m.find() && !m.group(1).isBlank()) {
                return m.group(1).trim();
            }
        }
        String reason = op.getReason();
        if (reason != null) {
            int hash = reason.lastIndexOf('#');
            if (hash >= 0 && hash < reason.length() - 1) {
                return reason.substring(hash + 1).trim();
            }
        }
        return null;
    }

    /** F5：退款痕迹置失败必须带状态谓词，0 行说明已被并发闭环，禁止覆盖终态。 */
    default int failIfInitiated(String operationId, java.time.Instant updatedAt) {
        if (operationId == null || operationId.isBlank()) {
            return 0;
        }
        return update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<PaymentOperation>lambdaUpdate()
                .eq(PaymentOperation::getOperationId, operationId)
                .eq(PaymentOperation::getStatus, "REFUND_INITIATED")
                .set(PaymentOperation::getStatus, "REFUND_FAILED")
                .set(PaymentOperation::getUpdatedAt, updatedAt));
    }

    /** F5：静默期续命同样只认 REFUND_INITIATED，避免把已终结痕迹改回中间态。 */
    default int touchIfInitiated(String operationId, java.time.Instant updatedAt) {
        if (operationId == null || operationId.isBlank()) {
            return 0;
        }
        return update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<PaymentOperation>lambdaUpdate()
                .eq(PaymentOperation::getOperationId, operationId)
                .eq(PaymentOperation::getStatus, "REFUND_INITIATED")
                .set(PaymentOperation::getUpdatedAt, updatedAt));
    }

    /**
     * F3a / L2-1：超过静默期仍停留在 CHARGE_PENDING 的扣款痕迹（回执丢失/进程中断），
     * 供对账收敛与告警巡检复用同一口径。
     *
     * <p>报告 §04#4：这段「卡在 CHARGE_PENDING」的 SQL 原先还以<b>孤儿 {@code @Select}</b>
     * 形式挂在同文件的 {@code failIfInitiated} default 方法头上——MyBatis 会把注解得给紧随其后的
     * default 方法，等于一条永不执行的死 SQL，且它比本方法少了 {@code operation_type='CHARGE'}
     * 谓词。当前惰性，但任何「给 default 方法加参数/换签名」的重构都可能把它接活成第二个口径。
     * 已删除该注解，语义并回这里：只认 {@code CHARGE} + {@code CHARGE_PENDING} + 超静默期。</p>
     */
    @Select("""
            SELECT * FROM payment_operation
            WHERE operation_type = 'CHARGE'
              AND status = 'CHARGE_PENDING'
              AND created_at < #{cutoff}
            ORDER BY created_at ASC
            LIMIT #{limit}
            """)
    java.util.List<PaymentOperation> findStaleChargePending(@Param("cutoff") java.time.Instant cutoff,
                                                            @Param("limit") int limit);

    /**
     * A2 残留2（2027-01-02 复审）：某订单下**全部** CHARGE_PENDING 扣款痕迹（含带轮次因子的
     * 差额轮痕迹 {@code CHARGE:PENDING:<orderId>:F<已退>}）。
     *
     * <p>旧实现只按基键 {@code CHARGE:PENDING:<orderId>} 单点查：第二轮差额轮痕迹键带轮次因子，
     * {@code hasChargePending/finalizeChargePending} 都看不见它 —— 巡检是否放行、收口都不对。</p>
     */
    default java.util.List<PaymentOperation> findChargePendingTraces(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return java.util.List.of();
        }
        return selectList(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getOrderId, orderId)
                .eq(PaymentOperation::getOperationType, "CHARGE")
                .eq(PaymentOperation::getStatus, "CHARGE_PENDING")
                .likeRight(PaymentOperation::getIdempotencyKey, "CHARGE:PENDING:"));
    }

    /**
     * F3（2026-11-17）：**渠道已扣、本地无账**的存量单——痕迹已 FINALIZED 且带渠道单号
     * （渠道确实扣过），但订单侧没有一笔 COMPLETED 的 CHARGE 流水（本地记账随事务回滚了）。
     *
     * <p>为什么单独查而不用 {@code findStaleChargePending}：后者只认 {@code CHARGE_PENDING}，
     * 而旧代码在渠道返回成功时就地标了 FINALIZED ⇒ 这类单在 PENDING 视图里根本不存在。
     * 只告警不自动修：金额与渠道单号都齐了，但「订单该不该置 PAID」要人工核（可能已人工补记）。</p>
     */
    @Select("""
            SELECT p.* FROM payment_operation p
            WHERE p.operation_type = 'CHARGE'
              AND p.status = 'FINALIZED'
              AND p.gateway_trade_no IS NOT NULL AND p.gateway_trade_no <> ''
              AND p.idempotency_key LIKE 'CHARGE:PENDING:%'
              AND NOT EXISTS (
                  SELECT 1 FROM payment_operation c
                  WHERE c.order_id = p.order_id
                    AND c.operation_type = 'CHARGE'
                    AND c.status = 'COMPLETED'
              )
            ORDER BY p.updated_at ASC
            LIMIT #{limit}
            """)
    java.util.List<PaymentOperation> findSettledButUnbooked(@Param("limit") int limit);

    /**
     * MA-284：退款同步「扣了账、单据没推进」的存量单（账本 RECHARGE_REFUND 流水合计
     * 仍大于充值单 refunded_cents ⇒ finalizeChannelPartialRefund 那半段丢失），供告警巡检。
     * 只告警不自动修：补推进要按退款单逐笔核对渠道结果，与 MA-269 的残留边界（§11）同档。
     *
     * <p>🔴 2026-11-16 修正：充值退款流水的 {@code order_id} 恒为 NULL（充值单号不属于
     * cabinet_order，{@code recordRechargeRefundOperation} 显式置空避免 FK 失败），
     * 原 SQL JOIN cabinet_order 永远 0 行 ⇒ 告警是死查询。改为 JOIN recharge_order，
     * 用 {@code reason} 尾部的 {@code #<orderId>}（BalanceLedgerService.buildReason 的契约）
     * 关联。</p>
     */
    @org.apache.ibatis.annotations.Select("""
            SELECT r.order_id AS "orderId", r.user_id AS "userId",
                   COALESCE(SUM(p.amount_cents), 0) AS "debitedCents",
                   COALESCE(r.refunded_cents, 0) AS "refundedCents"
            FROM payment_operation p
            JOIN recharge_order r
              ON substring(p.reason from '#([^#]+)$') = r.order_id
            WHERE p.operation_type = 'RECHARGE_REFUND' AND p.status = 'COMPLETED'
            GROUP BY r.order_id, r.user_id, r.refunded_cents
            HAVING COALESCE(SUM(p.amount_cents), 0) > COALESCE(r.refunded_cents, 0)
            ORDER BY r.order_id
            LIMIT #{limit}
            """)
    java.util.List<java.util.Map<String, Object>> findRefundSyncNotAdvanced(@Param("limit") int limit);

}
