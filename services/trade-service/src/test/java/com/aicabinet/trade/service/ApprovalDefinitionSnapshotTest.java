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
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 外部82条 8-3 全量快照：发起落定义快照，在途推进/驳回只读快照不读现行定义；
 * 无快照存量单回退现行定义兼容；快照损坏 409 fail-loud 不回退。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalDefinitionSnapshotTest {

    static {
        // 重提分支 LambdaUpdateWrapper 需要 TableInfo 缓存（同 ApprovalPassRuleAllTest）。
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), ApprovalInstance.class);
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), ApprovalTask.class);
    }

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
                instanceRepository, taskRepository, permissionRepository,
                userDepartmentRepository, userInfoMapper, notificationService,
                permissionService, auditService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(instanceRepository.save(any())).thenAnswer(inv -> {
            ApprovalInstance inst = inv.getArgument(0);
            if (inst.getInstanceId() == null) {
                inst.setInstanceId(10L);
            }
            return inst;
        });
    }

    private ApprovalDefinition def(boolean noSelfApproval) {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("CUSTOM_FLOW");
        def.setDefName("自定义审批");
        def.setEnabled(true);
        def.setNoSelfApproval(noSelfApproval);
        def.setRemark("备注");
        return def;
    }

    private ApprovalNode node(long nodeId, int seq, String name, String perm) {
        ApprovalNode node = new ApprovalNode();
        node.setNodeId(nodeId);
        node.setDefId(9L);
        node.setSeq(seq);
        node.setNodeName(name);
        node.setAssigneeType("PERM");
        node.setAssigneeValue(perm);
        node.setPassRule("ANY");
        return node;
    }

    private ApprovalInstance pendingInstance(String snapshotJson) {
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(10L);
        instance.setDefId(9L);
        instance.setBizType("CUSTOM_FLOW");
        instance.setBizId("77");
        instance.setTitle("自定义审批 77");
        instance.setStatus("PENDING");
        instance.setSubmitterId(11L);
        instance.setCurrentNodeSeq(1);
        instance.setDefinitionSnapshotJson(snapshotJson);
        return instance;
    }

    private ApprovalTask pendingTask(long assigneeId) {
        ApprovalTask task = new ApprovalTask();
        task.setTaskId(1L);
        task.setInstanceId(10L);
        task.setNodeSeq(1);
        task.setNodeName("一审");
        task.setAssigneeUserId(assigneeId);
        task.setStatus("PENDING");
        return task;
    }

    private void stubPending(ApprovalInstance instance) {
        when(instanceRepository.findPendingByBizTypeAndBizId("CUSTOM_FLOW", "77"))
                .thenReturn(Optional.of(instance));
        when(instanceRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(instance));
    }

    @Test
    void encodeDecode_roundTripFullDefinition() {
        ApprovalNode n1 = node(101L, 1, "一审", "ops:a");
        ApprovalNode n2 = node(102L, 2, "二审", "ops:b");
        n2.setPassRule("ALL");
        n2.setMinAmountCents(50001L);
        n2.setMaxAmountCents(null);

        String json = ApprovalWorkflowService.encodeDefinitionSnapshot(def(true), List.of(n1, n2));
        var snapshot = ApprovalWorkflowService.decodeDefinitionSnapshot(json);

        assertEquals(9L, snapshot.defId());
        assertEquals("CUSTOM_FLOW", snapshot.bizType());
        assertEquals("自定义审批", snapshot.defName());
        assertEquals(Boolean.TRUE, snapshot.enabled());
        assertEquals(Boolean.TRUE, snapshot.noSelfApproval());
        assertEquals("备注", snapshot.remark());
        assertEquals(2, snapshot.nodes().size());
        assertEquals("ops:a", snapshot.nodes().get(0).getAssigneeValue());
        assertEquals("ALL", snapshot.nodes().get(1).getPassRule());
        assertEquals(50001L, snapshot.nodes().get(1).getMinAmountCents());
        assertNull(snapshot.nodes().get(1).getMaxAmountCents());
    }

    @Test
    void decode_corruptOrWrongVersion_conflict() {
        var corrupt = assertThrows(ResponseStatusException.class,
                () -> ApprovalWorkflowService.decodeDefinitionSnapshot("{broken"));
        assertEquals(HttpStatus.CONFLICT, corrupt.getStatusCode());
        var wrongVersion = assertThrows(ResponseStatusException.class,
                () -> ApprovalWorkflowService.decodeDefinitionSnapshot(
                        "{\"version\":99,\"nodes\":[]}"));
        assertEquals(HttpStatus.CONFLICT, wrongVersion.getStatusCode());
    }

    @Test
    void decode_structurallyInvalidSnapshot_conflict() {
        String node = "{\"nodeId\":101,\"seq\":1,\"nodeName\":\"一审\","
                + "\"assigneeType\":\"PERM\",\"assigneeValue\":\"ops:a\","
                + "\"passRule\":\"ANY\",\"minAmountCents\":null,\"maxAmountCents\":null}";
        String head = "{\"version\":1,\"defId\":9,\"bizType\":\"CUSTOM_FLOW\","
                + "\"enabled\":true,\"noSelfApproval\":true,\"nodes\":[";
        // 重复 seq
        assertThrows(ResponseStatusException.class, () ->
                ApprovalWorkflowService.decodeDefinitionSnapshot(head + node + "," + node + "]}"));
        // 空节点
        assertThrows(ResponseStatusException.class, () ->
                ApprovalWorkflowService.decodeDefinitionSnapshot(head + "]}"));
        // min > max
        assertThrows(ResponseStatusException.class, () ->
                ApprovalWorkflowService.decodeDefinitionSnapshot(head
                        + node.replace("\"minAmountCents\":null", "\"minAmountCents\":200")
                                .replace("\"maxAmountCents\":null", "\"maxAmountCents\":100")
                        + "]}"));
        // 非法 passRule 不得默认 ANY 放行
        assertThrows(ResponseStatusException.class, () ->
                ApprovalWorkflowService.decodeDefinitionSnapshot(head
                        + node.replace("\"ANY\"", "\"MAJORITY\"") + "]}"));
        // 缺 bizType
        assertThrows(ResponseStatusException.class, () ->
                ApprovalWorkflowService.decodeDefinitionSnapshot(
                        head.replace("\"bizType\":\"CUSTOM_FLOW\",", "") + node + "]}"));
    }

    @Test
    void start_writesDefinitionSnapshot() {
        ApprovalDefinition def = def(true);
        when(definitionRepository.findByBizType("CUSTOM_FLOW")).thenReturn(Optional.of(def));
        when(definitionRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(
                node(101L, 1, "一审", "ops:a"), node(102L, 2, "二审", "ops:b")));
        when(instanceRepository.findByBizTypeAndBizId("CUSTOM_FLOW", "77"))
                .thenReturn(Optional.empty());
        when(permissionRepository.findUserIdsByPermCode("ops:a")).thenReturn(List.of(22L));

        service.start("CUSTOM_FLOW", "77", 11L, "标题");

        ArgumentCaptor<ApprovalInstance> captor = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(captor.capture());
        String json = captor.getValue().getDefinitionSnapshotJson();
        assertNotNull(json);
        var snapshot = ApprovalWorkflowService.decodeDefinitionSnapshot(json);
        assertEquals(Boolean.TRUE, snapshot.noSelfApproval());
        assertEquals(2, snapshot.nodes().size());
        assertEquals("二审", snapshot.nodes().get(1).getNodeName());
    }

    @Test
    void advance_usesSnapshotNotLiveDefinition() {
        // 快照两节点；现行定义已被热改删掉二审（mock 若被读到只剩一节点，推进会直接 APPROVED）。
        String json = ApprovalWorkflowService.encodeDefinitionSnapshot(def(false), List.of(
                node(101L, 1, "一审", "ops:a"), node(102L, 2, "二审", "ops:b")));
        ApprovalInstance instance = pendingInstance(json);
        stubPending(instance);
        when(taskRepository.findByInstanceIdAndNodeSeq(10L, 1))
                .thenReturn(List.of(pendingTask(22L)));
        when(permissionRepository.findUserIdsByPermCode("ops:b")).thenReturn(List.of(33L));

        service.completeApproved(22L, "CUSTOM_FLOW", "77", "同意");

        // 按快照推进到二审并按快照指派建任务，不整单批准、不读现行节点。
        assertEquals("PENDING", instance.getStatus());
        assertEquals(2, instance.getCurrentNodeSeq());
        ArgumentCaptor<ApprovalTask> taskCaptor = ArgumentCaptor.forClass(ApprovalTask.class);
        verify(taskRepository, org.mockito.Mockito.atLeastOnce()).save(taskCaptor.capture());
        assertTrue(taskCaptor.getAllValues().stream()
                .anyMatch(t -> t.getNodeSeq() == 2 && t.getAssigneeUserId() == 33L
                        && "二审".equals(t.getNodeName())));
        verify(nodeRepository, never()).findByDefIdOrderBySeqAsc(anyLong());
    }

    @Test
    void reject_noSelfApprovalFromSnapshotNotLive() {
        // 快照禁自审=true；现行定义已被热改关闭（selectById 若被读到返回 false）。
        String json = ApprovalWorkflowService.encodeDefinitionSnapshot(def(true), List.of(
                node(101L, 1, "一审", "ops:a")));
        ApprovalInstance instance = pendingInstance(json);
        stubPending(instance);
        when(taskRepository.findByInstanceIdAndNodeSeq(10L, 1))
                .thenReturn(List.of(pendingTask(11L)));
        ApprovalDefinition live = def(false);
        when(definitionRepository.selectById(9L)).thenReturn(live);
        when(permissionService.hasPermission(11L, "ops:admin")).thenReturn(false);

        // 提交人本人驳回：按快照禁自审口径 403，不因现行定义关掉禁自审而放行。
        var ex = assertThrows(ResponseStatusException.class,
                () -> service.completeRejected(11L, "CUSTOM_FLOW", "77", "自己驳回"));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals("PENDING", instance.getStatus());
    }

    @Test
    void advance_legacyWithoutSnapshot_fallsBackToLiveDefinition() {
        ApprovalInstance instance = pendingInstance(null);
        stubPending(instance);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(
                node(101L, 1, "一审", "ops:a"), node(102L, 2, "二审", "ops:b")));
        when(taskRepository.findByInstanceIdAndNodeSeq(10L, 1))
                .thenReturn(List.of(pendingTask(22L)));
        when(permissionRepository.findUserIdsByPermCode("ops:b")).thenReturn(List.of(33L));

        service.completeApproved(22L, "CUSTOM_FLOW", "77", "同意");

        assertEquals("PENDING", instance.getStatus());
        assertEquals(2, instance.getCurrentNodeSeq());
    }

    @Test
    void advance_corruptSnapshot_conflictWithoutLiveFallback() {
        ApprovalInstance instance = pendingInstance("{broken");
        stubPending(instance);

        var ex = assertThrows(ResponseStatusException.class,
                () -> service.completeApproved(22L, "CUSTOM_FLOW", "77", "同意"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("PENDING", instance.getStatus());
        verify(nodeRepository, never()).findByDefIdOrderBySeqAsc(anyLong());
    }

    @Test
    void resubmit_rewritesSnapshotFromCurrentDefinition() {
        ApprovalDefinition def = def(false);
        when(definitionRepository.findByBizType("CUSTOM_FLOW")).thenReturn(Optional.of(def));
        when(definitionRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(def));
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(
                node(101L, 1, "新一审", "ops:a")));
        ApprovalInstance rejected = pendingInstance(
                ApprovalWorkflowService.encodeDefinitionSnapshot(def(true), List.of(
                        node(101L, 1, "旧一审", "ops:old"))));
        rejected.setStatus("REJECTED");
        when(instanceRepository.findByBizTypeAndBizId("CUSTOM_FLOW", "77"))
                .thenReturn(Optional.of(rejected));
        when(instanceRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(rejected));
        when(taskRepository.selectList(any())).thenReturn(List.of());
        when(permissionRepository.findUserIdsByPermCode("ops:a")).thenReturn(List.of(22L));

        service.start("CUSTOM_FLOW", "77", 11L, "重提标题");

        assertEquals("PENDING", rejected.getStatus());
        var snapshot = ApprovalWorkflowService.decodeDefinitionSnapshot(
                rejected.getDefinitionSnapshotJson());
        assertEquals(Boolean.FALSE, snapshot.noSelfApproval());
        assertEquals("新一审", snapshot.nodes().get(0).getNodeName());
    }
}
