package com.aicabinet.trade.service;

import com.aicabinet.trade.config.MerchantWithdrawProperties;
import com.aicabinet.trade.domain.MerchantWithdrawRequest;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import com.aicabinet.trade.payout.PayoutConfirmTicketStore;
import com.aicabinet.trade.service.MerchantWithdrawPayoutService.PayoutResult;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 2026-12-02（二审 P2，V543）钉：渠道**明确拒绝**过的 FAILED 单禁止同号重试。
 *
 * <p>背景：微信商家转账口径「终态失败必须换单号，同号重试判重复」——重试只会让单据
 * 再进 PAYING 假在途 1 小时、多发一次失败通知，运营白等一轮。正确路径是「取消解冻 →
 * 重新申请」（新单新号）。负向对照：本地失败（未绑账户/通道未就绪）仍允许重试。</p>
 */
@ExtendWith(MockitoExtension.class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class MerchantWithdrawChannelRejectedGuardTest {

    @Mock private MerchantWithdrawRequestMapper withdrawMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private MerchantWithdrawPayoutService payoutService;
    @Mock private PayoutAccountService payoutAccountService;
    @Mock private PayoutAccountMapper payoutAccountMapper;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private PayoutChannelRegistry payoutChannelRegistry;
    @Mock private OrderRevenueSplitMapper orderRevenueSplitMapper;
    @Mock private WithdrawEligibilityService withdrawEligibilityService;
    @Mock private PayoutConfirmTicketStore confirmTicketStore;

    private MerchantWithdrawService service;

    @BeforeEach
    void setUp() {
        MerchantWithdrawProperties properties = new MerchantWithdrawProperties(true, 100, 0L, 500_000, 50_000, 0, 0);
        PlatformFundService fundService = org.mockito.Mockito.mock(PlatformFundService.class);
        org.mockito.Mockito.lenient().when(fundService.gatePayout(anyString(), anyLong(), anyLong()))
                .thenReturn(java.util.Optional.empty());
        service = new MerchantWithdrawService(
                withdrawMapper, merchantMapper,
                merchantWalletService, payoutService, properties,
                payoutAccountService, payoutAccountMapper,
                merchantFeaturePackService, null, merchantScopeService, permissionService, auditService,
                distributedLockService, null, WithdrawPolicyResolver.ymlOnly(properties),
                payoutChannelRegistry, orderRevenueSplitMapper, withdrawEligibilityService, fundService, null,
                confirmTicketStore, null, null, null);
        ReflectionTestUtils.setField(service, "self", service);
        // 钱包锁 + 备付 gate 渠道锁（platform-fund:gate:*，gate+markPaying 原子化）默认放行
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(
                anyString(), eq(60L), eq(5L))).thenReturn(true);
    }

    private MerchantWithdrawRequest failedRequest(boolean channelRejected) {
        MerchantWithdrawRequest request = new MerchantWithdrawRequest();
        request.setRequestId(9L);
        request.setMerchantId("M-1");
        request.setAmountCents(10_000L);
        request.setStatus("FAILED");
        request.setChannelRejected(channelRejected);
        request.setPayoutMessage("微信转账终态=FAIL");
        return request;
    }

    @Test
    void channelRejectedFailedOrderRejectsRetryWith409() {
        when(withdrawMapper.findById(9L)).thenReturn(Optional.of(failedRequest(true)));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.payout(1L, 9L));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        org.junit.jupiter.api.Assertions.assertTrue(
                error.getReason() != null && error.getReason().contains("同号重试无效"),
                "错误文案须引导重新申请，实际=" + error.getReason());
        // 绝不进入出款（不抢占、不打款）
        verify(payoutService, never()).payout(any(), any(), any());
        verify(withdrawMapper, never()).claimForPayout(anyLong(), anyString(), any());
    }

    @Test
    void localFailedOrderStillAllowsRetry() {
        // 负向对照：本地失败（未到渠道，channel_rejected 未置位）仍可重试——不能一律禁
        MerchantWithdrawRequest request = failedRequest(false);
        when(withdrawMapper.findById(9L)).thenReturn(Optional.of(request));
        when(permissionService.hasPermission(anyLong(), anyString())).thenReturn(true);
        com.aicabinet.trade.domain.Merchant merchant = new com.aicabinet.trade.domain.Merchant();
        merchant.setMerchantId("M-1");
        merchant.setStatus("ACTIVE");
        when(merchantMapper.findById("M-1")).thenReturn(Optional.of(merchant));
        when(withdrawMapper.claimForPayout(eq(9L), anyString(), any())).thenReturn(1);
        when(payoutService.payout(any(), any(), any())).thenReturn(
                PayoutResult.failure(null, null, "未绑定收款账户"));

        service.payout(1L, 9L);

        verify(payoutService).payout(any(), any(), any());
    }

    @Test
    void rejectedPayoutResultMarksChannelRejected() {
        // 渠道 rejected 结果 ⇒ markChannelRejected 落标记（FAILE 落账后同号重试将被上面守卫拦）
        MerchantWithdrawRequest request = new MerchantWithdrawRequest();
        request.setRequestId(9L);
        request.setMerchantId("M-1");
        request.setAmountCents(10_000L);
        request.setFeeCents(0L);
        request.setStatus("PAYING");
        when(withdrawMapper.findById(9L)).thenReturn(Optional.of(request));
        when(withdrawMapper.markPayoutFailed(anyLong(), any(), any(), any(), any(), any())).thenReturn(1);

        service.finalizePayout(9L, PayoutResult.rejected("WECHAT", null, "微信转账终态=FAIL"));

        verify(withdrawMapper).markChannelRejected(9L);
    }

    @Test
    void localFailureDoesNotMarkChannelRejected() {
        MerchantWithdrawRequest request = new MerchantWithdrawRequest();
        request.setRequestId(9L);
        request.setMerchantId("M-1");
        request.setAmountCents(10_000L);
        request.setFeeCents(0L);
        request.setStatus("PAYING");
        when(withdrawMapper.findById(9L)).thenReturn(Optional.of(request));
        when(withdrawMapper.markPayoutFailed(anyLong(), any(), any(), any(), any(), any())).thenReturn(1);

        service.finalizePayout(9L, PayoutResult.failure(null, null, "未绑定收款账户"));

        verify(withdrawMapper, never()).markChannelRejected(anyLong());
    }

    @Test
    void wechatNotifyTerminalFailMarksChannelRejected() {
        MerchantWithdrawRequest paying = new MerchantWithdrawRequest();
        paying.setRequestId(11L);
        paying.setMerchantId("M-1");
        paying.setAmountCents(10_000L);
        paying.setFeeCents(0L);
        paying.setStatus("PAYING");
        paying.setPayChannel("WECHAT");
        paying.setPayoutAccountId(11L);
        paying.setIdemKey("MW11");
        when(withdrawMapper.findByIdemKey("MW11")).thenReturn(Optional.of(paying));
        when(withdrawMapper.findById(11L)).thenReturn(Optional.of(paying));
        when(withdrawMapper.finalizeIfPaying(eq(11L), eq("FAILED"), any(), eq("WX-BILL-11"), anyString())).thenReturn(1);
        // 回调终态落账前核金额==净额、openid==快照账户解密账号，夹具须给齐
        com.aicabinet.trade.domain.PayoutAccount account =
                new com.aicabinet.trade.domain.PayoutAccount();
        account.setAccountId(11L);
        account.setOwnerType(com.aicabinet.trade.payout.PayoutConstants.PAYEE_OWNER_MERCHANT);
        account.setOwnerId("M-1");
        account.setChannel("WECHAT");
        account.setStatus("ACTIVE");
        when(payoutAccountMapper.findByAccountId(11L)).thenReturn(Optional.of(account));
        PayoutAccountService.ResolvedPayee payee = new PayoutAccountService.ResolvedPayee();
        payee.accountNoPlain = "openid-11";
        when(payoutAccountService.resolveForPayout(account)).thenReturn(payee);

        service.handleTransferNotify("MW11", "CANCELLED", "WX-BILL-11", 10_000L, "openid-11");

        verify(withdrawMapper).markChannelRejected(11L);
    }

    @Test
    void queryClosureTerminalFailMarksChannelRejected() {
        MerchantWithdrawRequest paying = new MerchantWithdrawRequest();
        paying.setRequestId(12L);
        paying.setMerchantId("M-1");
        paying.setAmountCents(10_000L);
        paying.setFeeCents(0L);
        paying.setStatus("PAYING");
        paying.setPayChannel("WECHAT");
        paying.setIdemKey("MW12");
        com.aicabinet.trade.payout.PayoutChannel channel = org.mockito.Mockito.mock(com.aicabinet.trade.payout.PayoutChannel.class);
        when(withdrawMapper.findByStatusAndUpdatedAtBefore(eq("PAYING"), any())).thenReturn(java.util.List.of(paying));
        when(withdrawMapper.findById(12L)).thenReturn(Optional.of(paying));
        when(payoutChannelRegistry.find("WECHAT")).thenReturn(Optional.of(channel));
        // 查单终态双核：微信金额缺失 fail-closed 不收口，BillState 须带与净额一致的金额
        when(channel.queryBill("MW12")).thenReturn(Optional.of(
                new com.aicabinet.trade.payout.PayoutChannel.BillState("FAIL", false, true, "WX-BILL-12", "REJECT", 10_000L, null)));
        when(withdrawMapper.finalizeIfPaying(eq(12L), eq("FAILED"), any(), eq("WX-BILL-12"), anyString())).thenReturn(1);

        service.failStalePayingWithdraws();

        verify(withdrawMapper).markChannelRejected(12L);
    }

    @Test
    void stalePayingRealChannelReportsOpsExceptionWithoutOrderFkAndSuppressesDuplicateAudit() {
        OpsExceptionService opsExceptionService = org.mockito.Mockito.mock(OpsExceptionService.class);
        service.setOpsExceptionService(opsExceptionService);
        MerchantWithdrawRequest paying = new MerchantWithdrawRequest();
        paying.setRequestId(13L);
        paying.setMerchantId("M-1");
        paying.setAmountCents(10_000L);
        paying.setStatus("PAYING");
        paying.setPayChannel("WECHAT");
        paying.setIdemKey("MW13");
        when(withdrawMapper.findById(13L)).thenReturn(Optional.of(paying));
        when(opsExceptionService.hasOpen("WITHDRAW_PAYING_MANUAL", "MW:13")).thenReturn(false, true);

        // 首轮：上报异常卡点（refs 全 null，绝不借位 orderId 撞 FK）+ 写 1 次审计
        service.failSingleStalePaying(13L);
        // 二轮（10 分钟后）：已有 OPEN 卡点 ⇒ 不重复刷审计日志
        service.failSingleStalePaying(13L);

        verify(opsExceptionService, org.mockito.Mockito.times(2)).report(
                eq("WITHDRAW_PAYING_MANUAL"), eq("CRITICAL"),
                eq(new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null)),
                eq("MW:13"), anyString(), anyString());
        verify(auditService, org.mockito.Mockito.times(1)).appendLog(
                eq(0L), eq("MERCHANT_WITHDRAW_PAYOUT_STALE_MANUAL"), eq("MERCHANT_WITHDRAW"), eq("13"), anyString());
    }
}
