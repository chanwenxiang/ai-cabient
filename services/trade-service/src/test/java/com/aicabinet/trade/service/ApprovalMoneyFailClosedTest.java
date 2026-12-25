package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ApprovalDefinition;
import com.aicabinet.trade.domain.ApprovalInstance;
import com.aicabinet.trade.domain.ApprovalNode;
import com.aicabinet.trade.domain.ApprovalTask;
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
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * N2（2026-12-18 审查）回归防护：资金/承诺类审批的空审批人节点必须 fail-closed，
 * 绝不回退给提交人自审；非资金流程仍保留原回退语义。
 */
@ExtendWith(MockitoExtension.class)
class ApprovalMoneyFailClosedTest {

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
        service = new ApprovalWorkflowService(
                definitionRepository, nodeRepository, instanceRepository, taskRepository,
                permissionRepository, userDepartmentRepository, userInfoMapper, notificationService,
                permissionService, auditService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    private ApprovalNode permNode(long seq, String permCode) {
        ApprovalNode n = new ApprovalNode();
        n.setDefId(9L);
        n.setSeq((int) seq);
        n.setNodeName("资金审批节点");
        n.setAssigneeType("PERM");
        n.setAssigneeValue(permCode);
        return n;
    }

    private void stubEnabledSingleEmptyAssigneeDef(String bizType, String permCode) {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType(bizType);
        def.setEnabled(true);
        when(definitionRepository.findByBizType(bizType)).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(permNode(1, permCode)));
        when(instanceRepository.findByBizTypeAndBizId(bizType, "77")).thenReturn(Optional.empty());
        when(instanceRepository.save(any(ApprovalInstance.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        // 审批人解析为空（该 PERM 没有成员）
        when(permissionRepository.findUserIdsByPermCode(eq(permCode))).thenReturn(List.of());
    }

    @Test
    void moneyBiz_emptyApprover_failClosed_neverSelfApproves() {
        stubEnabledSingleEmptyAssigneeDef("MERCHANT_WITHDRAW", "OPS_MERCHANT_WITHDRAW_APPROVE");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.start("MERCHANT_WITHDRAW", "77", 11L, "商户提现申请"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());

        // 关键：绝不允许把审批任务派给提交人（11）或任何账号——一条任务都不该建。
        verify(taskRepository, never()).save(any(ApprovalTask.class));
        verify(notificationService, never()).notifyOpsInApp(any(), any(), any(), any(), any());
    }

    @Test
    void settlementBillAdjustment_emptyApprover_failClosed() {
        stubEnabledSingleEmptyAssigneeDef("SETTLEMENT_BILL_ADJUSTMENT", "OPS_SETTLEMENT_APPROVE");

        assertThrows(ResponseStatusException.class,
                () -> service.start("SETTLEMENT_BILL_ADJUSTMENT", "77", 12L, "月结调整"));
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void nonMoneyBiz_emptyApprover_stillFallsBackToSubmitter() {
        // 对照：非资金流程保持原「回退提交人」语义，证明本次修复未误伤。
        stubEnabledSingleEmptyAssigneeDef("OPS_NOTICE", "OPS_NOTICE_APPROVE");

        service.start("OPS_NOTICE", "77", 21L, "运营知会");
        // 回退给提交人 → 至少建一条任务，且分配对象是 21
        verify(taskRepository, times(1)).save(any(ApprovalTask.class));
    }

    @Test
    void merchantOnboard_emptyApprover_failClosed_noSelfApproval() {
        // 太松收口：商户进件纳入禁自审，空审批人且无超管可补发时 fail-closed。
        stubEnabledSingleEmptyAssigneeDef("MERCHANT_ONBOARD", "OPS_ONBOARD_APPROVE");

        assertThrows(ResponseStatusException.class,
                () -> service.start("MERCHANT_ONBOARD", "77", 21L, "入驻申请"));
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void merchantWalletAdjust_notifyOnly_emptyApproverFallsBackToSubmitter() {
        // 商户调账纯知会（调账已执行）：知会单不得阻断，空审批人回退提交人确认。
        stubEnabledSingleEmptyAssigneeDef("MERCHANT_WALLET_ADJUST", "OPS_WALLET_ADJUST_NOTIFY");

        service.start("MERCHANT_WALLET_ADJUST", "77", 21L, "调账知会");
        verify(taskRepository, times(1)).save(any(ApprovalTask.class));
    }

    @Test
    void moneyBiz_submitterInAssigneeList_removedAndFailsClosedIfNoOtherApprover() {
        // 2026-12-23 自审补洞：提交人本来就命中 PERM 审批人（如持 ops:replenishment:edit 的运营
        // 自己提交盘盈调整单）时，必须从审批人剔除；剔除后为空按 money fail-closed，绝不派给自己。
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("INVENTORY_ADJUSTMENT");
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        when(definitionRepository.findByBizType("INVENTORY_ADJUSTMENT")).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L))
                .thenReturn(List.of(permNode(1, "ops:replenishment:edit")));
        when(instanceRepository.findByBizTypeAndBizId("INVENTORY_ADJUSTMENT", "IA-1"))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(any(ApprovalInstance.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(permissionRepository.findUserIdsByPermCode(eq("ops:replenishment:edit")))
                .thenReturn(List.of(11L));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.start("INVENTORY_ADJUSTMENT", "IA-1", 11L, "盘盈调整单"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void noSelfApprovalFlag_onNonMoneyBizType_failClosed() {
        // 新流程不靠改代码加 MONEY_BIZ_TYPES：只要定义勾了 no_self_approval，同样禁止回退提交人。
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("CUSTOM_FLOW");
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        when(definitionRepository.findByBizType("CUSTOM_FLOW")).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(permNode(1, "OPS_CUSTOM")));
        when(instanceRepository.findByBizTypeAndBizId("CUSTOM_FLOW", "77")).thenReturn(Optional.empty());
        when(instanceRepository.save(any(ApprovalInstance.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        // start() 会用 instance.defId 回查定义读 no_self_approval 列
        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(permissionRepository.findUserIdsByPermCode(eq("OPS_CUSTOM"))).thenReturn(List.of());

        assertThrows(ResponseStatusException.class,
                () -> service.start("CUSTOM_FLOW", "77", 31L, "自定义资金流"));
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }
}
