package com.aicabinet.trade.service;

import com.aicabinet.trade.config.ProviderModeProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.MerchantPaymentOnboarding;
import com.aicabinet.trade.domain.ProviderProfitSharingInstruction;
import com.aicabinet.trade.mapper.MerchantPaymentOnboardingMapper;
import com.aicabinet.trade.mapper.ProviderProfitSharingInstructionMapper;
import com.aicabinet.trade.mapper.ProviderProfitSharingRefundEventMapper;
import com.aicabinet.trade.payment.ProviderChannelClient;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 高危1：渠道调用移出事务、退款事件幂等、feeBps 夹取。金额整数分。 */
class ProviderProfitSharingServiceTest {

    static {
        // 纯 Mockito 环境无 SqlSession ⇒ LambdaWrapper 解析列名需要 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ProviderProfitSharingInstruction.class);
    }

    private final MerchantPaymentOnboardingMapper onboarding =
            mock(MerchantPaymentOnboardingMapper.class);
    private final ProviderProfitSharingInstructionMapper instructions =
            mock(ProviderProfitSharingInstructionMapper.class);
    private final ProviderProfitSharingRefundEventMapper refundEvents =
            mock(ProviderProfitSharingRefundEventMapper.class);
    private final ProviderChannelClient channel = mock(ProviderChannelClient.class);

    @AfterEach
    void clearTxSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private ProviderProfitSharingService service(int feeBps) {
        ProviderModeProperties props = mock(ProviderModeProperties.class);
        when(props.enabled()).thenReturn(true);
        when(props.platformFeeBps()).thenReturn(feeBps);
        return new ProviderProfitSharingService(props, onboarding, instructions,
                refundEvents, channel);
    }

    private CabinetOrder order(int totalCents) {
        CabinetOrder order = mock(CabinetOrder.class);
        when(order.getOrderId()).thenReturn("O-1");
        when(order.getMerchantId()).thenReturn("M-1");
        when(order.getTotalAmountCents()).thenReturn(totalCents);
        MerchantPaymentOnboarding row = new MerchantPaymentOnboarding();
        row.setStatus("ACTIVE");
        row.setExternalMchId("SUB-1");
        when(onboarding.findByMerchantAndChannel("M-1", "WECHAT"))
                .thenReturn(Optional.of(row));
        when(instructions.findByOrderId("O-1")).thenReturn(Optional.empty());
        when(instructions.update(any(), any())).thenReturn(1);
        return order;
    }

    private ProviderProfitSharingInstruction submittedInstruction() {
        ProviderProfitSharingInstruction ins = new ProviderProfitSharingInstruction();
        ins.setInstructionId("PPS-O-1");
        ins.setOrderId("O-1");
        ins.setMerchantId("M-1");
        ins.setSubMchId("SUB-1");
        ins.setTotalAmountCents(10_000);
        ins.setPlatformFeeCents(1_000);
        ins.setFeeBps(1000);
        ins.setMode("PROFIT_SHARING");
        ins.setStatus("SUBMITTED");
        ins.setRefundReturnCents(0);
        when(instructions.findByOrderId("O-1")).thenReturn(Optional.of(ins));
        when(instructions.update(any(), any())).thenReturn(1);
        when(channel.isConfigured()).thenReturn(true);
        return ins;
    }

    @Test
    void feeBpsAbove10000_clampedToTotalAndLeaseBill() {
        when(channel.isConfigured()).thenReturn(true);
        // mock 绕过 record 构造夹取，验证服务层防御性夹取
        ProviderProfitSharingInstruction ins =
                service(20_000).planForOrder(order(10_000)).orElseThrow();
        assertEquals(10_000, ins.getFeeBps());
        assertEquals(10_000, ins.getPlatformFeeCents());
        assertEquals("LEASE_BILL", ins.getMode());
        verify(channel, never()).submitProfitSharing(any());
        // 配置层夹取
        assertEquals(10_000, new ProviderModeProperties(true, 20_000).platformFeeBps());
        assertEquals(0, new ProviderModeProperties(true, -5).platformFeeBps());
    }

    @Test
    void channelSubmit_deferredUntilAfterCommit() {
        when(channel.isConfigured()).thenReturn(true);
        when(channel.submitProfitSharing(any())).thenReturn("CH-1");
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        ProviderProfitSharingInstruction ins =
                service(1000).planForOrder(order(10_000)).orElseThrow();

        // 事务内只落 PENDING 指令，渠道未被调用
        assertEquals("PENDING", ins.getStatus());
        assertEquals(1_000, ins.getPlatformFeeCents());
        verify(instructions).insert(ins);
        verify(channel, never()).submitProfitSharing(any());

        List<TransactionSynchronization> syncs =
                TransactionSynchronizationManager.getSynchronizations();
        assertEquals(1, syncs.size());
        syncs.forEach(TransactionSynchronization::afterCommit);

        verify(channel, times(1)).submitProfitSharing(ins);
        assertEquals("SUBMITTED", ins.getStatus());
        assertEquals("CH-1", ins.getChannelRef());
    }

