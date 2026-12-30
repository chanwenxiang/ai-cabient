package com.aicabinet.trade.service;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.aicabinet.trade.domain.BalanceRefundAllocation;
import com.aicabinet.trade.domain.BalanceRefundRequest;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.BalanceRefundAllocationMapper;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.aicabinet.common.dto.PageResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * C05/C20：余额退款三段式资金流（扣减→渠道→终态）+ 审核锁内行锁重查。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BalanceRefundReviewFlowTest {
    static {
        // M01 门禁修复引入 LambdaUpdateWrapper：纯 Mockito 环境需手动注册 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                BalanceRefundRequest.class);
    }


    @Mock private BalanceRefundRequestMapper requestMapper;
    @Mock private BalanceRefundAllocationMapper allocationMapper;
    @Mock private UserAccountMapper accountMapper;
    @Mock private RechargeOrderMapper rechargeOrderMapper;
    @Mock private PaymentService paymentService;
    @Mock private BalanceLedgerService balanceLedgerService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private NotificationService notificationService;
    @Mock private UserInfoMapper userInfoMapper;

    private BalanceRefundService service;

    @BeforeEach
    void setUp() {
        service = new BalanceRefundService(
                requestMapper, allocationMapper, accountMapper, rechargeOrderMapper,
                paymentService, balanceLedgerService, permissionService, auditService,
                distributedLockService, approvalWorkflowService, systemConfigService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "notificationService", notificationService);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "userInfoMapper", userInfoMapper);
        doNothing().when(permissionService).requirePermission(anyLong(), anyString());
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        // 审批实例默认存在（G9-4 §7-B：无实例时应 409，由缺实例专项用例覆盖）
        lenient().when(approvalWorkflowService.instanceStatus(anyString(), anyString()))
                .thenReturn(Optional.of("PENDING"));
    }

    private BalanceRefundRequest pendingRequest() {
        BalanceRefundRequest req = new BalanceRefundRequest();
        req.setRequestId(77L);
        req.setRequestNo("BRTL77");
        req.setUserId(10001L);
        req.setAmountCents(600);
        req.setStatus("PENDING_REVIEW");
        return req;
    }

    private UserAccount account() {
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(2000);
        account.setFrozenCents(600);
        return account;
    }

    private List<RechargeOrder> refundables() {
        RechargeOrder first = new RechargeOrder();
        first.setOrderId("RC-1");
        first.setAmountCents(500);
        first.setRefundedCents(0);
        first.setChannel("WECHAT");
        RechargeOrder second = new RechargeOrder();
        second.setOrderId("RC-2");
        second.setAmountCents(500);
        second.setRefundedCents(0);
        second.setChannel("WECHAT");
        return List.of(first, second);
    }

    @Test
    void listAdmin_resolvesConsumerNicknameAndReviewerName() {
        BalanceRefundRequest req = pendingRequest();
        req.setReviewerId(10002L);
        Page<BalanceRefundRequest> page = new Page<>(1, 20);
        page.setRecords(List.of(req));
        page.setTotal(1);
        when(requestMapper.selectPage(any(), any())).thenReturn(page);

        UserInfo consumer = new UserInfo();
        consumer.setUserId(10001L);
        consumer.setName("微信用户");
        consumer.setNickname("产文祥");
        UserInfo reviewer = new UserInfo();
        reviewer.setUserId(10002L);
        reviewer.setName("cwx");
        when(userInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(consumer, reviewer));

        PageResult<com.aicabinet.common.dto.BalanceRefundRequestDto> result =
                service.listAdmin(1L, null, null, 0, 20);

        assertEquals("产文祥", result.items().get(0).userName());
        assertEquals("cwx", result.items().get(0).reviewerName());
    }

    /** 终审通过也必须落审批人/备注：此前仅初审 updateById，终审人留痕丢失、审计回落系统账号。 */
    @Test
    void completeApprovalGate_fullyApproved_persistsReviewer() {
        BalanceRefundRequest req = pendingRequest();
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(req));
        when(approvalWorkflowService.isInstanceApproved("BALANCE_REFUND", "77")).thenReturn(true);

        BalanceRefundService.ApprovalGate gate = service.completeApprovalGate(10002L, 77L, "终审通过");

        assertTrue(gate.fullyApproved());
        ArgumentCaptor<BalanceRefundRequest> captor =
                ArgumentCaptor.forClass(BalanceRefundRequest.class);
        verify(requestMapper).updateById(captor.capture());
        assertEquals(10002L, captor.getValue().getReviewerId());
        assertEquals("终审通过", captor.getValue().getReviewRemark());
    }

    /** C05(a)：outRefundNo 稳定按切片序号（BR{id}-S{n}），重试不换号。 */
    @Test
    void debitAndMarkProcessing_assignsStableSliceNumbersAndDebits() {
        BalanceRefundRequest req = pendingRequest();
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(req));
        when(rechargeOrderMapper.findRefundablePaidByUser(10001L)).thenReturn(refundables());
        when(accountMapper.findByIdForUpdate(10001L)).thenReturn(Optional.of(account()));
        when(accountMapper.save(any())).thenAnswer(inv -> inv.getArgument(0));

        List<BalanceRefundAllocation> allocations = service.debitAndMarkProcessing(77L);

        assertEquals(2, allocations.size());
        assertEquals("BR77-S1", allocations.get(0).getOutRefundNo());
        assertEquals(500, allocations.get(0).getAmountCents());
        assertEquals("BR77-S2", allocations.get(1).getOutRefundNo());
        assertEquals(100, allocations.get(1).getAmountCents());
        // 先扣减余额（capture 冻结）再落 PROCESSING
        ArgumentCaptor<UserAccount> accountCaptor = ArgumentCaptor.forClass(UserAccount.class);
        verify(accountMapper).save(accountCaptor.capture());
        assertEquals(1400, accountCaptor.getValue().getBalanceCents());
        assertEquals(0, accountCaptor.getValue().getFrozenCents());
        ArgumentCaptor<BalanceRefundRequest> reqCaptor =
                ArgumentCaptor.forClass(BalanceRefundRequest.class);
        verify(requestMapper).updateById(reqCaptor.capture());
        assertEquals("PROCESSING", reqCaptor.getValue().getStatus());
        // 事务① 即落切片（H63 断点续退的进度依据），outRefundNo 按序号稳定
        verify(allocationMapper, org.mockito.Mockito.times(2)).insert(any(BalanceRefundAllocation.class));
    }

    /** C20：锁内重查行后做状态守卫——非 PENDING 直接 409，不再触达资金。 */
    @Test
    void review_whenRowNoLongerPending_rejectsWithConflict() {
        BalanceRefundRequest snapshot = pendingRequest();
        BalanceRefundRequest stale = pendingRequest();
        stale.setStatus("REFUNDED");
        when(requestMapper.selectById(77L)).thenReturn(snapshot);
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(stale));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(1L, 77L, true, "late review"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(paymentService, never()).refundRechargeChannelPartial(
                anyString(), anyInt(), anyString(), anyString());
        verify(balanceLedgerService, never()).change(
                anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    /**
     * G9-4 §7-B：审批实例不存在时 approve 必须显式 409。
     * 原实现 completeApproved 在无实例时静默 return ⇒ 接口 200、还写「初审通过」审计，
     * 但单据永远停在 PENDING_REVIEW（实跑复现）。
     */
    @Test
    void review_whenApprovalInstanceMissing_conflictsWithoutTouchingFunds() {
        BalanceRefundRequest req = pendingRequest();
        when(requestMapper.selectById(77L)).thenReturn(req);
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(req));
        when(approvalWorkflowService.instanceStatus("BALANCE_REFUND", "77"))
                .thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(1L, 77L, true, "approve"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason() != null && ex.getReason().contains("审批流未发起"));
        verify(approvalWorkflowService, never()).completeApproved(anyLong(), anyString(), anyString(), any());
        verify(paymentService, never()).refundRechargeChannelPartial(
                anyString(), anyInt(), anyString(), anyString());
        assertEquals("PENDING_REVIEW", req.getStatus(), "无实例不得改动单据状态");
    }

    /** C05(b)：渠道退款放在扣减提交之后；部分成功时未成功切片冲回并置 PARTIAL（H63 可续退）。 */
    @Test
    void review_channelFailsAfterDebit_reversesUnsuccessfulSlicesAndMarksPartial() {
        BalanceRefundRequest req = pendingRequest();
        when(requestMapper.selectById(77L)).thenReturn(req);
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(req));
        when(rechargeOrderMapper.findRefundablePaidByUser(10001L)).thenReturn(refundables());
        when(accountMapper.findByIdForUpdate(10001L)).thenReturn(Optional.of(account()));
        when(accountMapper.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(approvalWorkflowService.isInstanceApproved("BALANCE_REFUND", "77")).thenReturn(true);
        doNothing().when(approvalWorkflowService).completeApproved(
                anyLong(), anyString(), anyString(), any());
        doNothing().when(auditService).appendLog(anyLong(), anyString(), anyString(), anyString(), anyString());
        when(paymentService.probeChannelRefundAccepted(anyString(), anyString()))
                .thenReturn(PaymentService.SliceRefundProbe.NOT_FOUND);
        org.mockito.Mockito.doReturn(new PaymentService.ChannelRefundResult("RF-MOCK", "SUCCESS"))
                .doThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "wechat refund failed"))
                .when(paymentService).refundRechargeChannelPartial(
                        anyString(), anyInt(), anyString(), anyString());

        ResponseStatusException wrapped = assertThrows(ResponseStatusException.class,
                () -> service.review(1L, 77L, true, "approve"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, wrapped.getStatusCode());
        assertInstanceOf(IllegalStateException.class, wrapped.getCause());

        // 切片一成功、切片二失败：只冲回切片二（100 分），并置 PARTIAL（保留进度可续退）
        verify(paymentService).refundRechargeChannelPartial(
                eq("RC-1"), eq(500), anyString(), eq("BR77-S1"));
        verify(paymentService).refundRechargeChannelPartial(
                eq("RC-2"), eq(100), anyString(), eq("BR77-S2"));
        verify(balanceLedgerService).change(eq(10001L), eq(100), eq("BALANCE_REFUND_REVERSAL"),
                eq("77"), eq("BALANCE_REFUND_REVERSAL:BRTL77"), contains("冲回"));
        ArgumentCaptor<BalanceRefundRequest> reqCaptor =
                ArgumentCaptor.forClass(BalanceRefundRequest.class);
        verify(requestMapper, org.mockito.Mockito.times(3)).updateById(reqCaptor.capture());
        assertEquals("PARTIAL", reqCaptor.getValue().getStatus());
        assertTrue(reqCaptor.getValue().getFailReason() != null);
    }

    /** C05(b)：首个切片即失败 → 无成功切片，冲回全部扣减并置 FAILED。 */
    @Test
    void review_allSlicesFailOnFirstChannelCall_marksFailedAndReversesAll() {
        BalanceRefundRequest req = pendingRequest();
        when(requestMapper.selectById(77L)).thenReturn(req);
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(req));
        when(rechargeOrderMapper.findRefundablePaidByUser(10001L)).thenReturn(refundables());
        when(accountMapper.findByIdForUpdate(10001L)).thenReturn(Optional.of(account()));
        when(accountMapper.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(approvalWorkflowService.isInstanceApproved("BALANCE_REFUND", "77")).thenReturn(true);
        doNothing().when(approvalWorkflowService).completeApproved(
                anyLong(), anyString(), anyString(), any());
        doNothing().when(auditService).appendLog(anyLong(), anyString(), anyString(), anyString(), anyString());
        when(paymentService.probeChannelRefundAccepted(anyString(), anyString()))
                .thenReturn(PaymentService.SliceRefundProbe.NOT_FOUND);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "wechat down"))
                .when(paymentService).refundRechargeChannelPartial(
                        anyString(), anyInt(), anyString(), anyString());

        ResponseStatusException wrappedAll = assertThrows(ResponseStatusException.class,
                () -> service.review(1L, 77L, true, "approve"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, wrappedAll.getStatusCode());
        assertInstanceOf(IllegalStateException.class, wrappedAll.getCause());

        verify(balanceLedgerService).change(eq(10001L), eq(600), eq("BALANCE_REFUND_REVERSAL"),
                eq("77"), eq("BALANCE_REFUND_REVERSAL:BRTL77"), contains("冲回"));
        ArgumentCaptor<BalanceRefundRequest> reqCaptor =
                ArgumentCaptor.forClass(BalanceRefundRequest.class);
        verify(requestMapper, org.mockito.Mockito.times(3)).updateById(reqCaptor.capture());
        assertEquals("FAILED", reqCaptor.getValue().getStatus());
    }

    /** C05：全部切片渠道成功 → REFUNDED 终态。 */
    @Test
    void review_allChannelSlicesSucceed_marksRefunded() {
        BalanceRefundRequest req = pendingRequest();
        when(requestMapper.selectById(77L)).thenReturn(req);
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(req));
        when(rechargeOrderMapper.findRefundablePaidByUser(10001L)).thenReturn(refundables());
        when(accountMapper.findByIdForUpdate(10001L)).thenReturn(Optional.of(account()));
        when(accountMapper.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(approvalWorkflowService.isInstanceApproved("BALANCE_REFUND", "77")).thenReturn(true);
        doNothing().when(approvalWorkflowService).completeApproved(
                anyLong(), anyString(), anyString(), any());
        doNothing().when(auditService).appendLog(anyLong(), anyString(), anyString(), anyString(), anyString());
        org.mockito.Mockito.doReturn(new PaymentService.ChannelRefundResult("RF-MOCK", "SUCCESS")).when(paymentService).refundRechargeChannelPartial(
                anyString(), anyInt(), anyString(), anyString());
        BalanceRefundAllocation slice = new BalanceRefundAllocation();
        slice.setRequestId(77L);
        slice.setAmountCents(600);
        slice.setStatus("PROCESSING");
        when(allocationMapper.findByRequestId(77L)).thenReturn(List.of(slice));

        var dto = service.review(1L, 77L, true, "approve");

        assertEquals("REFUNDED", dto.status());
        verify(balanceLedgerService, never()).change(
                anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
        verify(notificationService).notifyRefundAfterCommit(10001L, "BRTL77", 600, false,
                "BALANCE_REFUND:BRTL77");
    }

    @Test
    void markRefundSuccess_retry_reusesStableNotificationKeyForGatewayDedupe() {
        BalanceRefundRequest req = pendingRequest();
        req.setStatus("REFUNDED");
        when(requestMapper.selectByIdForUpdate(77L)).thenReturn(Optional.of(req));

        service.markRefundSuccess(77L);
        service.markRefundSuccess(77L);

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(notificationService, org.mockito.Mockito.times(2)).notifyRefundAfterCommit(
                eq(10001L), eq("BRTL77"), eq(600), eq(false), keys.capture());
        assertEquals(List.of("BALANCE_REFUND:BRTL77", "BALANCE_REFUND:BRTL77"), keys.getAllValues());
    }
}
