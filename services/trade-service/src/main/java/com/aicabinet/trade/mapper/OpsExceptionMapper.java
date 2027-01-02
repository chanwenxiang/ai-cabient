package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.OpsException;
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
public interface OpsExceptionMapper extends BaseTradeMapper<OpsException> {

    OpsException findByIdForUpdateRaw(@Param("exceptionId") String exceptionId);

    /**
     * 仅当前事务生效的 lock_timeout（秒/毫秒字符串，如 {@code "250ms"}）。
     * 独立事务 HIGH 上报用：外层主事务若正持有被引用行的 FOR UPDATE 行锁，INSERT 的外键检查
     * 要拿父行 FOR KEY SHARE 会被挡住（内层等锁、外层等内层 = 应用级死锁，PG 检测不到）——
     * 设一个小上限，等不到就快速失败并走「去外键列」降级路径（P0 批复审残留 B）。
     */
    @Select("SELECT set_config('lock_timeout', #{value}, true)")
    String setLocalLockTimeout(@Param("value") String value);

    default Optional<OpsException> findByIdForUpdate(String exceptionId) {
        return Optional.ofNullable(findByIdForUpdateRaw(exceptionId));
    }

    default Optional<OpsException> findFirstByDedupKeyAndStatusIn(String dedupKey, Collection<String> statuses) {
    return Optional.ofNullable(selectOne(Wrappers.<OpsException>lambdaQuery().eq(OpsException::getDedupKey, dedupKey).in(OpsException::getStatus, statuses).last("LIMIT 1")));
    }

    default Optional<OpsException> findFirstByExceptionTypeAndDeviceIdAndStatusIn(
            String exceptionType, String deviceId, Collection<String> statuses) {
        return Optional.ofNullable(selectOne(Wrappers.<OpsException>lambdaQuery()
                .eq(OpsException::getExceptionType, exceptionType)
                .eq(OpsException::getDeviceId, deviceId)
                .in(OpsException::getStatus, statuses)
                .last("LIMIT 1")));
    }

    default List<OpsException> findByDeviceIdAndExceptionTypeInAndStatusIn(
            String deviceId, Collection<String> exceptionTypes, Collection<String> statuses) {
        return selectList(Wrappers.<OpsException>lambdaQuery()
                .eq(OpsException::getDeviceId, deviceId)
                .in(OpsException::getExceptionType, exceptionTypes)
                .in(OpsException::getStatus, statuses));
    }

    default List<OpsException> findBySessionIdAndStatusIn(String sessionId, Collection<String> statuses) {
    return selectList(Wrappers.<OpsException>lambdaQuery().eq(OpsException::getSessionId, sessionId).in(OpsException::getStatus, statuses));
    }

    default Page<OpsException> findAllByOrderByCreatedAtDesc(Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OpsException>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OpsException>lambdaQuery().orderByDesc(OpsException::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /** 第15轮：工作台异常计数范围版（与 findByStatus 同判据不滤 archived，仅多设备范围；
     *  deviceIds=null 全平台，空集 0）。 */
    default long countByStatusAndDeviceIds(String status, Collection<String> deviceIds) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return 0L;
        }
        var query = Wrappers.<OpsException>lambdaQuery().eq(OpsException::getStatus, status);
        if (deviceIds != null) {
            query.in(OpsException::getDeviceId, deviceIds);
        }
        Long c = selectCount(query);
        return c == null ? 0L : c;
    }

