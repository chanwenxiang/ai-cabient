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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/** 采购审批节点显示指派人姓名：超管/提交人可见归属，禁自审不变。 */
@ExtendWith(MockitoExtension.class)
class ApprovalPendingAssigneeNamesTest {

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
    void pendingViews_returnsAssigneeNames_andSubmitterStillNotPendingForUser() {
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(70L);
        instance.setDefId(5L);
        instance.setBizType("PURCHASE_ORDER");
        instance.setBizId("8");
        instance.setCurrentNodeSeq(1);
        instance.setSubmitterId(10001L);

        ApprovalNode node = new ApprovalNode();
        node.setNodeName("采购申请");

        when(instanceRepository.findPendingByBizTypeAndBizIds("PURCHASE_ORDER", List.of("8")))
                .thenReturn(List.of(instance));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1))
                .thenReturn(List.of(task(10002L), task(10003L), task(10002L)));
        when(nodeRepository.findByDefIdAndSeq(5L, 1)).thenReturn(List.of(node));
        when(userInfoMapper.findByUserIdIn(anyList()))
                .thenReturn(List.of(user(10002L, "张三", null), user(10003L, null, "李四")));

        Map<String, ApprovalWorkflowService.ApprovalPendingView> views =
                service.pendingViewsForBiz("PURCHASE_ORDER", List.of("8"), 10001L);

        var view = views.get("8");
        assertEquals("采购申请", view.currentNodeName());
        assertEquals(List.of("张三", "李四"), view.pendingAssigneeNames());
        assertFalse(view.pendingForUser(), "提交人/超管自下单仍禁自审，仅可见归属");
        assertEquals(10001L, view.submitterId());
        assertTrue(view.selfSubmitted(), "查看者==实例提交人，前端据此弹自审二次确认");
    }

    @Test
    void pendingViews_assigneeViewerIsPendingForUser() {
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(71L);
        instance.setDefId(5L);
        instance.setBizId("9");
        instance.setCurrentNodeSeq(1);
        instance.setSubmitterId(10001L);
        when(instanceRepository.findPendingByBizTypeAndBizIds("PURCHASE_ORDER", List.of("9")))
                .thenReturn(List.of(instance));
        when(taskRepository.findByInstanceIdAndNodeSeq(71L, 1)).thenReturn(List.of(task(10002L)));
        when(nodeRepository.findByDefIdAndSeq(5L, 1)).thenReturn(List.of());
        when(userInfoMapper.findByUserIdIn(anyList())).thenReturn(List.of());

        var view = service.pendingViewsForBiz("PURCHASE_ORDER", List.of("9"), 10002L).get("9");
        assertTrue(view.pendingForUser());
        assertEquals(List.of("用户10002"), view.pendingAssigneeNames());
        assertEquals(10001L, view.submitterId());
        assertFalse(view.selfSubmitted(), "处理人非提交人，不走自审确认");
    }

    private static ApprovalTask task(Long assigneeUserId) {
        ApprovalTask task = new ApprovalTask();
        task.setStatus("PENDING");
        task.setAssigneeUserId(assigneeUserId);
        return task;
    }

    private static UserInfo user(Long userId, String name, String nickname) {
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setName(name);
        user.setNickname(nickname);
        return user;
    }
}
