package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.PurchaseCompareRowDto;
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
        return ledger(page, size, deviceIds, operatorUserId, days, lineType, null);
    }

    public PageResult<TallyRecordRowDto> ledger(int page, int size, java.util.Collection<String> deviceIds,
                                                Long operatorUserId, int days, String lineType,
                                                String keyword) {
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

        if (keyword != null && !keyword.isBlank()) {
            String kw = "%" + keyword.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" AND (u.name LIKE ? ESCAPE '\\' OR s.sku_name LIKE ? ESCAPE '\\'"
                    + " OR l.sku_id LIKE ? ESCAPE '\\' OR t.device_id LIKE ? ESCAPE '\\'");
            args.add(kw);
            args.add(kw);
            args.add(kw);
            args.add(kw);
            try {
                long numericId = Long.parseLong(keyword.trim());
                where.append(" OR t.task_id = ? OR ").append(OPERATOR_ID_SQL).append(" = ?");
                args.add(numericId);
                args.add(numericId);
            } catch (NumberFormatException ignored) {
                // 非数字关键词不匹配任务号/工号
            }
            where.append(')');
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

    /**
     * 采购对比：窗口内「采购收货」vs「补货上架/下架」，按补货员 × SKU 只读聚合（不建表不写数据）。
     *
     * <p>口径：
     * <ul>
     *   <li>补货侧：任务 {@code COMPLETED}、行 {@code applied}、{@code completed_at} 落在窗口内，
     *       上架=RESTOCK 支数、下架=非 RESTOCK 支数（均取绝对值，与理货台账展示口径一致），
     *       操作员归属与台账同一表达式（assignee 优先、self-initiated notes 兜底）；
     *       无操作员的系统动作不计（同台账）。</li>
     *   <li>采购侧：{@code purchase_receive_allocation} 在窗口内创建的净收货支数
     *       （{@code received_qty - returned_qty} 逐行下限 0；已作废采购单除外），
     *       按收货仓归属：仓有多名负责人时只归主责人（{@code warehouse_manager} 最早绑定者，
     *       避免多人 join 把同一批货重复计数），仓无负责人（或仓号为空）落「未归属」桶
     *       （{@code userId=null}）。</li>
     *   <li>两侧 FULL OUTER JOIN 对齐（补货员 × SKU）：只有一侧有数据的行也出现，缺失侧记 0；
     *       差额 = 采购收货 − 上架 + 下架（采购净收货 − 净上架）。</li>
     *   <li>范围下推与台账同一契约：{@code deviceIds=null} 不限、空集直接空结果；非空时补货侧按
     *       {@code device_id} 过滤，采购侧无设备维度，经 {@code device_info.home_warehouse_id}
     *       反推可见仓集合过滤（与 {@code OpsWarehouseAdminService#pushdownWarehouseIds} 同判据，
     *       且额外尊重货柜范围）。</li>
     * </ul>
     *
     * <p>已知边界（读数时须知）：采购按收货时刻、补货按完成时刻分属窗口，跨窗消耗窗口前库存时
     * 差额为负属正常；{@code returned_qty} 是当前累计值，窗口内收货、窗口后退货会被追溯扣减；
     * 多负责人仓的采购全归主责人，其他负责人的采购列为 0、差额偏负，不能直接当个人损耗考核。
     */
    @Transactional(readOnly = true)
    public List<PurchaseCompareRowDto> purchaseCompare(int days,
                                                       java.util.Collection<String> deviceIds) {
        int window = Math.min(Math.max(days, 1), 365);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        Instant since = LocalDate.now(ZONE).minusDays(window - 1L).atStartOfDay(ZONE).toInstant();
        java.sql.Timestamp sinceTs = java.sql.Timestamp.from(since);

        List<Object> args = new ArrayList<>();
        args.add(sinceTs);
        String devicePredicate = "";
        if (deviceIds != null) {
            devicePredicate = " AND t.device_id IN ("
                    + String.join(",", java.util.Collections.nCopies(deviceIds.size(), "?")) + ")";
            args.addAll(deviceIds);
        }
        args.add(sinceTs);
        String warehousePredicate = "";
        if (deviceIds != null) {
            warehousePredicate = " AND btrim(a.warehouse_id) IN (SELECT btrim(d.home_warehouse_id)"
                    + " FROM device_info d WHERE d.device_id IN ("
                    + String.join(",", java.util.Collections.nCopies(deviceIds.size(), "?")) + "))";
            args.addAll(deviceIds);
        }

        String sql = "WITH restock AS ("
                + " SELECT " + OPERATOR_ID_SQL + " AS user_id, l.sku_id,"
                + " COALESCE(SUM(ABS(l.quantity)) FILTER (WHERE l.line_type = 'RESTOCK'), 0) AS restock_qty,"
                + " COALESCE(SUM(ABS(l.quantity)) FILTER (WHERE COALESCE(l.line_type, '') <> 'RESTOCK'), 0) AS pull_off_qty"
                + " FROM replenishment_task t"
                + " JOIN replenishment_task_line l ON l.task_id = t.task_id"
                + " WHERE t.status = 'COMPLETED' AND t.completed_at >= ?"
                + " AND COALESCE(" + OPERATOR_ID_SQL + ", 0) > 0"
                + " AND l.applied IS TRUE AND l.sku_id IS NOT NULL AND btrim(l.sku_id) <> ''"
                + devicePredicate
                + " GROUP BY " + OPERATOR_ID_SQL + ", l.sku_id)"
                + ", purchase AS ("
                + " SELECT mgr.user_id AS user_id, a.sku_id,"
                + " COALESCE(SUM(GREATEST(COALESCE(a.received_qty, 0) - COALESCE(a.returned_qty, 0), 0)), 0) AS purchase_qty"
                + " FROM purchase_receive_allocation a"
                + " LEFT JOIN purchase_order po ON po.purchase_order_id = a.purchase_order_id"
                + " LEFT JOIN LATERAL (SELECT wm.user_id FROM warehouse_manager wm"
                + " WHERE btrim(wm.warehouse_id) = btrim(a.warehouse_id) AND wm.user_id > 0"
                + " ORDER BY wm.created_at ASC NULLS LAST, wm.manager_id ASC LIMIT 1) mgr ON TRUE"
                + " WHERE a.created_at >= ? AND a.sku_id IS NOT NULL AND btrim(a.sku_id) <> ''"
                + " AND COALESCE(po.status, '') <> 'CANCELLED'"
                + warehousePredicate
                + " GROUP BY mgr.user_id, a.sku_id)"
                + " SELECT COALESCE(r.user_id, p.user_id) AS user_id,"
                + " CASE WHEN COALESCE(r.user_id, p.user_id) IS NULL THEN '未归属' ELSE u.name END AS user_name,"
                + " COALESCE(r.sku_id, p.sku_id) AS sku_id,"
                + " COALESCE(s.sku_name, COALESCE(r.sku_id, p.sku_id)) AS sku_name,"
                + " COALESCE(p.purchase_qty, 0) AS purchase_qty,"
                + " COALESCE(r.restock_qty, 0) AS restock_qty,"
                + " COALESCE(r.pull_off_qty, 0) AS pull_off_qty,"
                + " COALESCE(p.purchase_qty, 0) - COALESCE(r.restock_qty, 0) + COALESCE(r.pull_off_qty, 0) AS difference_qty"
                + " FROM restock r"
                + " FULL OUTER JOIN purchase p ON p.user_id = r.user_id AND p.sku_id = r.sku_id"
                + " LEFT JOIN user_info u ON u.user_id = COALESCE(r.user_id, p.user_id)"
                + " LEFT JOIN sku_catalog s ON s.sku_id = COALESCE(r.sku_id, p.sku_id)"
                + " ORDER BY (COALESCE(r.user_id, p.user_id) IS NULL) ASC, u.name ASC NULLS LAST,"
                + " COALESCE(r.user_id, p.user_id) ASC NULLS LAST, COALESCE(r.sku_id, p.sku_id) ASC";
        return jdbc.query(sql, (rs, i) -> new PurchaseCompareRowDto(
                (Long) rs.getObject("user_id"),
                rs.getString("user_name"),
                rs.getString("sku_id"),
                rs.getString("sku_name"),
                rs.getLong("purchase_qty"),
                rs.getLong("restock_qty"),
                rs.getLong("pull_off_qty"),
                rs.getLong("difference_qty")
        ), args.toArray());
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
