package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FootfallAnalyticsDto;
import com.aicabinet.common.dto.FootfallDeviceDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FootfallAnalyticsServiceTest {

    @Mock private ShoppingSessionMapper sessionRepository;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private CabinetOrderLineMapper orderLineRepository;
    @Mock private DeviceInfoMapper deviceRepository;

    private FootfallAnalyticsService service;

    @BeforeEach
    void setUp() {
        service = new FootfallAnalyticsService(sessionRepository, orderRepository,
                orderLineRepository, deviceRepository);
    }

    private static CabinetOrder order(String orderId, long userId, String deviceId, int cents, Instant createdAt) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId(orderId);
        o.setUserId(userId);
        o.setDeviceId(deviceId);
        o.setStatus("PAID");
        o.setTotalAmountCents(cents);
        o.setCreatedAt(createdAt);
        return o;
    }

    @Test
    void analytics_shouldComputeOverviewDevicesHourlyAndSkus() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        Instant t1 = LocalDateTime.of(2026, 8, 9, 10, 0).atZone(zone).toInstant();
        Instant t2 = LocalDateTime.of(2026, 8, 9, 11, 30).atZone(zone).toInstant();
        Instant t3 = LocalDateTime.of(2026, 8, 9, 11, 45).atZone(zone).toInstant();
        List<CabinetOrder> orders = List.of(
                order("O1", 1L, "CAB-001", 1000, t1),
                order("O2", 1L, "CAB-001", 2000, t2),
                order("O3", 2L, "CAB-002", 3000, t3));

        when(orderRepository.findByStatusInAndCreatedAtBetween(any(), any(), any())).thenReturn(orders);
        when(sessionRepository.countByCreatedAtBetween(any(), any())).thenReturn(10L);
        // R20 P2-17：各柜开门数改成一条 group-by 取回，不再逐台 count
        when(sessionRepository.countOpensGroupByDeviceBetween(any(), any())).thenReturn(List.of(
                opensRow("CAB-001", 6L), opensRow("CAB-002", 4L)));
        when(deviceRepository.findAllOrderByDeviceIdAsc()).thenReturn(List.of(
                device("CAB-001", "柜A"), device("CAB-002", "柜B")));
        // SKU 热区走可计状态净额分摊：c3=毛额分摊，c6=退款分摊
        when(orderLineRepository.skuBreakdownByDevicesBetween(any(), any(), any(), any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{"SKU-1", "可乐", 3, 6500, 0, 3, 500, 1}));

        FootfallAnalyticsDto dto = service.analytics(7, 50, 20);

        // 开门 10 次，订单 3，转化 30%，客单价 2000 分，复购用户 1（userId=1 两单）
        assertEquals(10, dto.overview().totalOpens());
        assertEquals(3, dto.overview().totalPaidOrders());
        assertEquals(6000, dto.overview().revenueCents());
        assertEquals(30.0, dto.overview().conversionRate(), 0.01);
        assertEquals(2000, dto.overview().avgOrderValueCents());
        assertEquals(1, dto.overview().repeatBuyers());
        // 坪效排行：CAB-001 营收 3000 居首
        assertEquals("CAB-001", dto.devices().get(0).deviceId());
        assertEquals(6, dto.devices().get(0).opens());
        assertEquals(33.33, dto.devices().get(0).conversionRate(), 0.01);
        // 时段热力：10 点 1 单、11 点 2 单
        assertEquals(1, dto.hourly().get(10).orders());
        assertEquals(2, dto.hourly().get(11).orders());
        // 商品热区
        assertEquals("SKU-1", dto.topSkus().get(0).skuId());

        // R20 P2-17：不得回退成「每台柜机一次 count」
        verify(sessionRepository, never()).countByDeviceIdAndCreatedAtAfter(anyString(), any());
        // 柜机清单只加载一次（原来 overview 与设备循环各一次）
        verify(deviceRepository, times(1)).findAllOrderByDeviceIdAsc();
    }

    /**
     * R20 P2-17：group-by 结果里缺失的柜机按 0 记，不能因为聚合行没覆盖到就当它「没数据」而跳过。
     * 同时聚合结果里的 null 设备（历史脏行）不得凭空造出一台柜机。
     */
    @Test
    void analytics_deviceWithoutOpenRows_isStillListedWithZeroOpens() {
        when(orderRepository.findByStatusInAndCreatedAtBetween(any(), any(), any())).thenReturn(List.of());
        when(sessionRepository.countByCreatedAtBetween(any(), any())).thenReturn(3L);
        when(sessionRepository.countOpensGroupByDeviceBetween(any(), any())).thenReturn(List.of(opensRow("CAB-001", 3L)));
        when(deviceRepository.findAllOrderByDeviceIdAsc()).thenReturn(List.of(
                device("CAB-001", "柜A"), device("CAB-002", "柜B")));
        when(orderLineRepository.skuBreakdownByDevicesBetween(any(), any(), any(), any(), any()))
                .thenReturn(List.of());

        FootfallAnalyticsDto dto = service.analytics(7, 50, 20);

        assertEquals(2, dto.devices().size(), "两台柜机都要在榜上，没开门的那台记 0");
        assertEquals(2, dto.overview().deviceCount());
        FootfallDeviceDto zero = dto.devices().stream()
                .filter(x -> "CAB-002".equals(x.deviceId())).findFirst().orElseThrow();
        assertEquals(0, zero.opens());
        assertEquals(0.0, zero.conversionRate(), 1e-9);
    }

    /**
     * 2026-12-28 审查：净额口径 + 空 userId 不算复购 + 未登记柜机补行对平总览
     * + SKU 改名合并 + days=1 为上海自然日零点（非滚动 24 小时）。
     */
    @Test
    void analytics_netRevenueNullUserUnlistedDeviceAndSkuMerge() {
        CabinetOrder partial = order("O1", 1L, "CAB-001", 1000, Instant.now());
        partial.setStatus("PARTIAL_REFUNDED");
        partial.setPaidAmountCents(1000);
        partial.setRefundedCents(400);
        CabinetOrder guest1 = order("O2", 0L, "CAB-GONE", 500, Instant.now());
        guest1.setUserId(null);
        CabinetOrder guest2 = order("O3", 0L, "CAB-GONE", 500, Instant.now());
        guest2.setUserId(null);
        org.mockito.ArgumentCaptor<Instant> sinceCaptor =
                org.mockito.ArgumentCaptor.forClass(Instant.class);
        when(orderRepository.findByStatusInAndCreatedAtBetween(any(), sinceCaptor.capture(), any()))
                .thenReturn(List.of(partial, guest1, guest2));
        when(sessionRepository.countByCreatedAtBetween(any(), any())).thenReturn(5L);
        when(sessionRepository.countOpensGroupByDeviceBetween(any(), any()))
                .thenReturn(List.of(opensRow("CAB-001", 3L), opensRow("CAB-GONE", 2L)));
        when(deviceRepository.findAllOrderByDeviceIdAsc())
                .thenReturn(List.of(device("CAB-001", "柜A")));
        when(orderLineRepository.skuBreakdownByDevicesBetween(any(), any(), any(), any(), any()))
                .thenReturn(List.of(
                        new Object[]{"SKU-1", "可乐", 2, 800, 0, 2, 200, 1},
                        new Object[]{"SKU-1", "可乐330ml", 1, 300, 0, 1, 0, 0}));

        FootfallAnalyticsDto dto = service.analytics(1, 50, 20);

        // 净营收 = (1000-400) + 500 + 500
        assertEquals(1600, dto.overview().revenueCents());
        assertEquals(0, dto.overview().repeatBuyers(), "空 userId 两单不得合并成复购用户");
        assertEquals(2, dto.devices().size(), "未登记柜机须补行，排行与总览对平");
        assertTrue(dto.devices().stream().anyMatch(d -> "CAB-GONE".equals(d.deviceId())));
        assertEquals(1, dto.topSkus().size(), "改名 SKU 按 skuId 合并");
        assertEquals(3, dto.topSkus().get(0).qtySold());
        assertEquals(900, dto.topSkus().get(0).revenueCents());
        Instant expectedSince = java.time.LocalDate.now(ZoneId.of("Asia/Shanghai"))
                .atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();
        assertEquals(expectedSince, sinceCaptor.getValue(), "今天=上海自然日零点");
    }

    private static java.util.Map<String, Object> opensRow(String deviceId, long opens) {
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("device_id", deviceId);
        row.put("opens", opens);
        return row;
    }

    private static DeviceInfo device(String id, String name) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(id);
        d.setDeviceName(name);
        return d;
    }

}
