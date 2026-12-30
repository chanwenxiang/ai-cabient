package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantWithdrawRequestDto;
import com.aicabinet.trade.config.MerchantWithdrawProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantWithdrawRequest;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import com.aicabinet.trade.payout.PayoutConfirmTicketStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MerchantWithdrawFundingRetryTest {

    @Mock private MerchantWithdrawRequestMapper withdrawMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private MerchantWithdrawPayoutService payoutService;
    @Mock private PayoutAccountService payoutAccountService;
    @Mock private PayoutAccountMapper payoutAccountMapper;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private MerchantWalletArrearsService walletArrearsService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private PayoutChannelRegistry payoutChannelRegistry;
    @Mock private OrderRevenueSplitMapper orderRevenueSplitMapper;
    @Mock private WithdrawEligibilityService withdrawEligibilityService;
    @Mock private PlatformFundService platformFundService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private PayoutConfirmTicketStore confirmTicketStore;
    @Mock private NotificationService notificationService;
    @Mock private OpsUserMerchantMapper userMerchantRepository;

    private MerchantWithdrawService service;

    @BeforeEach
    void setUp() {
        MerchantWithdrawProperties properties =
                new MerchantWithdrawProperties(false, 100, 0L, 500_000, 50_000, 0, 0);
        service = new MerchantWithdrawService(
                withdrawMapper, merchantMapper, merchantWalletService, payoutService, properties,
                payoutAccountService, payoutAccountMapper, merchantFeaturePackService, walletArrearsService,
                merchantScopeService, permissionService, auditService, distributedLockService,
                approvalWorkflowService, WithdrawPolicyResolver.ymlOnly(properties), payoutChannelRegistry,
                orderRevenueSplitMapper, withdrawEligibilityService, platformFundService, systemConfigService,
                confirmTicketStore, notificationService, userMerchantRepository, null);
        ReflectionTestUtils.setField(service, "self", service);
        stubPayeeAndMerchant();
        // 钱包锁 + 备付 gate 渠道锁（platform-fund:gate:*，gate+markPaying 原子化）默认放行
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L)))
                .thenReturn(true);
        lenient().when(withdrawMapper.claimForPayout(anyLong(), anyString(), any())).thenReturn(1);
        lenient().when(withdrawMapper.finalizeIfPaying(anyLong(), eq("PAID"), any(), any(), any()))
                .thenReturn(1);
        lenient().when(withdrawMapper.markPayoutFailed(anyLong(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        lenient().when(withdrawMapper.markAwaitingUserConfirm(anyLong(), any(), any(), any(), any()))
                .thenReturn(1);
        // 2026-12-30：所有打款路径（含备付恢复自动重试）都先过备付 gate；
        // 默认台账充足放行，拦截场景在用例内单独 stub。
        lenient().when(platformFundService.gatePayout(anyString(), anyLong(), anyLong()))
                .thenReturn(Optional.empty());
        // 打款前限额复查 fail-closed：渠道未注册即保留 APPROVED 不调 gate/渠道，
        // 夹具须注册真实 WECHAT 渠道及渠道硬限额（单笔 ¥200/单收款人日 ¥2000/日总额 ¥50000）
        com.aicabinet.trade.payout.PayoutChannel wechatChannel =
                org.mockito.Mockito.mock(com.aicabinet.trade.payout.PayoutChannel.class);
        lenient().when(wechatChannel.channel()).thenReturn("WECHAT");
        lenient().when(wechatChannel.channelLimits()).thenReturn(
                new com.aicabinet.trade.payout.PayoutChannelLimits(20_000L, 200_000L, 5_000_000L));
        lenient().when(payoutChannelRegistry.find(anyString()))
                .thenReturn(Optional.of(wechatChannel));
    }

    @Test
    void fundingRetry_passesFundGateBeforeCallingChannel() {
        MerchantWithdrawRequest request = candidate("APPROVED");
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of(request));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(payoutService.payout(any(), any(), any())).thenReturn(
                MerchantWithdrawPayoutService.PayoutResult.success("WECHAT", "TX-1", "成功"));

        int attempted = service.retryFundingBlockedWithdraws();

        assertEquals(1, attempted);
        assertEquals("PAID", request.getStatus());
        // 重试路径也必须先过备付 gate（exclude 自身单防在途双计），放行后才调渠道
        verify(platformFundService).gatePayout("WECHAT", 1_000L, 1L);
        verify(payoutService).payout(any(), any(), any());
        verify(merchantWalletService).consumeFrozenSplit(eq("M-1"), eq(1_000L), eq(0L),
                eq("WITHDRAW"), eq("1"), anyString());
        verify(withdrawMapper).finalizeIfPaying(eq(1L), eq("PAID"), any(), eq("TX-1"), eq("成功"));
    }

    @Test
    void fundingRetry_notEnoughReschedulesOneHourAndRefreezesFailedOrder() {
        MerchantWithdrawRequest request = candidate("FAILED");
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of(request));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(payoutService.payout(any(), any(), any())).thenReturn(
                MerchantWithdrawPayoutService.PayoutResult.failure("WECHAT", null,
                        "微信转账失败 code=NOT_ENOUGH 运营账户余额不足"));
        when(userMerchantRepository.findActiveByMerchantId("M-1"))
                .thenReturn(List.of(new OpsUserMerchant(101L, "M-1")));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.retryFundingBlockedWithdraws();
            assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty(),
                    "提现通知不得再注册 afterCommit：外部副作用统一由 NotificationService 提交后执行");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertEquals("FAILED", request.getStatus());
        assertNotNull(request.getNextPayoutRetryAt());
        assertEquals(1, request.getPayoutRetryCount());
        verify(merchantWalletService).freezeForWithdraw(eq("M-1"), eq(1_000L),
                eq("WITHDRAW"), eq("1"), anyString());
        verify(merchantWalletService).releaseFrozen(eq("M-1"), eq(1_000L),
                eq("WITHDRAW"), eq("1"), anyString());
        verify(withdrawMapper).markPayoutFailed(eq(1L), any(), isNull(), anyString(),
                notNull(), notNull());
        verify(notificationService).send(eq("MERCHANT"), eq(101L), eq("M-1"),
                eq("merchant_withdraw_failed"), anyMap(), eq("WITHDRAW_FAILED"), eq("1"));
    }

    @Test
    void normalizeWithdrawFailureReason_mapsChannelErrorsToApprovedEnums() {
        assertEquals("提现次数超限", ReflectionTestUtils.invokeMethod(service,
                "normalizeWithdrawFailureReason", "微信转账失败 code=SENDNUM_LIMIT"));
        assertEquals("账户信息有误", ReflectionTestUtils.invokeMethod(service,
                "normalizeWithdrawFailureReason", "银行卡拒收"));
        assertEquals("其他原因", ReflectionTestUtils.invokeMethod(service,
                "normalizeWithdrawFailureReason", "NOT_ENOUGH 备付金不足"));
    }

    @Test
    void withdrawFailedNotificationCarriesRealFailureReason() {
        // WA-025：站内信 body / 运营台应看到真实失败原因，不再归一化成「其他原因」；
        // 微信卡片侧枚举由 ExternalNotificationDispatcher.withdrawFailureEnum 映射。
        MerchantWithdrawRequest request = candidate("FAILED");
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of(request));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(userMerchantRepository.findActiveByMerchantId("M-1"))
                .thenReturn(List.of(new OpsUserMerchant(101L, "M-1")));
        when(payoutService.payout(any(), any(), any())).thenReturn(
                MerchantWithdrawPayoutService.PayoutResult.failure("WECHAT", null,
                        "微信转账失败 code=SENDNUM_LIMIT 提现次数超限"));

        service.retryFundingBlockedWithdraws();

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Map<String, String>> params =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(notificationService).send(eq("MERCHANT"), eq(101L), eq("M-1"),
                eq("merchant_withdraw_failed"), params.capture(), eq("WITHDRAW_FAILED"), eq("1"));
        assertEquals("微信转账失败 code=SENDNUM_LIMIT 提现次数超限", params.getValue().get("failureReason"));
    }

    @Test
    void fundingRetry_notEnoughAfterFirstAttemptDoesNotNotifyAgain() {
        MerchantWithdrawRequest request = candidate("FAILED");
        request.setPayoutRetryCount(1);
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of(request));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(payoutService.payout(any(), any(), any())).thenReturn(
                MerchantWithdrawPayoutService.PayoutResult.failure("WECHAT", null,
                        "微信转账失败 code=NOT_ENOUGH 运营账户余额不足"));

        service.retryFundingBlockedWithdraws();

        assertEquals(2, request.getPayoutRetryCount());
        verify(notificationService, never()).send(anyString(), anyLong(), anyString(), anyString(),
                anyMap(), anyString(), anyString());
    }

    @Test
    void fundingRetry_nonFundingFailureStopsAutomaticRetry() {
        MerchantWithdrawRequest request = candidate("APPROVED");
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of(request));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(payoutService.payout(any(), any(), any())).thenReturn(
                MerchantWithdrawPayoutService.PayoutResult.failure("WECHAT", null,
                        "微信转账失败 code=USER_ERROR 收款用户不存在"));

        service.retryFundingBlockedWithdraws();

        assertEquals("FAILED", request.getStatus());
        assertNull(request.getNextPayoutRetryAt());
        assertNull(request.getLastPayoutBlockReason());
        verify(withdrawMapper).markPayoutFailed(eq(1L), any(), isNull(), anyString(),
                isNull(), isNull());
    }

    @Test
    void finalizePayout_whenCallbackAlreadyFinalized_stopsBeforeWalletConsume() {
        MerchantWithdrawRequest request = candidate("PAYING");
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(withdrawMapper.finalizeIfPaying(eq(1L), eq("PAID"), any(), eq("TX-1"), eq("成功")))
                .thenReturn(0);

        service.finalizePayout(1L,
                MerchantWithdrawPayoutService.PayoutResult.success("WECHAT", "TX-1", "成功"));

        verify(merchantWalletService, never()).consumeFrozenSplit(
                anyString(), anyLong(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    void finalizePayout_awaitingConfirmCasZero_returnsCurrentWithoutTicketOrWalletRelease() {
        MerchantWithdrawRequest stale = candidate("PAYING");
        MerchantWithdrawRequest current = candidate("PAID");
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(stale), Optional.of(current));
        when(withdrawMapper.markAwaitingUserConfirm(eq(1L), any(), eq("WECHAT"), eq("TX-1"), eq("待确认")))
                .thenReturn(0);

        MerchantWithdrawRequestDto dto = service.finalizePayout(1L,
                MerchantWithdrawPayoutService.PayoutResult.awaitingUserConfirm(
                        "WECHAT", "TX-1", "package-info", "待确认"));

        assertEquals("PAID", dto.status());
        verify(confirmTicketStore, never()).save(anyString(), any());
        verify(merchantWalletService, never()).releaseFrozen(anyString(), anyLong(),
                anyString(), anyString(), anyString());
        verify(merchantWalletService, never()).consumeFrozenSplit(anyString(), anyLong(), anyLong(),
                anyString(), anyString(), anyString());
    }

    @Test
    void finalizePayout_failureCasZero_returnsCurrentWithoutReleasingFrozen() {
        MerchantWithdrawRequest stale = candidate("PAYING");
        MerchantWithdrawRequest current = candidate("PAID");
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(stale), Optional.of(current));
        when(withdrawMapper.markPayoutFailed(eq(1L), any(), eq("TX-1"), eq("失败"), any(), any()))
                .thenReturn(0);

        MerchantWithdrawRequestDto dto = service.finalizePayout(1L,
                MerchantWithdrawPayoutService.PayoutResult.failure("WECHAT", "TX-1", "失败"));

        assertEquals("PAID", dto.status());
        verify(merchantWalletService, never()).releaseFrozen(anyString(), anyLong(),
                anyString(), anyString(), anyString());
    }

    /**
     * 2026-12-30 验收回归：台账 ¥0.00 时备付恢复自动重试此前跳过 gate 直达微信转账。
     * 现重试仍被 gate 拦：不调渠道、不标 PAYING、保留原状态并重新登记下一次重试
     * （markFundingBlocked 计数递增，达上限走超限收尾）。
     */
    @Test
    void fundingRetry_stillBlockedByFundGate_neverCallsChannel() {
        MerchantWithdrawRequest request = candidate("APPROVED");
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of(request));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(platformFundService.gatePayout("WECHAT", 1_000L, 1L))
                .thenReturn(Optional.of("平台备付金不足"));

        int attempted = service.retryFundingBlockedWithdraws();

        assertEquals(1, attempted);
        assertEquals("APPROVED", request.getStatus());
        verify(platformFundService).gatePayout("WECHAT", 1_000L, 1L);
        verify(payoutService, never()).payout(any(), any(), any());
        verify(withdrawMapper, never()).claimForPayout(anyLong(), anyString(), any());
        // 自动重试被 gate 拦计入重试计数（countAsAutoRetry=true）
        verify(withdrawMapper).markFundingBlocked(eq(1L), eq("平台备付金不足"), any(), any(), eq(true));
    }

    @Test
    void manualPayout_blockedByLocalFundLedgerSchedulesGatedRetry() {
        MerchantWithdrawRequest request = candidate("APPROVED");
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(platformFundService.gatePayout("WECHAT", 1_000L, 1L))
                .thenReturn(Optional.of("平台备付金不足"));

        MerchantWithdrawRequestDto dto = service.executePayout(1L);

        assertEquals("APPROVED", dto.status());
        // 人工打款被 gate 拦不消耗自动重试额度（countAsAutoRetry=false）
        verify(withdrawMapper).markFundingBlocked(eq(1L), eq("平台备付金不足"), any(), any(), eq(false));
        verify(payoutService, never()).payout(any(), any(), any());
    }

    @Test
    void fundingRetryExhausted_finalizesFailedAndReleasesFrozen_noFurtherReschedule() {
        // WA-034：重试达上限的单不再无限循环——走标准失败收尾（专用 CAS markFundingRetryExhausted
        // 终态化 + releaseFrozen + 商户通知），且收尾消息不含 NOT_ENOUGH/备付金不足 关键词
        // ⇒ isFundingFailure=false ⇒ 不再排下一次重试。
        // 🔴 不再断言 markPayoutFailed 被调用：它的 WHERE 限 status='PAYING'，超限单是
        //    APPROVED/FAILED ⇒ 0 行 ⇒ 旧测试把假修复钉成了「绿」。收尾必须走专用 CAS。
        MerchantWithdrawRequest exhausted = candidate("APPROVED");
        exhausted.setPayoutRetryCount(48);
        when(withdrawMapper.findFundingRetryExhausted(48)).thenReturn(List.of(exhausted));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(exhausted));
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of());
        when(withdrawMapper.markFundingRetryExhausted(eq(1L), any(), anyString())).thenReturn(1);
        when(userMerchantRepository.findActiveByMerchantId("M-1"))
                .thenReturn(List.of(new OpsUserMerchant(101L, "M-1")));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.retryFundingBlockedWithdraws();
        } finally {
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCommit());
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertEquals("FAILED", exhausted.getStatus());
        // 资金闸收尾不是资金失败：不再登记 nextPayoutRetryAt / blockReason
        verify(withdrawMapper).markFundingRetryExhausted(eq(1L), any(),
                eq("备付恢复自动重试已达上限，停止自动重试转人工处理"));
        verify(merchantWalletService).releaseFrozen(eq("M-1"), eq(1_000L),
                eq("WITHDRAW"), eq("1"), anyString());
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Map<String, String>> params =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(notificationService).send(eq("MERCHANT"), eq(101L), eq("M-1"),
                eq("merchant_withdraw_failed"), params.capture(), eq("WITHDRAW_FAILED"), eq("1"));
        String closingReason = params.getValue().get("failureReason");
        assertTrue(!closingReason.contains("NOT_ENOUGH") && !closingReason.contains("备付金不足"),
                "收尾消息不得命中 isFundingFailure 禁词，否则又排下一次重试、收尾收不住");
        verify(auditService).appendLog(isNull(), eq("MERCHANT_WITHDRAW_PAYOUT_RETRY_EXHAUSTED"),
                eq("MERCHANT_WITHDRAW"), eq("1"), anyString());
        verify(payoutService, never()).payout(any(), any(), any());
        verify(withdrawMapper, never()).markPayoutFailed(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void fundingRetryExhausted_casZero_skipsReleaseAndNotify() {
        // WA-034 双分支之二：CAS=0（并发方已收尾）⇒ 绝不重复解冻/重复通知/重复留审计。
        MerchantWithdrawRequest exhausted = candidate("APPROVED");
        exhausted.setPayoutRetryCount(48);
        when(withdrawMapper.findFundingRetryExhausted(48)).thenReturn(List.of(exhausted));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(exhausted));
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of());
        when(withdrawMapper.markFundingRetryExhausted(eq(1L), any(), anyString())).thenReturn(0);
        when(userMerchantRepository.findActiveByMerchantId("M-1"))
                .thenReturn(List.of(new OpsUserMerchant(101L, "M-1")));

        service.retryFundingBlockedWithdraws();

        assertEquals("APPROVED", exhausted.getStatus());
        verify(merchantWalletService, never()).releaseFrozen(anyString(), anyLong(),
                anyString(), anyString(), anyString());
        verify(notificationService, never()).send(anyString(), anyLong(), anyString(), anyString(),
                anyMap(), anyString(), anyString());
        verify(auditService, never()).appendLog(isNull(), eq("MERCHANT_WITHDRAW_PAYOUT_RETRY_EXHAUSTED"),
                anyString(), anyString(), anyString());
    }

    @Test
    void fundingRetryExhausted_underCap_stillRetriedNormally() {
        MerchantWithdrawRequest request = candidate("APPROVED");
        request.setPayoutRetryCount(47);
        when(withdrawMapper.findFundingRetryExhausted(48)).thenReturn(List.of());
        when(withdrawMapper.findFundingRetryCandidates(any(), anyInt())).thenReturn(List.of(request));
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(payoutService.payout(any(), any(), any())).thenReturn(
                MerchantWithdrawPayoutService.PayoutResult.success("WECHAT", "TX-CAP", "成功"));

        int attempted = service.retryFundingBlockedWithdraws();

        assertEquals(1, attempted);
        verify(payoutService).payout(any(), any(), any());
    }

    @Test
    void reviewReject_notifiesMerchantOperators() {
        MerchantWithdrawRequest request = candidate("PENDING_REVIEW");
        when(withdrawMapper.findById(1L)).thenReturn(Optional.of(request));
        when(userMerchantRepository.findActiveByMerchantId("M-1"))
                .thenReturn(List.of(new OpsUserMerchant(101L, "M-1")));

        service.review(10001L, 1L, false, "资料有误");

        assertEquals("REJECTED", request.getStatus());
        verify(merchantWalletService).releaseFrozen(eq("M-1"), eq(1_000L),
                eq("WITHDRAW"), eq("1"), anyString());
        verify(notificationService).send(eq("MERCHANT"), eq(101L), eq("M-1"),
                eq("merchant_withdraw_failed"), anyMap(), eq("WITHDRAW_FAILED"), eq("1"));
    }

    private MerchantWithdrawRequest candidate(String status) {
        MerchantWithdrawRequest request = new MerchantWithdrawRequest();
        request.setRequestId(1L);
        request.setRequestNo("REQ-1");
        request.setMerchantId("M-1");
        request.setMerchantName("测试商户");
        request.setAmountCents(1_000L);
        request.setFeeCents(0L);
        request.setStatus(status);
        request.setPayChannel("WECHAT");
        request.setPayoutAccountId(1L);
        request.setIdemKey("MW0000000001");
        request.setLastPayoutBlockReason("NOT_ENOUGH");
        request.setNextPayoutRetryAt(Instant.now().minusSeconds(1));
        request.setPayoutRetryCount(0);
        return request;
    }

    private void stubPayeeAndMerchant() {
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setMerchantName("测试商户");
        when(merchantMapper.findById("M-1")).thenReturn(Optional.of(merchant));
        PayoutAccount account = new PayoutAccount();
        account.setAccountId(1L);
        // 打款前快照校验复核 owner/channel 与单据一致，夹具须给真实归属
        account.setOwnerType(com.aicabinet.trade.payout.PayoutConstants.PAYEE_OWNER_MERCHANT);
        account.setOwnerId("M-1");
        account.setChannel("WECHAT");
        when(payoutAccountMapper.findByAccountId(1L)).thenReturn(Optional.of(account));
        account.setStatus("ACTIVE"); // 2026-12-02 打款前拦截上线：默认启用的账户
    }
}
