package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiRestockClient;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.JiangyiSkuJiangyiLink;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockProgress;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockSubmitCommand;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockSubmitResult;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuPriceMapper;
import com.aicabinet.trade.mapper.JiangyiSkuJiangyiLinkMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * §7.11 整单提交器钉测：下架语义必须显式确认、空清单拒绝、无挂接条码拒绝、
 * requestId 同内容同号/异内容异号（附录 B 重试口径）、清单用 barCode 不用 productId。
 */
@ExtendWith(MockitoExtension.class)
class JiangyiRestockServiceTest {

    private static final String DEVICE = "EG943322621391";
    private static final String IDENT = "CQYB10720";
    private static final String BAR = "6954767430386";

    @Mock private JiangyiRestockClient restockClient;
    @Mock private JiangyiDeviceDirectory deviceDirectory;
    @Mock private DeviceSkuInventoryMapper inventoryMapper;
    @Mock private SkuCatalogMapper skuCatalogMapper;
    @Mock private JiangyiSkuJiangyiLinkMapper linkMapper;
    @Mock private DeviceSkuPriceMapper priceMapper;
    @Mock private MerchantSkuPricingService pricingService;
    @Mock private AdminAuditService auditService;
    @Mock private OpsExceptionService opsExceptionService;

    private JiangyiRestockService service() {
        return new JiangyiRestockService(restockClient, deviceDirectory, inventoryMapper,
                skuCatalogMapper, linkMapper, priceMapper, pricingService, auditService, opsExceptionService);
    }

    private JiangyiDevice device() {
        JiangyiDevice d = new JiangyiDevice();
        d.setDeviceId(DEVICE);
        d.setIdentifier(IDENT);
        return d;
    }

    private JiangyiSkuJiangyiLink link(String barCode) {
        JiangyiSkuJiangyiLink l = new JiangyiSkuJiangyiLink();
        l.setSkuId("100013");
        l.setBarCode(barCode);
        l.setSyncStatus("BOUND");
        l.setJiangyiState("READY");
        return l;
    }

    @Test
    void preview_skipsSkuWithoutBoundBarCode() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setSkuId("100013");
        inv.setQuantity(3);
        when(inventoryMapper.findByIdDeviceId(DEVICE)).thenReturn(List.of(inv));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("100013");
        sku.setSkuName("雪碧");
        when(skuCatalogMapper.selectById("100013")).thenReturn(sku);
        when(linkMapper.listBySku("100013")).thenReturn(List.of());

        JiangyiRestockService.Preview preview = service().preview(DEVICE);

