package com.aicabinet.trade.service;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A5：审批人解析必须过滤被软删 / 非 ACTIVE 的用户。
 *
 * <p>两条防线一起钉住：① PERM / ROLE / DEPT 三条 SQL 手写 {@code u.is_deleted = false}
 * （{@code @TableLogic} 不管 XML / 注解 SQL）；② USER 指定审批人分支校验用户存在且 ACTIVE。
 * 否则被软删的运营仍会被解析成处理人，待办无人可办（无法登录），且 completeApproved 的
 * actor==assignee 约束使唯一的处理人节点永久卡死。</p>
 */
@ExtendWith(MockitoExtension.class)
class ApprovalAssigneeDeletedFilterTest {

    private static final long OPERATOR_ID = 100000009L;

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

    private void stubUserNodeFlow(String userId) {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("MERCHANT_WITHDRAW");
        def.setEnabled(true);
        ApprovalNode node = new ApprovalNode();
        node.setDefId(9L);
        node.setSeq(1);
        node.setNodeName("指定用户审批");
        node.setAssigneeType("USER");
        node.setAssigneeValue(userId);
        node.setPassRule("ANY");
        when(definitionRepository.findByBizType("MERCHANT_WITHDRAW")).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(node));
        when(instanceRepository.findByBizTypeAndBizId("MERCHANT_WITHDRAW", "77"))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(any(ApprovalInstance.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    private static UserInfo user(long userId, String status) {
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setStatus(status);
        return user;
    }

    @Test
    void userAssignee_activeOperator_isAssigned() {
        when(userInfoMapper.selectById(OPERATOR_ID)).thenReturn(user(OPERATOR_ID, "ACTIVE"));
        stubUserNodeFlow(String.valueOf(OPERATOR_ID));

        service.start("MERCHANT_WITHDRAW", "77", 11L, "商户提现申请");

        ArgumentCaptor<ApprovalTask> captor = ArgumentCaptor.forClass(ApprovalTask.class);
        verify(taskRepository).save(captor.capture());
        assertEquals(OPERATOR_ID, captor.getValue().getAssigneeUserId());
    }

    @Test
    void userAssignee_softDeleted_dropped_failClosedForMoneyFlow() {
        // @TableLogic 生效时软删行 selectById 返回 null
        when(userInfoMapper.selectById(OPERATOR_ID)).thenReturn(null);
        stubUserNodeFlow(String.valueOf(OPERATOR_ID));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.start("MERCHANT_WITHDRAW", "77", 11L, "商户提现申请"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void userAssignee_inactive_dropped_failClosedForMoneyFlow() {
        when(userInfoMapper.selectById(OPERATOR_ID)).thenReturn(user(OPERATOR_ID, "INACTIVE"));
        stubUserNodeFlow(String.valueOf(OPERATOR_ID));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.start("MERCHANT_WITHDRAW", "77", 11L, "商户提现申请"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void userAssignee_consumerId_dropped_failClosedForMoneyFlow() {
        long consumerId = 100L;
        when(userInfoMapper.selectById(consumerId)).thenReturn(user(consumerId, "ACTIVE"));
        stubUserNodeFlow(String.valueOf(consumerId));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.start("MERCHANT_WITHDRAW", "77", 11L, "商户提现申请"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void permRoleDeptSql_explicitlyFilterSoftDeletedUsers() throws Exception {
        String xml = Files.readString(Path.of("src/main/resources/mapper/OpsPermissionMapper.xml"),
                StandardCharsets.UTF_8);
        assertTrue(selectBlock(xml, "findUserIdsByPermCode").contains("u.is_deleted = false"),
                "findUserIdsByPermCode 必须手写 u.is_deleted = false");
        assertTrue(selectBlock(xml, "findUserIdsByRoleKey").contains("u.is_deleted = false"),
                "findUserIdsByRoleKey 必须手写 u.is_deleted = false");

        String dept = Files.readString(
                Path.of("src/main/java/com/aicabinet/trade/mapper/OpsUserDepartmentMapper.java"),
                StandardCharsets.UTF_8);
        int start = dept.indexOf("findUserIdsByDeptKey");
        assertTrue(start > 0, "缺少 findUserIdsByDeptKey");
        String annotation = dept.substring(0, start);
        annotation = annotation.substring(Math.max(0, annotation.lastIndexOf("@Select")));
        assertTrue(annotation.contains("u.is_deleted = false"),
                "findUserIdsByDeptKey 必须手写 u.is_deleted = false");
    }

    private static String selectBlock(String xml, String id) {
        int start = xml.indexOf("id=\"" + id + "\"");
        assertTrue(start >= 0, "缺少查询：" + id);
        int end = xml.indexOf("</select>", start);
        return xml.substring(start, end);
    }
}
