package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ApprovalDefinition;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 后台手动发起审批守卫：资金/系统 bizType 不可预造实例。
 * 负向漂移：去掉 startManual 的 SYSTEM_BIZ_TYPES 拒绝后，下列用例会走到
 * 定义查询（mock 返回空 → 「定义不存在」）而非资金拒绝文案，断言即红。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalManualStartGuardTest {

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
    }

    @Test
    void startManual_moneyBizTypes_rejectedBeforeDefinitionLookup() {
        List<String> moneyTypes = List.of(
                "MERCHANT_WITHDRAW", "LINE_WITHDRAW", "BALANCE_REFUND",
                "BATCH_ORDER_REFUND", "PURCHASE_ORDER", "MERCHANT_WALLET_ADJUST",
                "SETTLEMENT_BILL_ADJUSTMENT", "MERCHANT_ONBOARD",
                "INVENTORY_ADJUSTMENT", "INVENTORY_LOSS_ADJUSTMENT",
                "WAREHOUSE_INBOUND", "WAREHOUSE_STOCKTAKE_DIFF",
                "CS_MONEY_ACTION", "PULL_OFF", "MERCHANT_REPLEN_REQUEST");
        for (String bizType : moneyTypes) {
            ResponseStatusException e = assertThrows(ResponseStatusException.class,
                    () -> service.startManual(1L, bizType, "999", "预造"), bizType);
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode(), bizType);
            assertTrue(e.getReason() != null && e.getReason().contains("不可手动发起"), bizType);
        }
        verify(definitionRepository, never()).findByBizType(org.mockito.ArgumentMatchers.anyString());
        verify(instanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void startManual_lowercaseMoneyBizType_alsoRejected() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.startManual(1L, " merchant_withdraw ", "999", null));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        assertTrue(e.getReason() != null && e.getReason().contains("不可手动发起"));
    }

    @Test
    void startManual_noSelfApprovalCustomDefinition_rejected() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(7L);
        def.setBizType("CUSTOM_EXPENSE");
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        when(definitionRepository.findByBizType("CUSTOM_EXPENSE")).thenReturn(Optional.of(def));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.startManual(1L, "CUSTOM_EXPENSE", "1", null));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        assertTrue(e.getReason() != null && e.getReason().contains("不可手动发起"));
    }

    @Test
    void startManual_plainCustomType_passesGuardToDefinitionLookup() {
        when(definitionRepository.findByBizType("LEAVE_REQUEST")).thenReturn(Optional.empty());

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.startManual(1L, "leave_request", "1", null));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        // 非资金自定义类型不被守卫拦：失败原因是定义不存在（且已归一大写查询）
        assertTrue(e.getReason() != null && e.getReason().contains("审批定义不存在"));
        verify(definitionRepository).findByBizType("LEAVE_REQUEST");
    }

    @Test
    void startBusinessRequired_systemBizType_bypassesManualBanButFailsLoudOnMissingConfig() {
        // 业务内部发起 SETTLEMENT_BILL_ADJUSTMENT 不得被「不可手动发起」拦（曾因误调 startManual 全量 400）
        when(definitionRepository.findByBizType("SETTLEMENT_BILL_ADJUSTMENT")).thenReturn(Optional.empty());
        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> service.startBusinessRequired("SETTLEMENT_BILL_ADJUSTMENT", "1", 1L, "月结调整", 900L));
        assertEquals(HttpStatus.BAD_REQUEST, missing.getStatusCode());
        assertTrue(missing.getReason() != null && missing.getReason().contains("审批定义不存在"));

        // 定义齐全时正常进入 start 建实例（不落入 startManual 的系统类型拒绝）
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("SETTLEMENT_BILL_ADJUSTMENT");
        def.setEnabled(true);
        when(definitionRepository.findByBizType("SETTLEMENT_BILL_ADJUSTMENT")).thenReturn(Optional.of(def));
        com.aicabinet.trade.domain.ApprovalNode node = new com.aicabinet.trade.domain.ApprovalNode();
        node.setNodeId(91L);
        node.setSeq(1);
        node.setAssigneeType("PERM");
        node.setAssigneeValue("ops:merchant-withdraw:review");
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(node));
        when(permissionRepository.findUserIdsByPermCode("ops:merchant-withdraw:review"))
                .thenReturn(List.of(2L));
        when(instanceRepository.findByBizTypeAndBizId("SETTLEMENT_BILL_ADJUSTMENT", "2"))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            com.aicabinet.trade.domain.ApprovalInstance a = inv.getArgument(0);
            a.setInstanceId(102L);
            return a;
        });

        service.startBusinessRequired("SETTLEMENT_BILL_ADJUSTMENT", "2", 1L, "月结调整", 900L);
        verify(instanceRepository).save(org.mockito.ArgumentMatchers.any());
        verify(taskRepository).save(org.mockito.ArgumentMatchers.any());
    }

    /**
     * startBusinessRequired 护栏与 startManual 同口径：小写 bizType 归一大写后
     * 查定义（此前小写误报「定义不存在」）；bizId/title 超列宽先 400，
     * 不直达 DB 500 连带回滚调用方业务单据。
     */
    @Test
    void startBusinessRequired_lowercaseTypeNormalizedBeforeDefinitionLookup() {
        when(definitionRepository.findByBizType("SETTLEMENT_BILL_ADJUSTMENT"))
                .thenReturn(Optional.empty());
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.startBusinessRequired(" settlement_bill_adjustment ", "1", 1L, "月结调整", 900L));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        assertTrue(e.getReason() != null && e.getReason().contains("审批定义不存在"));
        verify(definitionRepository).findByBizType("SETTLEMENT_BILL_ADJUSTMENT");
    }

    @Test
    void startBusinessRequired_overlongBizIdOrTitle_rejectedBeforeDefinitionLookup() {
        ResponseStatusException idEx = assertThrows(ResponseStatusException.class,
                () -> service.startBusinessRequired("SETTLEMENT_BILL_ADJUSTMENT",
                        "1".repeat(65), 1L, "月结调整", 900L));
        assertEquals(HttpStatus.BAD_REQUEST, idEx.getStatusCode());
        assertTrue(idEx.getReason() != null && idEx.getReason().contains("业务单号上限 64 字"));

        ResponseStatusException titleEx = assertThrows(ResponseStatusException.class,
                () -> service.startBusinessRequired("SETTLEMENT_BILL_ADJUSTMENT",
                        "1", 1L, "题".repeat(161), 900L));
        assertEquals(HttpStatus.BAD_REQUEST, titleEx.getStatusCode());
        assertTrue(titleEx.getReason() != null && titleEx.getReason().contains("审批标题上限 160 字"));

        verify(definitionRepository, never()).findByBizType(org.mockito.ArgumentMatchers.anyString());
        verify(instanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }
}