        assertTrue(preview.lines().isEmpty());
        assertEquals(List.of("100013"), preview.skippedSkus());
        assertTrue(preview.skippedReasons().get(0).contains("无挂接/无条码"));
    }

    /** 未就绪（待手机采集等）的挂接同样进跳过并标注原因，不能进上架清单。 */
    @Test
    void preview_skipsNotReadyLinkWithReason() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setSkuId("100013");
        inv.setQuantity(3);
        when(inventoryMapper.findByIdDeviceId(DEVICE)).thenReturn(List.of(inv));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("100013");
        sku.setSkuName("雪碧");
        when(skuCatalogMapper.selectById("100013")).thenReturn(sku);
        JiangyiSkuJiangyiLink notReady = link(BAR);
        notReady.setJiangyiState("NEED_PHONE");
        when(linkMapper.listBySku("100013")).thenReturn(List.of(notReady));

        JiangyiRestockService.Preview preview = service().preview(DEVICE);

        assertTrue(preview.lines().isEmpty());
        assertEquals(List.of("100013"), preview.skippedSkus());
        assertTrue(preview.skippedReasons().get(0).contains("待手机采集"));
    }

    /**
     * 多柜候选摘要：一次批量查询库存/商品/挂接（不逐柜 preview、不逐 SKU 查库、不算价），
     * 同时保持与 preview 相同的目标可上架/跳过原因/可上架行数口径。
     */
    @Test
    void candidatePreviewsBatchesQueriesAndMirrorsPreviewVerdicts() {
        DeviceSkuInventory a13 = new DeviceSkuInventory();
        a13.setDeviceId("D-A"); a13.setSkuId("100013"); a13.setQuantity(3);
        DeviceSkuInventory a14 = new DeviceSkuInventory();
        a14.setDeviceId("D-A"); a14.setSkuId("100014"); a14.setQuantity(1);
        DeviceSkuInventory b13 = new DeviceSkuInventory();
        b13.setDeviceId("D-B"); b13.setSkuId("100013"); b13.setQuantity(2);
        when(inventoryMapper.findByIdDeviceIdIn(List.of("D-A", "D-B")))
                .thenReturn(List.of(a13, a14, b13));

        SkuCatalog sku13 = new SkuCatalog();
        sku13.setSkuId("100013"); sku13.setSkuName("雪碧"); sku13.setPriceCents(350);
        SkuCatalog sku14 = new SkuCatalog();
        sku14.setSkuId("100014"); sku14.setSkuName("冰红茶"); sku14.setPriceCents(350);
        when(skuCatalogMapper.findBySkuIds(any())).thenReturn(List.of(sku13, sku14));

        JiangyiSkuJiangyiLink ready13 = link(BAR);
        JiangyiSkuJiangyiLink notReady14 = link(BAR);
        notReady14.setSkuId("100014");
        notReady14.setJiangyiState("NEED_PHONE");
        when(linkMapper.listBySkus(any())).thenReturn(List.of(ready13, notReady14));
        when(priceMapper.findByIdDeviceIdIn(List.of("D-A", "D-B"))).thenReturn(List.of());

        Map<String, JiangyiRestockService.CandidatePreview> result =
                service().candidatePreviews(List.of("D-A", "D-B"), "100014");

        var da = result.get("D-A");
        assertFalse(da.containsTarget());
        assertEquals(1, da.lineCount(), "100013 可上架计入行数，100014 未就绪跳过");
        assertEquals("待手机采集，暂不可上架", da.skipReason());
        assertEquals(1, da.skippedItems().size());
        assertEquals("冰红茶", da.skippedItems().get(0).skuName());
        assertEquals("待手机采集，暂不可上架", da.skippedItems().get(0).reason());
        var db = result.get("D-B");
        assertFalse(db.containsTarget());
        assertEquals(1, db.lineCount());
        assertTrue(db.skippedItems().isEmpty(), "D-B 仅含可上架的 100013，无跳过行");
        assertEquals("该柜库存清单没有它的可上架行（未挂接/未就绪）", db.skipReason());

        verify(inventoryMapper).findByIdDeviceIdIn(List.of("D-A", "D-B"));
        verify(skuCatalogMapper).findBySkuIds(any());
        verify(linkMapper).listBySkus(any());
        verify(priceMapper).findByIdDeviceIdIn(List.of("D-A", "D-B"));
        verify(skuCatalogMapper, never()).selectById(anyString());
        verify(linkMapper, never()).listBySku(anyString());
        verify(pricingService, never()).loadPromoPolicy();
        verify(pricingService, never()).resolveUnitPriceCents(anyString(), any(SkuCatalog.class), any());
    }

    /** 候选摘要必须提前发现「0 元行」，否则界面显示可上架、提交才被 submit 拒绝。 */
    @Test
    void candidatePreviews_marksCabinetIneligibleWhenLinePriceIsNonPositive() {
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId("D-C"); inv.setSkuId("100099"); inv.setQuantity(2);
        when(inventoryMapper.findByIdDeviceIdIn(List.of("D-C"))).thenReturn(List.of(inv));

        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("100099"); sku.setSkuName("零价商品"); sku.setPriceCents(0);
        when(skuCatalogMapper.findBySkuIds(any())).thenReturn(List.of(sku));

        JiangyiSkuJiangyiLink ready = link(BAR);
        ready.setSkuId("100099");
        when(linkMapper.listBySkus(any())).thenReturn(List.of(ready));
        when(priceMapper.findByIdDeviceIdIn(List.of("D-C"))).thenReturn(List.of());

        PricingPromoPolicy policy = new PricingPromoPolicy(false, 0, 0, 0, false, 0, 0);
        when(pricingService.loadPromoPolicy()).thenReturn(policy);
        when(pricingService.resolveUnitPriceCents(eq("D-C"), eq(sku), eq(policy))).thenReturn(0);

        Map<String, JiangyiRestockService.CandidatePreview> result =
                service().candidatePreviews(List.of("D-C"), "100099");

        var dc = result.get("D-C");
        assertFalse(dc.containsTarget(), "0 元行会被 submit 拒绝，候选必须标为不可上架");
        assertTrue(dc.skipReason().contains("未配置售价"));
        verify(pricingService).loadPromoPolicy();
        verify(pricingService).resolveUnitPriceCents("D-C", sku, policy);
    }

    /** READY（免采集）同样可以直接进上架清单。 */
    @Test
    void preview_includesReadyLink() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setSkuId("100013");
        inv.setQuantity(3);
        when(inventoryMapper.findByIdDeviceId(DEVICE)).thenReturn(List.of(inv));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("100013");
        sku.setSkuName("雪碧");
        when(skuCatalogMapper.selectById("100013")).thenReturn(sku);
        when(linkMapper.listBySku("100013")).thenReturn(List.of(link(BAR)));
        when(pricingService.resolveUnitPriceCents(eq(DEVICE), any(SkuCatalog.class), any()))
                .thenReturn(350);

        JiangyiRestockService.Preview preview = service().preview(DEVICE);

        assertEquals(1, preview.lines().size());
        assertEquals(BAR, preview.lines().get(0).barCode());
        assertTrue(preview.skippedSkus().isEmpty());
        assertTrue(preview.skippedReasons().isEmpty());
    }

    /**
     * 2026-11-10 实测回归：我方 7.6 新建（CREATED）的商品审核通过后同样要上架——
     * 预览若只收 BOUND，冰红茶 41175 永远进不了 7.11 清单，柜内采集永远 onShelf=false。
     */
    @Test
    void preview_includesSelfCreatedLink() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setSkuId("100014");
        inv.setQuantity(2);
        when(inventoryMapper.findByIdDeviceId(DEVICE)).thenReturn(List.of(inv));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("100014");
        sku.setSkuName("冰红茶");
        when(skuCatalogMapper.selectById("100014")).thenReturn(sku);
        JiangyiSkuJiangyiLink created = new JiangyiSkuJiangyiLink();
        created.setSkuId("100014");
        created.setBarCode("6921294307016");
        created.setSyncStatus("CREATED");
        created.setJiangyiState("CABINET_PENDING");
        when(linkMapper.listBySku("100014")).thenReturn(List.of(created));
        when(pricingService.resolveUnitPriceCents(eq(DEVICE), any(SkuCatalog.class), any()))
                .thenReturn(350);

        JiangyiRestockService.Preview preview = service().preview(DEVICE);

        assertEquals(1, preview.lines().size());
        assertEquals("100014", preview.lines().get(0).skuId());
        assertEquals("6921294307016", preview.lines().get(0).barCode());
        assertEquals(2, preview.lines().get(0).stockNum());
        assertTrue(preview.skippedSkus().isEmpty());
    }

    @Test
    void submit_withoutConfirmDelistIs409() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service().submit(1L, DEVICE, new JiangyiRestockService.SubmitCommand(
                        1, List.of(new JiangyiRestockService.SubmitLine(BAR, 3, 350)), false)));
        assertEquals(409, ex.getStatusCode().value());
        verify(restockClient, never()).submitRestock(any());
    }

    @Test
    void submit_emptyLinesIs409() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service().submit(1L, DEVICE, new JiangyiRestockService.SubmitCommand(1, List.of(), true)));
        assertEquals(409, ex.getStatusCode().value());
    }

    @Test
    void submit_unlinkedBarCodeIs409() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        when(linkMapper.byBarCode(BAR)).thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service().submit(1L, DEVICE, new JiangyiRestockService.SubmitCommand(
                        1, List.of(new JiangyiRestockService.SubmitLine(BAR, 3, 350)), true)));
        assertEquals(409, ex.getStatusCode().value());
        verify(restockClient, never()).submitRestock(any());
    }

    /** 条码已挂接但商品状态未就绪（待手机采集）→ 提交 409，不打厂商接口。 */
    @Test
    void submit_notReadyLinkIs409() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        JiangyiSkuJiangyiLink notReady = link(BAR);
        notReady.setJiangyiState("NEED_PHONE");
        when(linkMapper.byBarCode(BAR)).thenReturn(Optional.of(notReady));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service().submit(1L, DEVICE, new JiangyiRestockService.SubmitCommand(
                        1, List.of(new JiangyiRestockService.SubmitLine(BAR, 3, 350)), true)));
        assertEquals(409, ex.getStatusCode().value());
        assertTrue(ex.getReason() != null && ex.getReason().contains("待手机采集"));
        verify(restockClient, never()).submitRestock(any());
    }

    @Test
    void submit_usesBarCodeAndReturnsProgressAndAudits() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        when(linkMapper.byBarCode(BAR)).thenReturn(Optional.of(link(BAR)));
        when(restockClient.submitRestock(any())).thenReturn(new RestockSubmitResult("H-1", List.of()));
        when(restockClient.restockProgress(IDENT, "H-1"))
                .thenReturn(new RestockProgress(true, "APPLIED", 1, 1, List.of(), List.of()));

        JiangyiRestockService.SubmitResult result = service().submit(1L, DEVICE,
                new JiangyiRestockService.SubmitCommand(1,
                        List.of(new JiangyiRestockService.SubmitLine(BAR, 3, 350)), true));

        ArgumentCaptor<RestockSubmitCommand> captor = ArgumentCaptor.forClass(RestockSubmitCommand.class);
        verify(restockClient).submitRestock(captor.capture());
        assertEquals(IDENT, captor.getValue().deviceIdentifier());
        assertEquals(1, captor.getValue().floorNum());
        assertEquals(BAR, captor.getValue().products().get(0).barCode());
        assertEquals(null, captor.getValue().products().get(0).productId());
        assertEquals(350, captor.getValue().products().get(0).salePriceCents());
        assertEquals("H-1", result.historyNo());
        assertTrue(result.progress().ready());
        verify(auditService).appendLog(eq(1L), eq("JIANGYI_RESTOCK_SUBMIT"), eq("JIANGYI_DEVICE"),
                eq(DEVICE), anyString());
    }

    @Test
    void submit_requestIdStableForSameContentAndChangesWithContent() {
        when(deviceDirectory.findDevice(DEVICE)).thenReturn(device());
        when(linkMapper.byBarCode(BAR)).thenReturn(Optional.of(link(BAR)));
        when(restockClient.submitRestock(any())).thenReturn(new RestockSubmitResult("H", List.of()));
        when(restockClient.restockProgress(eq(IDENT), anyString()))
                .thenReturn(new RestockProgress(false, "BUILDING", 1, 0, List.of(), List.of()));

        service().submit(1L, DEVICE, new JiangyiRestockService.SubmitCommand(
                1, List.of(new JiangyiRestockService.SubmitLine(BAR, 3, 350)), true));
        service().submit(1L, DEVICE, new JiangyiRestockService.SubmitCommand(
                1, List.of(new JiangyiRestockService.SubmitLine(BAR, 3, 350)), true));
        service().submit(1L, DEVICE, new JiangyiRestockService.SubmitCommand(
                1, List.of(new JiangyiRestockService.SubmitLine(BAR, 4, 350)), true));

        ArgumentCaptor<RestockSubmitCommand> captor = ArgumentCaptor.forClass(RestockSubmitCommand.class);
        verify(restockClient, org.mockito.Mockito.times(3)).submitRestock(captor.capture());
        List<RestockSubmitCommand> cmds = captor.getAllValues();
        assertEquals(cmds.get(0).requestId(), cmds.get(1).requestId(), "同内容重试必须同号");
        assertNotEquals(cmds.get(0).requestId(), cmds.get(2).requestId(), "内容变化必须换号");
        assertTrue(cmds.get(0).requestId().length() <= 64);
    }
}