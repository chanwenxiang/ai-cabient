package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsPrepOrderBatchResultDto;
import com.aicabinet.common.dto.OpsPrepOrderBatchUpdateRequest;
import com.aicabinet.common.dto.OpsPrepOrderDetailDto;
import com.aicabinet.common.dto.OpsPrepOrderDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.PrepOrder;
import com.aicabinet.trade.domain.PrepOrderItem;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OpsPrepOrderRow;
import com.aicabinet.trade.mapper.PrepOrderItemMapper;
import com.aicabinet.trade.mapper.PrepOrderMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsPrepOrderAdminServiceTest {

    static {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PrepOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PrepOrderItem.class);
    }

    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock PrepOrderMapper prepOrderMapper;
    @Mock PrepOrderItemMapper prepOrderItemMapper;
    @Mock DeviceInfoMapper deviceInfoMapper;
    @Mock MerchantMapper merchantMapper;
    @Mock SkuCatalogMapper skuCatalogMapper;
    @Mock AdminAuditService auditService;

    private OpsPrepOrderAdminService service;

    @BeforeEach
    void setUp() {
        service = new OpsPrepOrderAdminService(permissionService, merchantScopeService,
                prepOrderMapper, prepOrderItemMapper, deviceInfoMapper, merchantMapper,
                skuCatalogMapper, auditService);
    }

    @Test
    void list_emptyScope_returnsEmptyWithoutQuery() {
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of());
        PageResult<OpsPrepOrderDto> res = service.list(1L, "DRAFT", "DT", 0, 20);
        assertEquals(0, res.total());
        assertTrue(res.items().isEmpty());
        verify(prepOrderMapper, never()).searchOpsPage(any(), any(), any(), any());
    }

    @Test
    void list_passesNormalizedStatusKeywordAndScope() {
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        OpsPrepOrderRow row = new OpsPrepOrderRow();
        row.setPrepOrderId(9L);
        row.setDeviceId("D1");
        row.setDeviceName("柜1");
        row.setMerchantId("M1");
        row.setMerchantName("商户1");
        row.setStatus("DRAFT");
        row.setItemCount(2);
        row.setSuggestUnits(5);
        row.setConfirmUnits(4);
        Page<OpsPrepOrderRow> page = new Page<>(1, 20);
        page.setRecords(List.of(row));
        page.setTotal(1);
        when(prepOrderMapper.searchOpsPage(any(), eq(Set.of("D1")), eq("DRAFT"), eq("%DT\\%\\_%")))
                .thenReturn(page);

        PageResult<OpsPrepOrderDto> res = service.list(1L, " draft ", "DT%_", 0, 20);
        assertEquals(1, res.total());
        assertEquals(9L, res.items().get(0).prepOrderId());
        assertEquals(2, res.items().get(0).itemCount());
    }

    @Test
    void list_invalidStatus_throws400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.list(1L, "UNKNOWN", null, 0, 20));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void detail_outOfScope_throws403() {
        PrepOrder order = order(5L, "D-OTHER", PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.selectById(5L)).thenReturn(order);
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.detail(1L, 5L));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void detail_returnsItemsWithCatalogFallback() {
        PrepOrder order = order(5L, "D1", PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.selectById(5L)).thenReturn(order);
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(null);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("D1");
        device.setDeviceName("柜1");
        device.setAddress("某地址");
        device.setMerchantId("M1");
        when(deviceInfoMapper.selectById("D1")).thenReturn(device);
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M1");
        merchant.setMerchantName("商户1");
        when(merchantMapper.selectById("M1")).thenReturn(merchant);
        PrepOrderItem item = new PrepOrderItem();
        item.setItemId(11L);
        item.setPrepOrderId(5L);
        item.setSkuId("SKU1");
        item.setSuggestQty(3);
        item.setConfirmQty(2);
        item.setCapacity(8);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of(item));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        sku.setSkuName("可乐");
        sku.setBarcode("690");
        when(skuCatalogMapper.selectBatchIds(anyCollection())).thenReturn(List.of(sku));

        OpsPrepOrderDetailDto detail = service.detail(1L, 5L);
        assertEquals("柜1", detail.deviceName());
        assertEquals("商户1", detail.merchantName());
        assertEquals(1, detail.items().size());
        assertEquals("可乐", detail.items().get(0).skuName());
        assertEquals(3, detail.suggestUnits());
        assertEquals(2, detail.confirmUnits());
    }

    @Test
    void batchUpdate_nonDraft_returnsPerOrderFailureWithoutWriting() {
        PrepOrder locked = order(7L, "D1", PrepOrder.STATUS_LOCKED);
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        when(prepOrderMapper.findByIdForUpdate(7L)).thenReturn(Optional.of(locked));
        OpsPrepOrderBatchResultDto res = service.batchUpdateItems(1L,
                new OpsPrepOrderBatchUpdateRequest(List.of(7L), "SET_CONFIRM_QTY", List.of("SKU1"), 3));
        assertEquals(0, res.updatedOrders());
        assertFalse(res.results().get(0).ok());
        verify(prepOrderItemMapper, never()).updateById(any());
        verify(auditService).appendLog(eq(1L), eq("OPS_PREP_ORDER_BATCH_UPDATE"), eq("PREP_ORDER"),
                anyString(), anyString());
    }

    @Test
    void batchUpdate_removeLastSku_rejectedKeepsItems() {
        PrepOrder draft = order(8L, "D1", PrepOrder.STATUS_DRAFT);
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        when(prepOrderMapper.findByIdForUpdate(8L)).thenReturn(Optional.of(draft));
        PrepOrderItem only = new PrepOrderItem();
        only.setItemId(21L);
        only.setPrepOrderId(8L);
        only.setSkuId("SKU1");
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of(only));
        OpsPrepOrderBatchResultDto res = service.batchUpdateItems(1L,
                new OpsPrepOrderBatchUpdateRequest(List.of(8L), "REMOVE", List.of("SKU1"), null));
        assertFalse(res.results().get(0).ok());
        verify(prepOrderItemMapper, never()).deleteById(any(java.io.Serializable.class));
    }

    @Test
    void batchUpdate_setConfirmQty_updatesAndAudits() {
        PrepOrder draft = order(8L, "D1", PrepOrder.STATUS_DRAFT);
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        when(prepOrderMapper.findByIdForUpdate(8L)).thenReturn(Optional.of(draft));
        PrepOrderItem i1 = new PrepOrderItem();
        i1.setItemId(21L);
        i1.setPrepOrderId(8L);
        i1.setSkuId("SKU1");
        i1.setConfirmQty(1);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of(i1));
        OpsPrepOrderBatchResultDto res = service.batchUpdateItems(1L,
                new OpsPrepOrderBatchUpdateRequest(List.of(8L), "set_confirm_qty", List.of("SKU1"), 5));
        assertEquals(1, res.updatedOrders());
        assertEquals(1, res.updatedItems());
        assertEquals(5, i1.getConfirmQty());
        verify(prepOrderItemMapper).updateById(i1);
    }

    @Test
    void batchUpdate_outOfScope_throws403() {
        PrepOrder other = order(9L, "D-OTHER", PrepOrder.STATUS_DRAFT);
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        when(prepOrderMapper.findByIdForUpdate(9L)).thenReturn(Optional.of(other));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.batchUpdateItems(1L,
                        new OpsPrepOrderBatchUpdateRequest(List.of(9L), "REMOVE", List.of("SKU1"), null)));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void batchUpdate_invalidConfirmQty_throws400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.batchUpdateItems(1L,
                        new OpsPrepOrderBatchUpdateRequest(List.of(1L), "SET_CONFIRM_QTY",
                                List.of("SKU1"), 1001)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void export_overCap_throws400Honest() {
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        Page<OpsPrepOrderRow> page = new Page<>(1, 5001);
        page.setRecords(List.of());
        page.setTotal(5001);
        when(prepOrderMapper.searchOpsPage(any(), eq(Set.of("D1")), eq("DRAFT"), eq("%kw%")))
                .thenReturn(page);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportCsv(1L, "DRAFT", "kw"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void export_sameFilterAndEscapesCsv() {
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(Set.of("D1"));
        OpsPrepOrderRow row = new OpsPrepOrderRow();
        row.setPrepOrderId(1L);
        row.setDeviceId("D1");
        row.setDeviceName("=cmd");
        row.setStatus("DRAFT");
        row.setGeneratedAt(Instant.parse("2026-12-31T02:00:00Z"));
        Page<OpsPrepOrderRow> page = new Page<>(1, 5001);
        page.setRecords(List.of(row));
        page.setTotal(1);
        when(prepOrderMapper.searchOpsPage(any(), eq(Set.of("D1")), eq("DRAFT"), eq("%kw%")))
                .thenReturn(page);
        byte[] csv = service.exportCsv(1L, "DRAFT", "kw");
        String text = new String(csv, StandardCharsets.UTF_8);
        assertTrue(text.contains("'=cmd"));
        assertTrue(text.contains("2026-12-31 10:00:00"));
        ArgumentCaptor<Page<OpsPrepOrderRow>> cap = ArgumentCaptor.forClass(Page.class);
        verify(prepOrderMapper).searchOpsPage(cap.capture(), eq(Set.of("D1")), eq("DRAFT"), eq("%kw%"));
        assertEquals(5001L, cap.getValue().getSize());
        // 导出必留痕（谁/什么筛选/多少行）
        org.mockito.Mockito.verify(auditService).appendLog(
                eq(1L), eq("OPS_PREP_ORDER_EXPORT"), eq("PREP_ORDER"), eq("DRAFT"),
                org.mockito.ArgumentMatchers.contains("rows=1"));
    }

    private static PrepOrder order(Long id, String deviceId, String status) {
        PrepOrder o = new PrepOrder();
        o.setPrepOrderId(id);
        o.setDeviceId(deviceId);
        o.setStatus(status);
        o.setGeneratedAt(Instant.now());
        return o;
    }
}