    /** 未关闭计数（OPEN+PROCESSING，工作台「待处理异常」口径；已领取未解决也算待处理）。 */
    default long countByStatusesAndDeviceIds(Collection<String> statuses,
                                             Collection<String> deviceIds) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return 0L;
        }
        var query = Wrappers.<OpsException>lambdaQuery()
                .in(OpsException::getStatus, statuses)
                .eq(OpsException::getArchived, false);
        if (deviceIds != null) {
            query.in(OpsException::getDeviceId, deviceIds);
        }
        Long c = selectCount(query);
        return c == null ? 0L : c;
    }

    default Page<OpsException> findByStatusOrderByCreatedAtDesc(String status, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OpsException>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OpsException>lambdaQuery().eq(OpsException::getStatus, status).orderByDesc(OpsException::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OpsException> findFiltered(String status, String severity, Pageable pageable) {
        return findFiltered(status, severity, false, pageable);
    }

    default Page<OpsException> findFiltered(String status, String severity, boolean overdueOnly, Pageable pageable) {
        return findFiltered(status, severity, overdueOnly, null, pageable);
    }

    /** archived：null/false 仅看未归档（默认）；true 仅看已归档。deviceIds null=不限制；空集应在调用方直接返回空页。 */
    default Page<OpsException> findFiltered(String status, String severity, boolean overdueOnly,
                                            Boolean archived, Pageable pageable) {
        return findFiltered(status, severity, overdueOnly, archived, null, pageable);
    }

    default Page<OpsException> findFiltered(String status, String severity, boolean overdueOnly,
                                            Boolean archived, Collection<String> deviceIds, Pageable pageable) {
        return findFiltered(status, severity, null, overdueOnly, false, archived, deviceIds, pageable);
    }

    /** type=异常类型精确过滤；unresolvedOnly=仅未关闭（OPEN/PROCESSING）。 */
    default Page<OpsException> findFiltered(String status, String severity, String type,
                                            boolean overdueOnly, boolean unresolvedOnly,
                                            Boolean archived, Collection<String> deviceIds,
                                            Pageable pageable) {
        return findFiltered(status, severity, type, overdueOnly, unresolvedOnly, archived,
                deviceIds, null, null, null, pageable);
    }

    /**
     * keyword 定位：exceptionId/sessionId/deviceId/orderId 精确匹配（跳转落当前记录
     * 不能被前缀相近的编号串行），title/detail/dedupKey 包含匹配（运营手输业务引用）；
     * sessionId/deviceId 另作精确过滤。全部与 deviceIds 范围取交集，范围不放宽。
     */
    default Page<OpsException> findFiltered(String status, String severity, String type,
                                            boolean overdueOnly, boolean unresolvedOnly,
                                            Boolean archived, Collection<String> deviceIds,
                                            String keyword, String sessionId, String deviceId,
                                            Pageable pageable) {
        return findFiltered(status, severity, type, overdueOnly, unresolvedOnly, archived,
                false, deviceIds, keyword, sessionId, deviceId, pageable);
    }

    /**
     * includeArchived=true 且未显式 archived=true 时不加归档谓词（归档与未归档都看，
     * 定位跳转落已归档目标用）；archived=true 仍仅看已归档（显式过滤优先）；
     * 其余情况（默认）仅看未归档，行为不变。
     */
    default Page<OpsException> findFiltered(String status, String severity, String type,
                                            boolean overdueOnly, boolean unresolvedOnly,
                                            Boolean archived, boolean includeArchived,
                                            Collection<String> deviceIds,
                                            String keyword, String sessionId, String deviceId,
                                            Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OpsException>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var query = Wrappers.<OpsException>lambdaQuery();
    if (overdueOnly || unresolvedOnly) {
        // 超时口径与 DTO slaOverdue 同源：仅未关闭卡算超时。已解决/已关闭 + 仅超时
        // 此前返回时限已过的结案卡，页面横幅却报「已超时 N 条」自相矛盾。
        query.in(OpsException::getStatus, List.of("OPEN", "PROCESSING"));
        if (status != null && !status.isBlank()) {
            query.eq(OpsException::getStatus, status);
        }
        if (overdueOnly) {
            query.isNotNull(OpsException::getSlaDueAt)
                    .lt(OpsException::getSlaDueAt, Instant.now());
        }
    } else if (status != null && !status.isBlank()) {
        query.eq(OpsException::getStatus, status);
    }
    if (severity != null && !severity.isBlank()) {
        query.eq(OpsException::getSeverity, severity);
    }
    if (type != null && !type.isBlank()) {
        query.eq(OpsException::getExceptionType, type);
    }
    if (keyword != null && !keyword.isBlank()) {
        String kw = keyword.trim();
        // LIKE 通配符转义（PostgreSQL 默认反斜杠转义），手输 %/_ 不得放大成全表匹配。
        String likeKw = kw.replace("\\", "\\\\").replace("%", "\\%")
                .replace("_", "\\_");
        query.and(w -> w.eq(OpsException::getExceptionId, kw)
                .or().eq(OpsException::getSessionId, kw)
                .or().eq(OpsException::getDeviceId, kw)
                .or().eq(OpsException::getOrderId, kw)
                .or().like(OpsException::getTitle, likeKw)
                .or().like(OpsException::getDetail, likeKw)
                .or().like(OpsException::getDedupKey, likeKw));
    }
    if (sessionId != null && !sessionId.isBlank()) {
        query.eq(OpsException::getSessionId, sessionId.trim());
    }
    if (deviceId != null && !deviceId.isBlank()) {
        query.eq(OpsException::getDeviceId, deviceId.trim());
    }
    if (Boolean.TRUE.equals(archived)) {
        query.eq(OpsException::getArchived, true);
    } else if (!includeArchived) {
        query.eq(OpsException::getArchived, false);
    }
    // includeArchived 且未显式 archived=true：不加归档谓词，归档与未归档都看。
    if (deviceIds != null) {
        query.in(OpsException::getDeviceId, deviceIds);
    }
    if (overdueOnly) {
        query.orderByAsc(OpsException::getSlaDueAt).orderByDesc(OpsException::getCreatedAt);
    } else {
        query.orderByDesc(OpsException::getCreatedAt);
    }
    var result = selectPage(mpPage, query);
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OpsException> findByDeviceIdInOrderByCreatedAtDesc(Collection<String> deviceIds, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OpsException>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OpsException>lambdaQuery().in(OpsException::getDeviceId, deviceIds)
            .eq(OpsException::getArchived, false).orderByDesc(OpsException::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OpsException> findByDeviceIdInAndStatusOrderByCreatedAtDesc(Collection<String> deviceIds, String status, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OpsException>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OpsException>lambdaQuery().in(OpsException::getDeviceId, deviceIds)
            .eq(OpsException::getStatus, status).eq(OpsException::getArchived, false).orderByDesc(OpsException::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /** 某类型未关闭异常卡（超时扫描关闭已处理节点卡用，限量）。 */
    default List<OpsException> findOpenByExceptionType(String exceptionType, int limit) {
        return selectList(Wrappers.<OpsException>lambdaQuery()
                .eq(OpsException::getExceptionType, exceptionType)
                .in(OpsException::getStatus, List.of("OPEN", "PROCESSING"))
                .orderByAsc(OpsException::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 1000))));
    }

    default long countByExceptionTypeAndCreatedAtBetween(
            String exceptionType, Instant start, Instant end) {
        Long c = selectCount(Wrappers.<OpsException>lambdaQuery()
                .eq(OpsException::getExceptionType, exceptionType)
                .ge(OpsException::getCreatedAt, start)
                .lt(OpsException::getCreatedAt, end));
        return c == null ? 0 : c;
    }

    /** 当日已解决异常的创建→解决平均时长（小时）；全部未解决返回 null。 */
    default Double avgResolutionHoursByExceptionTypeAndCreatedAtBetween(
            String exceptionType, Instant start, Instant end) {
        List<Object> rows = selectObjs(Wrappers.<OpsException>query()
                .select("AVG(EXTRACT(EPOCH FROM (resolved_at - created_at)) / 3600.0)")
                .eq("exception_type", exceptionType)
                .ge("created_at", start)
                .lt("created_at", end)
                .isNotNull("resolved_at"));
        if (rows == null || rows.isEmpty() || rows.get(0) == null) {
            return null;
        }
        return ((Number) rows.get(0)).doubleValue();
    }

    /**
     * 中危20 KPI 口径：按类型+标题前缀计数（自动锁机卡标题前缀
     * OpsExceptionService.OFFLINE_AUTO_LOCK_TITLE；此前 autoLockCount 统计全部
     * DEVICE_FAULT 含消费者报修，名实不符）。
     */
    default long countByTypeAndTitlePrefixAndCreatedAtBetween(
            String exceptionType, String titlePrefix, Instant start, Instant end) {
        Long c = selectCount(Wrappers.<OpsException>lambdaQuery()
                .eq(OpsException::getExceptionType, exceptionType)
                .likeRight(OpsException::getTitle, titlePrefix)
                .ge(OpsException::getCreatedAt, start)
                .lt(OpsException::getCreatedAt, end));
        return c == null ? 0 : c;
    }

    /** 同上口径的平均解决时长（小时）；无已解决样本返回 null。 */
    default Double avgResolutionHoursByTypeAndTitlePrefixAndCreatedAtBetween(
            String exceptionType, String titlePrefix, Instant start, Instant end) {
        List<Object> rows = selectObjs(Wrappers.<OpsException>query()
                .select("AVG(EXTRACT(EPOCH FROM (resolved_at - created_at)) / 3600.0)")
                .eq("exception_type", exceptionType)
                .likeRight("title", titlePrefix)
                .ge("created_at", start)
                .lt("created_at", end)
                .isNotNull("resolved_at"));
        if (rows == null || rows.isEmpty() || rows.get(0) == null) {
            return null;
        }
        return ((Number) rows.get(0)).doubleValue();
    }

    /**
     * CB-018 ②：与日窗 [windowStart, windowEnd) 相交的离线区间（半开 [created_at, resolved_at)；
     * resolved_at 为 null 表示仍在离线中，视为右端开放）。裁剪到窗口由调用方完成。
     */
    default List<OpsException> findOfflineSegmentsOverlapping(Instant windowStart, Instant windowEnd) {
        return selectList(Wrappers.<OpsException>lambdaQuery()
                .eq(OpsException::getExceptionType, "DEVICE_OFFLINE")
                .lt(OpsException::getCreatedAt, windowEnd)
                .and(w -> w.isNull(OpsException::getResolvedAt)
                        .or(w2 -> w2.gt(OpsException::getResolvedAt, windowStart))));
    }

    /**
     * V620 认领 CAS：仅未认领（assignee 为空）或本人已认领、且未解决时可认领，
     * 防并发认领覆盖他人（此前 claim 无条件 setAssignee）。返回影响行数。
     */
    @Update("UPDATE ops_exception SET assignee_user_id = #{operatorId}, status = 'PROCESSING', "
            + "updated_at = NOW() WHERE exception_id = #{exceptionId} "
            + "AND status IN ('OPEN', 'PROCESSING') "
            + "AND (assignee_user_id IS NULL OR assignee_user_id = #{operatorId})")
    int claimCas(@Param("exceptionId") String exceptionId, @Param("operatorId") Long operatorId);

    /** V620 SLA 扫描：未关闭卡按 SLA 截止升序限量（临期/超时/催办共用）。 */
    default List<OpsException> findOpenForSlaScan(int limit) {
        return selectList(Wrappers.<OpsException>lambdaQuery()
                .in(OpsException::getStatus, List.of("OPEN", "PROCESSING"))
                .eq(OpsException::getArchived, false)
                .orderByAsc(OpsException::getSlaDueAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 1000))));
    }

    /** V620 积压计数：未关闭且未归档。 */
    default long countOpen() {
        Long c = selectCount(Wrappers.<OpsException>lambdaQuery()
                .in(OpsException::getStatus, List.of("OPEN", "PROCESSING"))
                .eq(OpsException::getArchived, false));
        return c == null ? 0 : c;
    }

    /** V620 摘要待发：MEDIUM/LOW 且从未告警的未关闭卡（DIGEST 模式聚合发送后标记）。 */
    default List<OpsException> findOpenUnalertedLowSeverity(int limit) {
        return selectList(Wrappers.<OpsException>lambdaQuery()
                .in(OpsException::getStatus, List.of("OPEN", "PROCESSING"))
                .in(OpsException::getSeverity, List.of("MEDIUM", "LOW"))
                .isNull(OpsException::getLastAlertedAt)
                .orderByAsc(OpsException::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 1000))));
    }

}
