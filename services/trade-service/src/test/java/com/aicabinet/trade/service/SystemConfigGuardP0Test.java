package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.MerchantDailyReportProperties;
import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.QrProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.config.WeChatWebProperties;
import com.aicabinet.trade.domain.SystemConfig;
import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.aicabinet.trade.domain.SystemConfigHistory;
import com.aicabinet.trade.mapper.SystemConfigChangeRequestMapper;
import com.aicabinet.trade.mapper.SystemConfigHistoryMapper;
import com.aicabinet.trade.mapper.SystemConfigMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * 落码自审 B 路配置守卫 P0/P1：双人复核开关不可单人关闭、元单位键校验真触发、
 * 危险键清单补漏（cs.money/refund.self/settlement.anomaly/dispute.auto_waive/
 * compensation.*）、V606 九键注册可重建、复核单时效/去重/验旧值。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SystemConfigGuardP0Test {

    @Mock private SystemConfigMapper repository;
    @Mock private SystemConfigHistoryMapper historyRepository;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SystemConfigChangeRequestMapper changeRepository;

    private SystemConfigService service;

    @BeforeEach
    void setUp() {
        service = new SystemConfigService(
                repository, historyRepository, auditService,
                new SecurityProperties(false),
                new AlipayProperties(false, "", "", "", "", "", "", "", "", "", "", "", ""),
                new AlipayMiniProperties(false, ""),
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new PayScoreProperties(false, false, 550, false, "", "", "", ""),
                new WeChatWebProperties(false, "", ""),
                new WeChatMiniAppProperties(false, "", "", "", "", "", "", "", "", "", "", "formal"),
                new QrProperties("", "", "", "", ""),
                MerchantDailyReportProperties.disabled(),
                distributedLockService, null);
        ReflectionTestUtils.setField(service, "self", service);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
        lenient().when(repository.save(any(SystemConfig.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(historyRepository.save(any(SystemConfigHistory.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(repository.findByIdForUpdate(anyString())).thenReturn(Optional.empty());
        lenient().when(repository.findById(anyString())).thenReturn(Optional.empty());
        lenient().when(changeRepository.findPendingByKeyAction(anyString(), anyString()))
                .thenReturn(Optional.empty());
        lenient().when(changeRepository.insert(any(SystemConfigChangeRequest.class)))
                .thenAnswer(inv -> {
                    inv.<SystemConfigChangeRequest>getArgument(0).setRequestId(42L);
                    return 1;
                });
    }

    private void existingRow(String key, String value) {
        SystemConfig row = new SystemConfig();
        row.setConfigKey(key);
        row.setConfigValue(value);
        when(repository.findByIdForUpdate(key)).thenReturn(Optional.of(row));
        when(repository.findById(key)).thenReturn(Optional.of(row));
    }

    // ── B1 双人复核开关本身 ──────────────────────────────────────────────

    @Test
    void dualReview_typoValue_rejected400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(
                        SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "ture", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    void dualReview_closeBySingleOperator_goesToReview409NotSaved() {
        existingRow(SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "true");
        service.setChangeRequestRepository(changeRepository);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(
                        SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "false", "d", 9L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("双人复核"));
        verify(changeRepository).insert(any(SystemConfigChangeRequest.class));
        verify(repository, never()).save(any());
    }

    @Test
    void dualReview_closeWhenAlreadyOff_stillRequiresReview() {
        existingRow(SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "false");
        service.setChangeRequestRepository(changeRepository);
        assertThrows(ResponseStatusException.class,
                () -> service.upsert(
                        SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "0", "d", 9L));
        verify(changeRepository).insert(any(SystemConfigChangeRequest.class));
        verify(repository, never()).save(any());
    }

    @Test
    void dualReview_closeWithoutReviewStore_failClosed409() {
        existingRow(SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "true");
        // 未注入 changeRequestRepository：不得退化为单人直写关闭
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(
                        SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "false", "d", 9L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    void dualReview_typoStoredValue_readAsEnabledAndDangerousChangeReviewed() {
        existingRow(SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED, "ture");
        existingRow(SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1000");
        assertTrue(service.dualReviewEnabled());
        service.setChangeRequestRepository(changeRepository);
        assertThrows(ResponseStatusException.class,
                () -> service.upsert(
                        SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1200", "d", 9L));
        verify(repository, never()).save(any());
    }

    // ── B2 元单位资金键校验真触发 ────────────────────────────────────────

    @Test
    void fundYuanKey_invalidAndOverCeiling_rejected_validDecimalSaves() {
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.PLATFORM_FUND_PLAN_BUFFER_YUAN, "12.345", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.PLATFORM_FUND_PLAN_BUFFER_YUAN, "100000.01", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.previewChange(
                SystemConfigService.PLATFORM_FUND_RECON_TOLERANCE_YUAN, "abc"));
        verify(repository, never()).save(any());
        service.upsert(SystemConfigService.PLATFORM_FUND_PLAN_BUFFER_YUAN, "500.50", "d",
                SystemConfigService.SYSTEM_OPERATOR_ID);
        verify(repository).save(any(SystemConfig.class));
    }

    // ── B3 危险键清单补漏 ────────────────────────────────────────────────

    @Test
    void dangerousFamilies_allCoveredAndRegistered() {
        List<String> keys = List.of(
                SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED,
                SystemConfigService.CS_MONEY_SINGLE_LIMIT_CENTS,
                SystemConfigService.CS_MONEY_DAILY_LIMIT_CENTS,
                SystemConfigService.REFUND_SELF_MAX_HOURS,
                SystemConfigService.REFUND_SELF_MAX_CENTS,
                SystemConfigService.REFUND_SELF_MAX_DAILY,
                SystemConfigService.REFUND_SELF_RISK_WINDOW_DAYS,
                SystemConfigService.REFUND_SELF_RISK_MAX_COUNT,
                SystemConfigService.REFUND_SELF_RISK_MAX_RATIO_PERCENT,
                SystemConfigService.REFUND_SELF_PARTIAL_ENABLED,
                SystemConfigService.SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS,
                SystemConfigService.SETTLEMENT_ANOMALY_MAX_ITEMS,
                SystemConfigService.DISPUTE_AUTO_WAIVE_ENABLED,
                SystemConfigService.DISPUTE_AUTO_WAIVE_HOURS,
                SystemConfigService.DISPUTE_AUTO_WAIVE_MAX_PER_ROUND,
                SystemConfigService.DISPUTE_AUTO_WAIVE_PER_USER_MAX,
                SystemConfigService.DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS,
                SystemConfigService.COMPENSATION_MISCHARGE_FULL_REFUND,
                SystemConfigService.COMPENSATION_MISCHARGE_COUPON_CENTS,
                SystemConfigService.COMPENSATION_EXPIRED_ITEM_MULTIPLIER,
                SystemConfigService.COMPENSATION_EXPIRED_ITEM_CAP_CENTS,
                SystemConfigService.COMPENSATION_DISPUTE_OVERDUE_HOURS,
                SystemConfigService.COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS,
                SystemConfigService.COMPENSATION_APPROVAL_AUTO_MAX_CENTS,
                SystemConfigService.COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS,
                SystemConfigService.ACCOUNT_DELETE_NEWCOMER_COOLDOWN_DAYS);
        for (String key : keys) {
            assertTrue(SystemConfigService.isDangerousKey(key), key + " 应入危险族");
            assertTrue(SystemConfigService.isRegisteredKey(key), key + " 应已注册");
        }
    }

    @Test
    void numericValidation_newFamilies_rejectIllegalAndOverCeiling() {
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.CS_MONEY_SINGLE_LIMIT_CENTS, "-1", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.CS_MONEY_DAILY_LIMIT_CENTS, "10000001", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.REFUND_SELF_MAX_HOURS, "abc", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS, "0", "d", null));
        // 自动免单小时 0 = 立即免单放钱，必须拒绝
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.DISPUTE_AUTO_WAIVE_HOURS, "0", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.COMPENSATION_EXPIRED_ITEM_MULTIPLIER, "0", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.COMPENSATION_EXPIRED_ITEM_MULTIPLIER, "101", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.ACCOUNT_DELETE_NEWCOMER_COOLDOWN_DAYS, "3651", "d", null));
        verify(repository, never()).save(any());
    }

    @Test
    void booleanValidation_newSwitches_rejectTypo() {
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.DISPUTE_AUTO_WAIVE_ENABLED, "yes", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.COMPENSATION_MISCHARGE_FULL_REFUND, "ture", "d", null));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.REFUND_SELF_PARTIAL_ENABLED, "on", "d", null));
        verify(repository, never()).save(any());
    }

    @Test
    void configKeyConstantPattern_rejectsUrlDescriptionAndVersion() {
        // 橙项A：含点常量不再自动成键——URL/描述/版本/前缀/审计 action 一律排除
        org.junit.jupiter.api.Assertions.assertFalse(
                SystemConfigService.isConfigKeyConstant("https://example.com/callback"));
        org.junit.jupiter.api.Assertions.assertFalse(
                SystemConfigService.isConfigKeyConstant("运营管理系统 v1.2"));
        org.junit.jupiter.api.Assertions.assertFalse(
                SystemConfigService.isConfigKeyConstant("1.5.0"));
        org.junit.jupiter.api.Assertions.assertFalse(
                SystemConfigService.isConfigKeyConstant(SystemConfigService.MERCHANT_WITHDRAW_FEE_BPS_PREFIX));
        org.junit.jupiter.api.Assertions.assertFalse(
                SystemConfigService.isConfigKeyConstant(SystemConfigService.CONFIG_ACTION_UPSERT));
        assertTrue(SystemConfigService.isConfigKeyConstant(SystemConfigService.OPS_BRAND_LOGO_URL));
        assertTrue(SystemConfigService.isRegisteredKey(SystemConfigService.OPS_BRAND_LOGO_URL));
    }

    // ── B4 V606 九键注册可重建 ───────────────────────────────────────────

    @Test
    void v606NineKeys_registeredAndRecreatableAfterDelete() {
        List<String> nine = List.of(
                "account.delete.newcomer_cooldown_days",
                "compensation.mischarge.full_refund",
                "compensation.mischarge.coupon_cents",
                "compensation.expired_item.multiplier",
                "compensation.expired_item.cap_cents",
                "compensation.dispute_overdue.hours",
                "compensation.dispute_overdue.coupon_cents",
                "compensation.approval.auto_max_cents",
                "compensation.approval.supervisor_max_cents");
        for (String key : nine) {
            assertTrue(SystemConfigService.isRegisteredKey(key), key + " 未注册删后无法重建");
        }
        // 行已删除（findByIdForUpdate 空）时仍可经运营台重建，不再报未注册
        service.upsert("compensation.mischarge.coupon_cents", "600", "d",
                SystemConfigService.SYSTEM_OPERATOR_ID);
        service.upsert("account.delete.newcomer_cooldown_days", "180", "d",
                SystemConfigService.SYSTEM_OPERATOR_ID);
        verify(repository, org.mockito.Mockito.times(2)).save(any(SystemConfig.class));
    }

    // ── P1 复核单时效 / 去重 / 验旧值 ────────────────────────────────────

    private SystemConfigChangeRequest pendingReq(long id, String oldValue, String newValue,
                                                 Instant createdAt) {
        SystemConfigChangeRequest req = new SystemConfigChangeRequest();
        req.setRequestId(id);
        req.setConfigKey(SystemConfigService.PLATFORM_COMMISSION_RATE_BPS);
        req.setAction("UPSERT");
        req.setOldValue(oldValue);
        req.setNewValue(newValue);
        req.setRequesterId(7L);
        req.setStatus("PENDING");
        req.setCreatedAt(createdAt);
        return req;
    }

    @Test
    void review_expiredRequest_approveRejectedNotApplied() {
        var repo = mock(SystemConfigChangeRequestMapper.class);
        var config = mock(SystemConfigService.class);
        var review = new SystemConfigChangeReviewService(
                repo, config, mock(PermissionService.class), mock(AdminAuditService.class));
        when(repo.findById(1L)).thenReturn(Optional.of(
                pendingReq(1L, "1000", "1200", Instant.now().minusSeconds(73 * 3600))));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> review.approve(9L, 1L, null));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(repo, never()).casReview(any(), any(), any(), any(), any());
        verify(config, never()).applyApprovedChange(any(), any(), any(), any(), any());
    }

    @Test
    void review_staleOldValue_approvePropagates409() {
        var repo = mock(SystemConfigChangeRequestMapper.class);
        var config = mock(SystemConfigService.class);
        var review = new SystemConfigChangeReviewService(
                repo, config, mock(PermissionService.class), mock(AdminAuditService.class));
        when(repo.findById(1L)).thenReturn(Optional.of(
                pendingReq(1L, "1000", "1200", Instant.now())));
        when(repo.casReview(eq(1L), eq("APPROVED"), eq(9L), any(), any())).thenReturn(1);
        when(config.applyApprovedChange(any(), any(), any(), any(), eq("1000")))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "陈旧批准"));
        assertThrows(ResponseStatusException.class, () -> review.approve(9L, 1L, null));
    }

    @Test
    void applyApproved_staleOldValue_rejectedInsideLock_freshValueSaves() {
        existingRow(SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1500");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyApprovedChange(
                        SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1200", null, 9L,
                        "1000"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(repository, never()).save(any());

        existingRow(SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1000");
        service.applyApprovedChange(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1200", null, 9L, "1000");
        verify(repository).save(any(SystemConfig.class));
    }

    @Test
    void applyApprovedDelete_staleOldValue_rejected() {
        existingRow(SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1500");
        assertThrows(ResponseStatusException.class,
                () -> service.applyApprovedDelete(
                        SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, 9L, "1000"));
        verify(repository, never()).deleteById(anyString());
    }

    @Test
    void createChangeRequest_sameIntentDedupReturnsExisting() {
        service.setChangeRequestRepository(changeRepository);
        when(changeRepository.findPendingByKeyAction(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "UPSERT"))
                .thenReturn(Optional.of(pendingReq(7L, "1000", "1200", Instant.now())));
        long id = service.createChangeRequest(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "UPSERT",
                "1000", "1200", null, null, 7L);
        assertEquals(7L, id);
        verify(changeRepository, never()).insert(any());
    }

    @Test
    void createChangeRequest_differentIntent_conflictsWithExisting() {
        service.setChangeRequestRepository(changeRepository);
        when(changeRepository.findPendingByKeyAction(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "UPSERT"))
                .thenReturn(Optional.of(pendingReq(7L, "1000", "1200", Instant.now())));
        assertThrows(ResponseStatusException.class, () -> service.createChangeRequest(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "UPSERT",
                "1000", "1500", null, null, 7L));
        verify(changeRepository, never()).insert(any());
    }

    @Test
    void createChangeRequest_expiredPending_expiredThenNewInserted() {
        service.setChangeRequestRepository(changeRepository);
        when(changeRepository.findPendingByKeyAction(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "UPSERT"))
                .thenReturn(Optional.of(pendingReq(
                        7L, "1000", "1200", Instant.now().minusSeconds(73 * 3600))));
        long id = service.createChangeRequest(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "UPSERT",
                "1000", "1500", null, null, 7L);
        assertEquals(42L, id);
        verify(changeRepository).expirePending(eq(7L), any());
        verify(changeRepository).insert(any(SystemConfigChangeRequest.class));
    }

    // ── 告警升级链防误开跨项校验（2026-12-30） ──────────────────────────

    @Test
    void escalationMissing_offAllowsIncomplete_onNamesEveryMissingItem() {
        assertTrue(SystemConfigService.escalationMissingRequirements(
                "false", "", "", "", "").isEmpty());
        java.util.List<String> missing = SystemConfigService.escalationMissingRequirements(
                "true", "", "[]", "", "");
        assertEquals(3, missing.size());
        assertTrue(missing.toString().contains("escalation_phone_webhook"));
        assertTrue(missing.toString().contains("oncall_roster"));
        assertTrue(missing.toString().contains("escalation_types"));
    }

    @Test
    void escalationMissing_completeChainOrSuperPhoneFallback_passes() {
        assertTrue(SystemConfigService.escalationMissingRequirements(
                "true", "DISPUTE_SLA_OVERDUE", "[]", "13800000000",
                "https://example.invalid/hook").isEmpty());
        assertTrue(SystemConfigService.escalationMissingRequirements(
                "true", "DISPUTE_SLA_OVERDUE",
                "[{\"name\":\"张三\",\"phone\":\"13800000000\"}]", "",
                "https://example.invalid/hook").isEmpty());
    }

    @Test
    void escalationEnable_incomplete_rejected400BeforeReviewAndNotSaved() {
        existingRow(SystemConfigService.OPS_ALERT_ESCALATION_ENABLED, "false");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(
                        SystemConfigService.OPS_ALERT_ESCALATION_ENABLED, "true", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("escalation_phone_webhook"));
        verify(repository, never()).save(any());
    }

    @Test
    void escalationClearTypesWhileEnabled_rejected400() {
        existingRow(SystemConfigService.OPS_ALERT_ESCALATION_ENABLED, "true");
        existingRow(SystemConfigService.OPS_ALERT_ESCALATION_TYPES, "DISPUTE_SLA_OVERDUE");
        existingRow(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE, "13800000000");
        existingRow(SystemConfigService.OPS_ALERT_ESCALATION_PHONE_WEBHOOK,
                "https://example.invalid/hook");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(
                        SystemConfigService.OPS_ALERT_ESCALATION_TYPES, "", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("escalation_types"));
        verify(repository, never()).save(any());
    }
}