    @Test
    void channelSubmitFailure_leavesFailedWithErrorNotThrow() {
        when(channel.isConfigured()).thenReturn(true);
        when(channel.submitProfitSharing(any()))
                .thenThrow(new IllegalStateException("channel timeout"));
        ProviderProfitSharingInstruction ins =
                service(1000).planForOrder(order(10_000)).orElseThrow();
        assertEquals("FAILED", ins.getStatus());
        assertTrue(ins.getLastError().contains("channel timeout"));
        verify(instructions).insert(ins);
    }

    @Test
    void refundReturn_sameEventReplay_doesNotAccumulateTwice() {
        ProviderProfitSharingInstruction ins = submittedInstruction();
        when(refundEvents.insertIfAbsent(anyString(), eq("R-1"), anyString(),
                anyInt(), anyInt(), any())).thenReturn(1, 0);
        when(channel.submitReturn(any(), anyInt())).thenReturn("CH-R1");
        ProviderProfitSharingService svc = service(1000);

        // 退款 5000 分占总额一半，回退平台费 1000 的一半 = 500 分
        svc.markRefundReturn("O-1", "R-1", 5_000);
        assertEquals(500, ins.getRefundReturnCents());
        assertEquals("RETURNED", ins.getStatus());

        // 同一退款事件重放：不重复累加、不重复调渠道
        svc.markRefundReturn("O-1", "R-1", 5_000);
        assertEquals(500, ins.getRefundReturnCents());
        verify(channel, times(1)).submitReturn(any(), eq(500));
    }

    @Test
    void refundReturn_channelFailureStaysPending_replayRetriesWithoutAccumulating() {
        ProviderProfitSharingInstruction ins = submittedInstruction();
        when(refundEvents.insertIfAbsent(anyString(), eq("R-1"), anyString(),
                anyInt(), anyInt(), any())).thenReturn(1, 0);
        when(channel.submitReturn(any(), anyInt()))
                .thenThrow(new IllegalStateException("return timeout"))
                .thenReturn("CH-R1");
        ProviderProfitSharingService svc = service(1000);

        svc.markRefundReturn("O-1", "R-1", 5_000);
        assertEquals(500, ins.getRefundReturnCents());
        assertEquals("RETURN_PENDING", ins.getStatus());
        assertTrue(ins.getLastError().contains("return timeout"));

        // 重放同一事件：只重试渠道，累计值不变
        svc.markRefundReturn("O-1", "R-1", 5_000);
        assertEquals(500, ins.getRefundReturnCents());
        assertEquals("RETURNED", ins.getStatus());
        verify(channel, times(2)).submitReturn(any(), eq(500));
    }

    @Test
    void refundReturn_appliedZero_doesNotRegressReturnedOrResubmit() {
        // U-B3：已全额回退（RETURNED，累计=平台费）后再来一笔退款事件，
        // applied=0（封顶）只落台账，状态不得倒退 RETURN_PENDING、不重复提交。
        ProviderProfitSharingInstruction ins = submittedInstruction();
        ins.setStatus("RETURNED");
        ins.setRefundReturnCents(1_000);
        when(refundEvents.insertIfAbsent(anyString(), eq("R-2"), anyString(),
                anyInt(), eq(0), any())).thenReturn(1);

        service(1000).markRefundReturn("O-1", "R-2", 5_000);

        assertEquals("RETURNED", ins.getStatus());
        assertEquals(1_000, ins.getRefundReturnCents());
        verify(instructions, never()).update(any(), any());
        verify(channel, never()).submitReturn(any(), anyInt());
    }

    @Test
    void refundReturn_dustAppliedZero_keepsSubmittedState() {
        // U-B3 尘埃：退 1 分、平台费比例取整为 0，状态保持 SUBMITTED 不提交渠道。
        ProviderProfitSharingInstruction ins = submittedInstruction();
        when(refundEvents.insertIfAbsent(anyString(), eq("R-DUST"), anyString(),
                anyInt(), eq(0), any())).thenReturn(1);

        service(1000).markRefundReturn("O-1", "R-DUST", 1);

        assertEquals("SUBMITTED", ins.getStatus());
        assertEquals(0, ins.getRefundReturnCents());
        verify(channel, never()).submitReturn(any(), anyInt());
    }

