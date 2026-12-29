package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ApprovalNodeDto;
import com.aicabinet.common.dto.CreateApprovalDefinitionRequest;
import com.aicabinet.common.dto.UpsertApprovalDefinitionRequest;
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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApprovalNodeUpsertTest {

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
        // 纯单测里没人初始化 MyBatis-Plus 的 lambda 列缓存：ApprovalWorkflowService 用
        // Wrappers.<ApprovalDefinition>lambdaUpdate().set(Entity::getXxx, …) 时要查列名，
        // 缺缓存直接抛「can not find lambda cache」。不显式注册的话，这个类只能碰巧在
        // 某个 @SpringBootTest 之后执行才绿 —— 顺序依赖的假绿（单独跑必红）。
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), ApprovalDefinition.class);
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), ApprovalNode.class);
        // 保存节点空命中拦截：既有用例的 PERM/ROLE 指派默认命中 1 人。
        org.mockito.Mockito.lenient()
                .when(permissionRepository.findUserIdsByPermCode(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(List.of(100000001L));
        org.mockito.Mockito.lenient()
                .when(permissionRepository.findUserIdsByRoleKey(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(List.of(100000001L));
        service = new ApprovalWorkflowService(
                definitionRepository, nodeRepository, instanceRepository, taskRepository,
                permissionRepository, userDepartmentRepository, userInfoMapper, notificationService,
                permissionService, auditService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void updateDefinition_preservesNodeIdsAndSwapsSeq() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("MERCHANT_ONBOARD");
        def.setDefName("入驻审批");
        def.setEnabled(true);

        ApprovalNode n1 = node(101L, 9L, 1, "一审", "PERM", "ops:approval:list");
        ApprovalNode n2 = node(102L, 9L, 2, "二审", "PERM", "ops:approval:config");

        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(n1, n2), List.of(n2, n1));

        UpsertApprovalDefinitionRequest req = new UpsertApprovalDefinitionRequest(
                "入驻审批",
                true,
                false,
                null,
                List.of(
                        new ApprovalNodeDto(102L, 1, "二审改", "PERM", "ops:approval:config", "ANY"),
                        new ApprovalNodeDto(101L, 2, "一审改", "PERM", "ops:approval:list", "ANY")));

        service.updateDefinition(1L, 9L, req);

        verify(nodeRepository, never()).deleteByDefId(anyLong());
        verify(nodeRepository, never()).deleteById(org.mockito.ArgumentMatchers.<Long>any());
        verify(nodeRepository, never()).insert(any());

        ArgumentCaptor<ApprovalNode> updateCaptor = ArgumentCaptor.forClass(ApprovalNode.class);
        // park (2) + final (2)
        verify(nodeRepository, times(4)).updateById(updateCaptor.capture());
        List<ApprovalNode> allUpdates = updateCaptor.getAllValues();
        assertEquals(4, allUpdates.size());
        // Captor holds mutable refs; assert the last (final) pass only.
        List<ApprovalNode> finals = allUpdates.subList(2, 4);
        ApprovalNode first = finals.stream().filter(n -> n.getSeq() == 1).findFirst().orElseThrow();
        ApprovalNode second = finals.stream().filter(n -> n.getSeq() == 2).findFirst().orElseThrow();
        assertEquals(102L, first.getNodeId());
        assertEquals("二审改", first.getNodeName());
        assertEquals(101L, second.getNodeId());
        assertEquals("一审改", second.getNodeName());
    }

    @Test
    void updateDefinition_deletesRemovedAndInsertsNew() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(3L);
        def.setBizType("X");
        def.setDefName("X");
        def.setEnabled(true);

        ApprovalNode keep = node(10L, 3L, 1, "保留", "PERM", "ops:a");
        ApprovalNode drop = node(11L, 3L, 2, "删除", "PERM", "ops:b");

        when(definitionRepository.selectById(3L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(3L)).thenReturn(List.of(keep, drop), List.of(keep));

        UpsertApprovalDefinitionRequest req = new UpsertApprovalDefinitionRequest(
                "X",
                true,
                false,
                null,
                List.of(
                        new ApprovalNodeDto(10L, 1, "保留", "PERM", "ops:a", "ANY"),
                        new ApprovalNodeDto(null, 2, "新建", "ROLE", "OPS", "ANY")));

        service.updateDefinition(1L, 3L, req);

        verify(nodeRepository).deleteById(eq(11L));
        ArgumentCaptor<ApprovalNode> insertCaptor = ArgumentCaptor.forClass(ApprovalNode.class);
        verify(nodeRepository).insert(insertCaptor.capture());
        ApprovalNode inserted = insertCaptor.getValue();
        assertEquals(3L, inserted.getDefId());
        assertEquals(2, inserted.getSeq());
        assertEquals("新建", inserted.getNodeName());
        assertEquals("ROLE", inserted.getAssigneeType());
        assertTrue(inserted.getNodeId() == null || inserted.getNodeId() != 11L);
    }

    /**
     * P3：入参 seq=[1,3]（直调 API 才可达，管理台保存前会 reseq）落库必须归一为 [1,2]——
     * completeApproved 用「currentNodeSeq + 1」找下一节点，序号有洞时首节点通过即整单 APPROVED，
     * 财务复核节点永不建任务。
     */
    @Test
    void updateDefinition_nonContiguousSeq_normalizedToContiguous() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("MERCHANT_WITHDRAW");
        def.setDefName("提现审批");
        def.setEnabled(true);

        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of());

        UpsertApprovalDefinitionRequest req = new UpsertApprovalDefinitionRequest(
                "提现审批",
                true,
                false,
                null,
                List.of(
                        new ApprovalNodeDto(null, 1, "运营审核", "PERM", "ops:approval:list", "ANY"),
                        new ApprovalNodeDto(null, 3, "财务复核", "PERM", "ops:approval:config", "ANY")));

        service.updateDefinition(1L, 9L, req);

        ArgumentCaptor<ApprovalNode> insertCaptor = ArgumentCaptor.forClass(ApprovalNode.class);
        verify(nodeRepository, times(2)).insert(insertCaptor.capture());
        List<ApprovalNode> inserted = insertCaptor.getAllValues();
        assertEquals(1, inserted.get(0).getSeq());
        assertEquals("运营审核", inserted.get(0).getNodeName());
        assertEquals(2, inserted.get(1).getSeq(), "seq=3 必须归一为 2（1..n 连续）");
        assertEquals("财务复核", inserted.get(1).getNodeName());
    }

    @Test
    void createDefinition_moneyBizType_forcesNoSelfApproval() {
        when(definitionRepository.findByBizType("MERCHANT_WITHDRAW")).thenReturn(java.util.Optional.empty());
        org.mockito.Mockito.doAnswer(inv -> {
            ApprovalDefinition inserted = inv.getArgument(0);
            inserted.setDefId(99L);
            return 1;
        }).when(definitionRepository).insert(any(ApprovalDefinition.class));
        when(definitionRepository.selectById(99L)).thenAnswer(inv -> {
            ApprovalDefinition def = new ApprovalDefinition();
            def.setDefId(99L);
            def.setBizType("MERCHANT_WITHDRAW");
            def.setDefName("提现审批");
            def.setEnabled(true);
            return def;
        });

        CreateApprovalDefinitionRequest req = new CreateApprovalDefinitionRequest(
                "MERCHANT_WITHDRAW", "提现审批", true, false, null,
                List.of(new ApprovalNodeDto(null, 1, "运营审核", "PERM", "ops:approval:list", "ANY")));

        service.createDefinition(1L, req);

        ArgumentCaptor<ApprovalDefinition> inserted = ArgumentCaptor.forClass(ApprovalDefinition.class);
        verify(definitionRepository).insert(inserted.capture());
        assertTrue(inserted.getValue().getNoSelfApproval(), "资金类审批定义新建时必须强制禁自审，忽略入参 false");
    }

    @Test
    void updateDefinition_moneyBizType_cannotDisableNoSelfApproval() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("MERCHANT_WITHDRAW");
        def.setDefName("提现审批");
        def.setEnabled(true);
        def.setNoSelfApproval(false);
        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of());

        UpsertApprovalDefinitionRequest req = new UpsertApprovalDefinitionRequest(
                "提现审批", true, false, null,
                List.of(new ApprovalNodeDto(null, 1, "运营审核", "PERM", "ops:approval:list", "ANY")));

        service.updateDefinition(1L, 9L, req);

        assertTrue(def.getNoSelfApproval(), "资金类审批定义更新时禁止关闭禁自审");
    }

    /** P3 配套：归一后首节点通过必须推进到第二节点，而不是找不到 seq+1 就整单 APPROVED。 */
    @Test
    void completeApproved_firstNodeAdvancesToSecondNode() {
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(10L);
        instance.setDefId(9L);
        instance.setBizType("MERCHANT_WITHDRAW");
        instance.setBizId("77");
        instance.setStatus("PENDING");
        instance.setCurrentNodeSeq(1);

        when(instanceRepository.findPendingByBizTypeAndBizId("MERCHANT_WITHDRAW", "77"))
                .thenReturn(java.util.Optional.of(instance));
        when(instanceRepository.findByIdForUpdate(10L)).thenReturn(java.util.Optional.of(instance));
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(
                node(null, 9L, 1, "运营审核", "PERM", "ops:approval:list"),
                node(null, 9L, 2, "财务复核", "PERM", "ops:approval:config")));

        ApprovalTask mine = new ApprovalTask();
        mine.setTaskId(1L);
        mine.setInstanceId(10L);
        mine.setNodeSeq(1);
        mine.setNodeName("运营审核");
        mine.setAssigneeUserId(11L);
        mine.setStatus("PENDING");
        when(taskRepository.findByInstanceIdAndNodeSeq(10L, 1)).thenReturn(List.of(mine));
        when(permissionRepository.findUserIdsByPermCode("ops:approval:config")).thenReturn(List.of(22L));
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.completeApproved(11L, "MERCHANT_WITHDRAW", "77", "ok");

        assertEquals("PENDING", instance.getStatus(), "还有下一节点时不得整单完结");
        assertEquals(2, instance.getCurrentNodeSeq(), "必须推进到第二节点");
        ArgumentCaptor<ApprovalTask> saved = ArgumentCaptor.forClass(ApprovalTask.class);
        verify(taskRepository, times(2)).save(saved.capture());
        ApprovalTask next = saved.getAllValues().get(1);
        assertEquals(2, next.getNodeSeq());
        assertEquals(22L, next.getAssigneeUserId());
    }

    /** 保存归一：PERM/ROLE 小写（种子口径）、DEPT 大写；此前一律大写导致命中 0 人。 */
    @Test
    void updateDefinition_normalizesAssigneeValueCase() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(3L);
        def.setBizType("X");
        def.setDefName("X");
        def.setEnabled(true);
        when(definitionRepository.selectById(3L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(3L)).thenReturn(List.of());
        when(userDepartmentRepository.findUserIdsByDeptKey("FINANCE"))
                .thenReturn(List.of(100000001L));

        service.updateDefinition(1L, 3L, new UpsertApprovalDefinitionRequest(
                "X", true, false, null,
                List.of(
                        new ApprovalNodeDto(null, 1, "一审", "PERM", "OPS:Approval:List", "ANY"),
                        new ApprovalNodeDto(null, 2, "二审", "ROLE", "Finance", "ALL"),
                        new ApprovalNodeDto(null, 3, "三审", "DEPT", "finance", "ANY"))));

        ArgumentCaptor<ApprovalNode> insertCaptor = ArgumentCaptor.forClass(ApprovalNode.class);
        verify(nodeRepository, times(3)).insert(insertCaptor.capture());
        List<ApprovalNode> inserted = insertCaptor.getAllValues();
        assertEquals("ops:approval:list", inserted.get(0).getAssigneeValue());
        assertEquals("finance", inserted.get(1).getAssigneeValue());
        assertEquals("FINANCE", inserted.get(2).getAssigneeValue());
    }

    /** 空命中拦截：权限码写错命中 0 人不得落库。 */
    @Test
    void updateDefinition_zeroHitAssignee_rejected() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(3L);
        def.setBizType("X");
        def.setDefName("X");
        def.setEnabled(true);
        when(definitionRepository.selectById(3L)).thenReturn(def);
        when(permissionRepository.findUserIdsByPermCode("ops:nope"))
                .thenReturn(List.of());

        var ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.updateDefinition(1L, 3L, new UpsertApprovalDefinitionRequest(
                        "X", true, false, null,
                        List.of(new ApprovalNodeDto(null, 1, "一审", "PERM", "ops:nope", "ANY")))));
        assertTrue(ex.getReason().contains("命中 0"));
        verify(nodeRepository, never()).insert(any());
    }

    /** 重复 nodeId 拒绝：同一节点传两次会把另一节点误删且序号错位。 */
    @Test
    void updateDefinition_duplicateNodeId_rejected() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(3L);
        def.setBizType("X");
        def.setDefName("X");
        def.setEnabled(true);
        when(definitionRepository.selectById(3L)).thenReturn(def);

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.updateDefinition(1L, 3L, new UpsertApprovalDefinitionRequest(
                        "X", true, false, null,
                        List.of(
                                new ApprovalNodeDto(10L, 1, "一审", "PERM", "ops:a", "ANY"),
                                new ApprovalNodeDto(10L, 2, "二审", "PERM", "ops:b", "ANY")))));
    }

    /** 金额门槛保留：旧客户端不传门槛保存，存量 min 不得被清。 */
    @Test
    void updateDefinition_withoutThreshold_preservesExistingThreshold() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("MERCHANT_WITHDRAW");
        def.setDefName("提现审批");
        def.setEnabled(true);
        ApprovalNode tier = node(102L, 9L, 1, "大额复核", "PERM", "ops:approval:config");
        tier.setMinAmountCents(50001L);
        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(tier));

        service.updateDefinition(1L, 9L, new UpsertApprovalDefinitionRequest(
                "提现审批", true, true, null,
                List.of(new ApprovalNodeDto(102L, 1, "大额复核", "PERM", "ops:approval:config", "ANY"))));

        assertEquals(50001L, tier.getMinAmountCents());
    }

    /** 外部82条 8-3：有无快照存量在途单时热改节点结构 fail-closed 409，不落库。 */
    @Test
    void updateDefinition_inFlight_nodeChangeRejected() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("MERCHANT_ONBOARD");
        def.setDefName("入驻审批");
        def.setEnabled(true);
        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(instanceRepository.countPendingByDefId(9L)).thenReturn(2L);
        when(instanceRepository.countPendingWithoutSnapshotByDefId(9L)).thenReturn(2L);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(
                node(101L, 9L, 1, "一审", "PERM", "ops:approval:list"),
                node(102L, 9L, 2, "二审", "PERM", "ops:approval:config")));

        var ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.updateDefinition(1L, 9L, new UpsertApprovalDefinitionRequest(
                        "入驻审批", true, false, null,
                        List.of(new ApprovalNodeDto(101L, 1, "一审", "PERM",
                                "ops:approval:list", "ANY")))));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("在途审批"));
        // 8-3：拒绝独立审计记影响在途单数（409 回滚不吞）
        verify(auditService).appendLogIndependent(eq(1L),
                eq("APPROVAL_DEF_UPDATE_REJECTED_IN_FLIGHT"),
                org.mockito.ArgumentMatchers.anyString(), eq("9"),
                org.mockito.ArgumentMatchers.contains("pendingInstances=2"));
        verify(definitionRepository, never()).updateById(any());
        verify(nodeRepository, never()).deleteById(org.mockito.ArgumentMatchers.<Long>any());
    }

    /** 外部82条 8-3：有在途单时同构节点整表回传 + 改名仍可保存，不误伤前端。 */
    @Test
    void updateDefinition_inFlight_identicalNodesAllowed() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("MERCHANT_ONBOARD");
        def.setDefName("入驻审批");
        def.setEnabled(true);
        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(instanceRepository.countPendingByDefId(9L)).thenReturn(1L);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(
                node(101L, 9L, 1, "一审", "PERM", "ops:approval:list")));

        service.updateDefinition(1L, 9L, new UpsertApprovalDefinitionRequest(
                "入驻审批（改名）", true, false, null,
                List.of(new ApprovalNodeDto(101L, 1, "一审", "PERM", "ops:approval:list", "ANY"))));

        assertEquals("入驻审批（改名）", def.getDefName());
        // 8-3：在途期允许变更审计记影响单数
        verify(auditService).appendLog(eq(1L),
                eq("APPROVAL_DEF_UPDATE_IN_FLIGHT_WARNING"),
                org.mockito.ArgumentMatchers.anyString(), eq("9"),
                org.mockito.ArgumentMatchers.contains("pendingInstances=1"));
    }

    /** 外部82条 8-3：有无快照存量在途单时关闭禁自审（放宽在途口径）fail-closed 409。
     *  用自定义类型：资金类（MERCHANT_ONBOARD 等）禁自审本就强制不可关，不走此拦截。 */
    @Test
    void updateDefinition_inFlight_looseningNoSelfApprovalRejected() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("CUSTOM_FLOW");
        def.setDefName("入驻审批");
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(instanceRepository.countPendingByDefId(9L)).thenReturn(1L);
        when(instanceRepository.countPendingWithoutSnapshotByDefId(9L)).thenReturn(1L);

        var ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.updateDefinition(1L, 9L, new UpsertApprovalDefinitionRequest(
                        "入驻审批", true, false, null, null)));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("禁自审"));
        verify(auditService).appendLogIndependent(eq(1L),
                eq("APPROVAL_DEF_UPDATE_REJECTED_IN_FLIGHT"),
                org.mockito.ArgumentMatchers.anyString(), eq("9"),
                org.mockito.ArgumentMatchers.contains("change=noSelfApprovalOff"));
    }

    /** 外部82条 8-3 全量快照：在途单全部带快照时热改节点放行（在途按快照推进，热改只影响新单）。 */
    @Test
    void updateDefinition_inFlightAllSnapshot_nodeChangeAllowed() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(9L);
        def.setBizType("CUSTOM_FLOW");
        def.setDefName("自定义审批");
        def.setEnabled(true);
        when(definitionRepository.selectById(9L)).thenReturn(def);
        when(instanceRepository.countPendingByDefId(9L)).thenReturn(2L);
        when(instanceRepository.countPendingWithoutSnapshotByDefId(9L)).thenReturn(0L);
        when(nodeRepository.findByDefIdOrderBySeqAsc(9L)).thenReturn(List.of(
                node(101L, 9L, 1, "一审", "PERM", "ops:approval:list"),
                node(102L, 9L, 2, "二审", "PERM", "ops:approval:config")));

        service.updateDefinition(1L, 9L, new UpsertApprovalDefinitionRequest(
                "自定义审批", true, false, null,
                List.of(new ApprovalNodeDto(101L, 1, "一审改", "PERM",
                        "ops:approval:list", "ANY"))));

        // 结构变更落库（删二审节点），且在途警告审计记 legacy=0
        verify(nodeRepository).deleteById(102L);
        verify(auditService).appendLog(eq(1L),
                eq("APPROVAL_DEF_UPDATE_IN_FLIGHT_WARNING"),
                org.mockito.ArgumentMatchers.anyString(), eq("9"),
                org.mockito.ArgumentMatchers.contains("legacyPendingWithoutSnapshot=0"));
    }

    private static ApprovalNode node(Long id, Long defId, int seq, String name, String type, String value) {
        ApprovalNode n = new ApprovalNode();
        n.setNodeId(id);
        n.setDefId(defId);
        n.setSeq(seq);
        n.setNodeName(name);
        n.setAssigneeType(type);
        n.setAssigneeValue(value);
        n.setPassRule("ANY");
        return n;
    }
}
