package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.CabinetOrder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

@Mapper
public interface CabinetOrderMapper extends BaseTradeMapper<CabinetOrder> {

    CabinetOrder findByIdForUpdateRaw(@Param("orderId") String orderId);

    default Optional<CabinetOrder> findByIdForUpdate(String orderId) {
        return Optional.ofNullable(findByIdForUpdateRaw(orderId));
    }

    /** 仅当 pay_trade_no 为空时写入，避免并发回填覆盖。 */
    int backfillPayTradeNoIfAbsent(@Param("orderId") String orderId, @Param("tradeNo") String tradeNo);

    /** 仅当 payment_operation_id 为空时写入，避免并发回填覆盖。 */
    int backfillPaymentOperationIdIfAbsent(@Param("orderId") String orderId, @Param("operationId") String operationId);

    /**
     * 支付分 DONE 回调把订单推进为已支付（#18，2026-12-10）。
     *
     * <p>🔴 只动三列：{@code status / pay_trade_no / paid_amount_cents}。原来是
     * {@code updateById(order)} 整行覆盖 —— 实体是回调入口 {@code selectById} 读出的快照，
     * {@code refunded_cents}、{@code total_amount_cents} 等由其它链路并发维护，整行回写会把
     * 并发退款刚落库的 {@code refunded_cents} 抹回旧值，{@code payment_operation} 的 REFUND 行
     * 与订单列永久分叉（之后按错误基数算下次可退额）。
     *
     * <p>条件 {@code status NOT IN ('PAID', 终态...)}：已支付/终态一律不覆盖，0 行由调用方重读判定
     * （并发投递已推进 ⇒ 幂等退出；否则抛错回滚让渠道重投）。{@code GREATEST} 保证毛额只增不减。</p>
     *
     * @return 1=本次推进成功；0=状态已 PAID 或已进终态（调用方必须重读确认）
     */
    @Update("""
        UPDATE cabinet_order
        SET status = 'PAID',
            pay_trade_no = #{tradeNo},
            paid_amount_cents = GREATEST(COALESCE(paid_amount_cents, 0), #{paidAmountCents}),
            updated_at = #{updatedAt}
        WHERE order_id = #{orderId}
          AND status NOT IN ('PAID', 'REFUNDED', 'PARTIAL_REFUNDED', 'CANCELLED', 'DISPUTED')
        """)
    int markPaidFromPayScore(@Param("orderId") String orderId,
                             @Param("tradeNo") String tradeNo,
                             @Param("paidAmountCents") int paidAmountCents,
                             @Param("updatedAt") Instant updatedAt);

    /**
     * MA-067：显式把订单的券字段摘干净。MP 的 {@code updateById} **跳过 null 字段**，
     * 所以 {@code order.setCouponId(null) + save()} 对**已 insert 过**的订单根本落不到库
     * （2026-11-02 活栈实测：扣款失败转 PENDING 的单仍挂着 coupon_id，而那张券在
     * {@code user_coupon} 里仍是 UNUSED ⇒ 「券已绑单但未核销」的悬空态；后续按
     * {@code order.getCouponId()} 重算折扣的链路会对一张没收的券再折一次 = 少收钱）。
     */
    @Update("""
        UPDATE cabinet_order
        SET coupon_id = NULL,
            coupon_discount_cents = 0,
            total_amount_cents = #{totalAmountCents},
            updated_at = #{updatedAt}
        WHERE order_id = #{orderId}
        """)
    int clearOrderCouponSelection(@Param("orderId") String orderId,
                                  @Param("totalAmountCents") int totalAmountCents,
                                  @Param("updatedAt") Instant updatedAt);

    /**
     * MA-147：全额退返还券后清订单头的券列，但<b>不动应付</b>（退款场景的 total 是既成事实，
     * 脏的只有券列）。
     *
     * <p>为什么必须显式 SQL：{@code updateById} 跳过 null 字段——{@code setCouponId(null) + save()}
     * 看着对，库里仍挂旧 {@code coupon_id}。Docker 组合矩阵 E2E 实测抓到：券已回 UNUSED、
     * 订单头却仍 {@code coupon_id=6} ⇒ 读面显示「这张单用过券且已退还」，两头都对不上账。
     */
    @Update("""
        UPDATE cabinet_order
        SET coupon_id = NULL,
            coupon_discount_cents = 0,
            updated_at = #{updatedAt}
        WHERE order_id = #{orderId}
        """)
    int clearOrderCouponColumns(@Param("orderId") String orderId, @Param("updatedAt") Instant updatedAt);

