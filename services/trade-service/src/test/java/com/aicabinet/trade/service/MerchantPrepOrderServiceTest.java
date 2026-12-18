package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantPrepOrderDetailDto;
import com.aicabinet.common.dto.MerchantPrepOrderDto;
import com.aicabinet.common.dto.MerchantPrepOrderItemUpdate;
import com.aicabinet.common.dto.MerchantPrepOrderSaveRequest;
import com.aicabinet.common.dto.MerchantPrepSummaryDto;
import com.aicabinet.common.dto.MerchantPrepSummaryItemDto;
import com.aicabinet.common.dto.MerchantPrepPreviewGroupDto;
import com.aicabinet.common.dto.MerchantPrepPreviewItemDto;
import com.aicabinet.common.dto.ReplenishmentTaskDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.PrepOrder;
import com.aicabinet.trade.domain.PrepOrderItem;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.PrepOrderItemMapper;
import com.aicabinet.trade.mapper.PrepOrderMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantPrepOrderServiceTest {

    static {
        // 纯 Mockito 环境无 Spring 上下文：LambdaQueryWrapper 解析列名需先注册 TableInfo 缓存，
        // 否则测试顺序变化（如未先跑带 MyBatis 扫描的测试）会报 can not find lambda cache。
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PrepOrder.class);
    }

    @Mock PermissionService permissionService;
    @Mock MerchantPortalGuard merchantPortalGuard;
    @Mock MerchantScopeService merchantScopeService;
    @Mock MerchantFeaturePackService merchantFeaturePackService;
    @Mock PrepOrderMapper prepOrderMapper;
    @Mock PrepOrderItemMapper prepOrderItemMapper;
    @Mock DeviceInfoMapper deviceRepository;
    @Mock SkuCatalogMapper skuCatalogMapper;
    @Mock DeviceSkuInventoryMapper inventoryRepository;
    @Mock MerchantReplenishmentService merchantReplenishmentService;
    @Mock AdminAuditService auditService;

    private MerchantPrepOrderService service;

    @BeforeEach
    void setUp() {
        service = new MerchantPrepOrderService(
                permissionService, merchantPortalGuard, merchantScopeService, merchantFeaturePackService,
                prepOrderMapper, prepOrderItemMapper, deviceRepository, skuCatalogMapper,
                inventoryRepository, merchantReplenishmentService, auditService);
    }

    private DeviceInfo device(String id) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(id);
        d.setDeviceName("将邑测试机");
        d.setMerchantId("M-1");
        return d;
    }

    @Test
    void generate_whenNoDraft_insertsOrderAndItemsFromPreview() {
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        when(prepOrderMapper.selectList(any())).thenReturn(List.of());
        // 2026-12-15 技术债：generate 只取单柜预览，不得再跑全量 prepPreview
        when(merchantReplenishmentService.prepPreviewForDevice(9L, "EG-1", true)).thenReturn(
                new MerchantPrepPreviewGroupDto("EG-1", "将邑测试机", null, List.of(
                        new MerchantPrepPreviewItemDto("100013", "雪碧", null, "罐", 24, 2, 4, 0, 3))));
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));
        org.mockito.Mockito.doAnswer(inv -> {
            PrepOrder o = inv.getArgument(0);
            o.setPrepOrderId(77L);
            return 1;
        }).when(prepOrderMapper).insertDraftIfAbsent(any(PrepOrder.class));
        when(inventoryRepository.findByIdDeviceId("EG-1")).thenReturn(List.of());
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());

        MerchantPrepOrderDetailDto out = service.generate(9L, "EG-1");

        assertEquals(77L, out.prepOrderId());
        assertEquals(PrepOrder.STATUS_DRAFT, out.status());
        assertEquals("EG-1", out.deviceId());
        verify(prepOrderItemMapper, times(1)).insert(any(PrepOrderItem.class));
        verify(auditService).appendLog(eq(9L), eq("MERCHANT_PREP_ORDER_GENERATE"), anyString(),
                eq("77"), anyString());
        verify(merchantReplenishmentService, never()).prepPreview(any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void generate_whenDraftExists_returnsExistingWithoutInserting() {
        PrepOrder existing = new PrepOrder();
        existing.setPrepOrderId(88L);
        existing.setDeviceId("EG-1");
        existing.setStatus(PrepOrder.STATUS_DRAFT);
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        when(prepOrderMapper.selectList(any())).thenReturn(List.of(existing));
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));

        MerchantPrepOrderDetailDto out = service.generate(9L, "EG-1");

        assertEquals(88L, out.prepOrderId());
        verify(prepOrderMapper, never()).insertDraftIfAbsent(any(PrepOrder.class));
        verify(merchantReplenishmentService, never()).prepPreview(any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(merchantReplenishmentService, never()).prepPreviewForDevice(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    /**
     * 🔴 2026-12-15 审查修复：并发「一键生成」撞部分唯一索引时，写入走 ON CONFLICT DO NOTHING
     * （返回 0、不抛异常），随后在同一事务里回读并发方落下的那张。
     *
     * <p>原实现是普通 insert + catch DuplicateKeyException 后回读——PostgreSQL 里唯一键冲突会把
     * 当前事务打成 aborted（25P02），同事务内随后的查询必然失败，商户看到的是服务端错误。</p>
     */
    @Test
    void generate_whenInsertSkippedByConflict_returnsRacedDraft() {
        PrepOrder raced = new PrepOrder();
        raced.setPrepOrderId(88L);
        raced.setDeviceId("EG-1");
        raced.setStatus(PrepOrder.STATUS_DRAFT);
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        // 第一次查不到待锁定单据；插入被并发方抢先（返回 0）；回读拿到对方落的那张
        when(prepOrderMapper.selectList(any())).thenReturn(List.of(), List.of(raced));
        when(merchantReplenishmentService.prepPreviewForDevice(9L, "EG-1", true)).thenReturn(
                new MerchantPrepPreviewGroupDto("EG-1", "将邑测试机", null, List.of(
                        new MerchantPrepPreviewItemDto("100013", "雪碧", null, "罐", 24, 2, 4, 0, 3))));
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));
        when(prepOrderMapper.insertDraftIfAbsent(any(PrepOrder.class))).thenReturn(0);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());

        MerchantPrepOrderDetailDto out = service.generate(9L, "EG-1");

        assertEquals(88L, out.prepOrderId());
        verify(prepOrderItemMapper, never()).insert(any(PrepOrderItem.class));
        verify(auditService, never()).appendLog(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void save_isFullReplacement_removesUnlistedAndClampsQty() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        PrepOrderItem a = new PrepOrderItem();
        a.setItemId(1L);
        a.setPrepOrderId(77L);
        a.setSkuId("100013");
        a.setConfirmQty(3);
        PrepOrderItem b = new PrepOrderItem();
        b.setItemId(2L);
        b.setPrepOrderId(77L);
        b.setSkuId("100014");
        b.setConfirmQty(2);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of(a, b));
        when(inventoryRepository.findByIdDeviceId("EG-1")).thenReturn(List.of());
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));

        MerchantPrepOrderDetailDto out = service.save(9L, 77L, new MerchantPrepOrderSaveRequest(List.of(
                new MerchantPrepOrderItemUpdate("100013", 1200, true))));

        assertEquals(1000, a.getConfirmQty(), "确认值按上限钳到 1000，不能把 1200 原样落库");
        assertEquals(true, a.isChecked());
        verify(prepOrderItemMapper).updateById(a);
        verify(prepOrderItemMapper).deleteById(2L);
        assertEquals(77L, out.prepOrderId());
    }

    @Test
    void save_whenNewSkuListed_insertsSnapshotFromCatalogAndLedger() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId("EG-1");
        inv.setSkuId("100015");
        inv.setQuantity(2);
        inv.setCapacity(6);
        inv.setLastRestockQty(4);
        when(inventoryRepository.findByIdDeviceId("EG-1")).thenReturn(List.of(inv));
        SkuCatalog catalog = new SkuCatalog();
        catalog.setSkuId("100015");
        catalog.setSkuName("可乐");
        catalog.setUnit("罐");
        catalog.setPackQty(24);
        // 2026-12-15 技术债：新增行目录走一次批量查询，不再循环单查
        when(skuCatalogMapper.selectBatchIds(any())).thenReturn(List.of(catalog));
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));

        service.save(9L, 77L, new MerchantPrepOrderSaveRequest(List.of(
                new MerchantPrepOrderItemUpdate("100015", 5, false))));

        verify(skuCatalogMapper, times(1)).selectBatchIds(any());
        verify(skuCatalogMapper, never()).selectById(any());
        ArgumentCaptor<PrepOrderItem> captor = ArgumentCaptor.forClass(PrepOrderItem.class);
        verify(prepOrderItemMapper).insert(captor.capture());
        PrepOrderItem inserted = captor.getValue();
        assertEquals("100015", inserted.getSkuId());
        assertEquals(77L, inserted.getPrepOrderId().longValue());
        assertEquals(2, inserted.getCurrentQty(), "当前库存取柜机台账");
        assertEquals(6, inserted.getCapacity(), "容量取柜机台账");
        assertEquals(Integer.valueOf(4), inserted.getLastRestockQty(), "上次配货后取柜机台账");
        assertEquals(0, inserted.getSuggestQty(), "手工加的行没有算法建议值");
        assertEquals("罐", inserted.getUnit(), "单位取商品目录");
        assertEquals(24, inserted.getPackQty(), "箱规取商品目录");
        assertEquals(5, inserted.getConfirmQty(), "确认值按前端提交落库");
        assertFalse(inserted.isChecked());
    }

    @Test
    void save_whenItemsEmpty_rejects() {
        // P2-3：全量语义下空 items = 删光明细；空 DRAFT 会占住「同柜唯一 DRAFT」
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.save(9L, 77L, new MerchantPrepOrderSaveRequest(List.of())));
        assertEquals(400, ex.getStatusCode().value());
        verify(prepOrderItemMapper, never()).deleteById(any(java.io.Serializable.class));
    }

    @Test
    void save_whenNewSkuNotInDeviceInventory_rejects() {
        // P2-2：新增行必须在柜机台账（在售）里，不能凭商品目录塞任意 SKU
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());
        when(inventoryRepository.findByIdDeviceId("EG-1")).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.save(9L, 77L, new MerchantPrepOrderSaveRequest(List.of(
                        new MerchantPrepOrderItemUpdate("999999", 1, false)))));
        assertEquals(400, ex.getStatusCode().value());
        verify(prepOrderItemMapper, never()).insert(any());
    }

    @Test
    void save_whenLocked_rejects() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_LOCKED);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.save(9L, 77L, new MerchantPrepOrderSaveRequest(List.of())));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void lock_createsReplenishmentTaskAndMarksLocked() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        PrepOrderItem a = new PrepOrderItem();
        a.setItemId(1L);
        a.setPrepOrderId(77L);
        a.setSkuId("100013");
        a.setConfirmQty(3);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of(a));
        DeviceSkuInventory shelf = new DeviceSkuInventory();
        shelf.setDeviceId("EG-1");
        shelf.setSkuId("100013");
        shelf.setQuantity(1);
        shelf.setCapacity(9);
        when(inventoryRepository.findByIdDeviceId("EG-1")).thenReturn(List.of(shelf));
        when(merchantReplenishmentService.selfInitiateTask(eq(9L), any())).thenReturn(
                new ReplenishmentTaskDto(9L, null, "EG-1", null, "PENDING", null,
                        null, null, null, null, null, 5L, null, null, null, null, null, null, null));
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));
        when(prepOrderMapper.update(any(), any(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class)))
                .thenReturn(1);

        MerchantPrepOrderDetailDto out = service.lock(9L, 77L);

        assertEquals(PrepOrder.STATUS_LOCKED, out.status());
        assertEquals(9L, out.taskId());
        assertEquals(5L, out.outboundId());
        verify(prepOrderMapper).update(any(),
                any(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class));
        verify(auditService).appendLog(eq(9L), eq("MERCHANT_PREP_ORDER_LOCK"), anyString(),
                eq("77"), anyString());
    }

    @Test
    void lock_whenConfirmedSkuOffShelf_rejects() {
        // 第二轮审查补全：下架商品不能靠旧 DRAFT 锁定出库
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_DRAFT);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        PrepOrderItem offShelfItem = new PrepOrderItem();
        offShelfItem.setItemId(1L);
        offShelfItem.setPrepOrderId(77L);
        offShelfItem.setSkuId("100099");
        offShelfItem.setConfirmQty(2);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of(offShelfItem));
        DeviceSkuInventory other = new DeviceSkuInventory();
        other.setDeviceId("EG-1");
        other.setSkuId("100013");
        when(inventoryRepository.findByIdDeviceId("EG-1")).thenReturn(List.of(other));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.lock(9L, 77L));
        assertEquals(400, ex.getStatusCode().value());
        verify(merchantReplenishmentService, never()).selfInitiateTask(any(), any());
    }

    @Test
    void lock_whenAlreadyLocked_isIdempotent() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_LOCKED);
        order.setTaskId(9L);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));

        service.lock(9L, 77L);

        verify(merchantReplenishmentService, never()).selfInitiateTask(any(), any());
        verify(prepOrderMapper, never()).updateById(any(PrepOrder.class));
    }

    @Test
    void cancel_whenLocked_cancelsTaskThenMarksCancelled() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(77L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_LOCKED);
        order.setTaskId(9L);
        when(prepOrderMapper.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);
        when(merchantReplenishmentService.cancelEmptyTask(9L, 9L)).thenReturn(
                new ReplenishmentTaskDto(9L, null, "EG-1", null, "CANCELLED", null,
                        null, null, null, null, null, null, null, null, null, null, null, null, null));
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());
        when(deviceRepository.findById("EG-1")).thenReturn(java.util.Optional.of(device("EG-1")));
        when(prepOrderMapper.update(any(), any(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class)))
                .thenReturn(1);

        MerchantPrepOrderDetailDto out = service.cancel(9L, 77L);

        assertEquals(PrepOrder.STATUS_CANCELLED, out.status());
        verify(merchantReplenishmentService).cancelEmptyTask(9L, 9L);
    }

    @Test
    void cancel_whenCompleted_conflictsAndDoesNotTouchTask() {
        // V568 终态：已备货完成的单不能撤销（任务与库存已落定），也不能再去 cancelEmptyTask
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(78L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_COMPLETED);
        order.setTaskId(9L);
        when(prepOrderMapper.findByIdForUpdate(78L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);

        ResponseStatusException ex1 =
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.cancel(9L, 78L));
        assertEquals(409, ex1.getStatusCode().value());
        verify(merchantReplenishmentService, never()).cancelEmptyTask(any(), any());
        verify(prepOrderMapper, never()).update(any(), any(
                com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class));
    }

    @Test
    void lock_whenCompleted_conflicts() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(79L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_COMPLETED);
        when(prepOrderMapper.findByIdForUpdate(79L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);

        ResponseStatusException ex =
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.lock(9L, 79L));
        assertEquals(409, ex.getStatusCode().value());
        verify(merchantReplenishmentService, never()).selfInitiateTask(any(), any());
    }

    @Test
    void save_whenCompleted_conflicts() {
        PrepOrder order = new PrepOrder();
        order.setPrepOrderId(80L);
        order.setDeviceId("EG-1");
        order.setStatus(PrepOrder.STATUS_COMPLETED);
        when(prepOrderMapper.findByIdForUpdate(80L)).thenReturn(java.util.Optional.of(order));
        when(merchantScopeService.canAccessDevice(9L, "EG-1")).thenReturn(true);

        ResponseStatusException ex =
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.save(9L, 80L, new MerchantPrepOrderSaveRequest(List.of())));
        assertEquals(409, ex.getStatusCode().value());
    }

    @Test
    void summary_mergesSameSkuAcrossOrdersAndCountsDevices() {
        PrepOrder a = new PrepOrder();
        a.setPrepOrderId(1L);
        a.setDeviceId("EG-1");
        a.setStatus(PrepOrder.STATUS_DRAFT);
        PrepOrder b = new PrepOrder();
        b.setPrepOrderId(2L);
        b.setDeviceId("EG-2");
        b.setStatus(PrepOrder.STATUS_LOCKED);
        when(prepOrderMapper.selectList(any())).thenReturn(List.of(a, b));
        when(merchantScopeService.pushdownDeviceIds(eq(9L), any())).thenReturn(List.of("EG-1", "EG-2"));
        DeviceInfo second = new DeviceInfo();
        second.setDeviceId("EG-2");
        second.setDeviceName("二号机");
        when(deviceRepository.selectBatchIds(any())).thenReturn(List.of(device("EG-1"), second));

        PrepOrderItem i1 = new PrepOrderItem();
        i1.setItemId(11L);
        i1.setPrepOrderId(1L);
        i1.setSkuId("100013");
        i1.setSuggestQty(3);
        i1.setConfirmQty(2);
        i1.setUnit("罐");
        i1.setPackQty(24);
        PrepOrderItem i2 = new PrepOrderItem();
        i2.setItemId(12L);
        i2.setPrepOrderId(2L);
        i2.setSkuId("100013");
        i2.setSuggestQty(1);
        i2.setConfirmQty(4);
        i2.setUnit("罐");
        i2.setPackQty(24);
        PrepOrderItem i3 = new PrepOrderItem();
        i3.setItemId(13L);
        i3.setPrepOrderId(2L);
        i3.setSkuId("100014");
        i3.setSuggestQty(5);
        i3.setConfirmQty(5);
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of(i1, i2, i3));

        SkuCatalog sprite = new SkuCatalog();
        sprite.setSkuId("100013");
        sprite.setSkuName("雪碧");
        sprite.setBarcode("6928804010145");
        SkuCatalog cola = new SkuCatalog();
        cola.setSkuId("100014");
        cola.setSkuName("可乐");
        when(skuCatalogMapper.selectList(any())).thenReturn(List.of(sprite, cola));

        MerchantPrepSummaryDto out = service.summary(9L, null);

        assertEquals(2, out.orderCount());
        assertEquals(2, out.deviceCount(), "两张单分属两台柜");
        assertEquals(2, out.skuCount());
        assertEquals(9, out.suggestUnits());
        assertEquals(11, out.confirmUnits());
        assertEquals("100014", out.items().get(0).skuId(), "行按商品名称排序，可乐在前");
        assertEquals(5, out.items().get(0).confirmQty());
        MerchantPrepSummaryItemDto merged = out.items().get(1);
        assertEquals("100013", merged.skuId());
        assertEquals("雪碧", merged.skuName());
        assertEquals(4, merged.suggestQty(), "跨单建议量相加");
        assertEquals(6, merged.confirmQty(), "跨单确认量相加");
        assertEquals(2, merged.orderCount(), "同一 SKU 出现在两张单");
        assertEquals(List.of("二号机", "将邑测试机"), merged.deviceNames(), "柜机去重后按名称排序");
        assertEquals("罐", merged.unit());
        assertEquals(24, merged.packQty());
        assertEquals("6928804010145", merged.barcode());
    }

    @Test
    void summary_whenNoOrders_returnsZerosWithoutQueryingItems() {
        // 🔴 必须显式 stub 成 null（= 不限范围）：Mockito 对 Collection 返回值默认给**空集合**，
        //    空集合在业务语义里是「范围内没有任何柜机」⇒ 会直接空结果返回，根本走不到明细查询。
        when(merchantScopeService.pushdownDeviceIds(eq(9L), any())).thenReturn(null);
        when(prepOrderMapper.selectList(any())).thenReturn(List.of());

        MerchantPrepSummaryDto out = service.summary(9L, null);

        assertEquals(0, out.orderCount());
        assertEquals(0, out.skuCount());
        assertEquals(0, out.items().size());
        verify(prepOrderItemMapper, never()).selectList(any());
        verify(skuCatalogMapper, never()).selectList(any());
    }

    /**
     * 2026-12-15 审查 P2：带 merchantId 时按所选组织收窄（汇总只有柜名、没有柜号，
     * 前端无法自行重算）。越权组织必须 403，而不是静默返回空汇总。
     */
    @Test
    void summary_withMerchantId_narrowsToOrgDevices() {
        when(merchantScopeService.pushdownDeviceIds(eq(9L), any())).thenReturn(null);
        when(deviceRepository.findByMerchantIdIn(List.of("M-2"))).thenReturn(List.of(device("EG-2")));
        when(prepOrderMapper.selectList(any())).thenReturn(List.of());

        service.summary(9L, "M-2");

        verify(merchantScopeService).requireMerchantAccess(9L, "M-2");
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<PrepOrder>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(prepOrderMapper).selectList(captor.capture());
        String sql = ((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>)
                captor.getValue()).getSqlSegment();
        assertTrue(sql.contains("device_id"), "组织收窄必须下推到 SQL：实际=" + sql);
    }

    @Test
    void summary_withForeignMerchantId_forbidden() {
        when(merchantScopeService.pushdownDeviceIds(eq(9L), any())).thenReturn(null);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该商户"))
                .when(merchantScopeService).requireMerchantAccess(9L, "M-OTHER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.summary(9L, "M-OTHER"));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(prepOrderMapper, never()).selectList(any());
    }

    /**
     * 🔴 2026-12-15 审查修复：列表范围必须下推到查询。
     *
     * <p>原实现「先取全局最新 200 条再在内存里按可访问柜机过滤」，多商户共用时范围账号自己的
     * 备货单会被其他商户的单挤出窗口、整页显示为空。范围内一台柜机都没有时直接空结果。</p>
     */
    @Test
    void list_whenScopeHasNoDevices_returnsEmptyWithoutQuerying() {
        when(merchantScopeService.pushdownDeviceIds(9L, null)).thenReturn(List.of());

        com.aicabinet.common.dto.MerchantPrepOrderListDto out = service.list(9L, null);

        assertEquals(0, out.items().size());
        assertEquals(0, out.total());
        assertFalse(out.truncated());
        verify(prepOrderMapper, never()).selectList(any());
    }

    /**
     * 🔴 2026-12-15 审查 P2-1：窗口截断必须「说实话」。
     *
     * <p>口径：total 走独立 count（不受窗口影响），列表取 limit+1 条判截断，返回时裁回窗口大小。
     * 原实现直接把 limit 200 的结果当全集，页面无从知道还有多少张单没显示。</p>
     */
    @Test
    void list_whenMoreThanWindow_reportsTotalAndTruncated() {
        when(merchantScopeService.pushdownDeviceIds(9L, null)).thenReturn(null);
        when(prepOrderMapper.selectCount(any())).thenReturn(201L);
        when(prepOrderMapper.selectList(any())).thenReturn(orders(201));
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());

        com.aicabinet.common.dto.MerchantPrepOrderListDto out = service.list(9L, null);

        assertEquals(200, out.items().size(), "窗口内最多 200 张");
        assertEquals(201, out.total(), "total 是范围全量，不能被窗口截断");
        assertEquals(true, out.truncated());
    }

    @Test
    void summary_whenMoreThanWindow_marksTruncated() {
        when(merchantScopeService.pushdownDeviceIds(9L, null)).thenReturn(null);
        when(prepOrderMapper.selectList(any())).thenReturn(orders(201));
        when(prepOrderItemMapper.selectList(any())).thenReturn(List.of());

        MerchantPrepSummaryDto out = service.summary(9L, null);

        assertEquals(200, out.orderCount(), "汇总只统计窗口内的单");
        assertEquals(true, out.truncated(), "合计少算必须显式告知页面");
    }

    private List<PrepOrder> orders(int n) {
        List<PrepOrder> out = new java.util.ArrayList<>();
        for (int i = 1; i <= n; i++) {
            PrepOrder o = new PrepOrder();
            o.setPrepOrderId((long) i);
            o.setDeviceId("EG-1");
            o.setStatus(PrepOrder.STATUS_DRAFT);
            out.add(o);
        }
        return out;
    }
}
