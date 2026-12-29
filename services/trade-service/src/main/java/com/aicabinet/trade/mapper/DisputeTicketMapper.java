package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DisputeTicket;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

@Mapper
public interface DisputeTicketMapper extends BaseTradeMapper<DisputeTicket> {

    /** P3-r19-3：inSql 拼接前的设备编号白名单（inSql 无参数位，只能靠格式约束防注入）。 */
    java.util.regex.Pattern SAFE_DEVICE_ID =
            java.util.regex.Pattern.compile("^[A-Za-z0-9_.:\\-]{1,64}$");

    /**
     * V625 admin 列表默认排序：超时优先 &gt; priority(P0-P3，兼容历史值) &gt; 创建时间升序。
     * 与 CustomerServicePolicy.compareForAdminList 同口径。
     */
    String ADMIN_LIST_ORDER = "ORDER BY "
            + "CASE WHEN status = 'OPEN' AND sla_due_at IS NOT NULL AND sla_due_at <= NOW()"
            + " THEN 0 ELSE 1 END, "
            + "CASE UPPER(COALESCE(priority, 'P2'))"
            + " WHEN 'P0' THEN 0 WHEN 'URGENT' THEN 0 WHEN 'CRITICAL' THEN 0"
            + " WHEN 'P1' THEN 1 WHEN 'HIGH' THEN 1"
            + " WHEN 'P3' THEN 3 WHEN 'LOW' THEN 3 ELSE 2 END, "
            + "created_at ASC";

    DisputeTicket findByIdForUpdateRaw(@Param("ticketId") String ticketId);

    default Optional<DisputeTicket> findByIdForUpdate(String ticketId) {
        return Optional.ofNullable(findByIdForUpdateRaw(ticketId));
    }

    default Optional<DisputeTicket> findBySessionId(String sessionId) {
    return Optional.ofNullable(selectOne(Wrappers.<DisputeTicket>lambdaQuery().eq(DisputeTicket::getSessionId, sessionId)));
    }

    default List<DisputeTicket> findByStatusOrderByCreatedAtDesc(String status) {
        return findByStatusOrderByCreatedAtDesc(status, 500);
    }

