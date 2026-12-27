package com.aicabinet.trade.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 补货记录明细 / 销售汇总导出钉住测试：双码权限、设备范围下推、BOM+中文表头、
 * 实际字段口径（已完成已生效行 / 销售报表同源状态集与退款冲减）、空范围不查库。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpsReportExportServiceTest {

    private static final long OPERATOR = 100000003L;

    @Mock private JdbcTemplate jdbc;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private SysDictService sysDictService;

    private OpsReportExportService service;
    private final AtomicReference<String> capturedSql = new AtomicReference<>();
    private final AtomicReference<Object[]> capturedArgs = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        service = new OpsReportExportService(jdbc, permissionService, merchantScopeService,
                sysDictService);
        lenient().when(sysDictService.labelMapOf("category_code"))
                .thenReturn(Map.of("1", "饮料"));
    }

    /** 让 mock JdbcTemplate 真正执行 RowMapper（喂假 ResultSet），并捕获 SQL/参数。 */
    private void stubJdbcRow(ResultSet rs) throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    capturedSql.set(invocation.getArgument(0));
                    // varargs 在 Mockito 记录里已展开为逐参数：第 2 位起才是 SQL 绑定参数
                    Object[] all = invocation.getArguments();
                    capturedArgs.set(java.util.Arrays.copyOfRange(all, 2, all.length));
                    RowMapper<?> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(rs, 0));
                });
    }

    @Test
    @DisplayName("补货明细：双码齐备导出 BOM+表头+行，SQL 只取已完成已生效行且带范围/商户谓词")
    void exportReplenishmentRecordsCsv_happyPath() throws Exception {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, "CAB-1"))
                .thenReturn(List.of("CAB-1"));
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("merchant_id")).thenReturn("M-1");
        when(rs.getString("merchant_name")).thenReturn("商户甲");
        when(rs.getTimestamp("completed_at"))
                .thenReturn(Timestamp.from(Instant.parse("2026-12-20T02:30:00Z")));
        when(rs.getLong("task_id")).thenReturn(42L);
        when(rs.getString("device_id")).thenReturn("CAB-1");
        when(rs.getString("device_name")).thenReturn("一号柜");
        when(rs.getString("slot_id")).thenReturn(null);
        when(rs.getString("sku_id")).thenReturn("SKU-A");
        when(rs.getString("sku_name")).thenReturn("可乐");
        when(rs.getString("brand")).thenReturn("品牌甲");
        when(rs.getString("spec")).thenReturn("330ml");
        when(rs.getObject("price_cents")).thenReturn(350);
        when(rs.getString("line_type")).thenReturn("RESTOCK");
        when(rs.getLong("quantity")).thenReturn(6L);
        when(rs.getString("batch_no")).thenReturn("B1");
        when(rs.getDate("production_date")).thenReturn(Date.valueOf("2026-12-01"));
        when(rs.getDate("expiry_date")).thenReturn(Date.valueOf("2027-06-01"));
        when(rs.getObject("operator_id")).thenReturn(10001L);
        when(rs.getString("operator_name")).thenReturn("张三");
        stubJdbcRow(rs);

        String csv = new String(service.exportReplenishmentRecordsCsv(
                OPERATOR, "2026-12-01", "2026-12-25", "CAB-1", "M-1"), StandardCharsets.UTF_8);

        assertTrue(csv.startsWith("\uFEFF商户ID,商户名称,补货时间"), "须带 BOM 供 Excel 识别中文");
        // 同销售汇总的列位纪律：补货明细 20 列冻结，新列只能尾部追加（表头/行同钉）
        String[] replenishmentLines = csv.split("\n");
        assertEquals(20, replenishmentLines[0].substring(1).split(",", -1).length,
                "补货明细表头须为 20 列");
        assertEquals(20, replenishmentLines[1].split(",", -1).length,
                "补货明细数据行列数须与表头一致");
        // 2026-12-20T02:30Z = Asia/Shanghai 10:30
        assertTrue(csv.contains("M-1,商户甲,2026-12-20 10:30:00,42,CAB-1,一号柜,,SKU-A,可乐,"
                + "品牌甲,330ml,3.50,350,上架,6,B1,2026-12-01,2027-06-01,10001,张三"));
        verify(permissionService).requirePermission(OPERATOR, "ops:replenishment:export");
        verify(permissionService).requirePermission(OPERATOR, "ops:replenishment:list");
        String sql = capturedSql.get();
        assertTrue(sql.contains("t.status = 'COMPLETED' AND l.applied IS TRUE"),
                "只导已完成已生效的补货行，计划行不算记录");
        assertTrue(sql.contains("t.device_id IN (?)"), "设备范围必须下推进 SQL");
        assertTrue(sql.contains("d.merchant_id = ?"), "商户过滤必须进 SQL");
        assertTrue(sql.contains("LIMIT " + OpsReportExportService.EXPORT_QUERY_LIMIT),
                "多取 1 行供切面判定截断");
        assertEquals("M-1", capturedArgs.get()[capturedArgs.get().length - 1]);
    }

    @Test
    @DisplayName("补货明细：只有导出码、没有列表码 ⇒ 403 且不查库")
    void exportReplenishmentRecordsCsv_deniesWhenListPermissionMissing() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(permissionService).requirePermission(OPERATOR, "ops:replenishment:list");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportReplenishmentRecordsCsv(OPERATOR, null, null, null, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("销售汇总：货柜×商品聚合，分类字典翻译，净额=销售额−退款（元/分并存）")
    void exportSalesSummaryCsv_happyPath() throws Exception {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, null))
                .thenReturn(List.of("CAB-1", "CAB-2"));
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("device_id")).thenReturn("CAB-1");
        when(rs.getString("device_name")).thenReturn("一号柜");
        when(rs.getString("org_name")).thenReturn("华东区");
        when(rs.getString("merchant_id")).thenReturn("M-1");
        when(rs.getString("merchant_name")).thenReturn("商户甲");
        when(rs.getString("sku_id")).thenReturn("SKU-A");
        when(rs.getString("barcode")).thenReturn("6900001");
        when(rs.getString("sku_name")).thenReturn("可乐");
        when(rs.getString("brand")).thenReturn("品牌甲");
        when(rs.getString("category")).thenReturn("1");
        when(rs.getLong("qty")).thenReturn(10L);
        when(rs.getLong("order_count")).thenReturn(8L);
        when(rs.getLong("revenue_cents")).thenReturn(3500L);
        when(rs.getLong("refunded_cents")).thenReturn(350L);
        stubJdbcRow(rs);

        String csv = new String(service.exportSalesSummaryCsv(
                OPERATOR, "2026-12-01", "2026-12-25", null, null), StandardCharsets.UTF_8);

        assertTrue(csv.startsWith("\uFEFF货柜编号,货柜名称,所属组织"));
        assertTrue(csv.contains("CAB-1,一号柜,华东区,M-1,商户甲,SKU-A,6900001,可乐,品牌甲,饮料,"
                + "10,8,35.00,3500,3.50,350,31.50,3150"));
        // 列位兼容钉死：口径说明是后加列，只能尾部追加。既有 20 列列位冻结
        // （口径标识第 19 列、数据时点第 20 列），说明列第 21 列；插队平移会让
        // 按列号对账的下游把说明读成数据时点。表头与数据行列数/列序一起钉。
        String[] lines = csv.split("\n");
        String[] headerCols = lines[0].substring(1).split(",", -1); // 去 BOM
        assertEquals(21, headerCols.length, "销售汇总须为 21 列");
        assertEquals(List.of("货柜编号", "货柜名称", "所属组织", "商户ID", "商户名称", "商品ID",
                        "条码", "商品名称", "品牌", "分类", "销售数量", "订单数",
                        "销售金额(元)", "销售金额(分)", "退款金额(元)", "退款金额(分)",
                        "净销售金额(元)", "净销售金额(分)", "口径标识", "数据时点", "口径说明"),
                List.of(headerCols), "表头列序冻结，新列只能尾部追加");
        String[] rowCols = lines[1].split(",", -1);
        assertEquals(21, rowCols.length, "数据行列数须与表头一致");
        assertEquals("PAID_ONLY_MINUS_REFUND", rowCols[18], "口径标识保留机器码且列位不变");
        assertTrue(rowCols[19].matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"),
                "数据时点列位不变（第 20 列），实际：" + rowCols[19]);
        assertEquals("实付减退款（未实付不计入）", rowCols[20], "口径中文说明在尾列");
        // 所属组织为空显「暂无」
        assertEquals("暂无", OpsReportExportService.orgNameOrNone(null));
        assertEquals("暂无", OpsReportExportService.orgNameOrNone("  "));
        assertEquals("华东区", OpsReportExportService.orgNameOrNone("华东区"));
        verify(permissionService).requirePermission(OPERATOR, "ops:report:export");
        verify(permissionService).requirePermission(OPERATOR, "ops:sales-report:list");
        String sql = capturedSql.get();
        // 批次3 实付口径：paid=0 不回落 total 成交额，尾列带口径标识+数据时点
        assertTrue(sql.contains("GREATEST(COALESCE(o.paid_amount_cents, 0), 0) AS order_gross"));
        assertTrue(!sql.contains("total_amount_cents"), "导出不得回落成交额虚增已收");
        assertTrue(csv.contains("PAID_ONLY_MINUS_REFUND"));
        assertTrue(sql.contains("GROUP BY device_id, sku_id"), "按货柜×商品聚合");
        assertTrue(sql.contains("ops_device_org"), "所属组织取柜机组织归属");
        assertTrue(sql.contains("o.device_id IN (?,?)"), "设备范围必须下推进 SQL");
        // 状态集与现有销售报表同源：可计状态 + REFUNDED，PENDING/CANCELLED 不入
        List<Object> args = List.of(capturedArgs.get());
        assertTrue(args.containsAll(List.of("PAID", "COMPLETED", "PARTIAL_REFUNDED", "REFUNDED")));
        assertTrue(!args.contains("PENDING") && !args.contains("CANCELLED"));
    }

    @Test
    @DisplayName("销售汇总：只有导出码、没有列表码 ⇒ 403 且不查库")
    void exportSalesSummaryCsv_deniesWhenListPermissionMissing() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(permissionService).requirePermission(OPERATOR, "ops:sales-report:list");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportSalesSummaryCsv(OPERATOR, null, null, null, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("空设备范围 ⇒ 只导表头，不降级成全平台查询")
    void export_emptyScope_headerOnlyWithoutQuerying() {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, null)).thenReturn(List.of());

        String replenishment = new String(service.exportReplenishmentRecordsCsv(
                OPERATOR, null, null, null, null), StandardCharsets.UTF_8);
        String sales = new String(service.exportSalesSummaryCsv(
                OPERATOR, null, null, null, null), StandardCharsets.UTF_8);

        assertEquals(OpsReportExportService.REPLENISHMENT_HEADER, replenishment);
        assertEquals(OpsReportExportService.SALES_SUMMARY_HEADER, sales);
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("日期带时间部分（ISO/空格分隔）⇒ 按业务日解析不报校验失败")
    void export_dateTimeParams_parseAsBusinessDay() {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, null)).thenReturn(List.of());

        String csv = new String(service.exportReplenishmentRecordsCsv(
                OPERATOR, "2026-12-01T00:00:00", "2026-12-25 23:59:59", null, null),
                StandardCharsets.UTF_8);
        String withZone = new String(service.exportReplenishmentRecordsCsv(
                OPERATOR, "2026-12-01T00:00:00.000Z", "2026-12-25T23:59:59+08:00", null, null),
                StandardCharsets.UTF_8);

        assertEquals(OpsReportExportService.REPLENISHMENT_HEADER, csv);
        assertEquals(OpsReportExportService.REPLENISHMENT_HEADER, withZone);
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("日期非法/起止倒置/超 366 天 ⇒ 400")
    void export_invalidWindow_isBadRequest() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.exportSalesSummaryCsv(OPERATOR, "2026/12/01", null, null, null))
                .getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.exportReplenishmentRecordsCsv(
                        OPERATOR, "2026-12-25", "2026-12-01", null, null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.exportSalesSummaryCsv(
                        OPERATOR, "2025-01-01", "2026-12-31", null, null)).getStatusCode());
        verifyNoInteractions(jdbc);
    }
}
