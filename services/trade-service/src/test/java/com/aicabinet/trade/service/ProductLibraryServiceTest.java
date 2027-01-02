package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DistributeTemplateRequest;
import com.aicabinet.common.dto.DistributeTemplateResultDto;
import com.aicabinet.common.dto.DistributionTemplateItemRequest;
import com.aicabinet.common.dto.ProductLibraryItemDto;
import com.aicabinet.common.dto.ProductLibraryItemSaveRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DistributionPriceApplication;
import com.aicabinet.trade.domain.DistributionTemplate;
import com.aicabinet.trade.domain.DistributionTemplateItem;
import com.aicabinet.trade.domain.ProductLibraryItem;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuPriceMapper;
import com.aicabinet.trade.mapper.DistributionPriceApplicationMapper;
import com.aicabinet.trade.mapper.DistributionTemplateItemMapper;
import com.aicabinet.trade.mapper.DistributionTemplateItemRow;
import com.aicabinet.trade.mapper.DistributionTemplateMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ProductLibraryItemMapper;
import com.aicabinet.trade.mapper.ProductLibraryItemRow;
import com.aicabinet.trade.mapper.ProductLibraryOrgMapper;
import com.aicabinet.trade.mapper.ProductLibraryOrgRow;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductLibraryServiceTest {

    static {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ProductLibraryItem.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                DistributionTemplate.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                DistributionTemplateItem.class);
    }

    @Mock PermissionService permissionService;
    @Mock MerchantPortalGuard merchantPortalGuard;
    @Mock MerchantScopeService merchantScopeService;
    @Mock ProductLibraryItemMapper itemMapper;
    @Mock ProductLibraryOrgMapper orgMapper;
    @Mock DistributionTemplateMapper templateMapper;
    @Mock DistributionTemplateItemMapper templateItemMapper;
    @Mock DeviceInfoMapper deviceInfoMapper;
    @Mock DeviceSkuInventoryMapper inventoryMapper;
    @Mock DeviceSkuPriceMapper priceMapper;
    @Mock DistributionPriceApplicationMapper priceApplicationMapper;
    @Mock SkuCatalogMapper skuCatalogMapper;
    @Mock MerchantMapper merchantMapper;
    @Mock AdminAuditService auditService;

    private ProductLibraryService service;

    @BeforeEach
    void setUp() {
        service = new ProductLibraryService(permissionService, merchantPortalGuard,
                merchantScopeService, itemMapper, orgMapper, templateMapper, templateItemMapper,
                deviceInfoMapper, inventoryMapper, priceMapper, priceApplicationMapper,
                skuCatalogMapper, merchantMapper, auditService);
    }

    @Test
    void merchant_cannotEditPlatformSharedItem() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        ProductLibraryItem platform = item(1L, ProductLibraryItem.OWNER_PLATFORM, null, "SKU1");
        when(itemMapper.selectById(1L)).thenReturn(platform);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.merchantUpdateItem(9L, 1L,
                        new ProductLibraryItemSaveRequest(null, null, null, "改名", null, null, "INACTIVE", null)));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(itemMapper, never()).updateById(any());
        verify(skuCatalogMapper, never()).updateById(any());
    }

    @Test
    void merchant_createItem_forcesOwnershipAndRejectsOutOfScopeOrg() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        when(skuCatalogMapper.selectById("SKU1")).thenReturn(sku);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.merchantCreateItem(9L,
                        new ProductLibraryItemSaveRequest("PLATFORM", "M-OTHER", "SKU1", null, null, null, null, null)));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(itemMapper, never()).insert(any());
    }

    @Test
    void merchant_createItem_createsMerchantOwnedOnly() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        sku.setSkuName("可乐");
        sku.setPriceCents(500);
        when(skuCatalogMapper.selectById("SKU1")).thenReturn(sku);
        when(merchantMapper.selectById("M1")).thenReturn(new com.aicabinet.trade.domain.Merchant());
        when(itemMapper.selectCount(any())).thenReturn(0L);
        when(itemMapper.insert(any())).thenAnswer(inv -> {
            ProductLibraryItem saved = inv.getArgument(0);
            saved.setItemId(77L);
            return 1;
        });
        when(itemMapper.selectById(77L)).thenAnswer(inv -> {
            ProductLibraryItem saved = new ProductLibraryItem();
            saved.setItemId(77L);
            saved.setOwnerType(ProductLibraryItem.OWNER_MERCHANT);
            saved.setOwnerMerchantId("M1");
            saved.setSkuId("SKU1");
            saved.setCapacity(8);
            saved.setStatus("ACTIVE");
            return saved;
        });
        when(orgMapper.findByItemId(77L)).thenReturn(List.of());
        service.merchantCreateItem(9L,
                new ProductLibraryItemSaveRequest("PLATFORM", "M1", "SKU1", "我的可乐", 450, 12, null, null));
        org.mockito.ArgumentCaptor<ProductLibraryItem> cap =
                org.mockito.ArgumentCaptor.forClass(ProductLibraryItem.class);
        verify(itemMapper).insert(cap.capture());
        assertEquals(ProductLibraryItem.OWNER_MERCHANT, cap.getValue().getOwnerType());
        assertEquals("M1", cap.getValue().getOwnerMerchantId());
        assertEquals(450, cap.getValue().getPriceCents());
        assertEquals(12, cap.getValue().getCapacity());
        // 商户改自己的库条目绝不改全局 SKU 主数据
        verify(skuCatalogMapper, never()).updateById(any());
        verify(skuCatalogMapper, never()).insert(any());
    }

    @Test
    void distribute_isIdempotentAndNeverTouchesQuantity() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setTemplateName("模板A");
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setItemId(1L);
        row.setTemplateId(5L);
        row.setLibraryItemId(3L);
        row.setSkuId("SKU1");
        row.setCapacity(12);
        row.setLibraryCapacity(8);
        row.setLibraryPriceCents(500);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryOwnerType("PLATFORM");
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(row));
        com.aicabinet.trade.domain.DeviceInfo device = new com.aicabinet.trade.domain.DeviceInfo();
        device.setDeviceId("D1");
        when(deviceInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));
        when(inventoryMapper.insertInventoryRowIfAbsent("D1", "SKU1", 12)).thenReturn(1);
        when(inventoryMapper.updateCapacityIfDifferent("D1", "SKU1", 12)).thenReturn(0);
        when(priceMapper.upsertPriceIfChanged("D1", "SKU1", 500, 1L)).thenReturn(1);

        DistributeTemplateResultDto first = service.adminDistribute(1L, 5L,
                new DistributeTemplateRequest(List.of("D1")));
        assertEquals(1, first.createdInventoryRows());
        assertEquals(1, first.priceUpserts());
        verify(inventoryMapper).insertInventoryRowIfAbsent("D1", "SKU1", 12);
        verify(priceMapper).upsertPriceIfChanged("D1", "SKU1", 500, 1L);
        verify(permissionService).requirePermission(1L, "ops:device:edit");
        verify(permissionService).requirePermission(1L, "ops:pricing:edit");
        verify(inventoryMapper, never()).updateById(any());
        verify(inventoryMapper, never()).update(any(), any());

        // 第二次点击：行已存在且容量/价格一致 ⇒ 幂等 0 写入
        when(inventoryMapper.insertInventoryRowIfAbsent("D1", "SKU1", 12)).thenReturn(0);
        when(inventoryMapper.updateCapacityIfDifferent("D1", "SKU1", 12)).thenReturn(0);
        when(priceMapper.upsertPriceIfChanged("D1", "SKU1", 500, 1L)).thenReturn(0);
        DistributeTemplateResultDto second = service.adminDistribute(1L, 5L,
                new DistributeTemplateRequest(List.of("D1")));
        assertEquals(0, second.createdInventoryRows());
        assertEquals(0, second.updatedCapacityRows());
        assertEquals(0, second.priceUpserts());
        assertTrue(second.results().get(0).ok());
    }

    @Test
    void distribute_outOfScopeDevice_throws403BeforeWriting() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(6L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(6L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setSkuId("SKU1");
        row.setLibraryItemId(3L);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryOwnerType("PLATFORM");
        row.setCapacity(8);
        when(templateItemMapper.findDetailRows(6L)).thenReturn(List.of(row));
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
                .when(merchantScopeService).requireDeviceAccess(9L, "D-OTHER");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.merchantDistribute(9L, 6L, new DistributeTemplateRequest(List.of("D-OTHER"))));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(inventoryMapper, never()).insertInventoryRowIfAbsent(anyString(), anyString(), anyInt());
    }

    @Test
    void addTemplateItem_duplicate_returns409() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        ProductLibraryItem lib = item(3L, ProductLibraryItem.OWNER_PLATFORM, null, "SKU1");
        when(itemMapper.selectById(3L)).thenReturn(lib);
        when(templateItemMapper.selectCount(any())).thenReturn(1L);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminAddTemplateItem(1L, 5L,
                        new DistributionTemplateItemRequest(3L, null, null, null)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(templateItemMapper, never()).insert(any());
    }

    @Test
    void merchant_cannotEditPlatformTemplate() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setTemplateName("平台模板");
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.merchantUpdateTemplate(9L, 5L,
                        new com.aicabinet.common.dto.DistributionTemplateSaveRequest("改名", null, null, null)));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(templateMapper, never()).updateById(any());
    }

    @Test
    void merchant_updateOwnItem_clearsPriceOverrideWithoutTouchingGlobalSku() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        ProductLibraryItem own = item(1L, ProductLibraryItem.OWNER_MERCHANT, "M1", "SKU1");
        own.setPriceCents(500);
        when(itemMapper.selectById(1L)).thenReturn(own);
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        sku.setSkuName("可乐");
        sku.setPriceCents(600);
        when(skuCatalogMapper.selectById("SKU1")).thenReturn(sku);
        when(merchantMapper.selectById("M1")).thenReturn(new com.aicabinet.trade.domain.Merchant());
        when(orgMapper.findByItemId(1L)).thenReturn(List.of());

        service.merchantUpdateItem(9L, 1L,
                new ProductLibraryItemSaveRequest(null, null, null, null, null, 8, "INACTIVE", null));

        assertNull(own.getPriceCents());
        assertEquals("INACTIVE", own.getStatus());
        verify(skuCatalogMapper, never()).updateById(any());
        verify(skuCatalogMapper, never()).insert(any());
    }

    @Test
    void merchant_distribute_skipsInactivePlatformItem() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setSkuId("SKU1");
        row.setLibraryItemId(3L);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("INACTIVE");
        row.setLibraryOwnerType(ProductLibraryItem.OWNER_PLATFORM);
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(row));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.merchantDistribute(9L, 5L,
                        new DistributeTemplateRequest(List.of("D1"))));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(inventoryMapper, never()).insertInventoryRowIfAbsent(anyString(), anyString(), anyInt());
    }

    @Test
    void scopedAdmin_cannotCreatePlatformItemOrTemplateOrClearOrgs() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(false);
        when(merchantScopeService.allowedMerchantIds(1L)).thenReturn(Set.of("M1"));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        when(skuCatalogMapper.selectById("SKU1")).thenReturn(sku);

        ResponseStatusException createItem = assertThrows(ResponseStatusException.class,
                () -> service.adminCreateItem(1L,
                        new ProductLibraryItemSaveRequest("PLATFORM", null, "SKU1", null, null, 8, null, null)));
        assertEquals(HttpStatus.FORBIDDEN, createItem.getStatusCode());
        verify(itemMapper, never()).insert(any());

        ResponseStatusException createTemplate = assertThrows(ResponseStatusException.class,
                () -> service.adminCreateTemplate(1L,
                        new com.aicabinet.common.dto.DistributionTemplateSaveRequest(
                                "平台模板", "PLATFORM", null, null)));
        assertEquals(HttpStatus.FORBIDDEN, createTemplate.getStatusCode());
        verify(templateMapper, never()).insert(any());

        ResponseStatusException setOrgs = assertThrows(ResponseStatusException.class,
                () -> service.adminSetOrgs(1L, 1L,
                        new com.aicabinet.common.dto.ProductLibraryOrgsRequest(List.of())));
        assertEquals(HttpStatus.FORBIDDEN, setOrgs.getStatusCode());
        verify(orgMapper, never()).deleteByItemId(anyLong());
    }

    @Test
    void scopedAdmin_cannotEditPlatformItem() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(false);
        when(merchantScopeService.allowedMerchantIds(1L)).thenReturn(Set.of("M1"));
        ProductLibraryItem platform = item(1L, ProductLibraryItem.OWNER_PLATFORM, null, "SKU1");
        when(itemMapper.selectById(1L)).thenReturn(platform);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminUpdateItem(1L, 1L,
                        new ProductLibraryItemSaveRequest(null, null, null, "改名", null, null, null, null)));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(itemMapper, never()).updateById(any());
    }

    @Test
    void merchantTemplateDetail_filtersInvisibleItemPriceAndBarcode() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);

        DistributionTemplateItemRow hidden = new DistributionTemplateItemRow();
        hidden.setItemId(1L);
        hidden.setLibraryItemId(3L);
        hidden.setSkuId("SKU-HIDDEN");
        hidden.setSkuName("不可见商品");
        hidden.setBarcode("HIDDEN-BARCODE");
        hidden.setPriceCents(999);
        hidden.setLibraryStatus("ACTIVE");
        hidden.setLibraryOwnerType(ProductLibraryItem.OWNER_PLATFORM);
        hidden.setLibraryCapacity(8);

        DistributionTemplateItemRow visible = new DistributionTemplateItemRow();
        visible.setItemId(2L);
        visible.setLibraryItemId(4L);
        visible.setSkuId("SKU-VISIBLE");
        visible.setSkuName("可见商品");
        visible.setBarcode("VISIBLE-BARCODE");
        visible.setPriceCents(500);
        visible.setLibraryStatus("ACTIVE");
        visible.setLibraryOwnerType(ProductLibraryItem.OWNER_MERCHANT);
        visible.setLibraryOwnerMerchantId("M1");
        visible.setLibraryCapacity(8);
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(hidden, visible));
        ProductLibraryOrgRow org = new ProductLibraryOrgRow();
        org.setItemId(3L);
        org.setMerchantId("M-OTHER");
        when(orgMapper.findByItemIds(anyCollection())).thenReturn(List.of(org));

        var detail = service.merchantTemplateDetail(9L, 5L);
        assertEquals(1, detail.items().size());
        assertEquals("SKU-VISIBLE", detail.items().get(0).skuId());
        assertTrue(detail.items().stream().noneMatch(i -> "HIDDEN-BARCODE".equals(i.barcode())));
    }

    @Test
    void productLibraryList_returnsOrgCountOnlyNotAllOrgIds() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        ProductLibraryItemRow row = new ProductLibraryItemRow();
        row.setItemId(1L);
        row.setOwnerType("PLATFORM");
        row.setSkuId("SKU1");
        row.setSkuName("可乐");
        row.setCapacity(8);
        row.setStatus("ACTIVE");
        Page<ProductLibraryItemRow> page = new Page<>(1, 20);
        page.setRecords(List.of(row));
        page.setTotal(1);
        when(itemMapper.searchPage(any(), any(), any(), any(), anyBoolean(), anyBoolean(), any()))
                .thenReturn(page);
        ProductLibraryOrgRow o1 = new ProductLibraryOrgRow();
        o1.setItemId(1L);
        o1.setMerchantId("M1");
        ProductLibraryOrgRow o2 = new ProductLibraryOrgRow();
        o2.setItemId(1L);
        o2.setMerchantId("M2");
        when(orgMapper.findByItemIds(List.of(1L))).thenReturn(List.of(o1, o2));

        var result = service.adminListItems(1L, null, null, null, 0, 20);
        ProductLibraryItemDto dto = result.items().get(0);
        assertEquals(2, dto.orgCount());
        assertTrue(dto.orgMerchantIds().isEmpty());
        assertTrue(dto.orgMerchantNames().isEmpty());
    }

    @Test
    void distribute_rejectsDeviceMerchantMismatchBeforeWriting() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setTemplateName("M1模板");
        t.setOwnerType(DistributionTemplate.OWNER_MERCHANT);
        t.setOwnerMerchantId("M1");
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setSkuId("SKU1");
        row.setLibraryItemId(3L);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryOwnerType(ProductLibraryItem.OWNER_PLATFORM);
        row.setCapacity(8);
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(row));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("D1");
        device.setMerchantId("M2");
        when(deviceInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminDistribute(1L, 5L,
                        new DistributeTemplateRequest(List.of("D1"))));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(inventoryMapper, never()).insertInventoryRowIfAbsent(anyString(), anyString(), anyInt());
    }

    // ── 导出：权限双检 + 审计 + 不按页截断 ──────────────────────────────────

    @Test
    void merchantExportItems_requiresExportAndViewPermAndAudits() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        Page<ProductLibraryItemRow> page = new Page<>(1, 20);
        page.setRecords(List.of(row(1L)));
        page.setTotal(1);
        when(itemMapper.searchPage(any(), any(), any(), any(), anyBoolean(), anyBoolean(), any()))
                .thenReturn(page);
        when(orgMapper.findByItemIds(anyCollection())).thenReturn(List.of());

        byte[] csv = service.merchantExportItemsCsv(9L, null, null, null);
        String text = new String(csv, StandardCharsets.UTF_8);
        assertTrue(text.contains("SKU1"));
        verify(permissionService).requirePermission(9L, "merchant:product-library:export");
        verify(permissionService).requirePermission(9L, "merchant:product-library:view");
        verify(auditService).appendLog(eq(9L), eq("PRODUCT_LIBRARY_ITEMS_EXPORT"),
                eq("PRODUCT_LIBRARY_ITEM"), eq("MERCHANT"), contains("rows=1"));
    }

    @Test
    void merchantExport_withoutExportPerm_throws403BeforeQuery() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
                .when(permissionService).requirePermission(9L, "merchant:product-library:export");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.merchantExportTemplatesCsv(9L, null, null, null));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(templateMapper, never()).searchExportRows(any(), any(), any(), any(), anyInt());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void adminExportItems_exportsAllMatchedRowsNotJustFirstPageAndAudits() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        List<ProductLibraryItemRow> rows = new ArrayList<>();
        for (long i = 1; i <= 60; i++) {
            rows.add(row(i));
        }
        Page<ProductLibraryItemRow> page = new Page<>(1, 5001);
        page.setRecords(rows);
        page.setTotal(60);
        when(itemMapper.searchPage(any(), any(), any(), any(), anyBoolean(), anyBoolean(), any()))
                .thenReturn(page);
        when(orgMapper.findByItemIds(anyCollection())).thenReturn(List.of());

        byte[] csv = service.adminExportItemsCsv(1L, null, null, null);
        String text = new String(csv, StandardCharsets.UTF_8);
        assertEquals(61, text.split("\n").length, "表头 + 60 行，不得截断成前 50 条");
        verify(auditService).appendLog(eq(1L), eq("PRODUCT_LIBRARY_ITEMS_EXPORT"),
                eq("PRODUCT_LIBRARY_ITEM"), eq("OPS"), contains("rows=60"));
    }

    @Test
    void exportTemplates_auditsWithRowCount() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        com.aicabinet.trade.mapper.DistributionTemplateExportRow row =
                new com.aicabinet.trade.mapper.DistributionTemplateExportRow();
        row.setTemplateId(5L);
        row.setTemplateName("模板A");
        row.setOwnerType("PLATFORM");
        row.setItemId(1L);
        row.setSkuId("SKU1");
        row.setLibraryOwnerType("PLATFORM");
        row.setLibraryStatus("ACTIVE");
        row.setLibraryCapacity(8);
        when(templateMapper.searchExportRows(any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(row));

        service.adminExportTemplatesCsv(1L, null, null, null);
        verify(auditService).appendLog(eq(1L), eq("DISTRIBUTION_TEMPLATES_EXPORT"),
                eq("DISTRIBUTION_TEMPLATE"), eq("OPS"), contains("rows=1"));
    }

    @Test
    void merchantExportTemplates_filtersInvisiblePlatformItemsAndAudits() {
        when(merchantScopeService.allowedMerchantIds(9L)).thenReturn(Set.of("M1"));
        com.aicabinet.trade.mapper.DistributionTemplateExportRow hidden =
                exportRow(1L, "SKU-HIDDEN", 3L, "PLATFORM", null);
        com.aicabinet.trade.mapper.DistributionTemplateExportRow visible =
                exportRow(2L, "SKU-VISIBLE", 4L, "MERCHANT", "M1");
        when(templateMapper.searchExportRows(any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(hidden, visible));
        ProductLibraryOrgRow org = new ProductLibraryOrgRow();
        org.setItemId(3L);
        org.setMerchantId("M-OTHER");
        when(orgMapper.findByItemIds(anyCollection())).thenReturn(List.of(org));

        byte[] csv = service.merchantExportTemplatesCsv(9L, null, null, null);
        String text = new String(csv, StandardCharsets.UTF_8);
        assertTrue(text.contains("SKU-VISIBLE"));
        assertFalse(text.contains("SKU-HIDDEN"), "不可见的平台共享条目不得经导出泄露");
        verify(auditService).appendLog(eq(9L), eq("DISTRIBUTION_TEMPLATES_EXPORT"),
                eq("DISTRIBUTION_TEMPLATE"), eq("MERCHANT"), contains("rows=1"));
    }

    private static com.aicabinet.trade.mapper.DistributionTemplateExportRow exportRow(
            Long itemId, String skuId, Long libraryItemId, String ownerType, String ownerMerchantId) {
        com.aicabinet.trade.mapper.DistributionTemplateExportRow row =
                new com.aicabinet.trade.mapper.DistributionTemplateExportRow();
        row.setTemplateId(5L);
        row.setTemplateName("模板A");
        row.setOwnerType("PLATFORM");
        row.setItemId(itemId);
        row.setSkuId(skuId);
        row.setLibraryItemId(libraryItemId);
        row.setLibraryOwnerType(ownerType);
        row.setLibraryOwnerMerchantId(ownerMerchantId);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryCapacity(8);
        return row;
    }

    // ── 归属：编辑带错归属 fail-closed 拒绝 ──────────────────────────────

    @Test
    void adminUpdateItem_wrongOwnershipInBody_throws400AndDoesNotWrite() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        ProductLibraryItem own = item(1L, ProductLibraryItem.OWNER_MERCHANT, "M1", "SKU1");
        when(itemMapper.selectById(1L)).thenReturn(own);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminUpdateItem(1L, 1L,
                        new ProductLibraryItemSaveRequest("MERCHANT", "M2", null, "改名",
                                null, 8, "ACTIVE", null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(itemMapper, never()).updateById(any());
    }

    @Test
    void adminUpdateTemplate_wrongOwnerTypeInBody_throws400AndDoesNotWrite() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setTemplateName("M1模板");
        t.setOwnerType(DistributionTemplate.OWNER_MERCHANT);
        t.setOwnerMerchantId("M1");
        when(templateMapper.selectById(5L)).thenReturn(t);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminUpdateTemplate(1L, 5L,
                        new com.aicabinet.common.dto.DistributionTemplateSaveRequest(
                                "改名", "PLATFORM", null, null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(templateMapper, never()).updateById(any());
    }

    // ── 价格/容量回落：模板覆盖价 → 条目价 → 目录原价；容量缺失 fail-closed ──

    @Test
    void distribute_priceFallback_libraryPriceWinsOverCatalogAndRecordsApplication() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setTemplateName("模板A");
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setItemId(1L);
        row.setTemplateId(5L);
        row.setLibraryItemId(3L);
        row.setSkuId("SKU1");
        row.setCapacity(12);
        row.setLibraryCapacity(8);
        row.setLibraryPriceCents(500);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryOwnerType("PLATFORM");
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(row));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("D1");
        when(deviceInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));
        when(inventoryMapper.insertInventoryRowIfAbsent("D1", "SKU1", 12)).thenReturn(0);
        when(inventoryMapper.updateCapacityIfDifferent("D1", "SKU1", 12)).thenReturn(0);
        when(priceMapper.upsertPriceIfChanged("D1", "SKU1", 500, 1L)).thenReturn(1);

        service.adminDistribute(1L, 5L, new DistributeTemplateRequest(List.of("D1")));
        verify(priceMapper).upsertPriceIfChanged("D1", "SKU1", 500, 1L);
        verify(priceApplicationMapper).upsert(5L, "D1", "SKU1", 3L, 500);
    }

    @Test
    void distribute_noOverridePrice_clearsPreviouslyAppliedPriceOnlyWhenStillMatches() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setItemId(1L);
        row.setTemplateId(5L);
        row.setLibraryItemId(3L);
        row.setSkuId("SKU1");
        row.setLibraryCapacity(8);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryOwnerType("PLATFORM");
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(row));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("D1");
        when(deviceInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));
        when(inventoryMapper.insertInventoryRowIfAbsent("D1", "SKU1", 8)).thenReturn(0);
        when(inventoryMapper.updateCapacityIfDifferent("D1", "SKU1", 8)).thenReturn(0);
        DistributionPriceApplication app = new DistributionPriceApplication();
        app.setTemplateId(5L);
        app.setDeviceId("D1");
        app.setSkuId("SKU1");
        app.setLibraryItemId(3L);
        app.setPriceCents(400);
        when(priceApplicationMapper.findByTemplateDeviceSku(5L, "D1", "SKU1")).thenReturn(app);
        // 设备价仍是铺货写入的 400 → 删除；台账同步删除
        when(priceMapper.deleteIfPriceMatches("D1", "SKU1", 400)).thenReturn(1);

        service.adminDistribute(1L, 5L, new DistributeTemplateRequest(List.of("D1")));
        verify(priceMapper, never()).upsertPriceIfChanged(anyString(), anyString(), anyInt(), anyLong());
        verify(priceMapper).deleteIfPriceMatches("D1", "SKU1", 400);
        verify(priceApplicationMapper).deleteByTemplateDeviceSku(5L, "D1", "SKU1");
    }

    @Test
    void distribute_manualPriceChanged_appliedPriceNotDeleted() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setItemId(1L);
        row.setTemplateId(5L);
        row.setLibraryItemId(3L);
        row.setSkuId("SKU1");
        row.setLibraryCapacity(8);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryOwnerType("PLATFORM");
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(row));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("D1");
        when(deviceInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));
        when(inventoryMapper.insertInventoryRowIfAbsent("D1", "SKU1", 8)).thenReturn(0);
        when(inventoryMapper.updateCapacityIfDifferent("D1", "SKU1", 8)).thenReturn(0);
        DistributionPriceApplication app = new DistributionPriceApplication();
        app.setTemplateId(5L);
        app.setDeviceId("D1");
        app.setSkuId("SKU1");
        app.setPriceCents(400);
        when(priceApplicationMapper.findByTemplateDeviceSku(5L, "D1", "SKU1")).thenReturn(app);
        // 人工已把设备价改成 650：deleteIfPriceMatches 不命中（返回 0），设备价保留
        when(priceMapper.deleteIfPriceMatches("D1", "SKU1", 400)).thenReturn(0);

        service.adminDistribute(1L, 5L, new DistributeTemplateRequest(List.of("D1")));
        verify(priceMapper).deleteIfPriceMatches("D1", "SKU1", 400);
        verify(priceApplicationMapper).deleteByTemplateDeviceSku(5L, "D1", "SKU1");
    }

    @Test
    void distribute_libraryCapacityMissing_failsClosedWithoutDefault8() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItemRow row = new DistributionTemplateItemRow();
        row.setItemId(1L);
        row.setTemplateId(5L);
        row.setLibraryItemId(3L);
        row.setSkuId("SKU1");
        row.setLibraryCapacity(null);
        row.setLibraryDeleted(false);
        row.setLibraryStatus("ACTIVE");
        row.setLibraryOwnerType("PLATFORM");
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of(row));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("D1");
        when(deviceInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminDistribute(1L, 5L, new DistributeTemplateRequest(List.of("D1"))));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(inventoryMapper, never()).insertInventoryRowIfAbsent(anyString(), anyString(), anyInt());
    }

    @Test
    void updateTemplateItem_clearPriceOverride_removesAppliedDevicePrice() {
        when(merchantScopeService.isGlobalScope(1L)).thenReturn(true);
        DistributionTemplate t = new DistributionTemplate();
        t.setTemplateId(5L);
        t.setOwnerType(DistributionTemplate.OWNER_PLATFORM);
        when(templateMapper.selectById(5L)).thenReturn(t);
        DistributionTemplateItem item = new DistributionTemplateItem();
        item.setItemId(7L);
        item.setTemplateId(5L);
        item.setLibraryItemId(3L);
        item.setPriceCents(500);
        when(templateItemMapper.selectById(7L)).thenReturn(item);
        ProductLibraryItem lib = item(3L, ProductLibraryItem.OWNER_PLATFORM, null, "SKU1");
        when(itemMapper.selectById(3L)).thenReturn(lib);
        DistributionPriceApplication app = new DistributionPriceApplication();
        app.setTemplateId(5L);
        app.setDeviceId("D1");
        app.setSkuId("SKU1");
        app.setPriceCents(500);
        when(priceApplicationMapper.findByTemplateIdAndSkuId(5L, "SKU1")).thenReturn(List.of(app));
        when(priceApplicationMapper.findByTemplateDeviceSku(5L, "D1", "SKU1")).thenReturn(app);
        when(priceMapper.deleteIfPriceMatches("D1", "SKU1", 500)).thenReturn(1);
        when(templateItemMapper.findDetailRows(5L)).thenReturn(List.of());

        service.adminUpdateTemplateItem(1L, 5L, 7L,
                new DistributionTemplateItemRequest(3L, null, null, null));
        assertNull(item.getPriceCents());
        verify(priceMapper).deleteIfPriceMatches("D1", "SKU1", 500);
        verify(priceApplicationMapper).deleteByTemplateDeviceSku(5L, "D1", "SKU1");
        verify(auditService).appendLog(eq(1L), eq("DISTRIBUTION_TEMPLATE_ITEM_UPDATE"),
                eq("DISTRIBUTION_TEMPLATE"), eq("5"), contains("clearedDevicePrices=1"));
    }

    private static ProductLibraryItemRow row(Long id) {
        ProductLibraryItemRow row = new ProductLibraryItemRow();
        row.setItemId(id);
        row.setOwnerType("PLATFORM");
        row.setSkuId("SKU" + id);
        row.setSkuName("商品" + id);
        row.setCapacity(8);
        row.setStatus("ACTIVE");
        return row;
    }

    private static ProductLibraryItem item(Long id, String ownerType, String merchantId, String skuId) {
        ProductLibraryItem item = new ProductLibraryItem();
        item.setItemId(id);
        item.setOwnerType(ownerType);
        item.setOwnerMerchantId(merchantId);
        item.setSkuId(skuId);
        item.setCapacity(8);
        item.setStatus("ACTIVE");
        return item;
    }
}
