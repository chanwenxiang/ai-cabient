package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CouponDto;
import com.aicabinet.common.dto.CreateWarehouseTransferRequest;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.ReplenishmentTaskLine;
import com.aicabinet.trade.domain.WarehouseTransferLine;
import com.aicabinet.trade.domain.WarehouseTransferOrder;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import com.aicabinet.trade.mapper.PointsRedeemItemMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseTransferLineMapper;
import com.aicabinet.trade.mapper.WarehouseTransferOrderMapper;
import com.aicabinet.trade.recognition.RecognizedItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第10轮批次1守卫测试：调拨负数量/效期、退款回补无证据、积分行锁后复检、补货效期伪造。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Round10Batch1GuardTest {

    @Mock private WarehouseTransferOrderMapper transferOrderMapper;
    @Mock private WarehouseTransferLineMapper transferLineMapper;
    @Mock private WarehouseMapper warehouseMapper;
    @Mock private WarehouseService warehouseService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;

    private WarehouseTransferService transferService() {
        WarehouseTransferService service = new WarehouseTransferService(
                transferOrderMapper, transferLineMapper, warehouseMapper, warehouseService,
                permissionService, auditService, distributedLockService,
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.WarehouseMovementMapper.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.InventoryWriteOffMapper.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.SkuCatalogMapper.class), null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        return service;
    }

    @Test
    void transferCreate_negativeQuantity_rejectedBeforeInsert() {
        when(warehouseMapper.findById(anyString()))
                .thenReturn(Optional.of(new com.aicabinet.trade.domain.Warehouse()));
        var request = new CreateWarehouseTransferRequest("WH-A", "WH-B", null, List.of(
                new CreateWarehouseTransferRequest.Line("SKU-1", "B1",
                        LocalDate.now().plusDays(30), 1L, -10)));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> transferService().create(9L, request));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(transferOrderMapper, never()).insert(any(WarehouseTransferOrder.class));
        verify(warehouseService, never()).binStockChange(any());
    }

    @Test
    void transferCreate_expiryMismatchWithSourceBatch_rejected() {
        when(warehouseMapper.findById(anyString()))
                .thenReturn(Optional.of(new com.aicabinet.trade.domain.Warehouse()));
        when(warehouseService.requireWarehouseLotDates("WH-A", "SKU-1", "B1"))
                .thenReturn(new WarehouseService.LotSpec("SKU-1", "B1", null,
                        LocalDate.now().plusDays(5)));
        var request = new CreateWarehouseTransferRequest("WH-A", "WH-B", null, List.of(
                new CreateWarehouseTransferRequest.Line("SKU-1", "B1",
                        LocalDate.now().plusDays(365), 1L, 10)));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> transferService().create(9L, request));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(transferOrderMapper, never()).insert(any(WarehouseTransferOrder.class));
    }

    @Test
    void transferShip_negativeQuantityLine_rejectedWithoutDeduct() {
        WarehouseTransferOrder order = new WarehouseTransferOrder();
        order.setTransferId(55L);
        order.setFromWarehouseId("WH-A");
        order.setToWarehouseId("WH-B");
        order.setStatus("DRAFT");
        WarehouseTransferLine line = new WarehouseTransferLine();
        line.setLineId(1L);
        line.setSkuId("SKU-1");
        line.setBatchNo("B1");
        line.setExpiryDate(LocalDate.now().plusDays(30));
        line.setQuantity(-10);
        line.setFromBinId(1L);
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(transferOrderMapper.findByIdForUpdate(55L)).thenReturn(Optional.of(order));
        when(transferLineMapper.findByTransferId(55L)).thenReturn(List.of(line));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> transferService().ship(9L, 55L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(warehouseService, never()).binStockChange(any());
    }

    @Test
    void refundRestore_withoutDeductionEvidence_doesNotCreateStock() {
        DeviceSkuInventoryMapper inventoryRepository =
                org.mockito.Mockito.mock(DeviceSkuInventoryMapper.class);
        InventoryLotService lotService = org.mockito.Mockito.mock(InventoryLotService.class);
        OpsExceptionService opsExceptionService =
                org.mockito.Mockito.mock(OpsExceptionService.class);
        InventoryService service = new InventoryService(inventoryRepository, lotService,
                org.mockito.Mockito.mock(DeviceSlotService.class),
                org.mockito.Mockito.mock(DeviceValidationService.class),
                distributedLockService, null, opsExceptionService);
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(lotService.restoreFromDeductedBatches(anyString(), anyString(), any(),
                org.mockito.ArgumentMatchers.anyInt(), anyString()))
                .thenReturn(InventoryLotService.RestoreOutcome.notHandled());

        service.restoreForOrder("DEV-1", List.of(new RecognizedItem("SKU-1", 5, 1f)),
                Map.of("SKU-1", "B1"), "ORDER-1");

        verify(lotService, never()).restoreToBatch(anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(), anyString(), any());
        verify(inventoryRepository, never()).upsertIncreaseQuantity(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt());
        verify(opsExceptionService).reportIndependent(anyString(), anyString(), any(),
                anyString(), anyString(), anyString());
    }

    @Test
    void pointsRedeem_recheckAfterMemberRowLock_preventsDoubleDeduct() {
        MemberService memberService = org.mockito.Mockito.mock(MemberService.class);
        MemberMapper memberRepository = org.mockito.Mockito.mock(MemberMapper.class);
        CouponService couponService = org.mockito.Mockito.mock(CouponService.class);
        PointsRedeemItemMapper redeemItemRepository =
                org.mockito.Mockito.mock(PointsRedeemItemMapper.class);
        PointsRedeemService service = new PointsRedeemService(memberService, memberRepository,
                org.mockito.Mockito.mock(MemberPointsLogMapper.class), redeemItemRepository,
                couponService,
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.CouponDefinitionMapper.class),
                distributedLockService, auditService);
        Member member = new Member();
        member.setMemberId(10L);
        member.setAvailablePoints(500);
        CouponDto existing = new CouponDto(77L, "券", "AMOUNT_OFF", 500, 0,
                "UNUSED", null, null, null, "CODE");
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        // 预检未命中、行锁后复检命中（并发第一笔已提交）
        when(couponService.findIssuedBySourceRef(100L, "REDEEM:1:abcdefgh12345678"))
                .thenReturn(Optional.empty(), Optional.of(existing));
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));

        CouponDto result = service.redeem(100L, 1L, "abcdefgh12345678");

        assertEquals(77L, result.couponId());
        assertEquals(500, member.getAvailablePoints());
        verify(redeemItemRepository, never()).tryClaimStock(anyLong());
        verify(memberRepository, never()).save(any());
    }

    @Test
    void replenishmentLine_missingExpiry_rejectedInsteadOfFabricating() {
        InventoryLotService lotService = new InventoryLotService(
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.DeviceSkuLotMapper.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.InventoryMovementMapper.class),
                org.mockito.Mockito.mock(DeviceSkuInventoryMapper.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.SkuCatalogMapper.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.PullOffTaskMapper.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.DeviceSlotMapper.class),
                distributedLockService, null);
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        ReplenishmentTaskLine line = new ReplenishmentTaskLine();
        line.setLineType("RESTOCK");
        line.setSkuId("SKU-1");
        line.setBatchNo("B1");
        line.setQuantity(3);
        line.setExpiryDate(null);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> lotService.applyReplenishmentLine("DEV-1", line, 9L, "REF-1"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }
}
