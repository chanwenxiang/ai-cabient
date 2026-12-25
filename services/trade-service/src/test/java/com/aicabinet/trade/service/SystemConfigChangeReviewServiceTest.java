package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.SystemConfigChangeRequestMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V639 太严放宽：撤回自己单 / 无可用复核人预警 / 超管破窗（TOTP+原因+1h 延迟可撤回）/
 * 到期扫描生效。有可用复核人时破窗必须拒绝（不得退化为自批）。
 */
class SystemConfigChangeReviewServiceTest {

    private static final Long ADMIN = 100000001L;
    private static final Long OTHER = 100000002L;
    private static final long REQUEST_ID = 42L;

    private SystemConfigChangeRequestMapper repository;
    private SystemConfigService systemConfigService;
    private PermissionService permissionService;
    private OpsPermissionMapper permissionRepository;
    private OpsTwoFactorService twoFactorService;
    private SystemConfigChangeReviewService service;

    @BeforeEach
    void setUp() {
        repository = mock(SystemConfigChangeRequestMapper.class);
        systemConfigService = mock(SystemConfigService.class);
        permissionService = mock(PermissionService.class);
        permissionRepository = mock(OpsPermissionMapper.class);
        twoFactorService = mock(OpsTwoFactorService.class);
        service = new SystemConfigChangeReviewService(
                repository, systemConfigService, permissionService, mock(AdminAuditService.class));
        service.setPermissionRepository(permissionRepository);
        service.setTwoFactorService(twoFactorService);
        service.setSelf(service);
        when(permissionRepository.findUserIdsByPermCode(anyString())).thenReturn(List.of());
        when(permissionService.hasPermission(ADMIN, "ops:admin")).thenReturn(true);
    }

    private SystemConfigChangeRequest pending(Long requesterId, String status) {
        SystemConfigChangeRequest req = new SystemConfigChangeRequest();
        req.setRequestId(REQUEST_ID);
        req.setConfigKey("ops.config.dual_review.enabled");
        req.setAction("UPSERT");
        req.setOldValue("true");
        req.setNewValue("false");
        req.setRequesterId(requesterId);
        req.setStatus(status);
        req.setCreatedAt(Instant.now());
        when(repository.findById(REQUEST_ID)).thenReturn(Optional.of(req));
        return req;
    }

    @Test
    void withdraw_ownPending_allowed() {
        pending(ADMIN, "PENDING");
        when(repository.casWithdraw(eq(REQUEST_ID), eq(ADMIN), any())).thenReturn(1);

        var view = service.withdraw(ADMIN, REQUEST_ID);

        assertEquals("WITHDRAWN", view.status());
    }

    @Test
    void withdraw_othersRequest_forbidden() {
        pending(OTHER, "PENDING");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.withdraw(ADMIN, REQUEST_ID));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(repository, never()).casWithdraw(anyLong(), anyLong(), any());
    }

    @Test
    void withdraw_breakGlassPending_revokesBeforeEffective() {
        pending(ADMIN, "BREAK_GLASS_PENDING");
        when(repository.casWithdraw(eq(REQUEST_ID), eq(ADMIN), any())).thenReturn(1);

        assertEquals("WITHDRAWN", service.withdraw(ADMIN, REQUEST_ID).status());
    }

    @Test
    void reviewerAvailability_noOtherReviewer_warns() {
        when(permissionRepository.findUserIdsByPermCode("ops:config:edit"))
                .thenReturn(List.of(ADMIN));

        var availability = service.reviewerAvailability(ADMIN);

        assertFalse(availability.hasAvailableReviewer());
        assertTrue(availability.warning().contains("无可用复核人"));
    }

    @Test
    void reviewerAvailability_otherReviewerExists_noWarning() {
        when(permissionRepository.findUserIdsByPermCode("ops:config:edit"))
                .thenReturn(List.of(ADMIN, OTHER));

        var availability = service.reviewerAvailability(ADMIN);

        assertTrue(availability.hasAvailableReviewer());
        assertEquals(1, availability.availableReviewerCount());
    }

    @Test
    void breakGlass_noReviewer_totpAndReason_delayedOneHour() {
        pending(ADMIN, "PENDING");
        when(repository.casBreakGlass(eq(REQUEST_ID), eq(ADMIN), eq("单超管紧急调整"), any()))
                .thenReturn(1);
        Instant before = Instant.now();

        var view = service.breakGlass(ADMIN, REQUEST_ID, "123456", "单超管紧急调整");

        assertEquals("BREAK_GLASS_PENDING", view.status());
        assertTrue(view.breakGlass());
        assertFalse(view.effectiveAt().isBefore(before.plusSeconds(3590)));
        assertFalse(view.effectiveAt().isAfter(Instant.now().plusSeconds(3610)));
        verify(twoFactorService).verifyStepUpTotp(ADMIN, "123456");
        // 破窗不立即生效
        verify(systemConfigService, never()).applyApprovedChange(
                anyString(), anyString(), any(), anyLong(), anyString());
    }

    @Test
    void breakGlass_reviewerAvailable_rejectedWithoutBurningTotp() {
        pending(ADMIN, "PENDING");
        when(permissionRepository.findUserIdsByPermCode("ops:config:edit"))
                .thenReturn(List.of(OTHER));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.breakGlass(ADMIN, REQUEST_ID, "123456", "想单人改"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(twoFactorService, never()).verifyStepUpTotp(anyLong(), anyString());
        verify(repository, never()).casBreakGlass(anyLong(), anyLong(), anyString(), any());
    }

    @Test
    void breakGlass_blankReason_rejected() {
        pending(ADMIN, "PENDING");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.breakGlass(ADMIN, REQUEST_ID, "123456", "  "));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void breakGlass_notRequester_forbidden() {
        pending(OTHER, "PENDING");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.breakGlass(ADMIN, REQUEST_ID, "123456", "替别人破窗"));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void applyDueBreakGlass_dueRequest_appliesAndCounts() {
        SystemConfigChangeRequest req = pending(ADMIN, "BREAK_GLASS_PENDING");
        req.setEffectiveAt(Instant.now().minusSeconds(60));
        req.setBreakGlassReason("单超管紧急调整");
        when(repository.findDueBreakGlass(any(), eq(100))).thenReturn(List.of(req));
        when(repository.casApplyBreakGlass(eq(REQUEST_ID), any())).thenReturn(1);

        int applied = service.applyDueBreakGlass();

        assertEquals(1, applied);
        verify(systemConfigService).applyApprovedChange(
                eq("ops.config.dual_review.enabled"), eq("false"), any(), eq(ADMIN), eq("true"));
    }

    @Test
    void applyDueBreakGlass_notYetDue_doesNotApply() {
        SystemConfigChangeRequest req = pending(ADMIN, "BREAK_GLASS_PENDING");
        req.setEffectiveAt(Instant.now().plusSeconds(3600));

        assertFalse(service.applyOneBreakGlass(REQUEST_ID));
        verify(repository, never()).casApplyBreakGlass(anyLong(), any());
    }
}
