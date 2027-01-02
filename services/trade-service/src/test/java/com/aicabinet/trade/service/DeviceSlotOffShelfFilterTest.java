package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SkuQuantityDto;
import com.aicabinet.common.dto.SlotReplenishmentSuggestDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.DeviceSlot;
import com.aicabinet.trade.domain.DeviceSlotId;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceOpsEventMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.InventoryAdjustmentMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * V677 P1#2 / P1#4 与 inventorySnapshot 定性：柜机缺货 KPI、三类货道建议、可售快照均排除商户已下架行。
 */
@ExtendWith(MockitoExtension.class)
class DeviceSlotOffShelfFilterTest {

    static {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), SkuCatalog.class);
    }

    private static final String DEV = "CAB-OFF-1";
    private static final String SKU_ON = "SKU-ON";
    private static final String SKU_OFF = "SKU-OFF";

    @Mock private DeviceSlotMapper slotRepository;
    @Mock private DeviceSkuLotMapper lotRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private MerchantMapper merchantRepository;
    @Mock private ReplenishmentTaskMapper taskRepository;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private SalesVelocityService salesVelocityService;
    @Mock private RefundPolicyService refundPolicyService;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private MerchantOpsPolicyService opsPolicyService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ShoppingSessionMapper shoppingSessionMapper;
    @Mock private CabinetOrderLineMapper orderLineRepository;
    @Mock private DeviceOpsEventMapper opsEventRepository;
    @Mock private JiangyiDeviceDirectory jiangyiDeviceDirectory;
    @Mock private DeviceSlotService self;
    @Mock private InventoryAdjustmentMapper inventoryAdjustmentMapper;

    private DeviceSlotService service;

    @BeforeEach
    void setUp() {
        service = new DeviceSlotService(slotRepository, lotRepository, deviceRepository, inventoryRepository,
                skuCatalogRepository, merchantRepository, taskRepository, merchantScopeService, salesVelocityService,
                refundPolicyService, inventoryLotService, opsPolicyService, distributedLockService, shoppingSessionMapper,
                orderLineRepository, opsEventRepository, jiangyiDeviceDirectory, self, inventoryAdjustmentMapper);
        DeviceInfo dev = new DeviceInfo();
        dev.setDeviceId(DEV);
        lenient().when(deviceRepository.findById(DEV)).thenReturn(Optional.of(dev));
    }

    private static DeviceSkuInventory row(String skuId, int qty, int capacity, boolean offShelf) {
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setId(new DeviceSkuInventoryId(DEV, skuId));
        inv.setDeviceId(DEV);
        inv.setSkuId(skuId);
        inv.setQuantity(qty);
        inv.setCapacity(capacity);
        inv.setLowThreshold(2);
        if (offShelf) {
            inv.setOffShelfAt(Instant.parse("2026-12-31T00:00:00Z"));
            inv.setOffShelfScope("CABINET");
        }
        return inv;
    }

    private static SkuCatalog activeSku(String skuId) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(skuId);
        s.setStatus("ACTIVE");
        return s;
    }

    private static DeviceSlot slot(String code, String skuId) {
        DeviceSlot s = new DeviceSlot();
        s.setId(new DeviceSlotId(DEV, code));
        s.setDeviceId(DEV);
        s.setSlotCode(code);
        s.setEnabled(true);
        s.setAssignedSkuId(skuId);
        s.setParLevel(10);
        s.setMinLevel(5);
        s.setMaxLevel(10);
        return s;
    }

    @Test
    void doorCabinetStockStats_viaCountSkuStock_skipsOffShelfOosRow() {
        // SKU-ON 缺货(0)，SKU-OFF 也缺货(0)但已商户下架：KPI 只能算 1 个缺货（修复前算 2 个）
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(
                row(SKU_ON, 0, 10, false), row(SKU_OFF, 0, 10, true)));
        when(skuCatalogRepository.selectList(any())).thenReturn(List.of(activeSku(SKU_ON), activeSku(SKU_OFF)));
        when(inventoryLotService.lotLedgerSkuIds(DEV)).thenReturn(Set.of());

        DeviceSlotService.SkuStockCounts counts = service.countSkuStock(DEV);

        assertEquals(1, counts.oosSkuCount(), "已下架的缺货行不得再催补/计入缺货 KPI");
        assertEquals(0, counts.lowStockSkuCount());
    }

    @Test
    void allThreeSlotSuggestEntryPoints_excludeOffShelfAssignedSku() {
        when(inventoryRepository.findOffShelfSkuIds(DEV)).thenReturn(List.of(SKU_OFF));
        when(salesVelocityService.velocityBySku(DEV)).thenReturn(Map.of());
        when(slotRepository.findByIdDeviceIdOrderByRowNoAscColNoAsc(DEV))
                .thenReturn(List.of(slot("01-01", SKU_ON), slot("01-02", SKU_OFF)));

        List<String> s1 = service.suggestSlotsForDevice(DEV).stream()
                .map(SlotReplenishmentSuggestDto::skuId).toList();
        List<String> s2 = service.suggestSlotsForOutboundFill(DEV).stream()
                .map(SlotReplenishmentSuggestDto::skuId).toList();
        List<String> s3 = service.suggestSlotsForOutboundFillAll(DEV).stream()
                .map(SlotReplenishmentSuggestDto::skuId).toList();

        assertEquals(List.of(SKU_ON), s1, "suggestSlotsForDevice 须剔除已下架 SKU");
        assertEquals(List.of(SKU_ON), s2, "suggestSlotsForOutboundFill 须剔除已下架 SKU");
        assertEquals(List.of(SKU_ON), s3, "suggestSlotsForOutboundFillAll 全量视图同样只收在售 SKU");
    }

    @Test
    void inventorySnapshot_excludesOffShelfRows_inBothBookAndLotModes() {
        when(inventoryRepository.findOffShelfSkuIds(DEV)).thenReturn(List.of(SKU_OFF));
        // 账面模式
        when(inventoryLotService.deviceUsesLotLedger(DEV)).thenReturn(false);
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(
                row(SKU_ON, 3, 10, false), row(SKU_OFF, 5, 10, true)));
        List<SkuQuantityDto> bookSnap = service.inventorySnapshot(DEV);
        assertEquals(List.of(SKU_ON), bookSnap.stream().map(SkuQuantityDto::skuId).toList());

        // 批次模式（sellableQtyBySku 来自批次表，不含台账下架标记，必须靠 offShelfSkus 剔除）
        when(inventoryLotService.deviceUsesLotLedger(DEV)).thenReturn(true);
        when(inventoryLotService.sellableQtyBySku(DEV)).thenReturn(Map.of(SKU_ON, 3, SKU_OFF, 5));
        List<SkuQuantityDto> lotSnap = service.inventorySnapshot(DEV);
        assertEquals(List.of(SKU_ON), lotSnap.stream().map(SkuQuantityDto::skuId).toList());
        assertFalse(lotSnap.stream().anyMatch(q -> q.skuId().equals(SKU_OFF)));
        assertTrue(bookSnap.stream().allMatch(q -> q.skuId().equals(SKU_ON)));
    }
}
