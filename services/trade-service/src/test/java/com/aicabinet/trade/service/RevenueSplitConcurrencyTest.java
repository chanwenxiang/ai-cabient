package com.aicabinet.trade.service;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RevenueSplitConcurrencyTest {
    static {
        // M01 门禁修复引入 LambdaUpdateWrapper：纯 Mockito 环境需手动注册 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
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
    @Mock private com.aicabinet.trade.mapper.CabinetOrderMapper orderRepository;
    @Mock private MerchantSettlementBillAdjustmentService settlementBillAdjustmentService;
    @Mock private OpsAlertDispatcher opsAlertDispatcher;

    private RevenueSplitService service;

    @BeforeEach
    void setUp() {
        RevenueSplitService selfProxy = org.mockito.Mockito.mock(RevenueSplitService.class);
        service = new RevenueSplitService(splitRepository, deviceRepository, merchantRepository,
                profitSharingService, merchantWalletService, returnCompensationService,
                profitSharingAlertService, distributedLockService, returnLegService, orderRepository,
                settlementBillAdjustmentService, org.mockito.Mockito.mock(SystemConfigService.class), opsAlertDispatcher, selfProxy);
        // MA-276：recordSplit 经 self 代理进 REQUIRES_NEW 内层；纯单测里没有 Spring 代理，
        // 用 mock self 把 doRecordSplitInTx / findSplitAfterRace 委托回同包的真实方法，
        // 保证锁内路径与生产共用同一份业务逻辑。
        // 同上：非 recordSplit 用例用不到委托，lenient 免 UnnecessaryStubbing 误伤
        org.mockito.Mockito.lenient()
                .when(selfProxy.doRecordSplitInTx(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> service.doRecordSplit(inv.getArgument(0)));
        org.mockito.Mockito.lenient()
                .when(selfProxy.findSplitAfterRace(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> service.findSplitAfterRace(inv.getArgument(0)));
        // §04#1（2026-12-06）：与 RevenueSplitServiceTest 同款——新事务体委托回真实逻辑
        org.mockito.Mockito.lenient().doAnswer(inv -> { service.doResyncSplitForOrderTx(inv.getArgument(0)); return null; })
                .when(selfProxy).doResyncSplitForOrderTx(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.lenient().doAnswer(inv -> { service.doVoidSplitOnFullRefundTx(inv.getArgument(0)); return null; })
                .when(selfProxy).doVoidSplitOnFullRefundTx(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.lenient().doAnswer(inv -> { service.doAdjustSplitAfterOrderChangeTx(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(selfProxy).doAdjustSplitAfterOrderChangeTx(org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyInt());
        org.mockito.Mockito.lenient().doAnswer(inv -> { service.doAdjustSplitAfterPartialRefundTx(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(selfProxy).doAdjustSplitAfterPartialRefundTx(org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyBoolean());
        org.mockito.Mockito.lenient().doAnswer(inv -> { service.doConfirmLedgerOnlyTx(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(selfProxy).doConfirmLedgerOnlyTx(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void resyncSplitForOrder_whenLockBusy_rejectsWithConflict() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-LOCK");
        when(distributedLockService.tryLock(
                RevenueSplitService.orderSplitLockKey("O-LOCK"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.resyncSplitForOrder(order));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void resyncSplitForOrder_acquiresLockAndRowLock() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-OK");
        order.setTotalAmountCents(500);

        OrderRevenueSplit split = new OrderRevenueSplit();
        split.setSplitId("SPLIT-OK");
        split.setOrderId("O-OK");
        split.setMerchantId("M-1");
        split.setStatus("ACCRUED");
        split.setMerchantCents(400);

        when(distributedLockService.tryLock(
                RevenueSplitService.orderSplitLockKey("O-OK"), 60L, 5L))
                .thenReturn(true);
        when(splitRepository.findByOrderIdForUpdate("O-OK")).thenReturn(Optional.of(split));
        com.aicabinet.trade.domain.Merchant merchant = new com.aicabinet.trade.domain.Merchant();
        merchant.setMerchantId("M-1");
        merchant.setPlatformRateBps(1000);
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant));
        when(splitRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.resyncSplitForOrder(order);

        verify(splitRepository).findByOrderIdForUpdate("O-OK");
        verify(distributedLockService).unlock(RevenueSplitService.orderSplitLockKey("O-OK"));
    }
}
