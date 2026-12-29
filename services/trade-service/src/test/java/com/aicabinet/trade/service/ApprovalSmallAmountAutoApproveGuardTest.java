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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 节点金额门槛绕过收口：门槛可经定义 API 调高（validateNodeDto 只校验非负与
 * min≤max），此前 start() 无适用节点即无条件 APPROVED 小额自过，提现/余额退款/
 * 批量退款任意金额可静默自过、绕 maker-checker 与单人自批上限。
 *
 * <p>口径：仅白名单小额类型（PULL_OFF 当日累计 ≤¥200、WAREHOUSE_STOCKTAKE_DIFF
 * ≤¥500，种子上限封顶，门槛调高不放大额度）与非资金/非系统/非禁自审自定义类型
 * 在「金额低于全部节点 min」时自过；其余无适用节点（门槛调高、超全部 max、
 * 门槛空档）一律 409 fail-closed。金额均为整数分。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalSmallAmountAutoApproveGuardTest {

    private static final long SUBMITTER = 100_000_002L;
    /** 被调高的节点门槛：高于任何正常单笔金额，旧逻辑下整单静默自过。 */
    private static final long RAISED_MIN_CENTS = 10_000_000L;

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

    private static ApprovalNode node(Long minAmountCents, Long maxAmountCents) {
        ApprovalNode n = new ApprovalNode();
        n.setNodeId(1L);
        n.setDefId(5L);
        n.setSeq(1);
        n.setNodeName("审核");
        n.setAssigneeType("PERM");
        n.setAssigneeValue("ops:finance:review");
        n.setPassRule("ANY");
        n.setMinAmountCents(minAmountCents);
        n.setMaxAmountCents(maxAmountCents);
        return n;
    }

    private void stubDef(String bizType, boolean noSelfApproval, ApprovalNode... nodes) {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(5L);
        def.setBizType(bizType);
        def.setEnabled(true);
        def.setNoSelfApproval(noSelfApproval);
        when(definitionRepository.findByBizType(bizType)).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L)).thenReturn(List.of(nodes));
        when(instanceRepository.findByBizTypeAndBizId(eq(bizType), anyString()))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(any(ApprovalInstance.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        // 日累计类型（提现/退款/下架/盘点差异）当日累计为 0，判定金额=本单金额
        when(instanceRepository.sumAmountCentsBySubmitterSince(eq(bizType), anyLong(), any(), anyString()))
                .thenReturn(0L);
    }

    private void assertConflictAndNeverApproved(org.junit.jupiter.api.function.Executable start) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, start);
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(instanceRepository, never()).save(any(ApprovalInstance.class));
        verify(taskRepository, never()).save(any(ApprovalTask.class));
        verify(auditService, never()).appendLog(anyLong(),
                eq("APPROVAL_AUTO_APPROVED_SMALL_AMOUNT"), anyString(), anyString(), anyString());
    }

    @Test
    void withdrawNodeMinRaised_start_conflictNeverAutoApproves() {
        // ¥6000 提现（超单人自批上限 ¥5000）+ 节点 min 被调高：旧逻辑静默 APPROVED
        stubDef("MERCHANT_WITHDRAW", true, node(RAISED_MIN_CENTS, null));

        assertConflictAndNeverApproved(
                () -> service.start("MERCHANT_WITHDRAW", "W1", SUBMITTER, "提现", 600_000L));
    }

    @Test
    void balanceAndBatchRefundNodeMinRaised_startRequired_conflictNeverAutoApproves() {
        stubDef("BALANCE_REFUND", true, node(RAISED_MIN_CENTS, null));
        assertConflictAndNeverApproved(
                () -> service.startRequired("BALANCE_REFUND", "R1", SUBMITTER, "余额退款", 600_000L));

        stubDef("BATCH_ORDER_REFUND", true, node(RAISED_MIN_CENTS, null));
        assertConflictAndNeverApproved(
                () -> service.startRequired("BATCH_ORDER_REFUND", "B1", SUBMITTER, "批量退款", 600_000L));
    }

    @Test
    void systemBizTypeNodeMinRaised_conflictNeverAutoApproves() {
        // MERCHANT_WALLET_ADJUST 不在 MONEY 集合（知会口径）但属 SYSTEM 且大额调账
        // 冻结待审靠此审批解冻：门槛调高自过会让冻结单无人复核，必须 fail-closed
        stubDef("MERCHANT_WALLET_ADJUST", false, node(RAISED_MIN_CENTS, null));

        assertConflictAndNeverApproved(() -> service.startRequired(
                "MERCHANT_WALLET_ADJUST", "ADJ1", SUBMITTER, "商户调账", 600_000L));
    }

    @Test
    void customNoSelfApprovalNodeMinRaised_conflictNeverAutoApproves() {
        stubDef("CUSTOM_MONEY_FLOW", true, node(RAISED_MIN_CENTS, null));

        assertConflictAndNeverApproved(
                () -> service.start("CUSTOM_MONEY_FLOW", "C1", SUBMITTER, "自定义资金流", 600_000L));
    }

    @Test
    void amountAboveEveryNodeMax_conflictNeverAutoApproves() {
        // 金额超全部节点 max 不是「小额」：旧逻辑同样 first==null 静默自过
        stubDef("MERCHANT_WITHDRAW", true, node(null, 50_000L));

        assertConflictAndNeverApproved(
                () -> service.start("MERCHANT_WITHDRAW", "W2", SUBMITTER, "提现", 600_000L));
    }

    @Test
    void pullOffNodeMinRaisedBeyondWhitelistCap_conflictNeverAutoApproves() {
        // 白名单自过上限按种子 ¥200 封顶：节点 min 调高不能把 ¥600 下架放成自过
        stubDef("PULL_OFF", true, node(RAISED_MIN_CENTS, null));

        assertConflictAndNeverApproved(
                () -> service.start("PULL_OFF", "9:2", SUBMITTER, "柜机下架审批", 60_000L));
    }

    @Test
    void stocktakeDiffNodeMinRaisedBeyondWhitelistCap_conflictNeverAutoApproves() {
        stubDef("WAREHOUSE_STOCKTAKE_DIFF", true, node(RAISED_MIN_CENTS, null));

        assertConflictAndNeverApproved(() -> service.start(
                "WAREHOUSE_STOCKTAKE_DIFF", "S9", SUBMITTER, "盘点差异", 60_000L));
    }

    @Test
    void pullOffWithinWhitelistCap_stillAutoApproves() {
        // 明确小额自过保留：当日累计恰 ¥200（节点 min=20001）自过不建待办
        stubDef("PULL_OFF", true, node(20_001L, null));

        service.start("PULL_OFF", "9:2", SUBMITTER, "柜机下架审批", 20_000L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals("APPROVED", saved.getValue().getStatus());
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void stocktakeDiffWithinWhitelistCap_stillAutoApproves() {
        stubDef("WAREHOUSE_STOCKTAKE_DIFF", true, node(50_001L, null));

        service.start("WAREHOUSE_STOCKTAKE_DIFF", "S1", SUBMITTER, "盘点差异", 30_000L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals("APPROVED", saved.getValue().getStatus());
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void customNonProtectedBelowNodeMin_stillAutoApproves() {
        // 非资金/非系统/非禁自审自定义类型保留原小额自过语义，不误伤
        stubDef("OPS_NOTICE", false, node(50_001L, null));

        service.start("OPS_NOTICE", "N1", SUBMITTER, "运营知会", 30_000L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals("APPROVED", saved.getValue().getStatus());
    }

    @Test
    void rejectedResubmitNodeMinRaised_conflictNeverAutoApproves() {
        // 二轮：驳回重提分支同样收口，不得借重提把已驳回资金单自过
        stubDef("MERCHANT_WITHDRAW", true, node(RAISED_MIN_CENTS, null));
        ApprovalInstance rejected = new ApprovalInstance();
        rejected.setInstanceId(70L);
        rejected.setDefId(5L);
        rejected.setBizType("MERCHANT_WITHDRAW");
        rejected.setBizId("W3");
        rejected.setStatus("REJECTED");
        rejected.setSubmitterId(SUBMITTER);
        rejected.setAmountCents(600_000L);
        when(instanceRepository.findByBizTypeAndBizId("MERCHANT_WITHDRAW", "W3"))
                .thenReturn(Optional.of(rejected));
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(rejected));

        assertConflictAndNeverApproved(
                () -> service.start("MERCHANT_WITHDRAW", "W3", SUBMITTER, "提现", 600_000L));
    }

    @Test
    void existingApprovedInstance_idempotentReentryNotBlockedByBrokenThreshold() {
        // 已批准单据幂等重入不因定义事后被改坏而 409（不重复落实例/待办）
        stubDef("MERCHANT_WITHDRAW", true, node(RAISED_MIN_CENTS, null));
        ApprovalInstance approved = new ApprovalInstance();
        approved.setInstanceId(71L);
        approved.setDefId(5L);
        approved.setBizType("MERCHANT_WITHDRAW");
        approved.setBizId("W4");
        approved.setStatus("APPROVED");
        approved.setSubmitterId(SUBMITTER);
        // 幂等重入按同参（金额一致）放行；金额不一致另由 409 拦
        approved.setAmountCents(600_000L);
        when(instanceRepository.findByBizTypeAndBizId("MERCHANT_WITHDRAW", "W4"))
                .thenReturn(Optional.of(approved));
        when(instanceRepository.findByIdForUpdate(71L)).thenReturn(Optional.of(approved));

        service.start("MERCHANT_WITHDRAW", "W4", SUBMITTER, "提现", 600_000L);

        verify(instanceRepository, never()).save(any(ApprovalInstance.class));
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }
}
