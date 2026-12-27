package com.aicabinet.trade.service;

import com.aicabinet.trade.config.MerchantWithdrawProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantWalletAdjustHold;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantWalletAdjustHoldMapper;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** V605 大额调账冻结待审：超阈值冻结、终审通过解冻、驳回反向冲正、小额保持现行。 */
@ExtendWith(MockitoExtension.class)
class MerchantWithdrawAdjustHoldTest {

    @Mock private MerchantWithdrawRequestMapper withdrawMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private MerchantWithdrawPayoutService payoutService;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private PayoutAccountService payoutAccountService;
    @Mock private PayoutAccountMapper payoutAccountMapper;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private PayoutChannelRegistry payoutChannelRegistry;
    @Mock private WithdrawEligibilityService withdrawEligibilityService;
    @Mock private OrderRevenueSplitMapper orderRevenueSplitMapper;
    @Mock private WithdrawPolicyResolver policy;
    @Mock private MerchantWalletAdjustHoldMapper adjustHoldMapper;

    private MerchantWithdrawService service;

    @BeforeEach
    void setUp() {
        MerchantWithdrawProperties properties =
                new MerchantWithdrawProperties(true, 100, 0L, 500_000, 50_000, 0, 0);
        service = new MerchantWithdrawService(
                withdrawMapper, merchantMapper,
                merchantWalletService, payoutService, properties,
                payoutAccountService, payoutAccountMapper,
                merchantFeaturePackService, null, merchantScopeService, permissionService, auditService,
                distributedLockService, approvalWorkflowService,
                policy,
                payoutChannelRegistry, orderRevenueSplitMapper, withdrawEligibilityService,
                null, null, mock(com.aicabinet.trade.payout.PayoutConfirmTicketStore.class), null, null, null);
        ReflectionTestUtils.setField(service, "self", service);
        service.setAdjustHoldMapper(adjustHoldMapper);

        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setMerchantName("商户一");
        merchant.setStatus("ACTIVE");
        lenient().when(merchantMapper.findById("M-1")).thenReturn(Optional.of(merchant));
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true); 
        lenient().when(policy.merchantAdjustFreezeThresholdCents()).thenReturn(100_000L);
        lenient().when(policy.merchantReviewThresholdCents()).thenReturn(50_000L);
        lenient().when(merchantWalletService.findLedgerByRef(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
    }

    @Test
    void adjust_overThreshold_creditsThenFreezes_andStartsRequiredApproval() {
        when(merchantWalletService.creditIfAbsent(eq("M-1"), eq(150_000L), eq("ADJUST"),
                eq("OPS_ADJUST"), eq("REQ-1"), anyString())).thenReturn(true);

        service.adjust(9L, "M-1", 150_000L, "补款", "REQ-1");

        verify(merchantWalletService).freezeForWithdraw(eq("M-1"), eq(150_000L),
                eq("WITHDRAW"), eq("ADJUST_HOLD:REQ-1"), anyString());
        verify(adjustHoldMapper).insert(argThat((MerchantWalletAdjustHold h) ->
                "REQ-1".equals(h.getRequestNo()) && h.getAmountCents() == 150_000L
                        && MerchantWalletAdjustHold.STATUS_HELD.equals(h.getStatus())));
        verify(approvalWorkflowService).startRequired(eq("MERCHANT_WALLET_ADJUST"), eq("REQ-1"),
                eq(9L), anyString(), eq(150_000L));
    }

    @Test
    void adjust_atThreshold_notFrozen_keepsLegacyApproval() {
        when(merchantWalletService.creditIfAbsent(eq("M-1"), eq(100_000L), eq("ADJUST"),
                eq("OPS_ADJUST"), eq("REQ-2"), anyString())).thenReturn(true);

        service.adjust(9L, "M-1", 100_000L, "补款", "REQ-2");

        verify(merchantWalletService, never()).freezeForWithdraw(any(), anyLong(), any(), any(), any());
        verify(adjustHoldMapper, never()).insert(any());
        verify(approvalWorkflowService).start(eq("MERCHANT_WALLET_ADJUST"), eq("REQ-2"),
                eq(9L), anyString(), eq(100_000L));
    }

    private MerchantWalletAdjustHold held(long amountCents) {
        MerchantWalletAdjustHold hold = new MerchantWalletAdjustHold();
        hold.setRequestNo("REQ-1");
        hold.setMerchantId("M-1");
        hold.setAmountCents(amountCents);
        hold.setStatus(MerchantWalletAdjustHold.STATUS_HELD);
        return hold;
    }

    @Test
    void reviewAdjustment_finalApprove_releasesFreeze() {
        when(adjustHoldMapper.selectByRequestNo("REQ-1")).thenReturn(held(150_000L));
        when(approvalWorkflowService.instanceStatus("MERCHANT_WALLET_ADJUST", "REQ-1"))
                .thenReturn(Optional.of("PENDING"), Optional.of("APPROVED"));
        when(adjustHoldMapper.casSettle(eq("REQ-1"), eq("RELEASED"), eq(10L), any())).thenReturn(1);

        service.reviewAdjustment(10L, "REQ-1", true, "同意");

        verify(merchantWalletService).releaseFrozen(eq("M-1"), eq(150_000L),
                eq("WITHDRAW"), eq("ADJUST_HOLD:REQ-1"), anyString());
        verify(merchantWalletService, never()).debitIfAbsentAllowNegative(any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void reviewAdjustment_reject_releasesAndReverses() {
        when(adjustHoldMapper.selectByRequestNo("REQ-1")).thenReturn(held(150_000L));
        when(approvalWorkflowService.instanceStatus("MERCHANT_WALLET_ADJUST", "REQ-1"))
                .thenReturn(Optional.of("PENDING"), Optional.of("REJECTED"));
        when(adjustHoldMapper.casSettle(eq("REQ-1"), eq("REVERSED"), eq(10L), any())).thenReturn(1);

        service.reviewAdjustment(10L, "REQ-1", false, "驳回");

        verify(merchantWalletService).releaseFrozen(eq("M-1"), eq(150_000L),
                eq("WITHDRAW"), eq("ADJUST_HOLD:REQ-1"), anyString());
        verify(merchantWalletService).debitIfAbsentAllowNegative(eq("M-1"), eq(150_000L),
                eq("ADJUST_REVERSE"), eq("OPS_ADJUST_REV"), eq("REQ-1"), anyString());
    }

    @Test
    void reviewAdjustment_intermediateNode_keepsFrozen() {
        when(adjustHoldMapper.selectByRequestNo("REQ-1")).thenReturn(held(150_000L));
        when(approvalWorkflowService.instanceStatus("MERCHANT_WALLET_ADJUST", "REQ-1"))
                .thenReturn(Optional.of("PENDING"), Optional.of("PENDING"));

        service.reviewAdjustment(10L, "REQ-1", true, "初审同意");

        verify(merchantWalletService, never()).releaseFrozen(any(), anyLong(), any(), any(), any());
        verify(adjustHoldMapper, never()).casSettle(any(), any(), any(), any());
    }

    @Test
    void reviewAdjustment_negativeAdjustReject_creditsBack() {
        when(adjustHoldMapper.selectByRequestNo("REQ-1")).thenReturn(held(-150_000L));
        when(approvalWorkflowService.instanceStatus("MERCHANT_WALLET_ADJUST", "REQ-1"))
                .thenReturn(Optional.of("PENDING"), Optional.of("REJECTED"));
        when(adjustHoldMapper.casSettle(eq("REQ-1"), eq("REVERSED"), eq(10L), any())).thenReturn(1);

        service.reviewAdjustment(10L, "REQ-1", false, "驳回");

        verify(merchantWalletService).creditIfAbsent(eq("M-1"), eq(150_000L),
                eq("ADJUST_REVERSE"), eq("OPS_ADJUST_REV"), eq("REQ-1"), anyString());
    }
}
