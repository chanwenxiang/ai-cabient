package com.aicabinet.trade.service;

import com.aicabinet.trade.support.CsvCells;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 补货记录明细 / 销售汇总 CSV 导出（运营后台）。
 *
 * <p>字段只取系统实际落库的数据，不照抄老系统报表硬凑：
 * <ul>
 *   <li>补货明细 = 已完成任务（{@code COMPLETED}）中已生效（{@code applied}）的任务行，
 *       时间取 {@code completed_at}；系统没有补货前/后库存快照、也没有现金收款，
 *       故不导出这两类列（当前库存是时点值，冒充历史前后库存会误导对账）。</li>
 *   <li>单价取当前生效价（柜机覆盖价 {@code device_sku_price.enabled} 优先，
 *       否则目录价 {@code sku_catalog.price_cents}），是导出时点价、非补货当时价。</li>
 *   <li>销售汇总按货柜 × 商品聚合；状态集与现有销售报表同源
 *       （{@link CompetitiveGapService}：可计状态 + {@code REFUNDED}），但金额为
 *       <b>实付口径</b>（批次3：{@code paid_amount_cents} 为 0/空即 0，<b>不回落</b>
 *       {@code total_amount_cents} 成交额——未实付/历史缺实付不得虚增已收销售额）；
 *       实付与退款额按订单行金额比例摊到行、尾差归末行；净额 = 销售额 − 退款。
 *       与销售报表（净额对账、paid=0 回落成交额）的差额靠尾列口径标识区分。
 *       系统没有门序号、商品外部编码一对多无唯一口径，故不导出这两列。</li>
 * </ul>
 *
 * <p>权限双码（导出码 + 列表码，注解与本层各查一次）、设备范围下推
 * （{@link MerchantScopeService#pushdownDeviceIds}，越权 deviceId 直接 403）；
 * 限流 / 5000 行封顶 / 审计留痕由 {@code ExportGuardAspect} 按方法名含 export 统一纳管，
 * 本层查询取 5001 行，使超限时切面能如实标 {@code X-Export-Truncated=true}。
 */
@Service
public class OpsReportExportService {

    /** 多取 1 行供 ExportGuardAspect 封顶时判定截断（交付上限 5000 行）。 */
    static final int EXPORT_QUERY_LIMIT = 5001;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 操作人归属与理货台账同口径：assignee 优先，历史自助补货从 notes 兜底解析。 */
    private static final String OPERATOR_ID_SQL =
            "COALESCE(t.assignee_user_id, CAST(NULLIF(substring(btrim(t.notes) from '^self-initiated by user\\s+([0-9]+)$'), '') AS bigint))";

    static final String REPLENISHMENT_HEADER =
            "\uFEFF商户ID,商户名称,补货时间,任务ID,机器编号,机器名称,货道,商品ID,商品名称,品牌,规格,"
                    + "单价(元),单价(分),补货类型,补货数量,批次号,生产日期,效期,补货员ID,补货员\n";
    static final String SALES_SUMMARY_HEADER =
            "\uFEFF货柜编号,货柜名称,所属组织,商户ID,商户名称,商品ID,条码,商品名称,品牌,分类,"
                    + "销售数量,订单数,销售金额(元),销售金额(分),退款金额(元),退款金额(分),"
                    // 口径说明是后加列：只能追加在尾列之后，插在口径标识与数据时点之间会
                    // 平移既有列位（20→21 列时数据时点从第 20 列变第 21 列），按列号对账的
                    // 下游会把说明读成数据时点。既有列位冻结，新列一律尾部追加。
                    + "净销售金额(元),净销售金额(分),口径标识,数据时点,口径说明\n";

    /** 销售汇总导出口径标识（实付口径，paid=0 不回落成交额）。 */
    static final String SALES_SUMMARY_BASIS =
            com.aicabinet.common.dto.ReportBasis.PAID_ONLY_MINUS_REFUND;

    /** 口径标识的中文说明列（尾列追加，标识码保留供机器对账，运营看中文）。 */
    static final String SALES_SUMMARY_BASIS_LABEL = "实付减退款（未实付不计入）";

    private final JdbcTemplate jdbc;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final SysDictService sysDictService;

    public OpsReportExportService(JdbcTemplate jdbc,
                                  PermissionService permissionService,
                                  MerchantScopeService merchantScopeService,
                                  SysDictService sysDictService) {
        this.jdbc = jdbc;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.sysDictService = sysDictService;
    }

    /**
     * 补货记录明细导出。{@code fromDate}/{@code toDate} 为 Asia/Shanghai 业务日（含端点），
     * 缺省最近 30 天；{@code deviceId}/{@code merchantId} 可选过滤（商户按柜机当前归属）。
     */
    @Transactional(readOnly = true)
    public byte[] exportReplenishmentRecordsCsv(Long operatorId, String fromDate, String toDate,
                                                String deviceId, String merchantId) {
        permissionService.requirePermission(operatorId, "ops:replenishment:export");
        permissionService.requirePermission(operatorId, "ops:replenishment:list");
        Window window = window(fromDate, toDate);
        Collection<String> deviceIds = merchantScopeService.pushdownDeviceIds(operatorId, deviceId);
        StringBuilder sb = new StringBuilder(REPLENISHMENT_HEADER);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return bytes(sb);
        }
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(window.start()));
        args.add(Timestamp.from(window.end()));
        StringBuilder sql = new StringBuilder(
                "SELECT d.merchant_id, m.merchant_name, t.completed_at, t.task_id, t.device_id,"
                        + " d.device_name, l.slot_id, l.sku_id,"
                        + " COALESCE(s.sku_name, l.sku_id) AS sku_name, s.brand, s.spec,"
                        + " COALESCE(p.price_cents, s.price_cents) AS price_cents,"
                        + " l.line_type, ABS(COALESCE(l.quantity, 0)) AS quantity,"
                        + " l.batch_no, l.production_date, l.expiry_date, "
                        + OPERATOR_ID_SQL + " AS operator_id, u.name AS operator_name"
                        + " FROM replenishment_task t"
                        + " JOIN replenishment_task_line l ON l.task_id = t.task_id"
                        + " LEFT JOIN device_info d ON d.device_id = t.device_id"
                        + " LEFT JOIN merchant m ON m.merchant_id = d.merchant_id"
                        + " LEFT JOIN sku_catalog s ON s.sku_id = l.sku_id"
                        + " LEFT JOIN device_sku_price p ON p.device_id = t.device_id"
                        + " AND p.sku_id = l.sku_id AND p.enabled IS TRUE"
                        + " LEFT JOIN user_info u ON u.user_id = " + OPERATOR_ID_SQL
                        + " WHERE t.status = 'COMPLETED' AND l.applied IS TRUE"
                        + " AND t.completed_at >= ? AND t.completed_at < ?");
        appendDevicePredicate(sql, args, deviceIds, "t.device_id");
        appendMerchantPredicate(sql, args, merchantId, "d.merchant_id");
        sql.append(" ORDER BY t.completed_at DESC, t.task_id DESC, l.line_id ASC LIMIT ")
                .append(EXPORT_QUERY_LIMIT);

        List<String> rows = jdbc.query(sql.toString(), (rs, i) -> {
            Object price = rs.getObject("price_cents");
            Long priceCents = price instanceof Number n ? n.longValue() : null;
            Timestamp completedAt = rs.getTimestamp("completed_at");
            Object operator = rs.getObject("operator_id");
            return String.join(",",
                    csv(rs.getString("merchant_id")),
                    csvText(rs.getString("merchant_name")),
                    csv(completedAt == null ? null
                            : DATE_TIME.format(completedAt.toInstant().atZone(ZONE))),
                    String.valueOf(rs.getLong("task_id")),
                    csv(rs.getString("device_id")),
                    csvText(rs.getString("device_name")),
                    csv(rs.getString("slot_id")),
                    csv(rs.getString("sku_id")),
                    csvText(rs.getString("sku_name")),
                    csvText(rs.getString("brand")),
                    csvText(rs.getString("spec")),
                    priceCents == null ? "" : yuan(priceCents),
                    priceCents == null ? "" : String.valueOf(priceCents),
                    csv("RESTOCK".equals(rs.getString("line_type")) ? "上架" : "下架"),
                    String.valueOf(rs.getLong("quantity")),
                    csv(rs.getString("batch_no")),
                    csv(rs.getDate("production_date") == null ? null
                            : rs.getDate("production_date").toString()),
                    csv(rs.getDate("expiry_date") == null ? null
                            : rs.getDate("expiry_date").toString()),
                    operator instanceof Number n ? String.valueOf(n.longValue()) : "",
                    csvText(rs.getString("operator_name")));  // 姓名列自由文本：嵌联系方式脱敏，姓名本身保留（补货员归属）
        }, args.toArray());
        rows.forEach(row -> sb.append(row).append('\n'));
        return bytes(sb);
    }

    /**
     * 销售汇总导出（货柜 × 商品）。日期口径同补货明细，订单时间取
     * {@code cabinet_order.created_at}（与现有销售报表一致）；商户按柜机当前归属过滤/展示。
     */
    @Transactional(readOnly = true)
    public byte[] exportSalesSummaryCsv(Long operatorId, String fromDate, String toDate,
                                        String deviceId, String merchantId) {
        permissionService.requirePermission(operatorId, "ops:report:export");
        permissionService.requirePermission(operatorId, "ops:sales-report:list");
        Window window = window(fromDate, toDate);
        Collection<String> deviceIds = merchantScopeService.pushdownDeviceIds(operatorId, deviceId);
        StringBuilder sb = new StringBuilder(SALES_SUMMARY_HEADER);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return bytes(sb);
        }
        Map<String, String> categoryLabels = sysDictService.labelMapOf("category_code");
        if (categoryLabels == null) {
            categoryLabels = Map.of();
        }
        // 与 CompetitiveGapService 销售报表同一状态集：可计状态 + 全额退款（保留退款展示）
        List<String> statuses = new ArrayList<>(CommissionBaseCalc.COUNTABLE_STATUSES);
        statuses.add("REFUNDED");

        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(window.start()));
        args.add(Timestamp.from(window.end()));
        args.addAll(statuses);
        StringBuilder sql = new StringBuilder(
                "WITH order_lines AS ("
                        + " SELECT l.id, l.order_id, o.device_id, l.sku_id, l.sku_name,"
                        + " COALESCE(l.quantity, 0) AS quantity,"
                        + " COALESCE(l.line_amount_cents, 0) AS line_amount_cents,"
                        // 批次3 实付口径：paid=0/空即 0，不回落 total 成交额虚增已收
                        + " GREATEST(COALESCE(o.paid_amount_cents, 0), 0) AS order_gross,"
                        + " GREATEST(COALESCE(o.refunded_cents, 0), 0) AS order_refunded,"
                        + " SUM(COALESCE(l.line_amount_cents, 0)) OVER (PARTITION BY l.order_id)"
                        + " AS order_line_total,"
                        + " ROW_NUMBER() OVER (PARTITION BY l.order_id ORDER BY l.id) AS rn,"
                        + " COUNT(*) OVER (PARTITION BY l.order_id) AS line_cnt"
                        + " FROM cabinet_order_line l"
                        + " JOIN cabinet_order o ON o.order_id = l.order_id"
                        + " WHERE o.created_at >= ? AND o.created_at < ?"
                        + " AND UPPER(o.status) IN (" + placeholders(statuses.size()) + ")");
        appendDevicePredicate(sql, args, deviceIds, "o.device_id");
        sql.append("), alloc AS ("
                        + " SELECT ol.*,"
                        + " CASE WHEN ol.order_line_total > 0"
                        + " THEN (CAST(ol.order_gross AS bigint) * ol.line_amount_cents)"
                        + " / ol.order_line_total ELSE 0 END AS rev_alloc,"
                        + " CASE WHEN ol.order_line_total > 0"
                        + " THEN (CAST(ol.order_refunded AS bigint) * ol.line_amount_cents)"
                        + " / ol.order_line_total ELSE 0 END AS ref_alloc"
                        + " FROM order_lines ol),"
                        + " allocated AS ("
                        + " SELECT a.*,"
                        + " CASE WHEN a.order_line_total > 0"
                        + " THEN a.rev_alloc + CASE WHEN a.rn = a.line_cnt"
                        + " THEN a.order_gross - SUM(a.rev_alloc) OVER (PARTITION BY a.order_id)"
                        + " ELSE 0 END"
                        + " WHEN a.rn = 1 THEN a.order_gross ELSE 0 END AS rev_cents,"
                        + " CASE WHEN a.order_line_total > 0"
                        + " THEN a.ref_alloc + CASE WHEN a.rn = a.line_cnt"
                        + " THEN a.order_refunded - SUM(a.ref_alloc) OVER (PARTITION BY a.order_id)"
                        + " ELSE 0 END"
                        + " WHEN a.rn = 1 THEN a.order_refunded ELSE 0 END AS ref_cents"
                        + " FROM alloc a),"
                        + " agg AS ("
                        + " SELECT device_id, sku_id, MAX(sku_name) AS sku_name,"
                        + " COALESCE(SUM(quantity), 0) AS qty,"
                        + " COUNT(DISTINCT order_id) AS order_count,"
                        + " COALESCE(SUM(rev_cents), 0) AS revenue_cents,"
                        + " COALESCE(SUM(ref_cents), 0) AS refunded_cents"
                        + " FROM allocated GROUP BY device_id, sku_id)"
                        + " SELECT a.device_id, d.device_name,"
                        + " (SELECT string_agg(DISTINCT n.name, '/') FROM ops_device_org od"
                        + " JOIN ops_org_node n ON n.node_id = od.node_id"
                        + " WHERE od.device_id = a.device_id) AS org_name,"
                        + " d.merchant_id, m.merchant_name, a.sku_id, s.barcode,"
                        + " COALESCE(s.sku_name, a.sku_name) AS sku_name, s.brand, s.category,"
                        + " a.qty, a.order_count, a.revenue_cents, a.refunded_cents"
                        + " FROM agg a"
                        + " LEFT JOIN device_info d ON d.device_id = a.device_id"
                        + " LEFT JOIN merchant m ON m.merchant_id = d.merchant_id"
                        + " LEFT JOIN sku_catalog s ON s.sku_id = a.sku_id"
                        + " WHERE 1 = 1");
        appendMerchantPredicate(sql, args, merchantId, "d.merchant_id");
        sql.append(" ORDER BY a.device_id ASC, a.revenue_cents DESC, a.sku_id ASC LIMIT ")
                .append(EXPORT_QUERY_LIMIT);

        Map<String, String> labels = categoryLabels;
        String asOf = DATE_TIME.format(java.time.Instant.now().atZone(ZONE));
        List<String> rows = jdbc.query(sql.toString(), (rs, i) -> {
            long revenue = rs.getLong("revenue_cents");
            long refunded = rs.getLong("refunded_cents");
            long net = revenue - refunded;
            String category = rs.getString("category");
            return String.join(",",
                    csv(rs.getString("device_id")),
                    csvText(rs.getString("device_name")),
                    csvText(orgNameOrNone(rs.getString("org_name"))),
                    csv(rs.getString("merchant_id")),
                    csvText(rs.getString("merchant_name")),
                    csv(rs.getString("sku_id")),
                    csv(rs.getString("barcode")),
                    csvText(rs.getString("sku_name")),
                    csvText(rs.getString("brand")),
                    csvText(category == null ? null : labels.getOrDefault(category, category)),
                    String.valueOf(rs.getLong("qty")),
                    String.valueOf(rs.getLong("order_count")),
                    yuan(revenue),
                    String.valueOf(revenue),
                    yuan(refunded),
                    String.valueOf(refunded),
                    yuan(net),
                    String.valueOf(net),
                    SALES_SUMMARY_BASIS,
                    asOf,
                    csv(SALES_SUMMARY_BASIS_LABEL));
        }, args.toArray());
        rows.forEach(row -> sb.append(row).append('\n'));
        return bytes(sb);
    }

    private record Window(java.time.Instant start, java.time.Instant end) {
    }

    /** 业务日窗口：缺省最近 30 天（含今天）；只给一端时另一端按 30 天窗补齐。 */
    private static Window window(String fromDate, String toDate) {
        LocalDate today = LocalDate.now(ZONE);
        LocalDate to = parseDate(toDate, "toDate");
        LocalDate from = parseDate(fromDate, "fromDate");
        if (to == null) {
            to = from == null ? today : from.plusDays(29);
        }
        if (from == null) {
            from = to.minusDays(29);
        }
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fromDate 不能晚于 toDate");
        }
        if (ChronoUnit.DAYS.between(from, to) > 365) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "导出日期范围不能超过 366 天");
        }
        return new Window(from.atStartOfDay(ZONE).toInstant(),
                to.plusDays(1).atStartOfDay(ZONE).toInstant());
    }

    private static LocalDate parseDate(String value, String param) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        // 前端日期控件/其它调用方可能传 ISO 日期时间（yyyy-MM-ddTHH:mm:ss[.SSS][Z|±HH:mm]
        // 或空格分隔）：业务日口径只取日期部分，避免整表导出因格式多带时间而校验失败。
        if (text.length() > 10 && (text.charAt(10) == 'T' || text.charAt(10) == ' ')) {
            text = text.substring(0, 10);
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    param + " 须为 yyyy-MM-dd");
        }
    }

    private static void appendDevicePredicate(StringBuilder sql, List<Object> args,
                                              Collection<String> deviceIds, String column) {
        if (deviceIds == null) {
            return;
        }
        sql.append(" AND ").append(column).append(" IN (")
                .append(placeholders(deviceIds.size())).append(')');
        args.addAll(deviceIds);
    }

    private static void appendMerchantPredicate(StringBuilder sql, List<Object> args,
                                                String merchantId, String column) {
        if (merchantId == null || merchantId.isBlank()) {
            return;
        }
        sql.append(" AND ").append(column).append(" = ?");
        args.add(merchantId.trim());
    }

    private static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private static String yuan(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    private static byte[] bytes(StringBuilder sb) {
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String csv(String value) {
        return CsvCells.escape(value);
    }

    /** 自由文本列（商户/柜机/商品名等）：嵌入 PII 脱敏后再转义，见 CsvCells.escapeFreeText。 */
    private static String csvText(String value) {
        return CsvCells.escapeFreeText(value);
    }

    /** 所属组织未挂接时显「暂无」，勿留空让运营误以为导出丢列。 */
    static String orgNameOrNone(String orgName) {
        return orgName == null || orgName.isBlank() ? "暂无" : orgName;
    }
}
