package com.aicabinet.trade.service;

import com.aicabinet.common.dto.RiskCabinetPageDto;
import com.aicabinet.common.dto.RiskCabinetRowDto;
import com.aicabinet.common.dto.SlowMoverConfigDto;
import com.aicabinet.common.dto.SlowMoverPageDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsStockRiskServiceTest {

    static {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                DeviceSkuLot.class);
    }

    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock DeviceInfoMapper deviceInfoMapper;
    @Mock DeviceSkuInventoryMapper inventoryMapper;
    @Mock DeviceSkuLotMapper lotMapper;
    @Mock SkuCatalogMapper skuCatalogMapper;
    @Mock MerchantMapper merchantMapper;
    @Mock CabinetOrderLineMapper lineMapper;
    @Mock InventoryLotService inventoryLotService;
    @Mock SystemConfigService systemConfigService;
    @Mock AdminAuditService auditService;

    private OpsStockRiskService service;

    @BeforeEach
    void setUp() {
        service = new OpsStockRiskService(permissionService, merchantScopeService, deviceInfoMapper,
                inventoryMapper, lotMapper, skuCatalogMapper, merchantMapper, lineMapper,
                inventoryLotService, systemConfigService, auditService);
    }

    @Test
    void classify_usesConfigurableThresholds() {
        // 默认：窗口 14 天，覆盖 30 天，窗口内零销量即滞销
        assertEquals("SLOW", OpsStockRiskService.classify(5, 0, 14, null, 30, 0));
        assertNull(OpsStockRiskService.classify(5, 10, 14, null, 30, 0));
        // 销量腿：sold <= maxSoldQty 命中（覆盖天数未超阈）
        assertEquals("SLOW", OpsStockRiskService.classify(2, 3, 14, null, 30, 3));
        // 关闭销量腿（-1）且覆盖未超阈 ⇒ 不命中
        assertNull(OpsStockRiskService.classify(2, 3, 14, null, 30, -1));
        // 关闭覆盖腿（0）仍按销量腿判定
        assertEquals("SLOW", OpsStockRiskService.classify(100, 0, 14, null, 0, 0));
        assertNull(OpsStockRiskService.classify(100, 50, 14, null, 0, -1));
        // 效期腿优先：覆盖天数 > 剩余保质期
        assertEquals("EXPIRY_RISK", OpsStockRiskService.classify(10, 2, 14, 5L, 30, 0));
        assertEquals(70.0, OpsStockRiskService.coverDays(10, 2, 14));
        assertNull(OpsStockRiskService.coverDays(10, 0, 14));
    }

    @Test
    void slowMoverConfig_invalidValuesFallbackToDefaults() {
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_WINDOW_DAYS), eq(14)))
                .thenReturn(0);
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(99999);
        when(systemConfigService.getInt(eq(SystemConfigService.MERCHANT_SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(Integer.MIN_VALUE);
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_MAX_SOLD_QTY), eq(0)))
                .thenReturn(-5);
        SlowMoverConfigDto cfg = service.slowMoverConfig();
        assertEquals(14, cfg.windowDays());
        assertEquals(30, cfg.coverDaysThreshold());
        assertEquals(0, cfg.maxSoldQty());
        assertEquals(14, cfg.defaultWindowDays());
        assertEquals(30, cfg.defaultCoverDaysThreshold());
        assertEquals(0, cfg.defaultMaxSoldQty());
    }

    @Test
    void slowMoverConfig_newKeyMissingOrInvalid_fallsBackToLegacyMerchantKeyThenDefault() {
        // 新键缺行（getInt 返回哨兵 MIN_VALUE）→ 回落既有商户键现值 45，不得被默认 30 影子覆盖
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_WINDOW_DAYS), eq(14)))
                .thenReturn(14);
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(Integer.MIN_VALUE);
        when(systemConfigService.getInt(eq(SystemConfigService.MERCHANT_SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(45);
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_MAX_SOLD_QTY), eq(0)))
                .thenReturn(0);
        SlowMoverConfigDto legacy = service.slowMoverConfig();
        assertEquals(45, legacy.coverDaysThreshold());

        // 新键越界（99999）同样回落旧键现值；旧键也越界 → 回落默认 30
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(99999);
        assertEquals(45, service.slowMoverConfig().coverDaysThreshold());
        when(systemConfigService.getInt(eq(SystemConfigService.MERCHANT_SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(-3);
        assertEquals(30, service.slowMoverConfig().coverDaysThreshold());
    }

    @Test
    void slowMoverConfig_newKeyValid_winsOverLegacyKey() {
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_WINDOW_DAYS), eq(14)))
                .thenReturn(14);
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(60);
        when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_MAX_SOLD_QTY), eq(0)))
                .thenReturn(0);
        assertEquals(60, service.slowMoverConfig().coverDaysThreshold());
    }

    @Test
    void slowMovers_emptyScope_returnsEmptyWithoutQuery() {
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of());
        stubConfig();
        SlowMoverPageDto page = service.slowMovers(1L, null, null, null, 0, 20);
        assertEquals(0, page.total());
        assertTrue(page.items().isEmpty());
    }

    @Test
    void slowMovers_zeroSalesInWindow_marksSlow() {
        stubConfig();
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        DeviceInfo device = device("D1", "柜1", "M1");
        when(deviceInfoMapper.findAll()).thenReturn(List.of(device));
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId("D1");
        inv.setSkuId("SKU1");
        inv.setQuantity(10);
        inv.setCapacity(12);
        when(inventoryMapper.findByIdDeviceIdIn(Set.of("D1"))).thenReturn(List.of(inv));
        when(inventoryLotService.deviceUsesLotLedger("D1")).thenReturn(false);
        when(lineMapper.sumSoldQtyByDeviceSkuSince(anyCollection(), any(), anyCollection()))
                .thenReturn(List.of());
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        sku.setSkuName("可乐");
        sku.setStatus("ACTIVE");
        when(skuCatalogMapper.selectBatchIds(anyCollection())).thenReturn(List.of(sku));
        when(lotMapper.selectList(any())).thenReturn(List.of());
        Merchant m = new Merchant();
        m.setMerchantId("M1");
        m.setMerchantName("商户1");
        when(merchantMapper.selectBatchIds(anyCollection())).thenReturn(List.of(m));

        SlowMoverPageDto page = service.slowMovers(1L, null, null, null, 0, 20);
        assertEquals(1, page.total());
        assertEquals("SLOW", page.items().get(0).level());
        assertNull(page.items().get(0).coverDays());
        assertEquals("商户1", page.items().get(0).merchantName());
        assertEquals(14, page.config().windowDays());
    }

    @Test
    void riskCabinets_combinesFlagsAndDrillsDownByDevice() {
        stubConfig();
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        DeviceInfo device = device("D1", "柜1", "M1");
        device.setOnlineStatus("OFFLINE");
        device.setSalesLocked(true);
        when(deviceInfoMapper.findAll()).thenReturn(List.of(device));
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId("D1");
        inv.setSkuId("SKU1");
        inv.setQuantity(10);
        when(inventoryMapper.findByIdDeviceIdIn(Set.of("D1"))).thenReturn(List.of(inv));
        when(inventoryLotService.deviceUsesLotLedger("D1")).thenReturn(false);
        when(lineMapper.sumSoldQtyByDeviceSkuSince(anyCollection(), any(), anyCollection()))
                .thenReturn(List.of());
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        sku.setSkuName("可乐");
        sku.setStatus("ACTIVE");
        when(skuCatalogMapper.selectBatchIds(anyCollection())).thenReturn(List.of(sku));
        when(lotMapper.selectList(any())).thenReturn(List.of());
        Merchant m = new Merchant();
        m.setMerchantId("M1");
        m.setMerchantName("商户1");
        when(merchantMapper.selectBatchIds(anyCollection())).thenReturn(List.of(m));

        RiskCabinetPageDto page = service.riskCabinets(1L, null, null, null, null, 0, 20);
        assertEquals(1, page.total());
        RiskCabinetRowDto row = page.items().get(0);
        assertEquals("HIGH", row.riskLevel());
        assertTrue(row.flags().contains("OFFLINE"));
        assertTrue(row.flags().contains("ABNORMAL"));
        assertTrue(row.flags().contains("SLOW"));
        assertEquals(1, row.slowSkuCount());
    }

    @Test
    void riskCabinets_invalidFlag_throws400() {
        stubConfig();
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.riskCabinets(1L, "BOGUS", null, null, null, 0, 20));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    private void stubConfig() {
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_WINDOW_DAYS), eq(14)))
                .thenReturn(14);
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(30);
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.MERCHANT_SLOW_MOVER_COVER_DAYS), anyInt()))
                .thenReturn(30);
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.SLOW_MOVER_MAX_SOLD_QTY), eq(0)))
                .thenReturn(0);
    }

    private static DeviceInfo device(String id, String name, String merchantId) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(id);
        d.setDeviceName(name);
        d.setMerchantId(merchantId);
        d.setOnlineStatus("ONLINE");
        return d;
    }
}
