package com.aicabinet.trade.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.common.dto.AdminSessionDto;
import com.aicabinet.common.dto.InvoiceRequestDto;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.OrderViews;
import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.RechargeOrderDto;
import com.aicabinet.common.dto.UserFeedbackDto;
import com.aicabinet.common.dto.WarehouseExpiryAlertDto;
import com.aicabinet.common.dto.WarehouseInTransitDto;
import com.aicabinet.common.dto.WarehouseInventoryDto;
import com.aicabinet.common.dto.WarehouseMovementDto;
import com.aicabinet.common.dto.WarehouseOutboundDto;
import com.aicabinet.common.dto.WarehouseOutboundLineDto;
import com.aicabinet.common.dto.WarehouseTransferDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.mapper.WarehouseBinMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseOutboundLineMapper;
import com.aicabinet.trade.mapper.WarehouseOutboundMapper;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 任务A契约：FK 非空 ⇒ 展示 Name 非空；手机号脱敏；一页恒定 SQL（防 N+1）；
 * 金额汇总服务端算；包装 DTO JSON 平铺只增字段。
 */
class DisplayEnrichmentContractTest {

    private UserInfoMapper userMapper;
    private SkuCatalogMapper skuMapper;
    private DeviceInfoMapper deviceMapper;
    private WarehouseMapper warehouseMapper;
    private WarehouseBinMapper binMapper;
    private ShoppingSessionMapper sessionMapper;
    private DisplayEnrichmentService display;

    @BeforeEach
    void setUp() {
        userMapper = mock(UserInfoMapper.class);
        skuMapper = mock(SkuCatalogMapper.class);
        deviceMapper = mock(DeviceInfoMapper.class);
        warehouseMapper = mock(WarehouseMapper.class);
        binMapper = mock(WarehouseBinMapper.class);
        sessionMapper = mock(ShoppingSessionMapper.class);
        display = new DisplayEnrichmentService(userMapper, skuMapper, deviceMapper,
                warehouseMapper, binMapper, mock(MerchantMapper.class), sessionMapper,
                mock(WarehouseOutboundMapper.class), mock(WarehouseOutboundLineMapper.class));
    }

    private static UserInfo user(long id, String name, String phone) {
        UserInfo u = new UserInfo();
        u.setUserId(id);
        u.setName(name);
        u.setPhoneNumber(phone);
        return u;
    }

