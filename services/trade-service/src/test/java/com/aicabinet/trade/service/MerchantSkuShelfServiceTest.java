package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantSkuShelfRequest;
import com.aicabinet.common.dto.MerchantSkuShelfResultDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.DeviceSkuPriceId;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuPriceMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * V677 商户端商品下架/上架：单柜 vs 全店语义、归属 fail-closed、幂等（CAS 0 行）、审计只写实际跃迁。
 *
 * <p>真实 PG 的 CAS 语义（off_shelf_at IS NULL / scope='STORE' 谓词与并发只生效一次）另由
 * {@code MerchantSkuShelfSqlIT} 钉住；本类用 mock 钉服务层分支与「无操作不写审计」。</p>
 */
@ExtendWith(MockitoExtension.class)
class MerchantSkuShelfServiceTest {

    private static final Long USER = 100000002L;
    private static final String SKU = "SKU-A";
    private static final String MCH = "MCH-DEFAULT";

    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private DeviceSkuPriceMapper priceRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantPortalGuard merchantPortalGuard;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private AdminAuditService auditService;

    private MerchantSkuShelfService service;

    @BeforeEach
    void setUp() {
        service = new MerchantSkuShelfService(inventoryRepository, priceRepository, skuCatalogRepository,
                deviceRepository, permissionService, merchantPortalGuard, merchantFeaturePackService, auditService);
    }

    private static SkuCatalog sku() {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(SKU);
        s.setSkuName("可乐");
        s.setPriceCents(350);
        s.setStatus("ACTIVE");
        return s;
    }