    /**
     * B1-B：订单是否存在未收口的渠道扣款痕迹（forceCancel 409 判据）。
     * A2 残留2（2027-01-02 复审）：差额轮痕迹键带轮次因子 {@code <pendingKey>:F<已退>}，按前缀一并命中。
     */
    @Select("""
        SELECT EXISTS(
            SELECT 1 FROM payment_operation
             WHERE (idempotency_key = #{pendingKey}
                    OR idempotency_key LIKE #{pendingKey} || ':%')
               AND status = 'CHARGE_PENDING')
        """)
    boolean existsChargePending(@Param("pendingKey") String pendingKey);

    default Optional<CabinetOrder> findBySessionId(String sessionId) {
    return Optional.ofNullable(selectOne(Wrappers.<CabinetOrder>lambdaQuery().eq(CabinetOrder::getSessionId, sessionId)));
    }

    default Page<CabinetOrder> findAllByOrderByCreatedAtDesc(Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<CabinetOrder>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<CabinetOrder>lambdaQuery().orderByDesc(CabinetOrder::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<CabinetOrder> findByDeviceIdOrderByCreatedAtDesc(String deviceId, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<CabinetOrder>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<CabinetOrder>lambdaQuery().eq(CabinetOrder::getDeviceId, deviceId).orderByDesc(CabinetOrder::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    record OrderFilterCriteria(
            String deviceId,
            Collection<String> deviceIds,
            String status,
            Instant createdBefore,
            Instant createdFrom,
            Instant createdTo,
            String orderId,
            Long userId,
            String sessionId,
            String payTradeNo,
            String payChannel,
            String keyword,
            boolean excludeZeroAmount) {}

    default Page<CabinetOrder> findByFiltersOrderByCreatedAtDesc(
            String deviceId, Collection<String> deviceIds, String status, Pageable pageable) {
        return findByFiltersOrderByCreatedAtDesc(
                new OrderFilterCriteria(deviceId, deviceIds, status, null, null, null,
                        null, null, null, null, null, null, false), pageable);
    }

    default Page<CabinetOrder> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<CabinetOrder>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<CabinetOrder>lambdaQuery().eq(CabinetOrder::getUserId, userId).orderByDesc(CabinetOrder::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /** C-P2-9：消息中心待补缴角标，避免拉全页订单再 filter。 */
    default long countByUserIdAndStatusIn(Long userId, java.util.Collection<String> statuses) {
        if (userId == null || statuses == null || statuses.isEmpty()) {
            return 0L;
        }
        Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getUserId, userId)
                .in(CabinetOrder::getStatus, statuses));
        return c == null ? 0L : c;
    }

    // 第14轮：*After 窗口取数统一含起点（ge）——调用方传自然日/月零点，gt 漏零点整行，
    // 且与 sumTotalAmountSince 等 SQL 的 >= 分叉（计数与金额对不上同一窗口）。
    default java.util.List<CabinetOrder> findByCreatedAtAfter(Instant since) {
    return selectList(Wrappers.<CabinetOrder>lambdaQuery().ge(CabinetOrder::getCreatedAt, since));
    }

    default long countByCreatedAtAfter(Instant since) {
    Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery().ge(CabinetOrder::getCreatedAt, since));
    return c == null ? 0 : c;
    }

    long sumTotalAmountSince(@Param("since") Instant since);

    long sumTotalAmount();

    default long countByDeviceId(String deviceId) {
    Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery().eq(CabinetOrder::getDeviceId, deviceId));
    return c == null ? 0 : c;
    }

    default long countByDeviceIdAndCreatedAtAfter(String deviceId, Instant since) {
    Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery().eq(CabinetOrder::getDeviceId, deviceId).gt(CabinetOrder::getCreatedAt, since));
    return c == null ? 0 : c;
    }

        long sumAmountByDeviceId(@Param("deviceId") String deviceId);


        long sumAmountByDeviceIdSince(@Param("deviceId") String deviceId, @Param("since") Instant since);

