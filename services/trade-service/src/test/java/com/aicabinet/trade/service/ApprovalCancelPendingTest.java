package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ApprovalInstance;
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

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 采购单作废收口审批待办：cancelPending 只取消 PENDING 实例，
 * 无待审批实例（无审批流 / 已通过）为 no-op，不触碰历史留痕。
 */
@ExtendWith(MockitoExtension.class)
class ApprovalCancelPendingTest {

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

    @Test
    void cancelPending_withPendingInstance_skipsTasksAndCancelsInstance() {
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(55L);
        instance.setBizType("PURCHASE_ORDER");
        instance.setBizId("9");
        instance.setStatus("PENDING");
        ApprovalTask taskA = new ApprovalTask();
        taskA.setInstanceId(55L);
        taskA.setStatus("PENDING");
        ApprovalTask taskB = new ApprovalTask();
        taskB.setInstanceId(55L);
        taskB.setStatus("PENDING");
        when(instanceRepository.findPendingByBizTypeAndBizId("PURCHASE_ORDER", "9"))
                .thenReturn(Optional.of(instance));
        when(instanceRepository.findByIdForUpdate(55L)).thenReturn(Optional.of(instance));
        when(taskRepository.selectList(any())).thenReturn(List.of(taskA, taskB));

        service.cancelPending(1L, "PURCHASE_ORDER", "9", "供应商缺货");

        assertEquals("SKIPPED", taskA.getStatus());
        assertEquals("SKIPPED", taskB.getStatus());
        assertNotNull(taskA.getActedAt());
        assertEquals("CANCELLED", instance.getStatus());
        assertEquals("供应商缺货", instance.getRemark());
        assertNotNull(instance.getFinishedAt());
        verify(taskRepository, org.mockito.Mockito.times(2)).save(any(ApprovalTask.class));
        verify(instanceRepository).save(instance);
    }

    @Test
    void cancelPending_withoutPendingInstance_noOp() {
        // 无审批流配置 / 实例已 APPROVED（CREATED 单）时 findPending 为空：不得触碰任何任务与实例
        when(instanceRepository.findPendingByBizTypeAndBizId("PURCHASE_ORDER", "9"))
                .thenReturn(Optional.empty());

        service.cancelPending(1L, "PURCHASE_ORDER", "9", "下错单");

        verify(instanceRepository, never()).findByIdForUpdate(any());
        verify(instanceRepository, never()).save(any(ApprovalInstance.class));
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }
}