    private static DeviceInfo device(String id, String merchantId) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(id);
        d.setDeviceName("测试柜-" + id);
        d.setMerchantId(merchantId);
        return d;
    }

    private static DeviceSkuInventory row(String deviceId, int qty, String offScope) {
        DeviceSkuInventory r = new DeviceSkuInventory();
        r.setDeviceId(deviceId);
        r.setSkuId(SKU);
        r.setQuantity(qty);
        r.setCapacity(10);
        r.setOffShelfAt(offScope == null ? null : Instant.parse("2026-12-31T00:00:00Z"));
        r.setOffShelfScope(offScope);
        return r;
    }

    private void stubSkuAndDevice(String deviceId) {
        when(skuCatalogRepository.findById(SKU)).thenReturn(Optional.of(sku()));
        when(deviceRepository.findById(deviceId)).thenReturn(Optional.of(device(deviceId, MCH)));
    }

    @Test
    void offShelf_withoutPermission_isDeniedBeforeAnyRead() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "no perm"))
                .when(permissionService).requirePermission(USER, "merchant:pricing:off-shelf");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.offShelf(USER, SKU, new MerchantSkuShelfRequest("CABINET", "CAB-1")));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(inventoryRepository, auditService);
    }

    @Test
    void offShelf_crossMerchantDevice_isDeniedFailClosed_beforeSkuLookup() {
        // 归属校验必须先于 SKU 存在性查询：越权时不触发 findById，防 404/403 差异探测 SKU 是否存在
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "denied"))
                .when(merchantFeaturePackService).requireDevicePack(USER, "CAB-OTHER", MerchantFeaturePacks.BIZ);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.offShelf(USER, SKU, new MerchantSkuShelfRequest("CABINET", "CAB-OTHER")));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(skuCatalogRepository, never()).findById(anyString());
        verify(inventoryRepository, never()).markOffShelf(anyString(), anyString(), anyString(), anyLong(), any());
        verifyNoInteractions(auditService);
    }

    @Test
    void onShelf_crossMerchantDevice_isDeniedBeforeSkuLookup() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "denied"))
                .when(merchantFeaturePackService).requireDevicePack(USER, "CAB-OTHER", MerchantFeaturePacks.BIZ);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.onShelf(USER, SKU, new MerchantSkuShelfRequest("STORE", "CAB-OTHER")));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(skuCatalogRepository, never()).findById(anyString());
        verifyNoInteractions(auditService);
    }

    @Test
    void offShelf_cabinet_onlyMarksThatCabinet_andAuditsOnceWithSnapshot() {
        stubSkuAndDevice("CAB-1");
        when(inventoryRepository.findById(new DeviceSkuInventoryId("CAB-1", SKU)))
                .thenReturn(Optional.of(row("CAB-1", 5, null)));
        when(inventoryRepository.markOffShelf(eq("CAB-1"), eq(SKU), eq("CABINET"), eq(USER), any()))
                .thenReturn(1);
        DeviceSkuPrice override = new DeviceSkuPrice();
        override.setId(new DeviceSkuPriceId("CAB-1", SKU));
        override.setPriceCents(360);
        override.setEnabled(true);
        when(priceRepository.findByIdDeviceIdIn(List.of("CAB-1"))).thenReturn(List.of(override));

        MerchantSkuShelfResultDto result = service.offShelf(USER, SKU,
                new MerchantSkuShelfRequest("cabinet", " CAB-1 "));

        assertTrue(result.changed());
        assertFalse(result.alreadyOffShelf());
        assertEquals("OFF_SHELF", result.targetState());
        assertEquals("CABINET", result.scope());
        assertEquals(List.of("CAB-1"), result.affectedDeviceIds());
        // 单柜下架只动这一台柜机
        verify(inventoryRepository, times(1)).markOffShelf(eq("CAB-1"), eq(SKU), eq("CABINET"), eq(USER), any());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService, times(1)).appendLog(eq(USER), eq("MERCHANT_SKU_OFF_SHELF"), eq("SKU_SHELF"),
                eq("CAB-1:" + SKU), detail.capture());
        String d = detail.getValue();
        assertTrue(d.contains("source=MERCHANT_MP"), d);
        assertTrue(d.contains("merchant=" + MCH), d);
        assertTrue(d.contains("scope=CABINET"), d);
        assertTrue(d.contains("from=ON_SHELF;to=OFF_SHELF"), d);
        assertTrue(d.contains("devices=1[CAB-1(q=5,price=360)]"), d);
    }

    @Test
    void offShelf_cabinet_alreadyOff_isIdempotent_noWriteNoAudit() {
        stubSkuAndDevice("CAB-1");
        when(inventoryRepository.findById(new DeviceSkuInventoryId("CAB-1", SKU)))
                .thenReturn(Optional.of(row("CAB-1", 5, "CABINET")));

        MerchantSkuShelfResultDto result = service.offShelf(USER, SKU,
                new MerchantSkuShelfRequest("CABINET", "CAB-1"));

        assertFalse(result.changed());
        assertTrue(result.alreadyOffShelf());
        assertEquals(0, result.affectedCount());
        verify(inventoryRepository, never()).markOffShelf(anyString(), anyString(), anyString(), anyLong(), any());
        verifyNoInteractions(auditService);
    }

    @Test
    void offShelf_cabinet_concurrentLoser_isIdempotent_noAudit() {
        stubSkuAndDevice("CAB-1");
        DeviceSkuInventory onShelf = row("CAB-1", 5, null);
        DeviceSkuInventory nowOff = row("CAB-1", 5, "CABINET");
        when(inventoryRepository.findById(new DeviceSkuInventoryId("CAB-1", SKU)))
                .thenReturn(Optional.of(onShelf), Optional.of(nowOff));
        when(inventoryRepository.markOffShelf(eq("CAB-1"), eq(SKU), eq("CABINET"), eq(USER), any()))
                .thenReturn(0);

        MerchantSkuShelfResultDto result = service.offShelf(USER, SKU,
                new MerchantSkuShelfRequest("CABINET", "CAB-1"));

        assertFalse(result.changed());
        assertTrue(result.alreadyOffShelf());
        verifyNoInteractions(auditService);
    }

    @Test
    void offShelf_store_marksOnlyOnShelfRows_ofThatMerchant() {
        stubSkuAndDevice("CAB-1");
        // 可见柜机里混入另一商户的柜机：全店只作用于锚点柜所属商户
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ)).thenReturn(List.of(
                device("CAB-1", MCH), device("CAB-2", MCH), device("CAB-9", "MCH-OTHER")));
        when(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of("CAB-1", "CAB-2"), SKU))
                .thenReturn(List.of(row("CAB-1", 5, null), row("CAB-2", 2, "CABINET")));
        when(inventoryRepository.markOffShelf(eq("CAB-1"), eq(SKU), eq("STORE"), eq(USER), any()))
                .thenReturn(1);

        MerchantSkuShelfResultDto result = service.offShelf(USER, SKU,
                new MerchantSkuShelfRequest("STORE", "CAB-1"));

        assertTrue(result.changed());
        assertEquals("STORE", result.scope());
        assertEquals(List.of("CAB-1"), result.affectedDeviceIds());
        // 已被单柜下架的 CAB-2 不打 STORE 标记（保留 CABINET 来源，全店上架时不会复活它）
        verify(inventoryRepository, times(1)).markOffShelf(eq("CAB-1"), eq(SKU), eq("STORE"), eq(USER), any());
        verify(inventoryRepository, never()).markOffShelf(eq("CAB-2"), anyString(), anyString(), anyLong(), any());
        verify(inventoryRepository, never()).markOffShelf(eq("CAB-9"), anyString(), anyString(), anyLong(), any());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService, times(1)).appendLog(eq(USER), eq("MERCHANT_SKU_OFF_SHELF"), eq("SKU_SHELF"),
                eq("CAB-1:" + SKU), detail.capture());
        assertTrue(detail.getValue().contains("scope=STORE"), detail.getValue());
        assertTrue(detail.getValue().contains("devices=1[CAB-1(q=5,price=350)]"), detail.getValue());
    }

    @Test
    void offShelf_store_concurrentLoser_allRowsTaken_isIdempotent_noAudit() {
        stubSkuAndDevice("CAB-1");
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ))
                .thenReturn(List.of(device("CAB-1", MCH)));
        when(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of("CAB-1"), SKU))
                .thenReturn(List.of(row("CAB-1", 5, null)));
        when(inventoryRepository.markOffShelf(eq("CAB-1"), eq(SKU), eq("STORE"), eq(USER), any()))
                .thenReturn(0);

        MerchantSkuShelfResultDto result = service.offShelf(USER, SKU,
                new MerchantSkuShelfRequest("STORE", "CAB-1"));

        assertFalse(result.changed());
        assertTrue(result.alreadyOffShelf());
        verifyNoInteractions(auditService);
    }

    @Test
    void onShelf_store_restoresOnlyStoreScopeRows_notPreviouslyCabinetOff() {
        stubSkuAndDevice("CAB-1");
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ))
                .thenReturn(List.of(device("CAB-1", MCH), device("CAB-2", MCH)));
        when(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of("CAB-1", "CAB-2"), SKU))
                .thenReturn(List.of(row("CAB-1", 5, "STORE"), row("CAB-2", 2, "CABINET")));
        when(inventoryRepository.clearOffShelf("CAB-1", SKU, true)).thenReturn(1);

        MerchantSkuShelfResultDto result = service.onShelf(USER, SKU,
                new MerchantSkuShelfRequest("STORE", "CAB-1"));

        assertTrue(result.changed());
        assertEquals(List.of("CAB-1"), result.affectedDeviceIds());
        verify(inventoryRepository, times(1)).clearOffShelf("CAB-1", SKU, true);
        // 此前单柜下架的 CAB-2 不得被全店上架复活
        verify(inventoryRepository, never()).clearOffShelf(eq("CAB-2"), anyString(), eq(true));
        verify(inventoryRepository, never()).clearOffShelf(eq("CAB-2"), anyString(), eq(false));
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService, times(1)).appendLog(eq(USER), eq("MERCHANT_SKU_ON_SHELF"), eq("SKU_SHELF"),
                eq("CAB-1:" + SKU), detail.capture());
        assertTrue(detail.getValue().contains("from=OFF_SHELF;to=ON_SHELF"), detail.getValue());
    }

    @Test
    void onShelf_store_withOnlyCabinetOffRows_restoresNothing_andSaysWhy() {
        stubSkuAndDevice("CAB-1");
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ))
                .thenReturn(List.of(device("CAB-1", MCH)));
        when(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of("CAB-1"), SKU))
                .thenReturn(List.of(row("CAB-1", 5, "CABINET")));

        MerchantSkuShelfResultDto result = service.onShelf(USER, SKU,
                new MerchantSkuShelfRequest("STORE", "CAB-1"));

        assertFalse(result.changed());
        // 契约修正：范围内仍有 CABINET 下架行，并非「已全部处于在售态」⇒ alreadyOnShelf=false
        assertFalse(result.alreadyOnShelf());
        assertFalse(result.alreadyOffShelf());
        assertTrue(result.message().contains("单柜下架"), result.message());
        verify(inventoryRepository, never()).clearOffShelf(anyString(), anyString(), eq(true));
        verifyNoInteractions(auditService);
    }

    @Test
    void onShelf_cabinet_restoresRow_ofAnyScope_andAudits() {
        stubSkuAndDevice("CAB-1");
        when(inventoryRepository.findById(new DeviceSkuInventoryId("CAB-1", SKU)))
                .thenReturn(Optional.of(row("CAB-1", 5, "STORE")));
        when(inventoryRepository.clearOffShelf("CAB-1", SKU, false)).thenReturn(1);

        MerchantSkuShelfResultDto result = service.onShelf(USER, SKU,
                new MerchantSkuShelfRequest("CABINET", "CAB-1"));

        assertTrue(result.changed());
        assertEquals("ON_SHELF", result.targetState());
        assertEquals(List.of("CAB-1"), result.affectedDeviceIds());
        verify(auditService, times(1)).appendLog(eq(USER), eq("MERCHANT_SKU_ON_SHELF"), eq("SKU_SHELF"),
                eq("CAB-1:" + SKU), anyString());
    }

    @Test
    void onShelf_cabinet_alreadyOnShelf_isIdempotent_noAudit() {
        stubSkuAndDevice("CAB-1");
        when(inventoryRepository.findById(new DeviceSkuInventoryId("CAB-1", SKU)))
                .thenReturn(Optional.of(row("CAB-1", 5, null)));

        MerchantSkuShelfResultDto result = service.onShelf(USER, SKU,
                new MerchantSkuShelfRequest("CABINET", "CAB-1"));

        assertFalse(result.changed());
        assertTrue(result.alreadyOnShelf());
        verify(inventoryRepository, never()).clearOffShelf(anyString(), anyString(), anyBoolean());
        verifyNoInteractions(auditService);
    }

    @Test
    void onShelf_withoutPermission_isDenied() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "no perm"))
                .when(permissionService).requirePermission(USER, "merchant:pricing:on-shelf");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.onShelf(USER, SKU, new MerchantSkuShelfRequest("CABINET", "CAB-1")));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(inventoryRepository, auditService);
    }

    @Test
    void invalidScope_andMissingDevice_are400() {
        ResponseStatusException badScope = assertThrows(ResponseStatusException.class,
                () -> service.offShelf(USER, SKU, new MerchantSkuShelfRequest("GLOBAL", "CAB-1")));
        assertEquals(HttpStatus.BAD_REQUEST, badScope.getStatusCode());

        ResponseStatusException noDevice = assertThrows(ResponseStatusException.class,
                () -> service.offShelf(USER, SKU, new MerchantSkuShelfRequest("STORE", " ")));
        assertEquals(HttpStatus.BAD_REQUEST, noDevice.getStatusCode());
    }

    @Test
    void offShelf_cabinet_withoutInventoryRow_is409() {
        stubSkuAndDevice("CAB-1");
        when(inventoryRepository.findById(new DeviceSkuInventoryId("CAB-1", SKU))).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.offShelf(USER, SKU, new MerchantSkuShelfRequest("CABINET", "CAB-1")));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verifyNoInteractions(auditService);
    }

    @Test
    void offShelf_store_scopeLimitedTrue_whenVisibleDevicesNarrowedBelowMerchantTotal() {
        stubSkuAndDevice("CAB-1");
        // 商户共 3 台柜机，账号柜机收窄后只可见 2 台
        when(deviceRepository.findByMerchantIdIn(java.util.Set.of(MCH)))
                .thenReturn(List.of(device("CAB-1", MCH), device("CAB-2", MCH), device("CAB-3", MCH)));
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ))
                .thenReturn(List.of(device("CAB-1", MCH), device("CAB-2", MCH)));
        when(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of("CAB-1", "CAB-2"), SKU))
                .thenReturn(List.of(row("CAB-1", 5, null), row("CAB-2", 3, null)));
        when(inventoryRepository.markOffShelf(anyString(), eq(SKU), eq("STORE"), eq(USER), any()))
                .thenReturn(1);

        MerchantSkuShelfResultDto result = service.offShelf(USER, SKU,
                new MerchantSkuShelfRequest("STORE", "CAB-1"));

        assertTrue(result.changed());
        assertTrue(result.scopeLimited(), "可见柜机少于商户全部柜机时必须标 scopeLimited=true");
        assertEquals(2, result.affectedCount());
        assertTrue(result.message().contains("可见") && result.message().contains("2 台"), result.message());
        verify(inventoryRepository, never()).markOffShelf(eq("CAB-3"), anyString(), anyString(), anyLong(), any());
    }

    @Test
    void offShelf_store_scopeLimitedFalse_whenCoveringAllMerchantDevices() {
        stubSkuAndDevice("CAB-1");
        when(deviceRepository.findByMerchantIdIn(java.util.Set.of(MCH)))
                .thenReturn(List.of(device("CAB-1", MCH), device("CAB-2", MCH)));
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ))
                .thenReturn(List.of(device("CAB-1", MCH), device("CAB-2", MCH), device("CAB-9", "MCH-OTHER")));
        when(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of("CAB-1", "CAB-2"), SKU))
                .thenReturn(List.of(row("CAB-1", 5, null)));
        when(inventoryRepository.markOffShelf(eq("CAB-1"), eq(SKU), eq("STORE"), eq(USER), any()))
                .thenReturn(1);

        MerchantSkuShelfResultDto result = service.offShelf(USER, SKU,
                new MerchantSkuShelfRequest("STORE", "CAB-1"));

        assertFalse(result.scopeLimited());
        assertEquals(1, result.affectedCount());
    }

    @Test
    void onShelf_cabinet_whenCatalogStatusNotActive_restoresMarkerButWarnsCatalogInvisible() {
        stubSkuAndDevice("CAB-1");
        SkuCatalog inactive = sku();
        inactive.setStatus("INACTIVE");
        when(skuCatalogRepository.findById(SKU)).thenReturn(Optional.of(inactive));
        when(inventoryRepository.findById(new DeviceSkuInventoryId("CAB-1", SKU)))
                .thenReturn(Optional.of(row("CAB-1", 5, "CABINET")));
        when(inventoryRepository.clearOffShelf("CAB-1", SKU, false)).thenReturn(1);

        MerchantSkuShelfResultDto result = service.onShelf(USER, SKU,
                new MerchantSkuShelfRequest("CABINET", "CAB-1"));

        assertTrue(result.changed());
        assertTrue(result.message().contains("档案当前非在售状态") && result.message().contains("仍不会展示"),
                result.message());
    }

    @Test
    void auditDetail_isCappedAt512_forLongDeviceIdsAndLargeStore() {
        String longSku = "SKU-" + "X".repeat(60);
        SkuCatalog cat = new SkuCatalog();
        cat.setSkuId(longSku);
        cat.setSkuName("超长编号商品");
        cat.setPriceCents(350);
        cat.setStatus("ACTIVE");
        String anchor = "D".repeat(80);
        List<DeviceInfo> storeDevices = new java.util.ArrayList<>();
        List<DeviceSkuInventory> storeRows = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String did = "DEV-" + i + "-" + "N".repeat(70);
            storeDevices.add(device(did, MCH));
            DeviceSkuInventory r = row(did, 5, null);
            r.setSkuId(longSku);
            storeRows.add(r);
        }
        when(skuCatalogRepository.findById(longSku)).thenReturn(Optional.of(cat));
        when(deviceRepository.findById(anchor)).thenReturn(Optional.of(device(anchor, MCH)));
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ))
                .thenReturn(storeDevices);
        when(inventoryRepository.findRowsByDeviceIdsAndSkuId(any(), eq(longSku)))
                .thenReturn(storeRows);
        when(inventoryRepository.markOffShelf(anyString(), eq(longSku), eq("STORE"), eq(USER), any()))
                .thenReturn(1);

        service.offShelf(USER, longSku, new MerchantSkuShelfRequest("STORE", anchor));

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLog(eq(USER), anyString(), anyString(), anyString(), detail.capture());
        // 8 台 70+ 字符柜号拼接后远超 512：必须精确截断到 512（而非未触发截断的假绿）
        assertEquals(512, detail.getValue().length(), detail.getValue().length());
    }
}
