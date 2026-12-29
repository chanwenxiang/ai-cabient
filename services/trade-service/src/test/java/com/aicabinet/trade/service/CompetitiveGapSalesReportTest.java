package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SalesReportRowDto;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceOpsEventMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantOpsConfigMapper;
import com.aicabinet.trade.mapper.MerchantRoleTemplateMapper;
import com.aicabinet.trade.mapper.OpsUserDeviceScopeMapper;
import com.aicabinet.trade.mapper.OpsUserDeviceScopePrefMapper;
import com.aicabinet.trade.mapper.OpsUserRouteScopeMapper;
import com.aicabinet.trade.mapper.PhoneVerifyLogMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** salesReport CATEGORY 维：商品行按 sku_catalog.category 归并、未知 SKU 归入「未分类」。 */
@ExtendWith(MockitoExtension.class)
class CompetitiveGapSalesReportTest {

    @Mock private OpsUserDeviceScopeMapper deviceScopeMapper;
    @Mock private OpsUserDeviceScopePrefMapper deviceScopePrefMapper;
    @Mock private MerchantOpsConfigMapper opsConfigMapper;
    @Mock private MerchantRoleTemplateMapper roleTemplateMapper;
    @Mock private DeviceOpsEventMapper deviceOpsEventMapper;
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private PhoneVerifyLogMapper phoneVerifyLogMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private CabinetOrderMapper orderMapper;
    @Mock private CabinetOrderLineMapper lineMapper;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DeviceSalesLockService salesLockService;
    @Mock private OpsUserRouteScopeMapper routeScopeMapper;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SkuCatalogMapper skuCatalogMapper;
    @Mock private SysDictService sysDictService;

    private CompetitiveGapService service;

    @BeforeEach
    void setUp() {
        service = new CompetitiveGapService(deviceScopeMapper, deviceScopePrefMapper, opsConfigMapper,
                roleTemplateMapper, deviceOpsEventMapper, deviceInfoMapper, phoneVerifyLogMapper,
                merchantMapper, orderMapper, lineMapper, merchantScopeService, permissionService,
                auditService, salesLockService, new SecurityProperties(false),
                routeScopeMapper, distributedLockService, skuCatalogMapper, sysDictService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }


    /** 7-5：统一 SQL 分组行（dim_* + total_* 窗口合计），margin 按净额口径。 */
    private static java.util.LinkedHashMap<String, Object> groupedRow(
            String key, String label, long orderCount, long qty, long revenue,
            long cogs, long refunded, long refundOrders, long totalRows) {
        var row = new java.util.LinkedHashMap<String, Object>();
        long margin = revenue - Math.max(0L, refunded) - cogs;
        row.put("dim_key", key);
        row.put("dim_label", label);
        row.put("order_count", orderCount);
        row.put("qty", qty);
        row.put("revenue_cents", revenue);
        row.put("cogs_cents", cogs);
        row.put("margin_cents", margin);
        row.put("refunded_cents", refunded);
        row.put("refund_order_count", refundOrders);
        row.put("total_rows", totalRows);
        row.put("total_qty", qty);
        row.put("total_revenue_cents", revenue);
        row.put("total_cogs_cents", cogs);
        row.put("total_refunded_cents", refunded);
        row.put("total_margin_cents", margin);
        return row;
    }

    private void stubGrouped(String dimension,
                             List<java.util.LinkedHashMap<String, Object>> rows) {
        when(lineMapper.selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq(dimension), any(), any(), anyBoolean(), anyInt(), anyLong()))
                .thenReturn(rows);
    }

    @Test
    void salesReport_categoryDim_mergesByCategoryAndSortsByRevenue() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        // 品类归并/排序在 SQL（salesReportCategoryGrouped），此处桩 SQL 输出行验映射与维度下推
        stubGrouped("CATEGORY", List.of(
                groupedRow("零食", "零食", 1, 1, 800, 500, 0, 0, 2),
                groupedRow("饮料", "饮料", 3, 3, 700, 450, 50, 1, 2)));

        List<SalesReportRowDto> rows =
                service.salesReport(1L, "category", "2026-09-01", "2026-09-07");

