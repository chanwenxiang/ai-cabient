package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ApprovalDefinition;
import com.aicabinet.trade.domain.ApprovalInstance;
import com.aicabinet.trade.domain.ApprovalNode;
import com.aicabinet.trade.mapper.ApprovalDefinitionMapper;
import com.aicabinet.trade.mapper.ApprovalInstanceMapper;
import com.aicabinet.trade.mapper.ApprovalNodeMapper;
import com.aicabinet.trade.mapper.ApprovalTaskMapper;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 调账类带符号金额显式登记（V656）：方向落 signed_amount_cents，展示不再靠
 * 解析标题反推符号——标题文案改动（加后缀/括号/空格）时负向调账不得显成正向。
 * 分级口径不变：amount_cents/effective 恒存绝对值。存量实例 signed 为 null
 * 时仍回退标题解析兜底。金额均为整数分。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalSignedAmountTest {

    private static final long SUBMITTER = 100_000_002L;
    private static final long REVIEWER = 100_000_009L;

    @Mock private ApprovalDefinitionMapper definitionRepository;
    @Mock private ApprovalNodeMapper nodeRepository;
    @Mock private ApprovalInstanceMapper instanceRepository;
    @Mock private ApprovalTaskMapper taskRepository;
    @Mock private OpsPermissionMapper permissionRepository;
    @Mock private OpsUserDepartmentMapper userDepartmentRepository;
    @Mock private UserInfoMapper userInfoMapper;
    @Mock private NotificationService notificationService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;

    private ApprovalWorkflowService service;

    @BeforeEach
    void setUp() {
        service = new ApprovalWorkflowService(definitionRepository, nodeRepository,
                instanceRepository, taskRepository, permissionRepository, userDepartmentRepository,
                userInfoMapper, notificationService, permissionService, auditService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(permissionRepository.findUserIdsByPermCode(anyString()))
                .thenReturn(List.of(REVIEWER));
    }

    private void stubDef(String bizType) {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(5L);
        def.setBizType(bizType);
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        ApprovalNode node = new ApprovalNode();
        node.setNodeId(5L);
        node.setDefId(5L);
        node.setSeq(1);
        node.setNodeName("审核");
        node.setAssigneeType("PERM");
        node.setAssigneeValue("ops:finance:review");
        node.setPassRule("ANY");
        when(definitionRepository.findByBizType(bizType)).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L)).thenReturn(List.of(node));
        when(instanceRepository.findByBizTypeAndBizId(eq(bizType), anyString()))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(any(ApprovalInstance.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    private static ApprovalInstance instance(String bizType, Long amountCents,
                                             Long signedAmountCents, String title) {
        ApprovalInstance inst = new ApprovalInstance();
        inst.setBizType(bizType);
        inst.setAmountCents(amountCents);
        inst.setSignedAmountCents(signedAmountCents);
        inst.setTitle(title);
        return inst;
    }

    @Test
    void negativeSettlementAdjustment_storesAbsForGradingAndSignedForDisplay() {
        stubDef("SETTLEMENT_BILL_ADJUSTMENT");

        service.start("SETTLEMENT_BILL_ADJUSTMENT", "ADJ1", SUBMITTER,
                "月结调整（扣减）", -12_345L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals(12_345L, saved.getValue().getAmountCents());
        assertEquals(12_345L, saved.getValue().getEffectiveAmountCents());
        assertEquals(-12_345L, saved.getValue().getSignedAmountCents());
        assertEquals(-12_345L, ApprovalWorkflowService.displayAmountCents(saved.getValue()));
    }

    @Test
    void negativeWalletAdjust_storesSignedAmount() {
        stubDef("MERCHANT_WALLET_ADJUST");

        service.start("MERCHANT_WALLET_ADJUST", "REQ1", SUBMITTER,
                "商户调账 某商户", -50_000L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals(50_000L, saved.getValue().getAmountCents());
        assertEquals(-50_000L, saved.getValue().getSignedAmountCents());
    }

    @Test
    void display_explicitSignedWinsOverTitleWording() {
        // 标题已改版式/带正号字样，显式登记的负向不得被标题带偏
        assertEquals(-12_345L, ApprovalWorkflowService.displayAmountCents(instance(
                "SETTLEMENT_BILL_ADJUSTMENT", 12_345L, -12_345L,
                "月结调整 ADJ1 商户=M1 调整=123.45元（已复核）")));
        assertEquals(12_345L, ApprovalWorkflowService.displayAmountCents(instance(
                "MERCHANT_WALLET_ADJUST", 12_345L, 12_345L,
                "商户调账 某商户 ¥-123.45")));
    }

    @Test
    void display_legacyInstanceWithoutSigned_fallsBackToTitle() {
        assertEquals(-12_345L, ApprovalWorkflowService.displayAmountCents(instance(
                "SETTLEMENT_BILL_ADJUSTMENT", 12_345L, null,
                "月结调整 ADJ1 商户=M1 调整=-123.45元")));
        assertEquals(-12_345L, ApprovalWorkflowService.displayAmountCents(instance(
                "MERCHANT_WALLET_ADJUST", null, null,
                "商户调账 某商户 ¥-123.45")));
    }

    @Test
    void negativeAmountForNonAdjustType_rejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.start("MERCHANT_WITHDRAW", "W1", SUBMITTER, "提现", -100L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void nonAdjustDisplay_ignoresSignedColumn() {
        assertEquals(12_345L, ApprovalWorkflowService.displayAmountCents(instance(
                "MERCHANT_WITHDRAW", 12_345L, -12_345L, "提现")));
        assertNull(ApprovalWorkflowService.displayAmountCents(instance(
                "MERCHANT_WITHDRAW", null, null, "提现")));
    }
}