    /**
     * CB-018①：柜机×日营收聚合，返回行 [c0=device_id, c1=Asia/Shanghai 日(java.sql.Date),
     * c2=营收分, c3=订单数]。口径与 {@link #sumAmountByDeviceId} 一致（SUM(total_amount_cents)
     * 不过滤状态），保证日序列求和可与报表「累计营收」对平；{@code deviceIds} 为 null=全部（scope 由调用方裁剪）。
     *
     * <p>🔴 口径声明（审计 §14#99 / P3-68，2026-12-06）：这是<b>有意保留的毛额 GMV 口径</b>——
     * 只作趋势/展示用、<b>不对账</b>，与财务看板/商户月账单（净额，{@link #sumNetRevenue}）对不平是设计。
     * 不要把「可对平」当成营收对账口径的正确性证明。
     */
    List<java.util.LinkedHashMap<String, Object>> selectRevenueDailyByDeviceSince(
            @Param("deviceIds") Collection<String> deviceIds, @Param("since") Instant since);

    // 审计 §14#99：sumTotalAmountBetween 已随 P1-39 切 sumNetRevenue 后无调用方，按铁律 62 下线（XML 同步删除）。


        java.util.List<String> findOrderIdsBetween(@Param("start") Instant start, @Param("end") Instant end);


        java.util.List<CabinetOrder> findByCreatedAtBetween(@Param("start") Instant start, @Param("end") Instant end);

