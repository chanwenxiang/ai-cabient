package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import com.aicabinet.trade.support.RefundResponsibility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** V605 退款责任方：PLATFORM/VENDOR 不冲商户钱包、进平台成本台账；MERCHANT 存量行为。 */
@ExtendWith(MockitoExtension.class)
class RefundResponsibilitySplitTest {

    static {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                OrderRevenueSplit.class);
    }

    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private MerchantMapper merchantRepository;
    @Mock private WeChatProfitSharingService profitSharingService;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private ProfitSharingReturnCompensationService returnCompensationService;
    @Mock private ProfitSharingReturnAlertService profitSharingAlertService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ProfitSharingReturnLegService returnLegService;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private MerchantSettlementBillAdjustmentService settlementBillAdjustmentService;
    @Mock private OpsAlertDispatcher opsAlertDispatcher;
    @Mock private SystemConfigService systemConfigService;
    @Mock private PlatformRefundCostLedgerService costLedgerService;

    private RevenueSplitService service;

    @BeforeEach
    void setUp() {
        RevenueSplitService selfProxy = mock(RevenueSplitService.class);
        service = new RevenueSplitService(splitRepository, deviceRepository, merchantRepository,
                profitSharingService, merchantWalletService, returnCompensationService,
                profitSharingAlertService, distributedLockService, returnLegService, orderRepository,
                settlementBillAdjustmentService, systemConfigService, opsAlertDispatcher, selfProxy);
        service.setPlatformRefundCostLedgerService(costLedgerService);
        lenient().when(systemConfigService.getInt(
                        SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, -1))
                .thenReturn(-1);
        lenient().doAnswer(inv -> {
            service.doVoidSplitOnFullRefundTx(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(selfProxy).doVoidSplitOnFullRefundTx(anyString(), anyString());
        lenient().doAnswer(inv -> {
            service.doAdjustSplitAfterPartialRefundTx(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2));
            return null;
        }).when(selfProxy).doAdjustSplitAfterPartialRefundTx(any(), anyBoolean(), anyString());
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        lenient().when(splitRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private OrderRevenueSplit split(String status, long gross, long merchantCents) {
        OrderRevenueSplit split = new OrderRevenueSplit();
        split.setSplitId("SPLIT-1");
        split.setOrderId("O-1");
        split.setMerchantId("M-1");
        split.setStatus(status);
        split.setGrossCents(gross);
        split.setPlatformCents(gross - merchantCents);
        split.setMerchantCents(merchantCents);
        split.setRateBps(1000);
        return split;
    }

    @Test
    void normalize_defaultsMerchant_andRejectsUnknown() {
        assertEquals("MERCHANT", RefundResponsibility.normalize(null));
        assertEquals("PLATFORM", RefundResponsibility.normalize(" platform "));
        assertThrows(RuntimeException.class, () -> RefundResponsibility.normalize("NOBODY"));
    }

    @Test
    void fullRefund_platformBorne_keepsMerchantWallet_andRecordsCost() {
        OrderRevenueSplit split = split("LEDGER_ONLY", 1000, 900);
        when(splitRepository.findByOrderIdForUpdate("O-1")).thenReturn(Optional.of(split));

        service.voidSplitOnFullRefund("O-1", "PLATFORM");

        verify(merchantWalletService, never()).reverseCreditAllowNegativeIfPresent(any(), anyLong(), any(), any());
        verify(costLedgerService).recordFullRefund("O-1", "SPLIT-1", "M-1", "PLATFORM", 900L);
        verify(settlementBillAdjustmentService, never()).recordOrderChange(any(), any(), anyLong(), anyLong(), anyLong(), anyBoolean());
        assertEquals("VOIDED", split.getStatus());
    }

    @Test
    void fullRefund_vendorBorne_accruedSplit_creditsMerchantShare() {
        OrderRevenueSplit split = split("ACCRUED", 1000, 900);
        when(splitRepository.findByOrderIdForUpdate("O-1")).thenReturn(Optional.of(split));

        service.voidSplitOnFullRefund("O-1", "VENDOR");

        verify(merchantWalletService).creditIfAbsent(eq("M-1"), eq(900L),
                eq("SPLIT_CREDIT"), eq("SPLIT"), eq("SPLIT-1"), anyString());
        verify(costLedgerService).recordFullRefund("O-1", "SPLIT-1", "M-1", "VENDOR", 900L);
    }

    @Test
    void partialRefund_platformBorne_noClawback_recordsDeltaCost() {
        OrderRevenueSplit split = split("LEDGER_ONLY", 1000, 900);
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setTotalAmountCents(400);
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setStatus("ACTIVE");
        merchant.setPlatformRateBps(1000);
        when(splitRepository.findByOrderIdForUpdate("O-1")).thenReturn(Optional.of(split));
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant));

        service.adjustSplitAfterPartialRefund(order, false, "PLATFORM");

        verify(merchantWalletService, never()).debitIfAbsentGuarded(any(), anyLong(), any(), any(), any(), any());
        verify(costLedgerService).recordPartialRefund("O-1", "SPLIT-1", "M-1", "PLATFORM", 900L, 360L);
        assertEquals(360L, split.getMerchantCents());
    }

    @Test
    void partialRefund_merchantBorne_stillClawsBack() {
        OrderRevenueSplit split = split("LEDGER_ONLY", 1000, 900);
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setTotalAmountCents(400);
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setStatus("ACTIVE");
        merchant.setPlatformRateBps(1000);
        when(splitRepository.findByOrderIdForUpdate("O-1")).thenReturn(Optional.of(split));
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant));
        when(merchantWalletService.debitIfAbsentGuarded(eq("M-1"), eq(540L), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(com.aicabinet.trade.service.wallet.WalletMutationOutcome.APPLIED);

        service.adjustSplitAfterPartialRefund(order, false, "MERCHANT");

        verify(merchantWalletService).debitIfAbsentGuarded(eq("M-1"), eq(540L), anyString(), anyString(), anyString(), anyString());
        verify(costLedgerService, never()).recordPartialRefund(any(), any(), any(), any(), anyLong(), anyLong());
    }
}