        assertEquals(2, rows.size());
        assertEquals("零食", rows.get(0).dimKey());
        assertEquals(800, rows.get(0).revenueCents());
        assertEquals("饮料", rows.get(1).dimKey());
        assertEquals(700, rows.get(1).revenueCents());
        assertEquals(3, rows.get(1).qty());
        assertEquals(3, rows.get(1).orderCount());
        assertEquals(450, rows.get(1).cogsCents());
        assertEquals(50, rows.get(1).refundedCents());
        assertEquals(1, rows.get(1).refundOrderCount());
        // MA-658：毛利=净营收(700−50)−成本450=200，不再按毛营收直接减成本
        assertEquals(200, rows.get(1).marginCents());
        assertEquals(rows.get(1).dimKey(), rows.get(1).dimLabel());
    }

    @Test
    void salesReport_categoryDim_unknownSkuFallsBackToUncategorized() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        stubGrouped("CATEGORY", List.of(
                groupedRow("未分类", "未分类", 1, 1, 300, 200, 0, 0, 1)));
        List<SalesReportRowDto> rows =
                service.salesReport(1L, "CATEGORY", "2026-09-01", "2026-09-07");

        // 品类维不再全表扫 sku_catalog 进 JVM 归并
        verify(skuCatalogMapper, never()).findAllByOrderBySkuIdAsc();
        assertEquals(1, rows.size());
        assertEquals("未分类", rows.get(0).dimKey());
        assertEquals(300, rows.get(0).revenueCents());
        assertEquals(100, rows.get(0).marginCents());
    }

    /** MA-R1：category 存的是 category_code 字典值（如「1」），报表不得裸显字典码。 */
    @Test
    void salesReport_categoryDim_translatesDictCodeToLabel() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        // 字典翻译在 SQL（sys_dict_data category_code），桩翻译后行
        stubGrouped("CATEGORY", List.of(
                groupedRow("饮料", "饮料", 1, 1, 500, 300, 0, 0, 1)));

        List<SalesReportRowDto> rows =
                service.salesReport(1L, "category", "2026-09-01", "2026-09-07");

        assertEquals(1, rows.size());
        assertEquals("饮料", rows.get(0).dimKey());
        assertEquals("饮料", rows.get(0).dimLabel());
    }

    @Test
    void salesReportForDevices_categoryDim_aggregatesWithinScopedDevices() {
        stubGrouped("CATEGORY", List.of(
                groupedRow("饮料", "饮料", 1, 1, 500, 300, 0, 0, 1)));

        List<SalesReportRowDto> rows = service.salesReportForDevices(
                java.util.Set.of("CAB-001"), "CATEGORY", "2026-09-01", "2026-09-07");

        assertEquals(1, rows.size());
        assertEquals("饮料", rows.get(0).dimKey());
        assertEquals(500, rows.get(0).revenueCents());
        assertTrue(rows.get(0).marginCents() == 200);
    }

    /**
     * 🔴 MA-658（W2 B9 实测）：全退订单（实付/应收=退款=410，成本只计可计状态）下，
     * 商品维与货柜维的营收/退款/净营收/成本/毛利必须完全一致，不再出现 600/600/0 与 600/410/190 分叉，
     * 也不再把全额退款单成本 1200 算成 -600 毛利。
     */
    @Test
    void salesReport_fullyRefundedOrders_productAndDeviceShareNetCaliber() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        stubGrouped("PRODUCT", List.of(
                groupedRow("100009", "矿泉水", 5, 6, 410, 0, 410, 5, 1)));
        stubGrouped("DEVICE", List.of(
                groupedRow("CAB-1", "测试柜", 5, 6, 410, 0, 410, 5, 1)));

        SalesReportRowDto product = service.salesReport(1L, "PRODUCT", "2026-12-17", "2026-12-17").get(0);
        SalesReportRowDto cabinet = service.salesReport(1L, "DEVICE", "2026-12-17", "2026-12-17").get(0);

        for (SalesReportRowDto row : List.of(product, cabinet)) {
            assertEquals(410L, row.revenueCents());
            assertEquals(410L, row.refundedCents());
            assertEquals(0L, row.netRevenueCents());
            assertEquals(0L, row.cogsCents());
            assertEquals(0, row.marginCents());
        }

        // MA-658 复核：营收/退款仅纳入可计状态 + REFUNDED（PENDING/CANCELLED/FAILED 不入报表），
        // 成本仍只计可计状态，避免未收款/取消单出现有营收无成本。
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Collection<String>> statusCaptor = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(lineMapper).selectSalesReportGrouped(any(), any(), any(),
                statusCaptor.capture(), eq(CommissionBaseCalc.COUNTABLE_STATUSES),
                eq("PRODUCT"), any(), any(), anyBoolean(), anyInt(), anyLong());
        org.junit.jupiter.api.Assertions.assertTrue(statusCaptor.getValue().contains("REFUNDED"));
        org.junit.jupiter.api.Assertions.assertFalse(statusCaptor.getValue().contains("PENDING"));
        org.junit.jupiter.api.Assertions.assertFalse(statusCaptor.getValue().contains("CANCELLED"));
    }

    /** 日期窗校验：非法日期/倒置/超366天是 400 而非 500/静默空表/全量内存聚合。 */
    @Test
    void salesReport_invalidRangeRejected() {
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.salesReport(1L, "PRODUCT", "2026-13-01", "2026-12-01"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.salesReport(1L, "PRODUCT", "2026-12-02", "2026-12-01"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.salesReport(1L, "PRODUCT", "2025-01-01", "2026-12-31"));
    }

    /** 退款>营收时净额/毛利不钳 0：行、合计、CSV 三处勾稽（毛利=净营收−成本）。 */
    @Test
    void salesReport_refundExceedsRevenue_netAndMarginNegative() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        stubGrouped("PRODUCT", List.of(
                groupedRow("SKU-A", "可乐", 1, 1, 100, 60, 250, 1, 1)));

        SalesReportRowDto row = service.salesReport(1L, "PRODUCT", "2026-09-01", "2026-09-07").get(0);
        assertEquals(-150, row.netRevenueCents());
        assertEquals(-210, row.marginCents());

        var summary = com.aicabinet.common.dto.SalesReportSummaryDto.from(List.of(row));
        assertEquals(-150, summary.netRevenueCents());
        assertEquals(summary.netRevenueCents() - summary.cogsCents(), summary.marginCents());
    }

    /** 导出 CSV：带 BOM（中文 Excel 不乱码），合计订单数用去重值而非行求和。 */
    @Test
    void salesReportCsv_bomAndDistinctOrderTotals() {
        SalesReportRowDto a = new SalesReportRowDto("SKU-A", "可乐", 3, 3, 900, 600, 300, 0, 2);
        SalesReportRowDto b = new SalesReportRowDto("SKU-B", "薯片", 3, 3, 600, 400, 200, 0, 2);
        String csv = service.salesReportCsv(List.of(a, b), 4L, 3L);
        assertTrue(csv.startsWith("\uFEFF编号,名称,订单数"));
        // 合计行订单数=去重 4（行求和会是 6），退款订单数=去重 3（行求和会是 4）
        assertTrue(csv.contains("合计,,4,6,"));
        assertTrue(csv.contains(",3,"));
    }

    /** 商户维归属 join 在 SQL，不再内存查柜机归属（原全表 LIMIT 2000 静默截断落「(未绑定)」）。 */
    @Test
    void salesReport_merchantDim_onlyLooksUpSoldDevices() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        stubGrouped("MERCHANT", List.of(
                groupedRow("M-9", "M-9", 2, 2, 1000, 600, 0, 0, 1)));

        List<SalesReportRowDto> rows =
                service.salesReport(1L, "MERCHANT", "2026-09-01", "2026-09-07");

        assertEquals(1, rows.size());
        assertEquals("M-9", rows.get(0).dimKey());
        verify(deviceInfoMapper, never()).findByDeviceIdIn(anySet());
        verify(deviceInfoMapper, never()).selectList(any());
        verify(merchantMapper, never()).findAllById(anySet());
    }

    /** 导出行与页面同排序：排序下推 SQL（MARGIN asc），分块拉取不再触 20000 上限。 */
    @Test
    void salesReportExportRows_honorsSort() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        // SQL 已按毛利升序返回（B 毛利 100 < A 毛利 800），服务层保持 SQL 顺序
        stubGrouped("PRODUCT", List.of(
                groupedRow("SKU-B", "薯片", 1, 1, 500, 400, 0, 0, 2),
                groupedRow("SKU-A", "可乐", 1, 1, 900, 100, 0, 0, 2)));

        List<SalesReportRowDto> rows = service.salesReportExportRows(
                1L, "PRODUCT", "2026-09-01", "2026-09-07", null, "marginCents", "asc");

        assertEquals("SKU-B", rows.get(0).dimKey());
        assertEquals("SKU-A", rows.get(1).dimKey());
        verify(lineMapper).selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq("PRODUCT"), any(), eq("MARGIN"), eq(true), eq(5_000), eq(0L));
    }

    /** 分页合计订单数走去重查询：两行各 3 单（多商品单重复）合计应为去重 4 单。 */
    @Test
    void salesReportPage_summaryOrderCountDistinct() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        var rowA = groupedRow("SKU-A", "可乐", 3, 3, 900, 600, 0, 2, 2);
        var rowB = groupedRow("SKU-B", "薯片", 3, 3, 600, 400, 0, 2, 2);
        // 窗口合计是全量两行之和，不是本行值
        for (var row : List.of(rowA, rowB)) {
            row.put("total_qty", 6L);
            row.put("total_revenue_cents", 1500L);
            row.put("total_cogs_cents", 1000L);
            row.put("total_margin_cents", 500L);
        }
        stubGrouped("PRODUCT", List.of(rowA, rowB));
        when(lineMapper.salesReportOrderCounts(any(), any(), any(), any(), any(), any()))
                .thenReturn(new long[]{4L, 3L});

        var page = service.salesReportPage(1L, "PRODUCT", "2026-09-01", "2026-09-07", null, 0, 20);

        assertEquals(2, page.total());
        assertEquals(4, page.summary().orderCount());
        assertEquals(3, page.summary().refundOrderCount());
        assertEquals(1500, page.summary().revenueCents());
        assertEquals(500, page.summary().marginCents());
        // 7-5 真分页：LIMIT/OFFSET 下推，不再拉全量行内存切片
        verify(lineMapper).selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq("PRODUCT"), any(), eq("DEFAULT"), eq(false), eq(20), eq(0L));
        verify(lineMapper, never()).skuBreakdownBetween(any(), any(), any(), any());
    }

    /** 空页（offset 越界）合计走 selectSalesReportTotals 补，不假 0；排序白名单下推。 */
    @Test
    void salesReportPage_emptyPageTotalsAndSortPushdown() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        stubGrouped("PRODUCT", List.of());
        var totals = new java.util.LinkedHashMap<String, Object>();
        totals.put("total_rows", 2L);
        totals.put("total_qty", 6L);
        totals.put("total_revenue_cents", 1500L);
        totals.put("total_cogs_cents", 1000L);
        totals.put("total_refunded_cents", 0L);
        totals.put("total_margin_cents", 500L);
        when(lineMapper.selectSalesReportTotals(any(), any(), any(), any(), any(),
                eq("PRODUCT"), any())).thenReturn(List.of(totals));
        when(lineMapper.salesReportOrderCounts(any(), any(), any(), any(), any(), any()))
                .thenReturn(new long[]{4L, 3L});

        var page = service.salesReportPage(1L, "PRODUCT", "2026-09-01", "2026-09-07",
                null, "marginCents", "asc", 5, 20);

        assertEquals(0, page.items().size());
        assertEquals(2, page.total());
        assertEquals(1500, page.summary().revenueCents());
        verify(lineMapper).selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq("PRODUCT"), any(), eq("MARGIN"), eq(true), eq(20), eq(100L));
    }

    /** 关键词下推 SQL 且 LIKE 元字符转义：%/_ 按字面匹配，合计去重计数同带模式。 */
    @Test
    void salesReportPage_keywordPatternEscapedAndPushedDown() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        stubGrouped("PRODUCT", List.of(groupedRow("SKU-A", "可乐", 1, 1, 900, 600, 0, 0, 1)));
        when(lineMapper.salesReportOrderCounts(any(), any(), any(), any(), any(), any()))
                .thenReturn(new long[]{1L, 0L});

        var page = service.salesReportPage(1L, "PRODUCT", "2026-09-01", "2026-09-07",
                null, "可%乐_", null, null, 0, 20);

        assertEquals(1, page.total());
        verify(lineMapper).selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq("PRODUCT"), eq("%可\\%乐\\_%"), eq("DEFAULT"), eq(false), eq(20), eq(0L));
        verify(lineMapper).salesReportOrderCounts(any(), any(), any(), any(),
                eq("PRODUCT"), eq("%可\\%乐\\_%"));
    }
}