    @Test
    void refundReturn_beforeSharingSubmitted_accumulatesKeepsPendingNoSubmit() {
        // 退款先于分账提交：累加回退额但保留 PENDING（提交成功后链式回退），
        // 不得覆盖成 RETURN_PENDING 把分账提交 CAS 堵死。
        ProviderProfitSharingInstruction ins = submittedInstruction();
        ins.setStatus("PENDING");
        when(refundEvents.insertIfAbsent(anyString(), eq("R-1"), anyString(),
                anyInt(), eq(500), any())).thenReturn(1);

        service(1000).markRefundReturn("O-1", "R-1", 5_000);

        assertEquals("PENDING", ins.getStatus());
        assertEquals(500, ins.getRefundReturnCents());
        verify(channel, never()).submitReturn(any(), anyInt());
    }

    @Test
    void refundReturn_leaseBill_skippedWithoutStateChange() {
        ProviderProfitSharingInstruction ins = submittedInstruction();
        ins.setMode("LEASE_BILL");
        ins.setStatus("PENDING");

        service(4000).markRefundReturn("O-1", "R-1", 5_000);

        assertEquals("PENDING", ins.getStatus());
        assertEquals(0, ins.getRefundReturnCents());
        verify(refundEvents, never()).insertIfAbsent(anyString(), anyString(),
                anyString(), anyInt(), anyInt(), any());
        verify(channel, never()).submitReturn(any(), anyInt());
    }

    @Test
    void startupGuard_enabledButChannelNotConfigured_refuses() {
        when(channel.isConfigured()).thenReturn(false);
        assertThrows(IllegalStateException.class,
                () -> service(1000).validateProviderModeWiring());
    }

    @Test
    void startupGuard_feeBpsAboveCap_refusesLeaseBill() {
        when(channel.isConfigured()).thenReturn(true);
        assertThrows(IllegalStateException.class,
                () -> service(3001).validateProviderModeWiring());
        // 恰 3000bps（30% 上限内）且渠道已配置时放行
        service(3000).validateProviderModeWiring();
    }

    @Test
    void resolveSubMchIdForDevice_viaDeviceMerchant() {
        ProviderProfitSharingService svc = service(1000);
        com.aicabinet.trade.mapper.DeviceInfoMapper devices =
                mock(com.aicabinet.trade.mapper.DeviceInfoMapper.class);
        com.aicabinet.trade.domain.DeviceInfo device =
                mock(com.aicabinet.trade.domain.DeviceInfo.class);
        when(device.getMerchantId()).thenReturn("M-1");
        when(devices.findById("D-1")).thenReturn(Optional.of(device));
        when(devices.findById("D-404")).thenReturn(Optional.empty());
        svc.setDeviceInfoMapper(devices);
        MerchantPaymentOnboarding row = new MerchantPaymentOnboarding();
        row.setStatus("ACTIVE");
        row.setExternalMchId("SUB-1");
        when(onboarding.findByMerchantAndChannel("M-1", "WECHAT"))
                .thenReturn(Optional.of(row));

        assertEquals(Optional.of("SUB-1"), svc.resolveSubMchIdForDevice("D-1"));
        assertTrue(svc.resolveSubMchIdForDevice("D-404").isEmpty());
        assertTrue(svc.resolveSubMchIdForDevice(null).isEmpty());
    }

    @Test
    void partialRefundEventId_fitsColumnAndDistinguishesRounds() {
        // U-B2：128 位 clientRefundId 直接作键不超 VARCHAR(128)；无键时 prior 区分轮次。
        String clientId = "c".repeat(128);
        var withClient = new SettlementPartialRefundService.PartialRefundPrep(
                null, 500, 0, false, false, "PARTIAL:O-1:C:" + clientId);
        assertEquals(clientId,
                SettlementPartialRefundService.providerRefundEventId("O-1", withClient));
        var first = new SettlementPartialRefundService.PartialRefundPrep(
                null, 500, 0, false, false, null);
        var second = new SettlementPartialRefundService.PartialRefundPrep(
                null, 500, 500, false, false, null);
        assertTrue(!SettlementPartialRefundService.providerRefundEventId("O-1", first)
                .equals(SettlementPartialRefundService.providerRefundEventId("O-1", second)));
    }

    @Test
    void refundReturn_blankOrMissingEventKey_failClosed() {
        ProviderProfitSharingInstruction ins = submittedInstruction();
        ProviderProfitSharingService svc = service(1000);

        assertTrue(svc.markRefundReturn("O-1", "  ", 5_000).isEmpty());
        // 旧签名无事件键：不累加、不调渠道
        svc.markRefundReturn("O-1", 5_000);
        assertEquals(0, ins.getRefundReturnCents());
        verify(refundEvents, never()).insertIfAbsent(anyString(), anyString(),
                anyString(), anyInt(), anyInt(), any());
        verify(channel, never()).submitReturn(any(), anyInt());
    }
}
