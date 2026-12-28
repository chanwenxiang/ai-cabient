package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantPaymentOnboardingDto;
import com.aicabinet.common.dto.UpsertMerchantOnboardingRequest;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantPaymentOnboarding;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantPaymentOnboardingMapper;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 进件换号回归：已生效改外部商户号不得借旧批准直接生效；审批中冻结；
 * 商户/渠道身份不可改挂；第二轮提交须重开审批而非复用旧 APPROVED。
 */
@ExtendWith(MockitoExtension.class)
class MerchantOnboardingChangeNumberTest {

    @Mock private MerchantPaymentOnboardingMapper onboardingMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;

    private MerchantOnboardingService service;

    @BeforeEach
    void setUp() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                com.aicabinet.trade.domain.MerchantPaymentOnboarding.class);
        service = new MerchantOnboardingService(onboardingMapper, merchantMapper, permissionService,
                merchantScopeService, auditService, new SecurityProperties(true),
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new AlipayProperties(false, "", "", "", "", "", "", "", "", "", "", "", ""),
                new PayScoreProperties(false, false, 550, false, "", "", "", ""),
                distributedLockService, approvalWorkflowService);
    }

    private MerchantPaymentOnboarding row(String status, String externalMchId) {
        MerchantPaymentOnboarding row = new MerchantPaymentOnboarding();
        row.setOnboardingId(7L);
        row.setMerchantId("M-1");
        row.setChannel("WECHAT");
        row.setStatus(status);
        row.setExternalMchId(externalMchId);
        return row;
    }

    private void stubExisting(MerchantPaymentOnboarding row) {
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setMerchantName("测试商户");
        when(merchantMapper.findById("M-1")).thenReturn(Optional.of(merchant));
        when(onboardingMapper.findByIdForUpdate(7L)).thenReturn(Optional.of(row));
        org.mockito.Mockito.lenient().when(approvalWorkflowService.isDefinitionEnabled("MERCHANT_ONBOARD")).thenReturn(true);
    }

    private UpsertMerchantOnboardingRequest req(String status, String externalMchId) {
        return new UpsertMerchantOnboardingRequest("M-1", "WECHAT", status, externalMchId, null, null);
    }

    @Test
    void active_changeNumberStayingActive_rejected() {
        MerchantPaymentOnboarding row = row("ACTIVE", "OLD-1");
        stubExisting(row);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, 7L, req("ACTIVE", "NEW-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("OLD-1", row.getExternalMchId());
        assertEquals("ACTIVE", row.getStatus());
    }

    @Test
    void active_changeNumberResubmit_restartsApproval() {
        MerchantPaymentOnboarding row = row("ACTIVE", "OLD-1");
        stubExisting(row);
        when(approvalWorkflowService.instanceStatus("MERCHANT_ONBOARD", "7"))
                .thenReturn(Optional.of("APPROVED"));
        when(approvalWorkflowService.restartAfterApproved(eq("MERCHANT_ONBOARD"), eq("7"), eq(1L), anyString()))
                .thenReturn(true);

        MerchantPaymentOnboardingDto dto = service.upsert(1L, 7L, req("SUBMITTED", "NEW-1"));

        assertEquals("SUBMITTED", dto.status());
        assertEquals("NEW-1", dto.externalMchId());
        verify(approvalWorkflowService).restartAfterApproved(
                eq("MERCHANT_ONBOARD"), eq("7"), eq(1L), anyString());
    }

    @Test
    void submitted_changeNumber_rejected() {
        MerchantPaymentOnboarding row = row("SUBMITTED", "OLD-1");
        stubExisting(row);
        when(approvalWorkflowService.instanceStatus("MERCHANT_ONBOARD", "7"))
                .thenReturn(Optional.of("PENDING"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, 7L, req("SUBMITTED", "NEW-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("OLD-1", row.getExternalMchId());
    }

    @Test
    void active_downgradeToDraft_rejected() {
        MerchantPaymentOnboarding row = row("ACTIVE", "OLD-1");
        stubExisting(row);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, 7L, req("DRAFT", "OLD-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("ACTIVE", row.getStatus());
    }

    @Test
    void active_noteOnlyEdit_allowed() {
        MerchantPaymentOnboarding row = row("ACTIVE", "OLD-1");
        stubExisting(row);

        MerchantPaymentOnboardingDto dto = service.upsert(1L, 7L,
                new UpsertMerchantOnboardingRequest("M-1", "WECHAT", "ACTIVE", "OLD-1", null, "备注"));

        assertEquals("ACTIVE", dto.status());
        assertEquals("OLD-1", dto.externalMchId());
    }

    @Test
    void identityMismatch_rejected() {
        MerchantPaymentOnboarding row = row("DRAFT", "OLD-1");
        row.setMerchantId("M-OTHER");
        stubExisting(row);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, 7L, req("DRAFT", "NEW-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("M-OTHER", row.getMerchantId());
    }

    @Test
    void draftWithStaleApproved_resubmitRestartsApproval() {
        MerchantPaymentOnboarding row = row("DRAFT", "OLD-1");
        stubExisting(row);
        when(approvalWorkflowService.instanceStatus("MERCHANT_ONBOARD", "7"))
                .thenReturn(Optional.of("APPROVED"));
        when(approvalWorkflowService.restartAfterApproved(eq("MERCHANT_ONBOARD"), eq("7"), eq(1L), anyString()))
                .thenReturn(true);

        MerchantPaymentOnboardingDto dto = service.upsert(1L, 7L, req("SUBMITTED", "NEW-1"));

        assertEquals("SUBMITTED", dto.status());
        verify(approvalWorkflowService).restartAfterApproved(
                eq("MERCHANT_ONBOARD"), eq("7"), eq(1L), anyString());
    }

    @Test
    void draftWithPendingInstance_resubmitRejected() {
        MerchantPaymentOnboarding row = row("DRAFT", "OLD-1");
        stubExisting(row);
        when(approvalWorkflowService.instanceStatus("MERCHANT_ONBOARD", "7"))
                .thenReturn(Optional.of("PENDING"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, 7L, req("SUBMITTED", "NEW-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void create_duplicateMerchantChannel_rejected() {
        MerchantPaymentOnboarding existing = row("DRAFT", "OLD-1");
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setMerchantName("测试商户");
        when(merchantMapper.findById("M-1")).thenReturn(Optional.of(merchant));
        when(onboardingMapper.findByMerchantAndChannelForUpdate("M-1", "WECHAT"))
                .thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, null, req("DRAFT", "NEW-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("OLD-1", existing.getExternalMchId());
    }

    @Test
    void draft_directRejectedStatus_rejected() {
        MerchantPaymentOnboarding row = row("DRAFT", "OLD-1");
        stubExisting(row);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, 7L, req("REJECTED", "OLD-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("DRAFT", row.getStatus());
    }

    @Test
    void submit_approvalDisabled_rejected() {
        MerchantPaymentOnboarding row = row("DRAFT", "OLD-1");
        stubExisting(row);
        when(approvalWorkflowService.isDefinitionEnabled("MERCHANT_ONBOARD")).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, 7L, req("SUBMITTED", "OLD-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("DRAFT", row.getStatus());
    }

    @Test
    void submittedOrphan_resubmitStartsRequiredApproval() {
        MerchantPaymentOnboarding row = row("SUBMITTED", "OLD-1");
        stubExisting(row);
        when(approvalWorkflowService.instanceStatus("MERCHANT_ONBOARD", "7"))
                .thenReturn(Optional.empty(), Optional.empty(), Optional.of("PENDING"));

        MerchantPaymentOnboardingDto dto = service.upsert(1L, 7L, req("SUBMITTED", "NEW-1"));

        assertEquals("SUBMITTED", dto.status());
        assertEquals("NEW-1", dto.externalMchId());
        verify(approvalWorkflowService).startRequired(
                eq("MERCHANT_ONBOARD"), eq("7"), eq(1L), anyString());
    }

    @Test
    void review_approvedInstance_rejectRejected() {
        MerchantPaymentOnboarding row = row("SUBMITTED", "OLD-1");
        stubReview(row, "APPROVED");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(2L, 7L, false, "不通过"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("SUBMITTED", row.getStatus());
    }

    @Test
    void review_approvedInstance_approveSyncsActive() {
        MerchantPaymentOnboarding row = row("SUBMITTED", "OLD-1");
        stubReview(row, "APPROVED");

        MerchantPaymentOnboardingDto dto = service.review(2L, 7L, true, "同步");

        assertEquals("ACTIVE", dto.status());
        assertEquals(null, dto.lastSyncedAt());
    }

    @Test
    void review_rejectedInstance_approveRejected() {
        MerchantPaymentOnboarding row = row("SUBMITTED", "OLD-1");
        stubReview(row, "REJECTED");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(2L, 7L, true, "通过"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("SUBMITTED", row.getStatus());
    }

    @Test
    void review_pending_blankRejectReason_rejected() {
        MerchantPaymentOnboarding row = row("SUBMITTED", "OLD-1");
        stubReview(row, "PENDING");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(2L, 7L, false, "  "));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("SUBMITTED", row.getStatus());
    }

    private void stubReview(MerchantPaymentOnboarding row, String instanceStatus) {
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(onboardingMapper.findById(7L)).thenReturn(Optional.of(row));
        when(onboardingMapper.findByIdForUpdate(7L)).thenReturn(Optional.of(row));
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setMerchantName("测试商户");
        org.mockito.Mockito.lenient().when(merchantMapper.findById("M-1"))
                .thenReturn(Optional.of(merchant));
        when(approvalWorkflowService.instanceStatus("MERCHANT_ONBOARD", "7"))
                .thenReturn(Optional.of(instanceStatus));
    }
}
