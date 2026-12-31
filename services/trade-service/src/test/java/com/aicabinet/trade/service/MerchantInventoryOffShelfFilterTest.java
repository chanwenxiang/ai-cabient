package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantShortageSummaryDto;
import com.aicabinet.common.dto.MerchantWarehouseStockDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.WarehouseInventory;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.mapper.ReplenishmentRouteMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskLineMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseInventoryMapper;
import com.aicabinet.trade.mapper.WarehouseOutboundLineMapper;
import com.aicabinet.trade.mapper.WarehouseOutboundMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * V677 P1#3 / P2：缺货巡柜 skuShortageRow/listShortageSummary 与补货仓库存预检排除已下架柜×SKU。
 */
@ExtendWith(MockitoExtension.class)
class MerchantInventoryOffShelfFilterTest {

    static {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), SkuCatalog.class);
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), WarehouseInventory.class);
    }

    private static final Long USER = 9L;
    private static final String DEV = "CAB-1";

    @Mock private PermissionService permissionService;
    @Mock private MerchantPortalGuard merchantPortalGuard;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private PullOffTaskMapper pullOffTaskRepository;
    @Mock private DeviceSlotService deviceSlotService;
    @Mock private ReplenishmentTaskMapper replenishmentTaskRepository;
    @Mock private ReplenishmentTaskLineMapper replenishmentTaskLineRepository;
    @Mock private ReplenishmentRouteMapper replenishmentRouteRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private FileAttachmentService fileAttachmentService;
    @Mock private SkuCatalogMapper skuCatalogMapper;
    @Mock private WarehouseOutboundMapper outboundRepository;
    @Mock private WarehouseOutboundLineMapper outboundLineRepository;
    @Mock private WarehouseInventoryMapper warehouseInventoryRepository;

    private MerchantInventoryPortalService service;

    @BeforeEach
    void setUp() {
        service = new MerchantInventoryPortalService(permissionService, merchantPortalGuard,
                merchantFeaturePackService, inventoryRepository, inventoryLotService, pullOffTaskRepository,
                deviceSlotService, replenishmentTaskRepository, replenishmentTaskLineRepository,
                replenishmentRouteRepository, deviceRepository, fileAttachmentService, skuCatalogMapper,
                outboundRepository, outboundLineRepository, warehouseInventoryRepository);
    }

    private static DeviceSkuInventory inv(String skuId, int qty, int lowThreshold, boolean offShelf) {
        DeviceSkuInventory i = new DeviceSkuInventory();
        i.setId(new DeviceSkuInventoryId(DEV, skuId));
        i.setDeviceId(DEV);
        i.setSkuId(skuId);
        i.setQuantity(qty);
        i.setCapacity(10);
        i.setLowThreshold(lowThreshold);
        if (offShelf) {
            i.setOffShelfAt(Instant.now());
            i.setOffShelfScope("STORE");
        }
        return i;
    }

    private static SkuCatalog active(String skuId) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(skuId);
        s.setStatus("ACTIVE");
        return s;
    }

    @Test
    void listShortageSummary_viaSkuShortageRow_ignoresOffShelfShortageRows() {
        DeviceInfo dev = new DeviceInfo();
        dev.setDeviceId(DEV);
        dev.setDeviceName("测试柜");
        when(merchantFeaturePackService.allowedDeviceIdsForPack(USER, MerchantFeaturePacks.FIELD))
                .thenReturn(Set.of(DEV));
        when(deviceRepository.findAll()).thenReturn(List.of(dev));
        when(inventoryLotService.lotLedgerSkuIds(DEV)).thenReturn(Set.of());
        // 两个 SKU 账面都低于阈值：SKU-OFF 已下架不计缺货，SKU-ON 在售计 1 个待补商品
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(
                inv("SKU-OFF", 0, 2, true), inv("SKU-ON", 1, 2, false)));
        when(skuCatalogMapper.selectList(any())).thenReturn(List.of(active("SKU-OFF"), active("SKU-ON")));

        List<MerchantShortageSummaryDto> summary = service.listShortageSummary(USER);

        assertEquals(1, summary.size());
        assertEquals(1, summary.get(0).shortageSlots(), "待补商品数只能算在售低库存 SKU");
        assertEquals(9, summary.get(0).shortageQty(), "缺口件数=容量10-可售1，不含已下架行缺口");
    }

    @Test
    void listShortageSummary_whenOnlyOffShelfShortage_existsOmitsDevice() {
        DeviceInfo dev = new DeviceInfo();
        dev.setDeviceId(DEV);
        dev.setDeviceName("测试柜");
        when(merchantFeaturePackService.allowedDeviceIdsForPack(USER, MerchantFeaturePacks.FIELD))
                .thenReturn(Set.of(DEV));
        when(deviceRepository.findAll()).thenReturn(List.of(dev));
        when(inventoryLotService.lotLedgerSkuIds(DEV)).thenReturn(Set.of());
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(inv("SKU-OFF", 0, 2, true)));
        when(skuCatalogMapper.selectList(any())).thenReturn(List.of(active("SKU-OFF")));

        assertEquals(List.of(), service.listShortageSummary(USER));
    }

    @Test
    void replenishmentWarehouseStock_excludesOffShelfSkuFromCandidates() {
        DeviceInfo dev = new DeviceInfo();
        dev.setDeviceId(DEV);
        dev.setMerchantId("MCH-DEFAULT");
        dev.setHomeWarehouseId("WH-1");
        when(deviceRepository.findById(DEV)).thenReturn(Optional.of(dev));
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(
                inv("SKU-OFF", 0, 2, true), inv("SKU-ON", 1, 2, false)));
        when(outboundLineRepository.allocatedBySkuBatch("WH-1")).thenReturn(List.of());
        WarehouseInventory lot = new WarehouseInventory();
        lot.setSkuId("SKU-ON");
        lot.setQuantity(20);
        lot.setBatchNo("B1");
        lot.setExpiryDate(LocalDate.now().plusDays(30));
        when(warehouseInventoryRepository.selectList(any())).thenReturn(List.of(lot));

        List<MerchantWarehouseStockDto> rows = service.replenishmentWarehouseStock(USER, DEV);

        assertEquals(1, rows.size(), "已下架 SKU 不得出现在补货仓库存预检候选中");
        assertEquals("SKU-ON", rows.get(0).skuId());
        assertEquals(20, rows.get(0).availableQty());
    }
}