    private static SkuCatalog sku(String id, String name, int priceCents) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(id);
        s.setSkuName(name);
        s.setSpec("250ml");
        s.setUnit("罐");
        s.setImageUrl("https://img.example/" + id + ".png");
        s.setPriceCents(priceCents);
        return s;
    }

    @Test
    void users_batchInOnce_maskedPhone_fallbackNameNonEmpty() {
        when(userMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(1L, "张三", "13800006077"), user(2L, " ", "13900000001")));
        var page = new PageResult<>(IntStream.rangeClosed(1, 50)
                .mapToObj(i -> new RechargeOrderDto("R" + i, (long) i, 100, "WECHAT", "PAID",
                        null, null, null, Instant.now(), null, null)).toList(), 0, 50, 50);
        var enriched = display.enrichRecharges(page);
        // 50 行只发 1 条 IN，不逐行查
        verify(userMapper, times(1)).selectBatchIds(anyCollection());
        assertEquals("张三", enriched.items().get(0).userName());
        assertEquals("138****6077", enriched.items().get(0).userPhone());
        // 姓名为空 / 主数据缺失：FK 非空 ⇒ userName 非空
        assertFalse(enriched.items().get(1).userName().isBlank());
        assertEquals("用户50", enriched.items().get(49).userName());
    }

    @Test
    void emptyPage_noSql() {
        var enriched = display.enrichRecharges(new PageResult<>(List.of(), 0, 20, 0));
        assertTrue(enriched.items().isEmpty());
        verify(userMapper, never()).selectBatchIds(anyCollection());
    }

    @Test
    void orderAndSession_userAndDeviceDisplay_filled() {
        when(userMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(7L, "李四", "13700001111")));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("DEV-1");
        device.setDeviceName("一号柜");
        when(deviceMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));

        OrderReadModel order = new OrderReadModel("O1", "S1", 7L, "DEV-1", "M1", null, null,
                500, 500, 0, 0, 0, 500, "PAID", "WECHAT", 1, "东鹏特饮", "SKU-1", null,
                null, null, null, 0, false, null, Instant.now(), null, null, null, null, null);
        var enrichedOrder = display.enrichOrder(order);
        assertEquals("李四", enrichedOrder.userName());
        assertEquals("137****1111", enrichedOrder.userPhone());
        assertEquals("一号柜", enrichedOrder.deviceDisplayName());
        assertEquals("M1", enrichedOrder.merchantDisplayName());

        AdminSessionDto session = new AdminSessionDto("S1", 7L, "DEV-1", SessionState.SHOPPING,
                Instant.now(), null, null, null, Instant.now(), Instant.now(), "CONSUMER", null,
                "WECHAT", "WECHAT", null, null, null, null, null);
        var enrichedSession = display.enrichSession(session);
        assertEquals("李四", enrichedSession.userName());
        assertEquals("一号柜", enrichedSession.deviceDisplayName());
    }

    @Test
    void invoiceFeedbackException_userNameNonEmpty() {
        when(userMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(3L, "王五", "13600002222")));
        when(deviceMapper.selectBatchIds(anyCollection())).thenReturn(List.of());

        var invoice = display.enrichInvoice(new InvoiceRequestDto(1L, "O1", 3L, "抬头", null,
                null, 500, "PENDING", null, Instant.now(), null));
        assertEquals("王五", invoice.userName());
        assertEquals("136****2222", invoice.userPhone());

        var feedback = display.enrichFeedback(new UserFeedbackDto(1L, 3L, "BUG", "坏了", null,
                "DEV-9", "S1", 1, "PENDING", 99L, null, null, Instant.now()));
        assertEquals("王五", feedback.userName());
        assertEquals("用户99", feedback.handlerName());
        assertEquals("DEV-9", feedback.deviceName());

        var exception = display.enrichException(new OpsExceptionDto("E1", "SETTLEMENT_FAILED",
                "HIGH", "OPEN", "DEV-9", "S1", "O1", 3L, "t", "d", 99L, null,
                Instant.now(), Instant.now(), null));
        assertEquals("王五", exception.userName());
        assertEquals("用户99", exception.assigneeName());
        assertEquals("DEV-9", exception.deviceName());
    }

    @Test
    void dispute_userResolvedViaSessionBatch() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S1");
        session.setUserId(5L);
        when(sessionMapper.selectBatchIds(anyCollection())).thenReturn(List.of(session));
        when(userMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(5L, "赵六", "13500003333")));
        assertEquals(5L, display.sessionUserIds(List.of("S1")).get("S1"));
        assertEquals("赵六", display.users(List.of(5L)).get(5L).userName());
        assertEquals("135****3333", display.users(List.of(5L)).get(5L).userPhone());
    }

    @Test
    void warehouseInventoryExpiryMovement_namesAndServerAmount() {
        Warehouse wh = new Warehouse();
        wh.setWarehouseId("WH-1");
        wh.setWarehouseName("中心仓");
        when(warehouseMapper.selectBatchIds(anyCollection())).thenReturn(List.of(wh));
        when(skuMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(sku("SKU-1", "东鹏特饮", 600)));
        WarehouseBin bin = new WarehouseBin();
        bin.setBinId(11L);
        bin.setWarehouseId("WH-1");
        bin.setBinCode("A-01");
        bin.setBinName("饮料区A01");
        when(binMapper.selectBatchIds(anyCollection())).thenReturn(List.of(bin));
        when(userMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(8L, "仓管员", "13400004444")));

        var inv = display.enrichWarehouseInventory(new PageResult<>(List.of(
                new WarehouseInventoryDto(1L, "WH-1", "SKU-1", "B1",
                        LocalDate.now(), LocalDate.now().plusDays(10), 3)), 0, 20, 1)).items().get(0);
        assertEquals("中心仓", inv.warehouseName());
        assertEquals("东鹏特饮250ml", inv.skuName());
        assertNotNull(inv.skuImageUrl());
        assertEquals("罐", inv.unit());
        assertEquals(1800L, inv.stockAmountCents());

        var expiry = display.enrichWarehouseExpiry(new PageResult<>(List.of(
                new WarehouseExpiryAlertDto(1L, "WH-1", "SKU-1", "B1",
                        LocalDate.now().plusDays(3), 2, 3, false, "URGENT")), 0, 20, 1)).items().get(0);
        assertEquals("中心仓", expiry.warehouseName());
        assertFalse(expiry.skuName().isBlank());
        assertEquals(1200L, expiry.stockAmountCents());

        var movement = display.enrichMovements(new PageResult<>(List.of(
                new WarehouseMovementDto(1L, "WH-1", "SKU-1", "B1", 11L, "INBOUND", 3,
                        "PURCHASE", "P1", 8L, Instant.now())), 0, 20, 1)).items().get(0);
        assertEquals("A-01", movement.binCode());
        assertEquals("饮料区A01", movement.binName());
        assertEquals("仓管员", movement.operatorName());
    }

    @Test
    void outboundTransferInTransit_totalsServerComputed_namesNonEmpty() {
        Warehouse wh = new Warehouse();
        wh.setWarehouseId("WH-1");
        wh.setWarehouseName("中心仓");
        Warehouse wh2 = new Warehouse();
        wh2.setWarehouseId("WH-2");
        wh2.setWarehouseName("分仓");
        when(warehouseMapper.selectBatchIds(anyCollection())).thenReturn(List.of(wh, wh2));
        when(skuMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(sku("SKU-1", "东鹏特饮", 600)));
        when(userMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(8L, "补货员", "13400004444")));
        when(deviceMapper.selectBatchIds(anyCollection())).thenReturn(List.of());
        when(binMapper.selectBatchIds(anyCollection())).thenReturn(List.of());

        var outbound = display.enrichOutbound(new WarehouseOutboundDto(1L, "WH-1", 2L, "DRAFT",
                8L, null, Instant.now(), null, List.of(
                        new WarehouseOutboundLineDto(1L, "DEV-1", "SKU-1", "B1",
                                LocalDate.now().plusDays(30), 4, 0, false, "PENDING", null, null),
                        new WarehouseOutboundLineDto(2L, "DEV-1", "SKU-X", "B2",
                                null, 1, 0, false, "PENDING", null, null))));
        assertEquals("中心仓", outbound.warehouseName());
        assertEquals("补货员", outbound.assigneeName());
        assertEquals(5, outbound.totalQuantity());
        // L-02：含主数据缺失 SKU 行 ⇒ 行金额与总金额为 null（未统计），不是假 0/部分汇总
        assertEquals(2400L, outbound.lines().get(0).lineAmountCents());
        assertEquals(null, outbound.lines().get(1).lineAmountCents());
        assertEquals(null, outbound.totalAmountCents());
        assertFalse(outbound.lines().get(0).skuName().isBlank());
        // 主数据缺失的 SKU：名称回落 skuId，仍非空
        assertEquals("SKU-X", outbound.lines().get(1).skuName());
        assertEquals("DEV-1", outbound.lines().get(0).deviceDisplayName());

        var transfer = display.enrichTransfer(new WarehouseTransferDto(1L, "T1", "WH-1", "WH-2",
                "SHIPPED", null, 8L, Instant.now(), null, Instant.now(), List.of(
                        new WarehouseTransferDto.WarehouseTransferLineDto(1L, "SKU-1", "B1",
                                LocalDate.now().plusDays(30), 2, 11L, 12L, 0, 0, null, null))));
        assertEquals("中心仓", transfer.fromWarehouseName());
        assertEquals("分仓", transfer.toWarehouseName());
        assertEquals("补货员", transfer.operatorName());
        assertEquals(1200L, transfer.totalAmountCents());
        assertEquals("货位11", transfer.lines().get(0).fromBinCode());

        var transit = display.enrichInTransit(new PageResult<>(List.of(
                new WarehouseInTransitDto(1L, 1L, "DEV-1", "SKU-1", "B1", 4,
                        "IN_TRANSIT", Instant.now(), null, null)), 0, 20, 1)).items().get(0);
        assertFalse(transit.skuName().isBlank());
        assertEquals("DEV-1", transit.deviceDisplayName());
        assertEquals(2400L, transit.lineAmountCents());
    }

    @Test
    void json_unwrappedBasePlusDisplayFields_orderAdminView() throws Exception {
        when(userMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(7L, "李四", "13700001111")));
        when(deviceMapper.selectBatchIds(anyCollection())).thenReturn(List.of());
        OrderReadModel order = new OrderReadModel("O1", "S1", 7L, "DEV-1", "M1", null, null,
                500, 500, 0, 0, 0, 500, "PAID", "WECHAT", 1, "东鹏特饮", "SKU-1", null,
                null, null, null, 0, false, null, Instant.now(), null, null, null, null, null);
        // 🔴 必须复刻 Spring Boot 运行时：Boot 默认关闭 DEFAULT_VIEW_INCLUSION，
        // 裸 ObjectMapper 默认开启——旧写法下无视图注解的 @JsonUnwrapped base
        // 也能平铺，掩盖了运营订单列表整包基础字段被裁（前端显「无单号」）。
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(MapperFeature.DEFAULT_VIEW_INCLUSION);
        String json = mapper.writerWithView(OrderViews.Admin.class)
                .writeValueAsString(display.enrichOrder(order));
        assertTrue(json.contains("\"orderId\":\"O1\""), json);
        assertTrue(json.contains("\"sessionId\":\"S1\""), json);
        assertTrue(json.contains("\"status\":\"PAID\""), json);
        assertTrue(json.contains("\"totalAmountCents\":500"), json);
        assertTrue(json.contains("\"userName\":\"李四\""), json);
        assertTrue(json.contains("\"userPhone\":\"137****1111\""), json);
        assertFalse(json.contains("13700001111"), json);

        String rechargeJson = mapper.writeValueAsString(display.enrichRecharge(
                new RechargeOrderDto("R1", 7L, 100, "WECHAT", "PAID", null, null, null,
                        Instant.now(), null, null)));
        assertTrue(rechargeJson.contains("\"orderId\":\"R1\""), rechargeJson);
        assertTrue(rechargeJson.contains("\"userName\":\"李四\""), rechargeJson);
    }

    /** L-02：SKU 主数据缺失时库存/效期金额为 null（前端「未统计」），不得假 ¥0.00。 */
    @Test
    void warehouseInventoryExpiry_unknownSku_amountNullNotZero() {
        when(warehouseMapper.selectBatchIds(anyCollection())).thenReturn(List.of());
        when(skuMapper.selectBatchIds(anyCollection())).thenReturn(List.of());
        var inv = display.enrichWarehouseInventory(new PageResult<>(List.of(
                new WarehouseInventoryDto(1L, "WH-1", "SKU-GONE", "B1",
                        LocalDate.now(), LocalDate.now().plusDays(10), 3)), 0, 20, 1)).items().get(0);
        assertEquals(null, inv.stockAmountCents());
        var expiry = display.enrichWarehouseExpiry(new PageResult<>(List.of(
                new WarehouseExpiryAlertDto(1L, "WH-1", "SKU-GONE", "B1",
                        LocalDate.now().plusDays(3), 2, 3, false, "URGENT")), 0, 20, 1)).items().get(0);
        assertEquals(null, expiry.stockAmountCents());
    }

    @Test
    void fallback_noDb_stillNonEmptyNames() {
        DisplayEnrichmentService fallback = DisplayEnrichmentService.fallback();
        var enriched = fallback.enrichRecharge(new RechargeOrderDto("R1", 42L, 100, "WECHAT",
                "PAID", null, null, null, Instant.now(), null, null));
        assertEquals("用户42", enriched.userName());
        assertEquals("WH-9", fallback.warehouses(List.of("WH-9")).get("WH-9").warehouseName());
        assertEquals("SKU-9", fallback.skus(List.of("SKU-9")).get("SKU-9").skuName());
    }
}
