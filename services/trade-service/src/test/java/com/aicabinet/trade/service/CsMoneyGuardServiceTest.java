package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.trade.domain.CsMoneyAction;
import com.aicabinet.trade.mapper.CsMoneyActionMapper;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** 第六轮售后客服：动钱额度/审批守卫（单笔/日累计/平台责任/管理员豁免/禁止自审）。 */
class CsMoneyGuardServiceTest {

    private CsMoneyActionMapper mapper;
    private PermissionService permissionService;
    private ApprovalWorkflowService approvalWorkflowService;
    private AdminAuditService audit;
    private CsMoneyGuardService guard;

    @BeforeEach
    void setUp() {
        mapper = mock(CsMoneyActionMapper.class);
        permissionService = mock(PermissionService.class);
        SystemConfigService config = mock(SystemConfigService.class);
        approvalWorkflowService = mock(ApprovalWorkflowService.class);
        DistributedLockService lock = mock(DistributedLockService.class);
        audit = mock(AdminAuditService.class);
        when(lock.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(config.getInt(eq(SystemConfigService.CS_MONEY_SINGLE_LIMIT_CENTS), eq(10_000)))
                .thenReturn(10_000);
        when(config.getInt(eq(SystemConfigService.CS_MONEY_DAILY_LIMIT_CENTS), eq(100_000)))
                .thenReturn(100_000);
        when(config.getInt(eq("cs.money.platform_exempt_max_cents"), eq(3_000)))
                .thenReturn(3_000);
        when(permissionService.listPermCodes(anyLong())).thenReturn(Set.of("ops:dispute:resolve"));
        when(mapper.findOpenByIntent(anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn(Optional.empty());
        when(mapper.sumDailyCents(anyLong(), any(), any())).thenReturn(0L);
        doAnswer(invocation -> {
            CsMoneyAction row = invocation.getArgument(0);
            if (row.getActionId() == null) {
                row.setActionId(42L);
            }
            return row;
        }).when(mapper).save(any(CsMoneyAction.class));
        guard = new CsMoneyGuardService(mapper, permissionService, config,
                approvalWorkflowService, lock, audit, null);
    }

    private CsMoneyGuardService.MoneyIntent intent(int amountCents, String responsibility) {
        return new CsMoneyGuardService.MoneyIntent(100000010L, "WAIVE", "T1:WAIVE",
                "T1", "O1", amountCents, responsibility, "test");
    }

    @Test
    void withinLimitReservesLedger() {
        CsMoneyGuardService.Permit permit = guard.reserve(intent(10_000, "MERCHANT"));
        assertNotNull(permit.actionId());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void singleOverLimitCreatesPendingApprovalAndThrows409() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard.reserve(intent(10_001, "MERCHANT")));
        assertEquals(409, e.getStatusCode().value());
        verify(approvalWorkflowService).startRequired(
                eq(CsMoneyGuardService.BIZ_TYPE), eq("42"), eq(100000010L), anyString());
    }

    @Test
    void platformSmallAmountExemptButLedgered() {
        // PLATFORM ≤¥30 免审但仍记台账（Permit 带 actionId）
        CsMoneyGuardService.Permit permit = guard.reserve(intent(3_000, "PLATFORM"));
        assertNotNull(permit.actionId());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void platformOverExemptMaxNeedsApproval() {
        assertThrows(ResponseStatusException.class, () -> guard.reserve(intent(3_001, "PLATFORM")));
        verify(approvalWorkflowService).startRequired(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void dailyCumulativeOverLimitNeedsApproval() {
        when(mapper.sumDailyCents(anyLong(), any(), any())).thenReturn(99_500L);
        assertThrows(ResponseStatusException.class, () -> guard.reserve(intent(1_000, "MERCHANT")));
    }

    @Test
    void opsAdminExemptFromLimitButStillLedgered() {
        when(permissionService.listPermCodes(anyLong())).thenReturn(Set.of("ops:admin"));
        CsMoneyGuardService.Permit permit = guard.reserve(intent(999_999, "PLATFORM"));
        assertNotNull(permit.actionId());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void amountBeyondIntRangeDoesNotOverflow() {
        // 批量发券总额可超 Integer.MAX_VALUE：long 全链路不得溢出成负数绕过额度
        long huge = (long) Integer.MAX_VALUE + 1L;
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard.reserve(new CsMoneyGuardService.MoneyIntent(
                        100000010L, "COUPON_BATCH_ISSUE", "1:batch:x", null, null,
                        huge, "MERCHANT", "test")));
        assertEquals(409, e.getStatusCode().value());
        org.mockito.ArgumentCaptor<CsMoneyAction> captor =
                org.mockito.ArgumentCaptor.forClass(CsMoneyAction.class);
        verify(mapper).save(captor.capture());
        assertEquals(huge, captor.getValue().getAmountCents());
        assertEquals("PENDING_APPROVAL", captor.getValue().getStatus());
    }

    @Test
    void approvedIntentIsConsumedOnRetry() {
        CsMoneyAction approved = new CsMoneyAction();
        approved.setActionId(7L);
        approved.setStatus("APPROVED");
        approved.setOperatorId(100000010L);
        approved.setAmountCents(9_999);
        when(mapper.findOpenByIntent(anyLong(), anyString(), anyString(),
                anyLong())).thenReturn(Optional.of(approved));
        CsMoneyGuardService.Permit permit = guard.reserve(intent(9_999, "MERCHANT"));
        assertEquals(7L, permit.actionId());
        assertEquals("RESERVED", approved.getStatus());
    }

    @Test
    void approverCannotApproveOwnAction() {
        CsMoneyAction pending = new CsMoneyAction();
        pending.setActionId(9L);
        pending.setStatus("PENDING_APPROVAL");
        pending.setOperatorId(100000010L);
        pending.setAmountCents(9_999);
        when(mapper.findById(9L)).thenReturn(Optional.of(pending));
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard.approve(100000010L, 9L, "同意"));
        assertEquals(403, e.getStatusCode().value());
    }

    @Test
    void systemAndZeroAmountSkipGuard() {
        assertEquals(null, guard.reserve(new CsMoneyGuardService.MoneyIntent(
                null, "COUPON_ISSUE", "1:2", null, null, 9_999, "MERCHANT", "sys")).actionId());
        assertEquals(null, guard.reserve(intent(0, "PLATFORM")).actionId());
    }

    // ── 高危2：markExecuted 实际金额覆盖前重校验 ──────────────────────────

    private CsMoneyAction ledgerRow(long actionId, String status, int reservedCents,
                                    String responsibility, Long approverId) {
        CsMoneyAction row = new CsMoneyAction();
        row.setActionId(actionId);
        row.setActionType("WAIVE");
        row.setBizRef("T1:WAIVE");
        row.setOperatorId(100000010L);
        row.setAmountCents(reservedCents);
        row.setResponsibilityParty(responsibility);
        row.setStatus(status);
        row.setApproverId(approverId);
        row.setCreatedAt(Instant.now());
        when(mapper.findById(actionId)).thenReturn(Optional.of(row));
        return row;
    }

    @Test
    void markExecutedSmallReserveLargeActualOverSingleLimitRejected() {
        CsMoneyAction row = ledgerRow(11L, "RESERVED", 100, "MERCHANT", null);
        when(mapper.sumDailyCents(anyLong(), any(), any())).thenReturn(100L);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard.markExecuted(new CsMoneyGuardService.Permit(11L), 10_001));
        assertEquals(409, e.getStatusCode().value());
        assertEquals("RESERVED", row.getStatus());
        assertEquals(100, row.getAmountCents());
        verify(mapper, never()).save(any(CsMoneyAction.class));
        verify(audit).appendLogIndependent(eq(100000010L), eq("CS_MONEY_EXECUTE_REJECTED"),
                eq("CS_MONEY_ACTION"), eq("11"), anyString());
    }

    @Test
    void markExecutedActualOverDailyLimitByIncrementRejected() {
        // 日累计 99500 已含本行预留 1000；实际 2000（单笔内）增量后 100500 > 100000。
        CsMoneyAction row = ledgerRow(12L, "RESERVED", 1_000, "MERCHANT", null);
        when(mapper.sumDailyCents(anyLong(), any(), any())).thenReturn(99_500L);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard.markExecuted(new CsMoneyGuardService.Permit(12L), 2_000));
        assertEquals(409, e.getStatusCode().value());
        assertEquals("RESERVED", row.getStatus());
        assertEquals(1_000, row.getAmountCents());
    }

    @Test
    void markExecutedActualWithinLimitExecutes() {
        CsMoneyAction row = ledgerRow(13L, "RESERVED", 100, "MERCHANT", null);
        when(mapper.sumDailyCents(anyLong(), any(), any())).thenReturn(100L);
        guard.markExecuted(new CsMoneyGuardService.Permit(13L), 200);
        assertEquals("EXECUTED", row.getStatus());
        assertEquals(200, row.getAmountCents());
        assertNotNull(row.getExecutedAt());
    }

    @Test
    void markExecutedApprovedAmountExecutes() {
        // 已批准（approverId 非空）覆盖预留额：单笔超限 + 平台责任仍放行。
        CsMoneyAction row = ledgerRow(14L, "RESERVED", 9_999, "PLATFORM", 100000099L);
        when(mapper.sumDailyCents(anyLong(), any(), any())).thenReturn(9_999L);
        guard.markExecuted(new CsMoneyGuardService.Permit(14L), 9_999);
        assertEquals("EXECUTED", row.getStatus());
        assertEquals(9_999, row.getAmountCents());
    }

    @Test
    void markExecutedApprovedButActualExceedsApprovedAmountRejected() {
        CsMoneyAction row = ledgerRow(15L, "RESERVED", 6_000, "MERCHANT", 100000099L);
        when(mapper.sumDailyCents(anyLong(), any(), any())).thenReturn(6_000L);
        assertThrows(ResponseStatusException.class,
                () -> guard.markExecuted(new CsMoneyGuardService.Permit(15L), 10_001));
        assertEquals("RESERVED", row.getStatus());
        assertEquals(6_000, row.getAmountCents());
    }

    @Test
    void markExecutedPendingApprovalRowRejected() {
        CsMoneyAction row = ledgerRow(16L, "PENDING_APPROVAL", 9_999, "MERCHANT", null);
        assertThrows(ResponseStatusException.class,
                () -> guard.markExecuted(new CsMoneyGuardService.Permit(16L), 9_999));
        assertEquals("PENDING_APPROVAL", row.getStatus());
        assertEquals(9_999, row.getAmountCents());
    }

    @Test
    void markExecutedOpsAdminExemptFromActualLimit() {
        when(permissionService.listPermCodes(anyLong())).thenReturn(Set.of("ops:admin"));
        CsMoneyAction row = ledgerRow(17L, "RESERVED", 100, "PLATFORM", null);
        guard.markExecuted(new CsMoneyGuardService.Permit(17L), 999_999);
        assertEquals("EXECUTED", row.getStatus());
        assertEquals(999_999, row.getAmountCents());
    }
}
