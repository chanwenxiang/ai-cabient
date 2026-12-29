package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UpsertApprovalDefinitionRequest;
import com.aicabinet.trade.domain.ApprovalDefinition;
import com.aicabinet.trade.domain.ApprovalInstance;
import com.aicabinet.trade.domain.ApprovalNode;
import com.aicabinet.trade.domain.ApprovalTask;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.ApprovalDefinitionMapper;
import com.aicabinet.trade.mapper.ApprovalInstanceMapper;
import com.aicabinet.trade.mapper.ApprovalNodeMapper;
import com.aicabinet.trade.mapper.ApprovalTaskMapper;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 太严放宽收口：单人模式自批（无人可批+超管+确认+理由+上限+审计标记）、
 * 有人可批维持禁自审、提现/退款金额分级与日累计防拆单、小额自过、
 * 指派人失效补发、48h 升级通知超管、同一人连批标注、改定义在途警告。
 * 金额均为整数分。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalSingleModeTieringTest {

    static {
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(
                new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ApprovalTask.class);
        TableInfoHelper.initTableInfo(assistant, ApprovalDefinition.class);
        TableInfoHelper.initTableInfo(assistant, ApprovalInstance.class);
    }

    private static final long SUPER = 100_000_001L;
    private static final long USER_A = 100_000_002L;
    private static final long USER_B = 100_000_003L;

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
        when(permissionService.hasPermission(SUPER, "ops:admin")).thenReturn(true);
        when(userInfoMapper.selectById(SUPER)).thenReturn(user(SUPER, "ACTIVE"));
        when(userInfoMapper.selectById(USER_A)).thenReturn(user(USER_A, "ACTIVE"));
        when(userInfoMapper.selectById(USER_B)).thenReturn(user(USER_B, "ACTIVE"));
    }

    private static UserInfo user(long id, String status) {
        UserInfo u = new UserInfo();
        u.setUserId(id);
        u.setName("用户" + id);
        u.setStatus(status);
        return u;
    }

    private static ApprovalInstance instance(String bizType, long submitterId, Long amountCents) {
        ApprovalInstance i = new ApprovalInstance();
        i.setInstanceId(70L);
        i.setDefId(5L);
        i.setBizType(bizType);
        i.setBizId("8");
        i.setTitle(bizType + " 8");
        i.setStatus("PENDING");
        i.setCurrentNodeSeq(1);
        i.setSubmitterId(submitterId);
        i.setAmountCents(amountCents);
        i.setEffectiveAmountCents(amountCents);
        return i;
    }

    private static ApprovalNode node(int seq, String name, String perm, Long minAmountCents) {
        ApprovalNode n = new ApprovalNode();
        n.setDefId(5L);
        n.setSeq(seq);
        n.setNodeName(name);
        n.setAssigneeType("PERM");
        n.setAssigneeValue(perm);
        n.setPassRule("ANY");
        n.setMinAmountCents(minAmountCents);
        return n;
    }

    private static ApprovalTask task(long taskId, int seq, long assigneeId, String status) {
        ApprovalTask t = new ApprovalTask();
        t.setTaskId(taskId);
        t.setInstanceId(70L);
        t.setNodeSeq(seq);
        t.setNodeName("节点" + seq);
        t.setAssigneeUserId(assigneeId);
        t.setStatus(status);
        t.setCreatedAt(Instant.now());
        return t;
    }

    private ApprovalInstance stubPending(String bizType, Long amountCents, List<ApprovalTask> tasks) {
        ApprovalInstance instance = instance(bizType, SUPER, amountCents);
        when(instanceRepository.findPendingByBizTypeAndBizId(bizType, "8"))
                .thenReturn(Optional.of(instance));
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(instance));
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L))
                .thenReturn(List.of(node(1, "审核", "ops:approval:list", null)));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1)).thenReturn(tasks);
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        return instance;
    }

    @Test
    void singleMode_selfApproveWithinCap_confirmedWithReason_auditsAndMarks() {
        // 提现 ¥4000（400000分）≤ 自批上限 ¥5000，节点只有提交人本人（单人模式）
        ApprovalInstance instance = stubPending("MERCHANT_WITHDRAW", 400_000L,
                List.of(task(1L, 1, SUPER, "PENDING")));

        service.completeApproved(SUPER, "MERCHANT_WITHDRAW", "8", "通过", true, "店内仅我一人值班");

        assertEquals("APPROVED", instance.getStatus());
        assertTrue(Boolean.TRUE.equals(instance.getSelfApprovedSingleMode()), "报表标记须置位");
        verify(auditService).appendLog(eq(SUPER), eq("SELF_APPROVED_SINGLE_MODE"),
                eq("APPROVAL_INSTANCE"), eq("70"),
                argThat(d -> d.contains("amountCents=400000") && d.contains("reason=店内仅我一人值班")));
    }

    @Test
    void singleMode_selfApproveOverCap_rejected() {
        stubPending("MERCHANT_WITHDRAW", 600_000L, List.of(task(1L, 1, SUPER, "PENDING")));

        var error = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(SUPER, "MERCHANT_WITHDRAW", "8", "通过", true, "理由"));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertTrue(error.getReason().contains("上限"));
    }

    @Test
    void singleMode_withdrawAmountUnknown_selfApproveRejected() {
        stubPending("BALANCE_REFUND", null, List.of(task(1L, 1, SUPER, "PENDING")));

        var error = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(SUPER, "BALANCE_REFUND", "8", "通过", true, "理由"));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertTrue(error.getReason().contains("未登记金额"));
    }

    @Test
    void someoneElseCanApprove_selfApproveForbiddenEvenIfConfirmed() {
        stubPending("PURCHASE_ORDER", null,
                List.of(task(1L, 1, USER_A, "PENDING"), task(2L, 1, USER_B, "PENDING")));

        var error = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(SUPER, "PURCHASE_ORDER", "8", "通过", true, "理由"));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        assertTrue(error.getReason().contains("另有"));
        verify(auditService, never()).appendLog(anyLong(), eq("SELF_APPROVED_SINGLE_MODE"),
                anyString(), anyString(), anyString());
    }

    @Test
    void singleMode_unconfirmedOrNoReason_conflict() {
        stubPending("PURCHASE_ORDER", null, List.of(task(1L, 1, SUPER, "PENDING")));

        var unconfirmed = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(SUPER, "PURCHASE_ORDER", "8", "通过"));
        assertEquals(HttpStatus.CONFLICT, unconfirmed.getStatusCode());

        var noReason = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(SUPER, "PURCHASE_ORDER", "8", null, true, " "));
        assertEquals(HttpStatus.CONFLICT, noReason.getStatusCode());
    }

    private void stubTieredWithdraw(long todaySumCents) {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(5L);
        def.setBizType("MERCHANT_WITHDRAW");
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        when(definitionRepository.findByBizType("MERCHANT_WITHDRAW")).thenReturn(Optional.of(def));
        when(definitionRepository.selectById(5L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L)).thenReturn(List.of(
                node(1, "经理审核", "ops:manager:review", 50_001L),
                node(2, "财务复核", "ops:finance:review", null)));
        when(instanceRepository.findByBizTypeAndBizId("MERCHANT_WITHDRAW", "W1"))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(instanceRepository.sumAmountCentsBySubmitterSince(
                eq("MERCHANT_WITHDRAW"), eq(USER_A), any(), eq("W1"))).thenReturn(todaySumCents);
        when(permissionRepository.findUserIdsByPermCode("ops:manager:review"))
                .thenReturn(List.of(USER_B));
        when(permissionRepository.findUserIdsByPermCode("ops:finance:review"))
                .thenReturn(List.of(USER_B));
    }

    @Test
    void tiering_smallWithdraw_singleFinanceNode() {
        stubTieredWithdraw(0L);

        service.start("MERCHANT_WITHDRAW", "W1", USER_A, "提现", 40_000L);

        ArgumentCaptor<ApprovalTask> saved = ArgumentCaptor.forClass(ApprovalTask.class);
        verify(taskRepository, times(1)).save(saved.capture());
        assertEquals(2, saved.getValue().getNodeSeq(), "小额≤¥500 直达财务复核单节点");
    }

    @Test
    void tiering_dailyCumulativeAntiSplit_largeNodeApplies() {
        // 本单 ¥400，但当日累计已 ¥200，合计 ¥600 > ¥500，按大额走首节点（防拆单）
        stubTieredWithdraw(20_000L);

        service.start("MERCHANT_WITHDRAW", "W1", USER_A, "提现", 40_000L);

        ArgumentCaptor<ApprovalTask> saved = ArgumentCaptor.forClass(ApprovalTask.class);
        verify(taskRepository, times(1)).save(saved.capture());
        assertEquals(1, saved.getValue().getNodeSeq(), "日累计超阈值须走大额双节点首节点");
    }

    @Test
    void smallStocktakeDiff_autoApprovedNoTask() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(5L);
        def.setBizType("WAREHOUSE_STOCKTAKE_DIFF");
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        when(definitionRepository.findByBizType("WAREHOUSE_STOCKTAKE_DIFF"))
                .thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L)).thenReturn(List.of(
                node(1, "经理审核", "ops:manager:review", 50_001L)));
        when(instanceRepository.findByBizTypeAndBizId("WAREHOUSE_STOCKTAKE_DIFF", "S1"))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.start("WAREHOUSE_STOCKTAKE_DIFF", "S1", USER_A, "盘点差异", 30_000L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals("APPROVED", saved.getValue().getStatus(), "差异≤¥500 自过");
        verify(taskRepository, never()).save(any(ApprovalTask.class));
        verify(auditService).appendLog(eq(USER_A), eq("APPROVAL_AUTO_APPROVED_SMALL_AMOUNT"),
                eq("APPROVAL_INSTANCE"), anyString(), argThat(d -> d.contains("amountCents=30000")));
    }

    @Test
    void repairInvalidAssignee_reissuesWithAuditAndNotify() {
        ApprovalInstance instance = instance("PURCHASE_ORDER", USER_A, null);
        ApprovalTask stale = task(9L, 1, USER_B, "PENDING");
        when(userInfoMapper.selectById(USER_B)).thenReturn(user(USER_B, "DISABLED"));
        when(taskRepository.findPendingBatch(500)).thenReturn(List.of(stale));
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(instance));
        when(taskRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(stale));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1)).thenReturn(List.of(stale));
        // 8-3：无快照存量单回退现行定义，补发按全量节点列表解析当前节点
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L))
                .thenReturn(List.of(node(1, "采购审核", "ops:procurement:edit", null)));
        when(permissionRepository.findUserIdsByPermCode("ops:procurement:edit"))
                .thenReturn(List.of(SUPER));

        int repaired = service.repairInvalidPendingAssignees();

        assertEquals(1, repaired);
        assertEquals(SUPER, stale.getAssigneeUserId());
        verify(auditService).appendLog(eq(SUPER), eq("APPROVAL_TASK_REISSUE_INVALID_ASSIGNEE"),
                eq("APPROVAL_TASK"), eq("9"),
                argThat(d -> d.contains("fromUserId=" + USER_B) && d.contains("toUserId=" + SUPER)));
        verify(notificationService).notifyOpsInApp(eq(SUPER), anyString(), anyString(),
                eq("PURCHASE_ORDER"), eq("8"));
    }

    @Test
    void escalateOverdue48h_notifiesSuperAdminOnce() {
        ApprovalInstance instance = instance("PURCHASE_ORDER", USER_A, null);
        ApprovalTask overdue = task(9L, 1, USER_B, "PENDING");
        overdue.setCreatedAt(Instant.now().minus(java.time.Duration.ofHours(50)));
        when(taskRepository.findPendingCreatedBefore(any(), anyInt())).thenReturn(List.of(overdue));
        when(permissionRepository.findUserIdsByPermCode("ops:admin")).thenReturn(List.of(SUPER));
        com.aicabinet.trade.domain.UserInfo superInfo = new com.aicabinet.trade.domain.UserInfo();
        superInfo.setUserId(SUPER);
        superInfo.setStatus("ACTIVE");
        when(userInfoMapper.findByUserIdIn(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(superInfo));
        when(taskRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(overdue));
        when(instanceRepository.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(instance));

        int escalated = service.escalateOverdueToSuperAdmins(Instant.now());
        int again = service.escalateOverdueToSuperAdmins(Instant.now());

        assertEquals(1, escalated);
        assertEquals(0, again, "已升级标记后不得重复通知");
        assertNotNull(overdue.getEscalatedAt());
        verify(notificationService, times(1)).notifyOpsInApp(eq(SUPER), anyString(), anyString(),
                eq("PURCHASE_ORDER"), eq("8"));
    }

    @Test
    void sameActorConsecutiveNodes_auditedMarker() {
        ApprovalInstance instance = instance("PURCHASE_ORDER", USER_B, null);
        instance.setCurrentNodeSeq(2);
        when(instanceRepository.findPendingByBizTypeAndBizId("PURCHASE_ORDER", "8"))
                .thenReturn(Optional.of(instance));
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(instance));
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L)).thenReturn(List.of(
                node(1, "采购审核", "ops:procurement:edit", null),
                node(2, "财务复核", "ops:finance:review", null)));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 2))
                .thenReturn(List.of(task(2L, 2, USER_A, "PENDING")));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1))
                .thenReturn(List.of(task(1L, 1, USER_A, "APPROVED")));
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.completeApproved(USER_A, "PURCHASE_ORDER", "8", "ok");

        assertEquals("APPROVED", instance.getStatus());
        verify(auditService).appendLog(eq(USER_A), eq("APPROVAL_SAME_ACTOR_CONSECUTIVE_NODES"),
                eq("APPROVAL_INSTANCE"), eq("70"),
                argThat(d -> d.contains("priorNodeSeq=1") && d.contains("currentNodeSeq=2")));
    }

    @Test
    void updateDefinition_withInFlightInstances_warnsAndAudits() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(5L);
        def.setBizType("PURCHASE_ORDER");
        def.setDefName("采购审批");
        def.setEnabled(true);
        when(definitionRepository.selectById(5L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L)).thenReturn(List.of());
        when(instanceRepository.countPendingByDefId(5L)).thenReturn(3L);

        service.updateDefinition(SUPER, 5L,
                new UpsertApprovalDefinitionRequest("采购审批", true, true, null, null));

        verify(auditService).appendLog(eq(SUPER), eq("APPROVAL_DEF_UPDATE_IN_FLIGHT_WARNING"),
                eq("APPROVAL_DEF"), eq("5"), argThat(d -> d.contains("pendingInstances=3")));
    }
}
