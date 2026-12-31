package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DashboardRankingsDto;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** CB-110：首页排行榜复用销售报表同一分组 SQL/状态集/净额口径。 */
@ExtendWith(MockitoExtension.class)
class CompetitiveGapDashboardRankingsTest {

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

    private static LinkedHashMap<String, Object> row(String key, String label, long revenue) {
        var row = new LinkedHashMap<String, Object>();
        row.put("dim_key", key);
        row.put("dim_label", label);
        row.put("order_count", 2L);
        row.put("qty", 3L);
        row.put("revenue_cents", revenue);
        row.put("cogs_cents", 100L);
        row.put("margin_cents", revenue - 100L);
        row.put("refunded_cents", 0L);
        row.put("refund_order_count", 0L);
        return row;
    }

    @Test
    void dashboardRankings_reusesSalesReportSqlForThreeDimensions() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(Set.of("D1"));
        when(lineMapper.selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq("PRODUCT"), any(), eq("REVENUE"), eq(false), eq(5), eq(0L)))
                .thenReturn(List.of(row("SKU1", "可乐", 900)));
        when(lineMapper.selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq("DEVICE"), any(), eq("REVENUE"), eq(false), eq(5), eq(0L)))
                .thenReturn(List.of(row("D1", "柜1", 900)));
        when(lineMapper.selectSalesReportGrouped(any(), any(), any(), any(), any(),
                eq("MERCHANT"), any(), eq("REVENUE"), eq(false), eq(5), eq(0L)))
                .thenReturn(List.of(row("M1", "商户1", 900)));

        DashboardRankingsDto res = service.dashboardRankings(1L, 30, 5);
        assertEquals(30, res.days());
        assertEquals(1, res.products().size());
        assertEquals("SKU1", res.products().get(0).dimKey());
        assertEquals(900L, res.products().get(0).revenueCents());
        assertEquals(800L, res.products().get(0).marginCents());
        assertEquals("D1", res.cabinets().get(0).dimKey());
        assertEquals("M1", res.merchants().get(0).dimKey());
        assertEquals("NET_PAID_FALLBACK_TOTAL_MINUS_REFUND", res.basis());
    }

    @Test
    void dashboardRankings_emptyScope_returnsEmptyListsNotZeros() {
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(Set.of());
        DashboardRankingsDto res = service.dashboardRankings(1L, 7, 5);
        assertTrue(res.products().isEmpty());
        assertTrue(res.cabinets().isEmpty());
        assertTrue(res.merchants().isEmpty());
        assertEquals(7, res.days());
    }
}
