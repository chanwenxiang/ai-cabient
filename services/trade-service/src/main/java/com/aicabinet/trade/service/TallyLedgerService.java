package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.TallyRecordRowDto;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * C2 理货记录台账（老系统 stock_operator_record 对位，2026-10-15 backlog 拍板项）。
 *
 * <p>老系统语义：按「柜机 × 操作员 × SKU」记每日库存更新总量。新系统补货动作已结构化在
 * replenishment_task（谁/哪个柜/何时）× replenishment_task_line（什么货/几件/上架或下架），
 * 本台账为**纯只读聚合视图**，不建新表不写数据——补货链路落库即入台账。
 * 与老系统差异（有意不同）：老系统为日汇总粒度且无批次/货道维度；新系统行粒度更细
 * （批次号/货道/上架下架类型），台账直接展示明细行。
 */
@Service
public class TallyLedgerService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * MA-658：操作人归属表达式——优先 assignee_user_id；历史自助补货任务（如任务 1119）该列为空，
     * 但 notes 固定写入 {@code self-initiated by user <userId>}，从 notes 兜底解析操作人。
     */
    private static final String OPERATOR_ID_SQL =
            "COALESCE(t.assignee_user_id, CAST(NULLIF(substring(btrim(t.notes) from '^self-initiated by user\\s+([0-9]+)$'), '') AS bigint))";

    private final JdbcTemplate jdbc;

    public TallyLedgerService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 理货台账分页。
     *
     * <p>R23X C44：本方法自拼 SQL，旧的 WHERE 只有「时间窗 + assignee>0」，**不带设备范围**——
     * 有 {@code ops:replenishment:list} 功能码的域受限账号一页就能读到全平台理货明细。
     * 现在设备范围由调用方解析成集合下推（{@code null}=不限，空集=无可见柜机 ⇒ 直接空页），
     * 与补货路线/履约任务/在途分页同一契约（{@code MerchantScopeService#pushdownDeviceIds}）。
     *
     * <p>单值 {@code deviceId} 参数已移除：留着「只按柜号过滤」的口子，下一个调用方照样能绕过范围。
     */
    @Transactional(readOnly = true)
    public PageResult<TallyRecordRowDto> ledger(int page, int size, java.util.Collection<String> deviceIds,
                                                Long operatorUserId, int days, String lineType) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int window = Math.min(Math.max(days, 1), 365);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new PageResult<>(List.of(), safePage, safeSize, 0);
        }
        Instant since = LocalDate.now(ZONE).minusDays(window - 1L).atStartOfDay(ZONE).toInstant();
        // JDBC 驱动无法推断 Instant 类型（Can't infer the SQL type），统一转 Timestamp
        java.sql.Timestamp sinceTs = java.sql.Timestamp.from(since);

        StringBuilder where = new StringBuilder(
                " WHERE t.created_at >= ? AND COALESCE(" + OPERATOR_ID_SQL + ", 0) > 0");
        List<Object> args = new ArrayList<>();
        args.add(sinceTs);
        if (deviceIds != null) {
            where.append(" AND t.device_id IN (")
                    .append(String.join(",", java.util.Collections.nCopies(deviceIds.size(), "?")))
                    .append(')');
            args.addAll(deviceIds);
        }
        if (operatorUserId != null && operatorUserId > 0) {
            where.append(" AND ").append(OPERATOR_ID_SQL).append(" = ?");
            args.add(operatorUserId);
        }
        String action = normalizeActionFilter(lineType);
        if ("RESTOCK".equals(action)) {
            where.append(" AND l.line_type = 'RESTOCK'");
        } else if ("PULL_OFF".equals(action)) {
            // 与列表「非 RESTOCK 一律展示为下架」同口径（含历史别名 REMOVE/PULL）
            where.append(" AND COALESCE(l.line_type, '') <> 'RESTOCK'");
        }

        String baseSql = " FROM replenishment_task t"
                + " JOIN replenishment_task_line l ON l.task_id = t.task_id"
                + " LEFT JOIN user_info u ON u.user_id = " + OPERATOR_ID_SQL
                + " LEFT JOIN sku_catalog s ON s.sku_id = l.sku_id"
                + where;

        Long total = jdbc.queryForObject("SELECT COUNT(*)" + baseSql, Long.class, args.toArray());
        String sql = "SELECT l.line_id, t.task_id, t.device_id, " + OPERATOR_ID_SQL
                + " AS assignee_user_id, u.name AS operator_name,"
                + " t.status AS task_status, l.line_type, l.sku_id, COALESCE(s.sku_name, l.sku_id) AS sku_name,"
                + " l.quantity, l.slot_id, l.applied, t.completed_at"
                + baseSql
                + " ORDER BY COALESCE(t.completed_at, t.created_at) DESC, t.task_id DESC, l.line_id ASC"
                + " LIMIT ? OFFSET ?";
        args.add(safeSize);
        args.add((long) safePage * safeSize);
        List<TallyRecordRowDto> rows = jdbc.query(sql, (rs, i) -> new TallyRecordRowDto(
                rs.getLong("line_id"),
                rs.getLong("task_id"),
                rs.getString("device_id"),
                (Long) rs.getObject("assignee_user_id"),
                rs.getString("operator_name"),
                rs.getString("task_status"),
                rs.getString("line_type"),
                rs.getString("sku_id"),
                rs.getString("sku_name"),
                (Integer) rs.getObject("quantity"),
                rs.getString("slot_id"),
                (Boolean) rs.getObject("applied"),
                rs.getTimestamp("completed_at") == null
                        ? null
                        : rs.getTimestamp("completed_at").toInstant()
        ), args.toArray());
        return new PageResult<>(rows, safePage, safeSize, total == null ? 0 : total);
    }

    private static String normalizeActionFilter(String lineType) {
        if (lineType == null || lineType.isBlank()) {
            return null;
        }
        String code = lineType.trim().toUpperCase(java.util.Locale.ROOT);
        if ("RESTOCK".equals(code) || "PULL_OFF".equals(code)) {
            return code;
        }
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "lineType 仅支持 RESTOCK 或 PULL_OFF");
    }
}