    /**
     * 按柜机 + 时间窗拉订单（线长日佣等）；禁止在 Java 侧对全日全量订单再 filter deviceId。
     */
    default List<CabinetOrder> findByDeviceIdAndCreatedAtBetween(
            String deviceId, Instant start, Instant end) {
        if (deviceId == null || deviceId.isBlank()) {
            return List.of();
        }
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getDeviceId, deviceId)
                .ge(CabinetOrder::getCreatedAt, start)
                .lt(CabinetOrder::getCreatedAt, end));
    }

    /**
     * 已支付订单按用户聚合：userId / orderCount / revenueCents / firstAt / lastAt。
     * 供用户行为分析；禁止用 {@link #findAll()} 物化全表。
     *
     * <p>审计 §14#105（2026-12-06）：「已支付」为白名单正集
     * {@code UPPER(status) IN ('PAID','COMPLETED','PARTIAL_REFUNDED','REFUNDED')}
     * （= {@code CommissionBaseCalc.COUNTABLE_STATUSES} ∪ {REFUNDED}——全额退款单用户确实付过款，
     * 行为分析不应凭空消失）。原 {@code status <> 'PENDING'} 补集会把 CANCELLED/FAILED
     * 与未来新增状态默认算作已支付，已废弃。
     */
    java.util.List<java.util.LinkedHashMap<String, Object>> selectUserPaidOrderAgg();

    default List<Object[]> aggregatePaidOrdersByUser() {
        return ColumnMapRows.toObjectRows(selectUserPaidOrderAgg(), 5);
    }


    default Page<CabinetOrder> findByDeviceIdInOrderByCreatedAtDesc(Collection<String> deviceIds, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<CabinetOrder>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<CabinetOrder>lambdaQuery().in(CabinetOrder::getDeviceId, deviceIds).orderByDesc(CabinetOrder::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default long countByDeviceIdIn(Collection<String> deviceIds) {
    Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery().in(CabinetOrder::getDeviceId, deviceIds));
    return c == null ? 0 : c;
    }

    default long countByDeviceIdInAndCreatedAtAfter(Collection<String> deviceIds, Instant since) {
    Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery().in(CabinetOrder::getDeviceId, deviceIds).ge(CabinetOrder::getCreatedAt, since));
    return c == null ? 0 : c;
    }

    default long countByDeviceIdInAndCreatedAtBetween(
            Collection<String> deviceIds, Instant start, Instant end) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return 0;
        }
        Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery()
                .in(CabinetOrder::getDeviceId, deviceIds)
                .ge(CabinetOrder::getCreatedAt, start)
                .lt(CabinetOrder::getCreatedAt, end));
        return c == null ? 0 : c;
    }

    /**
     * 经营分析成交单数：排除开门未取货的零元单。
     * 全额退款后 total=0 但 refundedCents>0，仍计入（与运营列表 excludeZeroAmount 同口径）。
     */
    default long countBillableByDeviceIdInAndCreatedAtBetween(
            Collection<String> deviceIds, Instant start, Instant end) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return 0;
        }
        Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery()
                .in(CabinetOrder::getDeviceId, deviceIds)
                .ge(CabinetOrder::getCreatedAt, start)
                .lt(CabinetOrder::getCreatedAt, end)
                .and(w -> w.gt(CabinetOrder::getTotalAmountCents, 0)
                        .or()
                        .gt(CabinetOrder::getRefundedCents, 0)));
        return c == null ? 0 : c;
    }

    default List<CabinetOrder> findByDeviceIdInAndCreatedAtAfter(Collection<String> deviceIds, Instant since) {
    return selectList(Wrappers.<CabinetOrder>lambdaQuery().in(CabinetOrder::getDeviceId, deviceIds).ge(CabinetOrder::getCreatedAt, since));
    }

    default List<CabinetOrder> findByStatusAndCreatedAtBefore(String status, Instant cutoff) {
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getStatus, status)
                .lt(CabinetOrder::getCreatedAt, cutoff)
                .orderByAsc(CabinetOrder::getCreatedAt));
    }

    /** 超时关单等批处理：限制单次条数。 */
    default List<CabinetOrder> findByStatusAndCreatedAtBefore(String status, Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 1000));
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getStatus, status)
                .lt(CabinetOrder::getCreatedAt, cutoff)
                .orderByAsc(CabinetOrder::getCreatedAt)
                .last("LIMIT " + lim));
    }

    /**
     * 超时关单扫集（V574）：从超期 PENDING 单中按持久化轮转顺序取一批。
     *
     * <p>为什么不能固定取「最旧 N 条」：欠款单自 2026-12-07 起挂账不关单、永久 PENDING，
     * 会占满结果集前排；累计到 500 条后更新的超期单每轮都扫不到，任务仍记 SUCCESS（MA-629 同型）。
     * 为什么不用进程内游标：重启即回到队首，队头仍被挂账单/失败单占满时要重扫很久才轮到。
     * 现按 {@code COALESCE(cancel_attempt_at, created_at)} 升序：从未尝试的按创建时间最旧优先，
     * 尝试过的行（每轮取批后批量写 {@code cancel_attempt_at=now}）排到队尾按上次尝试时刻轮转
     * ⇒ 进度落库、重启/多实例共享、无队首饿死。
     */
    default List<CabinetOrder> findExpiredPendingForCancel(Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 1000));
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getStatus, "PENDING")
                .lt(CabinetOrder::getCreatedAt, cutoff)
                .last("ORDER BY COALESCE(cancel_attempt_at, created_at) ASC, order_id ASC LIMIT " + lim));
    }

    /**
     * 记录本轮已尝试的超时关单候选（V574）：只碰 {@code cancel_attempt_at}，不动 status/updated_at。
     * 空集合直接返回 0（避免生成非法 {@code IN ()}）。
     */
    default int markCancelAttemptBatch(Collection<String> orderIds, Instant at) {
        if (orderIds == null || orderIds.isEmpty()) {
            return 0;
        }
        return update(null, Wrappers.<CabinetOrder>lambdaUpdate()
                .in(CabinetOrder::getOrderId, orderIds)
                .eq(CabinetOrder::getStatus, "PENDING")
                .set(CabinetOrder::getCancelAttemptAt, at));
    }

    /**
     * 催缴短信档扫集（V572）：窗口内**尚未处理过**的 PENDING 单，按 order_id 分页。
     *
     * <p>为什么时间条件必须下推到 SQL：2026-12-07 起欠款单挂账不关单（保持 PENDING 保留补缴入口），
     * 会永久占住「最旧 N 条」的前排；累计到 N 条后窗口内真正该动作的新单每轮都扫不到，
     * 任务仍记 SUCCESS（MA-629/644/645 同型根因）。窗口再收窄到「一小时的量」后，
     * 窗口本身有界，按 order_id 分页即可取全，不需要跨轮轮转。
     *
     * <p>🔴 {@code dun_sms_at IS NULL} 是幂等底座：动作成功后由 {@link #markSmsDunned} CAS 打标，
     * 已处理的单下一轮不再出现——重启、多实例、窗口被重扫都不会重复处理，也不需要进程内游标。
     * 索引走 V460 的 {@code (status, created_at)}，标记列只是残差过滤。
     */
    default List<CabinetOrder> findPendingForSmsDunning(
            Instant fromInclusive, Instant toExclusive, String afterOrderId, int limit) {
        int lim = Math.max(1, Math.min(limit, 1000));
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getStatus, "PENDING")
                .ge(CabinetOrder::getCreatedAt, fromInclusive)
                .lt(CabinetOrder::getCreatedAt, toExclusive)
                .isNull(CabinetOrder::getDunSmsAt)
                .gt(afterOrderId != null && !afterOrderId.isBlank(), CabinetOrder::getOrderId, afterOrderId)
                .orderByAsc(CabinetOrder::getOrderId)
                .last("LIMIT " + lim));
    }

    /** 催缴电话待办档扫集（V572）：窗口内 {@code call_todo_at IS NULL} 的 PENDING 单，按 order_id 分页。 */
    default List<CabinetOrder> findPendingForCallTodo(
            Instant fromInclusive, Instant toExclusive, String afterOrderId, int limit) {
        int lim = Math.max(1, Math.min(limit, 1000));
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getStatus, "PENDING")
                .ge(CabinetOrder::getCreatedAt, fromInclusive)
                .lt(CabinetOrder::getCreatedAt, toExclusive)
                .isNull(CabinetOrder::getCallTodoAt)
                .gt(afterOrderId != null && !afterOrderId.isBlank(), CabinetOrder::getOrderId, afterOrderId)
                .orderByAsc(CabinetOrder::getOrderId)
                .last("LIMIT " + lim));
    }

    /**
     * 催缴短信档打标（V572）：只在该单尚未打标时写，0 行 = 别的实例已处理（幂等）。
     *
     * <p>🔴 不动 {@code status / updated_at}：催缴动作不是订单状态变更，刷新 {@code updated_at}
     * 会把「最近更新时间」语义带偏（订单/会话列表按它排序）。
     *
     * @return 1=本次打标成功；0=已被其它实例打标（调用方无需重试）
     */
    @Update("""
        UPDATE cabinet_order
        SET dun_sms_at = #{at}
        WHERE order_id = #{orderId}
          AND dun_sms_at IS NULL
        """)
    int markSmsDunned(@Param("orderId") String orderId, @Param("at") Instant at);

    /** 催缴电话待办档打标（V572）：只在该单尚未打标时写，0 行 = 别的实例已处理（幂等）。 */
    @Update("""
        UPDATE cabinet_order
        SET call_todo_at = #{at}
        WHERE order_id = #{orderId}
          AND call_todo_at IS NULL
        """)
    int markCallTodoCreated(@Param("orderId") String orderId, @Param("at") Instant at);

    default long countByStatusAndCreatedAtBefore(String status, Instant cutoff) {
        Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getStatus, status)
                .lt(CabinetOrder::getCreatedAt, cutoff));
        return c == null ? 0 : c;
    }

    default Page<CabinetOrder> findByFiltersOrderByCreatedAtDesc(
            String deviceId, Collection<String> deviceIds, String status,
            Instant createdBefore, Pageable pageable) {
        return findByFiltersOrderByCreatedAtDesc(
                new OrderFilterCriteria(deviceId, deviceIds, status, createdBefore, null, null,
                        null, null, null, null, null, null, false), pageable);
    }

    /**
     * 运营订单列表筛选：设备范围 + 状态/账龄 + 精确字段 + 关键词（订单号/设备/会话/用户/流水）。
     */
    default Page<CabinetOrder> findByFiltersOrderByCreatedAtDesc(
            OrderFilterCriteria criteria, Pageable pageable) {
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<CabinetOrder>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var q = Wrappers.<CabinetOrder>lambdaQuery();
        if (!applyOrderDeviceScope(q, criteria.deviceId(), criteria.deviceIds())) {
            return new org.springframework.data.domain.PageImpl<>(List.of(), pageable, 0);
        }
        applyOrderExactFilters(q, criteria);
        applyOrderKeywordFilter(q, criteria.keyword());
        // 第14轮：同刻多单仅按 created_at 排序不稳定，翻页重/漏；补主键次序。
        q.orderByDesc(CabinetOrder::getCreatedAt).orderByDesc(CabinetOrder::getOrderId);
        var result = selectPage(mpPage, q);
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    private static boolean applyOrderDeviceScope(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<CabinetOrder> q,
            String deviceId, Collection<String> deviceIds) {
        if (deviceId != null && !deviceId.isBlank()) {
            q.eq(CabinetOrder::getDeviceId, deviceId.trim());
            return true;
        }
        if (deviceIds == null) {
            return true;
        }
        if (deviceIds.isEmpty()) {
            return false;
        }
        q.in(CabinetOrder::getDeviceId, deviceIds);
        return true;
    }

    private static void applyOrderExactFilters(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<CabinetOrder> q,
            OrderFilterCriteria criteria) {
        if (criteria.status() != null && !criteria.status().isBlank()) {
            q.eq(CabinetOrder::getStatus, criteria.status().trim());
        }
        if (criteria.createdBefore() != null) {
            q.lt(CabinetOrder::getCreatedAt, criteria.createdBefore());
        }
        if (criteria.createdFrom() != null) {
            q.ge(CabinetOrder::getCreatedAt, criteria.createdFrom());
        }
        if (criteria.createdTo() != null) {
            q.le(CabinetOrder::getCreatedAt, criteria.createdTo());
        }
        if (criteria.orderId() != null && !criteria.orderId().isBlank()) {
            q.eq(CabinetOrder::getOrderId, criteria.orderId().trim());
        }
        if (criteria.userId() != null) {
            q.eq(CabinetOrder::getUserId, criteria.userId());
        }
        if (criteria.sessionId() != null && !criteria.sessionId().isBlank()) {
            q.eq(CabinetOrder::getSessionId, criteria.sessionId().trim());
        }
        if (criteria.payTradeNo() != null && !criteria.payTradeNo().isBlank()) {
            String trade = criteria.payTradeNo().trim();
            q.and(w -> w.eq(CabinetOrder::getPayTradeNo, trade)
                    .or()
                    .eq(CabinetOrder::getPaymentOperationId, trade));
        }
        if (criteria.payChannel() != null && !criteria.payChannel().isBlank()) {
            q.eq(CabinetOrder::getPayChannel, criteria.payChannel().trim());
        }
        // 零元单多为开门未取货结案；运营列表可屏蔽以免淹没真实成交。
        // 全额退款后 total=0 但 refundedCents>0，须保留（否则「已退款」Tab 被滤空，#204）。
        if (criteria.excludeZeroAmount()) {
            q.and(w -> w.gt(CabinetOrder::getTotalAmountCents, 0)
                    .or()
                    .gt(CabinetOrder::getRefundedCents, 0));
        }
    }

    private static void applyOrderKeywordFilter(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<CabinetOrder> q,
            String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        // LIKE 通配符转义：关键词里的 %/_ 是字面量不是通配符，否则搜 % 命中全部订单
        String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        Long kwUserId = parseOptionalUserId(keyword.trim());
        Long finalKwUserId = kwUserId;
        q.and(w -> {
            w.like(CabinetOrder::getOrderId, kw)
                    .or().like(CabinetOrder::getDeviceId, kw)
                    .or().like(CabinetOrder::getDeviceName, kw)
                    .or().like(CabinetOrder::getMerchantId, kw)
                    .or().like(CabinetOrder::getMerchantName, kw)
                    .or().like(CabinetOrder::getSessionId, kw)
                    .or().like(CabinetOrder::getPayTradeNo, kw)
                    .or().like(CabinetOrder::getPaymentOperationId, kw);
            if (finalKwUserId != null) {
                w.or().eq(CabinetOrder::getUserId, finalKwUserId);
            }
        });
    }

    private static Long parseOptionalUserId(String kw) {
        try {
            return Long.parseLong(kw);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** 充值自动补扣：该用户 PENDING 欠款单最旧优先取一批。 */
    default java.util.List<CabinetOrder> findPendingByUserIdOldestFirst(Long userId, int limit) {
        int lim = Math.max(1, Math.min(limit, 50));
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getUserId, userId)
                .eq(CabinetOrder::getStatus, "PENDING")
                .orderByAsc(CabinetOrder::getCreatedAt)
                .last("LIMIT " + lim));
    }

    default long countByUserIdAndStatus(Long userId, String status) {
        Long c = selectCount(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getUserId, userId)
                .eq(CabinetOrder::getStatus, status));
        return c == null ? 0 : c;
    }

    long sumTotalAmountByDeviceIdIn(@Param("deviceIds") Collection<String> deviceIds);

    long sumTotalAmountByDeviceIdInSince(@Param("deviceIds") Collection<String> deviceIds,
                                         @Param("since") Instant since);

    // 审计 §14#99：sumTotalAmountByDeviceIdInBetween 无任何调用方，按铁律 62 下线（XML 同步删除）。

    default List<CabinetOrder> findByCouponIdInAndCreatedAtAfter(
            Collection<Long> couponIds, Instant since) {
        if (couponIds == null || couponIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .in(CabinetOrder::getCouponId, couponIds)
                .ge(CabinetOrder::getCreatedAt, since)
                .orderByDesc(CabinetOrder::getCreatedAt));
    }

    /**
     * 按**活动**聚合用券订单（R20 P2-15）：单数 / 营收 / 券面额。
     *
     * <p>ROI 表原来「每个活动一次」{@link #findByCouponIdInAndCreatedAtAfter}（先拉该活动全部券实例 id
     * 再 `IN` 查订单），活动多就是 N 次大 IN 查询；这里一条 join + group-by 收口，且不再把订单实体
     * 整个搬进内存做 stream 求和。
     *
     * <p>内层 {@code SELECT DISTINCT} 不是多余：{@code user_coupon} 与 {@code cabinet_order} 是
     * 一对多方向上的两张表，join 后若同一订单匹配到多行（同一券重复登记/历史脏数据），外层直接
     * {@code COUNT(DISTINCT)} + {@code SUM} 会让「单数」与「金额」两列口径分叉（金额被翻倍）。
     * 先按 (活动, 订单, 金额) 去重，外层 {@code COUNT(*)} 与 {@code SUM} 就必然是同一批行。
     *
     * <p>时间窗 {@code [since, until)}；订单状态限已支付类白名单
     * （PAID/COMPLETED/PARTIAL_REFUNDED/REFUNDED，与用户分析同口径）——
     * 未支付/取消单绑券也不算带动营收；部分退款按毛额，整单全退券解绑自然退出。
     */
    @org.apache.ibatis.annotations.Select("""
            <script>
            SELECT t.activity_id AS activity_id,
                   COUNT(*) AS order_count,
                   COALESCE(SUM(t.total_amount_cents), 0) AS revenue_cents,
                   COALESCE(SUM(t.coupon_discount_cents), 0) AS discount_cents
            FROM (
              SELECT DISTINCT cd.activity_id, o.order_id, o.total_amount_cents, o.coupon_discount_cents
              FROM user_coupon uc
              JOIN coupon_definition cd ON cd.coupon_def_id = uc.coupon_def_id
              JOIN cabinet_order o ON o.coupon_id = uc.coupon_id
              WHERE cd.activity_id IN
              <foreach collection="activityIds" item="aid" open="(" separator="," close=")">#{aid}</foreach>
                AND o.created_at &gt;= #{since} AND o.created_at &lt; #{until}
                AND UPPER(o.status) IN ('PAID', 'COMPLETED', 'PARTIAL_REFUNDED', 'REFUNDED')
            ) t
            GROUP BY t.activity_id
            </script>
            """)
    List<java.util.Map<String, Object>> sumCouponOrdersByActivitySince(
            @Param("activityIds") Collection<Long> activityIds,
            @Param("since") Instant since,
            @Param("until") Instant until);

    default List<CabinetOrder> findByStatusAndCreatedAtAfter(String status, Instant since) {
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .eq(CabinetOrder::getStatus, status)
                .gt(CabinetOrder::getCreatedAt, since));
    }

    /**
     * 状态集 + 含起点（ge）：自然日窗口用，与开门计数 countByCreatedAtAfter 的 ge 同界，
     * 否则恰在 00:00:00 的订单漏计而开门计入，转化率分母分子错位。
     * 调用方传 CommissionBaseCalc.COUNTABLE_STATUSES，禁止本地另写清单。
     */
    /** 7-7：带 until 上界版（未来日期行不得进客流窗口）。 */
    default List<CabinetOrder> findByStatusInAndCreatedAtBetween(
            java.util.Collection<String> statuses, Instant since, Instant until) {
        if (statuses == null || statuses.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .in(CabinetOrder::getStatus, statuses)
                .ge(CabinetOrder::getCreatedAt, since)
                .lt(CabinetOrder::getCreatedAt, until));
    }

    default List<CabinetOrder> findByStatusInAndCreatedAtGe(
            java.util.Collection<String> statuses, Instant since) {
        if (statuses == null || statuses.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<CabinetOrder>lambdaQuery()
                .in(CabinetOrder::getStatus, statuses)
                .ge(CabinetOrder::getCreatedAt, since));
    }

    /**
     * P1-24（2026-12-05）：平台营收唯一口径 SQL —— 与 {@link com.aicabinet.trade.service.CommissionBaseCalc}
     * 同源（发佣/分账/冲正已共用该口径，AU-182）：
     * <ul>
     *   <li><b>状态</b>：仅 {@code statuses} 集合（调用方必须传
     *       {@code CommissionBaseCalc.COUNTABLE_STATUSES}，禁止本地另写清单）；</li>
     *   <li><b>毛额</b>：{@code paid_amount_cents &gt; 0 ? paid_amount_cents : GREATEST(total_amount_cents, 0)}
     *       （收款时点冻结值优先，冻结 0 回落成交额——与 {@code CommissionBaseCalc.grossCents} 一致）；</li>
     *   <li><b>净额</b>：{@code GREATEST(毛额 − GREATEST(refunded_cents,0), 0)}（单笔下限 0，
     *       全额退款单贡献 0 而非负数——与 {@code CommissionBaseCalc.netCents} 一致）。</li>
     * </ul>
     * 时间窗：start/end 均 null = 不限（累计）；仅 start = since；两者齐 = [start, end)。
     * deviceIds null = 全平台；空集由调用方短路返回 0（不进 SQL）。
     *
     * <p>🔴 旧口径 {@code sumTotalAmount*}（无状态过滤、不减退款）仍被工作台「营业额」展示使用，
     * 平台毛利/固化/分成一律走本方法（门禁 check:platform-margin-net-source 钉住调用方白名单）。
     */
    long sumNetRevenue(@Param("deviceIds") Collection<String> deviceIds,
                       @Param("start") Instant start,
                       @Param("end") Instant end,
                       @Param("statuses") Collection<String> statuses);

    /** 平台口径的可计订单数（状态集合同 {@link #sumNetRevenue}，客单价分母与营收同口径）。 */
    /** 7-2：趋势按日净额聚合下推（c0=Asia/Shanghai 日, c1=可计单数, c2=净额分），不再全量订单入 JVM。 */
    List<java.util.LinkedHashMap<String, Object>> selectNetDailyTrend(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start, @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses);

    /** 渠道净额聚合下推（c0=pay_channel 原值, c1=可计单数, c2=净额分）。 */
    List<java.util.LinkedHashMap<String, Object>> selectNetByPayChannel(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start, @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses);

    /** 7-3：柜机报表订单聚合批量（毛额口径同 sumAmountByDeviceId；c0=device,c1=累计单,c2=累计额,c3=今日单,c4=今日额）。 */
    @Select({"<script>",
            "SELECT device_id AS c0, COUNT(*) AS c1,",
            "COALESCE(SUM(total_amount_cents),0) AS c2,",
            "SUM(CASE WHEN created_at >= #{todayStart} THEN 1 ELSE 0 END) AS c3,",
            "COALESCE(SUM(CASE WHEN created_at >= #{todayStart} THEN total_amount_cents ELSE 0 END),0) AS c4",
            "FROM cabinet_order WHERE device_id IN",
            "<foreach collection='deviceIds' item='did' open='(' separator=',' close=')'>#{did}</foreach>",
            "GROUP BY device_id",
            "</script>"})
    List<java.util.LinkedHashMap<String, Object>> selectDeviceReportOrderAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("todayStart") Instant todayStart);

    long countCountable(@Param("deviceIds") Collection<String> deviceIds,
                        @Param("start") Instant start,
                        @Param("end") Instant end,
                        @Param("statuses") Collection<String> statuses);

}