    default List<DisputeTicket> findByStatusOrderByCreatedAtDesc(String status, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<DisputeTicket>lambdaQuery()
                .eq(DisputeTicket::getStatus, status)
                .orderByDesc(DisputeTicket::getCreatedAt)
                .last("LIMIT " + lim));
    }

    /** SLA 扫描：仅拉取仍可能需要提醒/逾期告警的 OPEN 工单。 */
    /**
     * 只写 SLA 三列（M01 同族：显式 set 可写 null）。🔴 DisputeSlaScheduler 禁止整实体
     * save 回写——并发读到的旧 status 会踩掉同时段的结案写入（2026-10-01 dev 实测：
     * SLA 扫描把 dispute-auto-waive 刚写的 RESOLVED 覆盖回 OPEN，resolved_at 却还在）。
     */
    default void updateSlaMarkers(String ticketId, java.time.Instant slaDueAt,
                                  java.time.Instant slaReminderAt, java.time.Instant slaAlertedAt) {
        update(Wrappers.<DisputeTicket>lambdaUpdate()
                .eq(DisputeTicket::getTicketId, ticketId)
                .set(DisputeTicket::getSlaDueAt, slaDueAt)
                .set(DisputeTicket::getSlaReminderAt, slaReminderAt)
                .set(DisputeTicket::getSlaAlertedAt, slaAlertedAt));
    }

    /** P3-4：超时来源 + 未认领 + 早于 cutoff 的 OPEN 单（自动免单候选，按创建时间正序）。 */
    default List<DisputeTicket> findOpenTimeoutUnclaimedCreatedBefore(Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<DisputeTicket>lambdaQuery()
                .eq(DisputeTicket::getStatus, "OPEN")
                .isNull(DisputeTicket::getAssignee)
                .likeRight(DisputeTicket::getReason, "识别超时")
                .lt(DisputeTicket::getCreatedAt, cutoff)
                .orderByAsc(DisputeTicket::getCreatedAt)
                .last("LIMIT " + lim));
    }

    default List<DisputeTicket> findOpenNeedingSlaScan(int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<DisputeTicket>lambdaQuery()
                .eq(DisputeTicket::getStatus, "OPEN")
                .and(w -> w.isNull(DisputeTicket::getSlaDueAt)
                        .or().isNull(DisputeTicket::getSlaReminderAt)
                        .or().isNull(DisputeTicket::getSlaAlertedAt))
                .orderByAsc(DisputeTicket::getCreatedAt)
                .last("LIMIT " + lim));
    }

    default List<DisputeTicket> findTop10ByStatusOrderBySlaDueAtAscCreatedAtAsc(String status) {
    return selectList(Wrappers.<DisputeTicket>lambdaQuery().eq(DisputeTicket::getStatus, status).orderByAsc(DisputeTicket::getSlaDueAt).orderByAsc(DisputeTicket::getCreatedAt).last("LIMIT 10"));
    }

    default long countByStatus(String status) {
    Long c = selectCount(Wrappers.<DisputeTicket>lambdaQuery().eq(DisputeTicket::getStatus, status));
    return c == null ? 0 : c;
    }

    default long countByCreatedAtAfter(Instant since) {
    Long c = selectCount(Wrappers.<DisputeTicket>lambdaQuery().gt(DisputeTicket::getCreatedAt, since));
    return c == null ? 0 : c;
    }

    default Page<DisputeTicket> search(
            String status, String sessionId, String deviceId, String orderId,
            String category, String reviewCode, Pageable pageable) {
        return search(status, sessionId, deviceId, orderId, category, reviewCode, null, pageable);
    }

    /**
     * 关键词 OR 组与状态/分类/设备范围等既有条件 AND 取交集，不借关键词越权。
     * 覆盖工单号 / 会话 / 原因 / 处理人，以及会话关联的设备编号·名称 / 订单 / 用户编号。
     */
    default void applyKeyword(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<DisputeTicket> q,
            String keyword) {
        if (keyword == null || keyword.isBlank()) return;
        String kw = keyword.trim()
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        String like = "%" + kw + "%";
        q.and(w -> w.like(DisputeTicket::getTicketId, kw)
                .or().like(DisputeTicket::getSessionId, kw)
                .or().like(DisputeTicket::getReason, kw)
                .or().like(DisputeTicket::getAssignee, kw)
                .or().apply("EXISTS (SELECT 1 FROM shopping_session s WHERE s.session_id = dispute_ticket.session_id AND s.device_id LIKE {0})", like)
                .or().apply("EXISTS (SELECT 1 FROM shopping_session s WHERE s.session_id = dispute_ticket.session_id AND s.order_id LIKE {0})", like)
                .or().apply("EXISTS (SELECT 1 FROM shopping_session s WHERE s.session_id = dispute_ticket.session_id AND CAST(s.user_id AS TEXT) LIKE {0})", like)
                .or().apply("EXISTS (SELECT 1 FROM shopping_session s JOIN device_info d ON d.device_id = s.device_id WHERE s.session_id = dispute_ticket.session_id AND d.device_name LIKE {0})", like));
    }

    default Page<DisputeTicket> search(
            @Param("status") String status,
            @Param("sessionId") String sessionId,
            @Param("deviceId") String deviceId,
            @Param("orderId") String orderId,
            @Param("category") String category,
            @Param("reviewCode") String reviewCode,
            @Param("keyword") String keyword,
            Pageable pageable) {
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<DisputeTicket>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var q = Wrappers.<DisputeTicket>lambdaQuery()
                .eq(status != null && !status.isEmpty(), DisputeTicket::getStatus, status)
                .eq(sessionId != null && !sessionId.isEmpty(), DisputeTicket::getSessionId, sessionId)
                .eq(category != null && !category.isEmpty(), DisputeTicket::getCategory, category)
                .eq(reviewCode != null && !reviewCode.isEmpty(), DisputeTicket::getReviewCode, reviewCode)
                .apply(deviceId != null && !deviceId.isBlank(),
                        "EXISTS (SELECT 1 FROM shopping_session s WHERE s.session_id = dispute_ticket.session_id AND s.device_id = {0})",
                        deviceId)
                .apply(orderId != null && !orderId.isBlank(),
                        "EXISTS (SELECT 1 FROM shopping_session s WHERE s.session_id = dispute_ticket.session_id AND s.order_id = {0})",
                        orderId);
        applyKeyword(q, keyword);
        q.last(ADMIN_LIST_ORDER);
        var result = selectPage(mpPage, q);
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /**
     * 工作台待办「待审核争议」：状态 + **设备范围一起下推**，按 createdAt 倒序，`LIMIT` 落在过滤之后。
     *
     * <p>旧写法是「先取全局最早 N 条 OPEN，再在内存里按 session→device 过滤」——窗口按 createdAt
     * 全局取，域受限账号（分仓/线长）自己的工单排在窗口外就一条都不返回，面板显示「没有待办」，
     * 而这些是**含资金**的待审工单（B13 同族，2026-11-10 四端审核 R2 复扫）。
     * 同时消掉逐行 {@code findById(sessionId)} 的 N+1。
     */
    default List<DisputeTicket> findByStatusAndDeviceIdsOrderByCreatedAtDesc(
            String status, Collection<String> deviceIds, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        if (deviceIds == null) {
            // R3-D3：不再走无 JOIN 的普通查询 —— 回退路径同样回填 sessionDeviceId
            return findByStatusOrderByCreatedAtDescRaw(status, lim);
        }
        if (deviceIds.isEmpty()) {
            return List.of();
        }
        return findByStatusAndDeviceIdsOrderByCreatedAtDescRaw(status, deviceIds, lim);
    }

    /** R3-D3：全局范围回退也走 JOIN（回填瞬态 sessionDeviceId），与 scoped 路径同源。 */
    List<DisputeTicket> findByStatusOrderByCreatedAtDescRaw(
            @Param("status") String status,
            @Param("limit") int limit);

    /** 判据与 {@link #countOpenByDeviceIds} 同源：都走 {@code dispute_ticket JOIN shopping_session}。 */
    List<DisputeTicket> findByStatusAndDeviceIdsOrderByCreatedAtDescRaw(
            @Param("status") String status,
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("limit") int limit);

    List<DisputeTicket> findByUserIdOrderByCreatedAtDesc(
            @Param("userId") Long userId,
            @Param("limit") int limit);

    default List<DisputeTicket> findByUserIdOrderByCreatedAtDesc(Long userId) {
        return findByUserIdOrderByCreatedAtDesc(userId, 100);
    }

    default Page<DisputeTicket> searchByDeviceIds(
            String status, String sessionId, Collection<String> deviceIds, String orderId,
            String category, String reviewCode, Pageable pageable) {
        return searchByDeviceIds(status, sessionId, deviceIds, orderId, category, reviewCode,
                null, pageable);
    }

    default Page<DisputeTicket> searchByDeviceIds(
            @Param("status") String status,
            @Param("sessionId") String sessionId,
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("orderId") String orderId,
            @Param("category") String category,
            @Param("reviewCode") String reviewCode,
            @Param("keyword") String keyword,
            Pageable pageable) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            // 空集=无可见设备（null 才是不限）：此前不加谓词查全平台，fail-open。
            return new org.springframework.data.domain.PageImpl<>(List.of(), pageable, 0);
        }
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<DisputeTicket>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var q = Wrappers.<DisputeTicket>lambdaQuery()
                .eq(status != null && !status.isEmpty(), DisputeTicket::getStatus, status)
                .eq(sessionId != null && !sessionId.isEmpty(), DisputeTicket::getSessionId, sessionId)
                .eq(category != null && !category.isEmpty(), DisputeTicket::getCategory, category)
                .eq(reviewCode != null && !reviewCode.isEmpty(), DisputeTicket::getReviewCode, reviewCode);
        if (deviceIds != null && !deviceIds.isEmpty()) {
            // P3-r19-3（2026-11-12）：MyBatis-Plus 的 inSql 只接原始 SQL 片段（没有占位符参数），
            // 因此这里无法直接参数化。改为**白名单校验**：设备编号只允许 [A-Za-z0-9_.:-] 且 ≤64 字符，
            // 非法值直接 400 —— 不再依赖「手工把 ' 翻倍」这种易忘的转义约定。
            String inList = deviceIds.stream()
                    .map(id -> {
                        String s = String.valueOf(id);
                        if (!SAFE_DEVICE_ID.matcher(s).matches()) {
                            throw new org.springframework.web.server.ResponseStatusException(
                                    org.springframework.http.HttpStatus.BAD_REQUEST, "设备编号格式非法");
                        }
                        return "'" + s + "'";
                    })
                    .collect(java.util.stream.Collectors.joining(","));
            q.inSql(DisputeTicket::getSessionId,
                    "SELECT session_id FROM shopping_session WHERE device_id IN (" + inList + ")");
        }
        if (orderId != null && !orderId.isBlank()) {
            q.apply(
                    "EXISTS (SELECT 1 FROM shopping_session s WHERE s.session_id = dispute_ticket.session_id AND s.order_id = {0})",
                    orderId);
        }
        // 关键词与上方设备范围 inSql AND 取交集，域受限账号不能借关键词看范围外工单
        applyKeyword(q, keyword);
        q.last(ADMIN_LIST_ORDER);
        var result = selectPage(mpPage, q);
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /** V625：RESOLVED 超期自动 CLOSED（CAS 只关仍为 RESOLVED 的行，使录像可删）。 */
    default int closeResolvedBefore(Instant cutoff, Instant now) {
        return update(Wrappers.<DisputeTicket>lambdaUpdate()
                .eq(DisputeTicket::getStatus, "RESOLVED")
                .isNotNull(DisputeTicket::getResolvedAt)
                .lt(DisputeTicket::getResolvedAt, cutoff)
                .set(DisputeTicket::getStatus, "CLOSED")
                .set(DisputeTicket::getClosedAt, now));
    }

    /** V625：等待时长优先级升级候选（OPEN 且创建早于 cutoff 且非 P0）。 */
    default List<DisputeTicket> findOpenForPriorityEscalation(Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<DisputeTicket>lambdaQuery()
                .eq(DisputeTicket::getStatus, "OPEN")
                .lt(DisputeTicket::getCreatedAt, cutoff)
                .ne(DisputeTicket::getPriority, "P0")
                .orderByAsc(DisputeTicket::getCreatedAt)
                .last("LIMIT " + lim));
    }

        long countOpenByDeviceIds(@Param("deviceIds") Collection<String> deviceIds);

        long countOverdue(@Param("now") Instant now);

        /** 第15轮：范围版（判据与 countOverdue 逐字一致，仅多 JOIN 会话设备范围）。 */
        long countOverdueByDeviceIds(@Param("now") Instant now,
                                     @Param("deviceIds") Collection<String> deviceIds);

        long countNearSla(@Param("now") Instant now, @Param("threshold") Instant threshold);

        /** 第15轮：范围版（判据与 countNearSla 逐字一致，仅多 JOIN 会话设备范围）。 */
        long countNearSlaByDeviceIds(@Param("now") Instant now,
                                     @Param("threshold") Instant threshold,
                                     @Param("deviceIds") Collection<String> deviceIds);

        long countResolvedSince(@Param("since") Instant since);

        long countResolvedWithinSlaSince(@Param("since") Instant since);

}
