package com.aicabinet.trade.service;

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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 超管（ops:admin）审批能力：全部待办可见+归属字段、转派、单人模式自审通道
 * （无人可批+二次确认+理由；有人可批维持禁自审，见 ApprovalSingleModeTieringTest）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalSuperAdminTest {

    static {
        // 转派清 readAt 的 LambdaUpdateWrapper 需要 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ApprovalTask.class);
    }

    private static final long SUPER = 100_000_001L;
    private static final long USER_A = 100_000_002L;
    private static final long USER_B = 100_000_003L;
    private static final long SUBMITTER = 100_000_009L;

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
    }

    private static ApprovalInstance instance(long id, long submitterId) {
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(id);
        instance.setDefId(5L);
        instance.setBizType("PURCHASE_ORDER");
        instance.setBizId("8");
        instance.setTitle("采购单 8");
        instance.setStatus("PENDING");
        instance.setCurrentNodeSeq(1);
        instance.setSubmitterId(submitterId);
        return instance;
    }

    private static ApprovalTask task(long taskId, long instanceId, long assigneeId) {
        ApprovalTask task = new ApprovalTask();
        task.setTaskId(taskId);
        task.setInstanceId(instanceId);
        task.setNodeSeq(1);
        task.setNodeName("采购审核");
        task.setAssigneeUserId(assigneeId);
        task.setStatus("PENDING");
        return task;
    }

    private static UserInfo user(long userId, String name, String status) {
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setName(name);
        user.setStatus(status);
        return user;
    }

    @Test
    void superAdmin_seesAllPendingTasks_withAssigneeNamesAndFlags() {
        ApprovalTask others = task(1L, 70L, USER_A);
        ApprovalTask sameNode = task(2L, 70L, USER_B);
        ApprovalTask mine = task(3L, 71L, SUPER);
        when(taskRepository.findAllPending(50)).thenReturn(List.of(others, mine));
        when(instanceRepository.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(instance(70L, SUPER), instance(71L, USER_A)));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1)).thenReturn(List.of(others, sameNode));
        when(taskRepository.findByInstanceIdAndNodeSeq(71L, 1)).thenReturn(List.of(mine));
        when(userInfoMapper.findByUserIdIn(anyList())).thenReturn(List.of(
                user(USER_A, "张三", "ACTIVE"), user(USER_B, "李四", "ACTIVE"),
                user(SUPER, "超管", "ACTIVE")));
        when(taskRepository.countAllPending()).thenReturn(5L);

        var tasks = service.listPendingTasks(SUPER, 50);

        assertEquals(2, tasks.size());
        assertEquals(List.of("张三", "李四"), tasks.get(0).assigneeNames(), "当前节点全部处理人姓名");
        assertEquals(SUPER, tasks.get(0).submitterId());
        assertFalse(tasks.get(0).assignedToMe());
        assertTrue(tasks.get(0).selfSubmitted(), "超管自己提交的单须标记，供前端弹自审确认");
        assertTrue(tasks.get(1).assignedToMe());
        assertFalse(tasks.get(1).selfSubmitted());
        assertEquals(5L, service.countPendingTasks(SUPER));
        verify(taskRepository, never()).findPendingByAssigneeUserId(eq(SUPER), anyInt());
    }

    /** 批次1：停用超管不进补发/升级名单，否则单子派给登不进系统的人卡死。 */
    @Test
    void superAdminIds_filtersInactiveAndNonOperator() {
        when(permissionRepository.findUserIdsByPermCode("ops:admin"))
                .thenReturn(List.of(SUPER, USER_A, 42L));
        when(userInfoMapper.findByUserIdIn(List.of(SUPER, USER_A))).thenReturn(List.of(
                user(SUPER, "超管", "ACTIVE"), user(USER_A, "离职超管", "INACTIVE")));

        assertEquals(java.util.Set.of(SUPER), service.superAdminIds());
    }

    @Test
    void normalUser_seesOnlyOwnPendingTasks() {
        ApprovalTask mine = task(1L, 70L, USER_A);
        when(taskRepository.findPendingByAssigneeUserId(USER_A, 50)).thenReturn(List.of(mine));
        when(instanceRepository.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(instance(70L, SUBMITTER)));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1)).thenReturn(List.of(mine));
        when(userInfoMapper.findByUserIdIn(anyList()))
                .thenReturn(List.of(user(USER_A, "张三", "ACTIVE")));

        var tasks = service.listPendingTasks(USER_A, 50);

        assertEquals(1, tasks.size());
        assertTrue(tasks.get(0).assignedToMe());
        assertFalse(tasks.get(0).selfSubmitted());
        verify(taskRepository, never()).findAllPending(anyInt());
    }

    private ApprovalTask stubReassignBase(String taskStatus) {
        ApprovalTask task = task(7L, 70L, USER_A);
        task.setStatus(taskStatus);
        task.setReadAt(Instant.now());
        ApprovalInstance instance = instance(70L, SUBMITTER);
        when(taskRepository.selectById(7L)).thenReturn(task);
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(instance));
        when(taskRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(task));
        when(instanceRepository.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(instance));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1)).thenReturn(List.of(task));
        return task;
    }

    @Test
    void reassign_superAdmin_movesTaskAuditsAndNotifies() {
        ApprovalTask task = stubReassignBase("PENDING");
        when(userInfoMapper.selectById(USER_B)).thenReturn(user(USER_B, "李四", "ACTIVE"));
        when(userInfoMapper.findByUserIdIn(anyList()))
                .thenReturn(List.of(user(USER_B, "李四", "ACTIVE")));

        var dto = service.reassignTask(SUPER, 7L, USER_B, "张三休假");

        assertEquals(USER_B, task.getAssigneeUserId());
        assertNull(task.getReadAt(), "新处理人应为未读");
        assertEquals(List.of("李四"), dto.assigneeNames());
        verify(auditService).appendLog(eq(SUPER), eq("APPROVAL_TASK_REASSIGN"),
                eq("APPROVAL_TASK"), eq("7"), argThat(detail -> detail.contains("fromUserId=" + USER_A)
                        && detail.contains("toUserId=" + USER_B)
                        && detail.contains("reason=张三休假")));
        verify(notificationService).notifyOpsInApp(eq(USER_B), anyString(), anyString(),
                eq("PURCHASE_ORDER"), eq("8"));
    }

    @Test
    void reassign_nonSuperAdmin_forbidden() {
        var error = assertThrows(ResponseStatusException.class,
                () -> service.reassignTask(USER_A, 7L, USER_B, "转派"));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void reassign_doneTask_conflict() {
        stubReassignBase("APPROVED");
        when(userInfoMapper.selectById(USER_B)).thenReturn(user(USER_B, "李四", "ACTIVE"));
        var error = assertThrows(ResponseStatusException.class,
                () -> service.reassignTask(SUPER, 7L, USER_B, "转派"));
        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void reassign_inactiveOrConsumerTarget_rejected() {
        stubReassignBase("PENDING");
        when(userInfoMapper.selectById(USER_B)).thenReturn(user(USER_B, "李四", "DISABLED"));
        var inactive = assertThrows(ResponseStatusException.class,
                () -> service.reassignTask(SUPER, 7L, USER_B, "转派"));
        assertEquals(HttpStatus.BAD_REQUEST, inactive.getStatusCode());

        when(userInfoMapper.selectById(123L)).thenReturn(user(123L, "消费者", "ACTIVE"));
        var consumer = assertThrows(ResponseStatusException.class,
                () -> service.reassignTask(SUPER, 7L, 123L, "转派"));
        assertEquals(HttpStatus.BAD_REQUEST, consumer.getStatusCode());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void reassign_toSubmitter_rejectedToKeepNoSelfApproval() {
        stubReassignBase("PENDING");
        when(userInfoMapper.selectById(SUBMITTER)).thenReturn(user(SUBMITTER, "提交人", "ACTIVE"));
        var error = assertThrows(ResponseStatusException.class,
                () -> service.reassignTask(SUPER, 7L, SUBMITTER, "转派"));
        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(taskRepository, never()).save(any());
    }

    private List<ApprovalTask> stubSelfReviewInstance(long submitterId, String passRule) {
        ApprovalInstance instance = instance(70L, submitterId);
        ApprovalNode node = new ApprovalNode();
        node.setDefId(5L);
        node.setSeq(1);
        node.setNodeName("采购审核");
        node.setPassRule(passRule);
        // 单人模式：当前节点只有提交人本人待办（无其他可审批人）
        List<ApprovalTask> tasks = List.of(task(1L, 70L, submitterId));
        when(instanceRepository.findPendingByBizTypeAndBizId("PURCHASE_ORDER", "8"))
                .thenReturn(Optional.of(instance));
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(instance));
        when(nodeRepository.findByDefIdOrderBySeqAsc(5L)).thenReturn(List.of(node));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1)).thenReturn(tasks);
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        return tasks;
    }

    @Test
    void selfReviewApprove_confirmedSuperSubmitter_advancesAndAudits() {
        List<ApprovalTask> tasks = stubSelfReviewInstance(SUPER, "ALL");

        service.completeApproved(SUPER, "PURCHASE_ORDER", "8", "自审通过", true);

        assertTrue(tasks.stream().allMatch(t -> "APPROVED".equals(t.getStatus())));
        verify(instanceRepository).save(argThat(inst -> "APPROVED".equals(inst.getStatus())
                && Boolean.TRUE.equals(inst.getSelfApprovedSingleMode())));
        verify(auditService).appendLog(eq(SUPER), eq("SELF_APPROVED_SINGLE_MODE"),
                eq("APPROVAL_INSTANCE"), eq("70"),
                argThat(detail -> detail.contains("action=APPROVE")
                        && detail.contains("submitterId=" + SUPER)));
    }

    @Test
    void selfReviewApprove_unconfirmedSuperSubmitter_conflictNeedsConfirmation() {
        List<ApprovalTask> tasks = stubSelfReviewInstance(SUPER, "ANY");

        var error = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(SUPER, "PURCHASE_ORDER", "8", "ok"));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertTrue(error.getReason().contains("二次确认"));
        assertTrue(tasks.stream().allMatch(t -> "PENDING".equals(t.getStatus())), "未确认不得推进");
        verify(auditService, never()).appendLog(anyLong(), eq("SELF_APPROVED_SINGLE_MODE"),
                anyString(), anyString(), anyString());
    }

    @Test
    void selfReviewReject_confirmedSuperSubmitter_rejectsAndAudits() {
        List<ApprovalTask> tasks = stubSelfReviewInstance(SUPER, "ANY");

        service.completeRejected(SUPER, "PURCHASE_ORDER", "8", "自审驳回", true);

        assertTrue(tasks.stream().allMatch(t -> "REJECTED".equals(t.getStatus())));
        verify(instanceRepository).save(argThat(inst -> "REJECTED".equals(inst.getStatus())));
        verify(auditService).appendLog(eq(SUPER), eq("SELF_REJECTED_SINGLE_MODE"),
                eq("APPROVAL_INSTANCE"), eq("70"),
                argThat(detail -> detail.contains("action=REJECT")));
    }

    @Test
    void selfReview_nonSuperSubmitter_stillForbiddenEvenIfConfirmed() {
        stubSelfReviewInstance(USER_A, "ANY");

        var error = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(USER_A, "PURCHASE_ORDER", "8", "ok", true));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(auditService, never()).appendLog(anyLong(), eq("SELF_APPROVED_SINGLE_MODE"),
                anyString(), anyString(), anyString());
    }
}
