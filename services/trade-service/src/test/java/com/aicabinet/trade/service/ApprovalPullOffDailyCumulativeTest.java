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
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 下架治理日累计防拆行：PULL_OFF 单行 ≤¥200 小额自过，但同操作人上海业务日
 * 当日已提交（待批+已批/自过，驳回/作废不计）累计+本行 >¥200 走经理审批
 * （V644 节点 min_amount_cents=20001，判定金额 effectiveAmountCents）。
 * 成本未知严档不变；单人模式自审不因防拆行被提现/退款自批上限卡死。
 * 金额均为整数分。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalPullOffDailyCumulativeTest {

    static {
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(
                new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ApprovalTask.class);
        TableInfoHelper.initTableInfo(assistant, ApprovalDefinition.class);
        TableInfoHelper.initTableInfo(assistant, ApprovalInstance.class);
    }

    private static final ZoneId BIZ_ZONE = ZoneId.of("Asia/Shanghai");
    private static final long SUPER = 100_000_001L;
    private static final long OPERATOR = 100_000_002L;
    private static final long MANAGER = 100_000_003L;
    private static final String BIZ_ID = "9:2";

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
        when(userInfoMapper.selectById(SUPER)).thenReturn(user(SUPER));
        when(userInfoMapper.selectById(OPERATOR)).thenReturn(user(OPERATOR));
        when(userInfoMapper.selectById(MANAGER)).thenReturn(user(MANAGER));
    }

    private static UserInfo user(long id) {
        UserInfo u = new UserInfo();
        u.setUserId(id);
        u.setName("用户" + id);
        u.setStatus("ACTIVE");
        return u;
    }

    private static ApprovalDefinition pullOffDef() {
        ApprovalDefinition def = new ApprovalDefinition();
        def.setDefId(12L);
        def.setBizType("PULL_OFF");
        def.setEnabled(true);
        def.setNoSelfApproval(true);
        return def;
    }

    private static ApprovalNode managerNode() {
        ApprovalNode n = new ApprovalNode();
        n.setDefId(12L);
        n.setSeq(1);
        n.setNodeName("经理审核");
        n.setAssigneeType("DEPT");
        n.setAssigneeValue("MANAGER");
        n.setPassRule("ANY");
        n.setMinAmountCents(20_001L);
        return n;
    }

    /** PULL_OFF 定义/经理节点/当日累计 stub；todaySumCents 为同操作人当日已提交累计。 */
    private void stubPullOff(long todaySumCents) {
        ApprovalDefinition def = pullOffDef();
        when(definitionRepository.findByBizType("PULL_OFF")).thenReturn(Optional.of(def));
        when(definitionRepository.selectById(12L)).thenReturn(def);
        when(nodeRepository.findByDefIdOrderBySeqAsc(12L)).thenReturn(List.of(managerNode()));
        when(instanceRepository.findByBizTypeAndBizId("PULL_OFF", BIZ_ID))
                .thenReturn(Optional.empty());
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(instanceRepository.sumAmountCentsBySubmitterSince(
                eq("PULL_OFF"), eq(OPERATOR), any(), eq(BIZ_ID))).thenReturn(todaySumCents);
        when(userDepartmentRepository.findUserIdsByDeptKey("MANAGER"))
                .thenReturn(List.of(MANAGER));
    }

    @Test
    void splitLines_dailyCumulativeOver200_managerApproval() {
        // 当日已自过/已提交 ¥150，本行 ¥60（单行 ≤¥200），累计 ¥210 > ¥200
        stubPullOff(15_000L);

        service.start("PULL_OFF", BIZ_ID, OPERATOR, "柜机下架审批", 6_000L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals("PENDING", saved.getValue().getStatus(), "累计超¥200 须待经理审批，不得小额自过");
        assertEquals(6_000L, saved.getValue().getAmountCents(), "本单金额仍为本行成本，不被累计污染");
        assertEquals(21_000L, saved.getValue().getEffectiveAmountCents(), "判定金额=当日累计+本行");
        ArgumentCaptor<ApprovalTask> task = ArgumentCaptor.forClass(ApprovalTask.class);
        verify(taskRepository, times(1)).save(task.capture());
        assertEquals(MANAGER, task.getValue().getAssigneeUserId(), "经理节点待办派给经理（提交人已剔除）");
        // 并发串行化：先取同提交人日累计锁，再读累计
        InOrder order = inOrder(instanceRepository);
        order.verify(instanceRepository).lockDailyCumulative("PULL_OFF", OPERATOR);
        order.verify(instanceRepository).sumAmountCentsBySubmitterSince(
                eq("PULL_OFF"), eq(OPERATOR), any(), eq(BIZ_ID));
    }

    @Test
    void dailyCumulativeExactly200_selfPasses() {
        // 当日累计 ¥140 + 本行 ¥60 = 恰 ¥200，≤¥200 小额自过（节点 min=20001）
        stubPullOff(14_000L);

        service.start("PULL_OFF", BIZ_ID, OPERATOR, "柜机下架审批", 6_000L);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals("APPROVED", saved.getValue().getStatus());
        assertEquals(20_000L, saved.getValue().getEffectiveAmountCents());
        verify(taskRepository, never()).save(any(ApprovalTask.class));
    }

    @Test
    void dailyWindow_startsAtShanghaiMidnight_yesterdayNotCounted() {
        // 跨日不累计：累计查询窗口 since 必须是上海业务日零点（mapper 以 created_at >= since 过滤，
        // 昨日发起实例不进今日累计）；用 UTC 零点会是上海 08:00，此断言可区分。
        stubPullOff(0L);

        service.start("PULL_OFF", BIZ_ID, OPERATOR, "柜机下架审批", 6_000L);

        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);
        verify(instanceRepository).sumAmountCentsBySubmitterSince(
                eq("PULL_OFF"), eq(OPERATOR), since.capture(), eq(BIZ_ID));
        assertEquals(LocalTime.MIDNIGHT, since.getValue().atZone(BIZ_ZONE).toLocalTime(),
                "业务日界须为上海零点，禁止裸 LocalDate.now()/UTC 日界");
        assertTrue(!since.getValue().isAfter(Instant.now()));
        assertTrue(since.getValue().isAfter(Instant.now().minus(Duration.ofHours(25))),
                "since 应为今日零点，昨日累计不带入");
    }

    @Test
    void mapperSum_countsSubmitted_excludesRejectedAndCancelled() {
        // 计入口径落在 mapper 查询条件：PENDING/APPROVED 计入，REJECTED/CANCELLED 不计，
        // 且限定同类型/同提交人/窗口内/排除本单。
        ApprovalInstanceMapper mapper = mock(ApprovalInstanceMapper.class,
                org.mockito.Answers.CALLS_REAL_METHODS);
        ApprovalInstance approved = new ApprovalInstance();
        approved.setAmountCents(10_000L);
        ApprovalInstance pending = new ApprovalInstance();
        pending.setAmountCents(5_000L);
        when(mapper.selectList(any())).thenReturn(List.of(approved, pending));
        Instant since = Instant.now().minus(Duration.ofHours(1));

        long sum = mapper.sumAmountCentsBySubmitterSince("PULL_OFF", OPERATOR, since, BIZ_ID);

        assertEquals(15_000L, sum);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<ApprovalInstance>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).selectList(captor.capture());
        LambdaQueryWrapper<ApprovalInstance> wrapper =
                (LambdaQueryWrapper<ApprovalInstance>) captor.getValue();
        // MP 3.5.5 参数惰性 format：须先 getSqlSegment() 触发渲染 pairs 才有值。
        wrapper.getSqlSegment();
        var params = wrapper.getParamNameValuePairs().values();
        assertTrue(params.contains("PULL_OFF"), "限定同类型: " + params);
        assertTrue(params.contains(OPERATOR), "限定同提交人（跨柜拆行也计）: " + params);
        assertTrue(params.contains(since), "限定业务日窗口: " + params);
        assertTrue(params.contains(BIZ_ID), "排除本单自身: " + params);
        assertTrue(params.contains("REJECTED") && params.contains("CANCELLED"),
                "驳回/作废行不计入累计: " + params);
    }

    @Test
    void rejectedResubmit_refreshesCreatedAt_andCountsTowardToday() {
        // 昨日被驳回的行今日重提：发起时刻刷新到今日（占今日额度），
        // 且判定含今日其他已提交累计（¥150+本行¥60>¥200 走经理审批）。
        stubPullOff(15_000L);
        ApprovalInstance rejected = new ApprovalInstance();
        rejected.setInstanceId(70L);
        rejected.setDefId(12L);
        rejected.setBizType("PULL_OFF");
        rejected.setBizId(BIZ_ID);
        rejected.setStatus("REJECTED");
        rejected.setSubmitterId(OPERATOR);
        rejected.setAmountCents(6_000L);
        rejected.setCreatedAt(Instant.now().minus(Duration.ofDays(1)));
        when(instanceRepository.findByBizTypeAndBizId("PULL_OFF", BIZ_ID))
                .thenReturn(Optional.of(rejected));
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(rejected));

        service.start("PULL_OFF", BIZ_ID, OPERATOR, "柜机下架审批", 6_000L);

        assertEquals("PENDING", rejected.getStatus());
        assertEquals(21_000L, rejected.getEffectiveAmountCents());
        assertTrue(rejected.getCreatedAt().isAfter(Instant.now().minus(Duration.ofMinutes(1))),
                "重提须刷新发起时刻，否则重提行不占今日累计额度");
        verify(taskRepository, times(1)).save(any(ApprovalTask.class));
    }

    @Test
    void costUnknown_managerApprovalStrictTierUnchanged() {
        // 成本未知（amount=null）：不查累计、判定金额 null，经理节点照常适用
        stubPullOff(0L);

        service.start("PULL_OFF", BIZ_ID, OPERATOR, "柜机下架审批", null);

        ArgumentCaptor<ApprovalInstance> saved = ArgumentCaptor.forClass(ApprovalInstance.class);
        verify(instanceRepository).save(saved.capture());
        assertEquals("PENDING", saved.getValue().getStatus(), "成本未知须经理审批，不得自过");
        assertNull(saved.getValue().getEffectiveAmountCents());
        verify(instanceRepository, never()).sumAmountCentsBySubmitterSince(any(), any(), any(), any());
        verify(taskRepository, times(1)).save(any(ApprovalTask.class));
    }

    @Test
    void singleModeSelfReview_costUnknownPullOff_notBlockedByWithdrawCap() {
        // PULL_OFF 只进日累计集、不进提现/退款自批上限集：无人可批+超管+确认+理由时，
        // 成本未知下架仍可单人模式自审留痕，不被「未登记金额禁自批」卡死。
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(70L);
        instance.setDefId(12L);
        instance.setBizType("PULL_OFF");
        instance.setBizId(BIZ_ID);
        instance.setStatus("PENDING");
        instance.setCurrentNodeSeq(1);
        instance.setSubmitterId(SUPER);
        instance.setAmountCents(null);
        instance.setEffectiveAmountCents(null);
        ApprovalTask own = new ApprovalTask();
        own.setTaskId(1L);
        own.setInstanceId(70L);
        own.setNodeSeq(1);
        own.setAssigneeUserId(SUPER);
        own.setStatus("PENDING");
        when(definitionRepository.selectById(12L)).thenReturn(pullOffDef());
        when(instanceRepository.findPendingByBizTypeAndBizId("PULL_OFF", BIZ_ID))
                .thenReturn(Optional.of(instance));
        when(instanceRepository.findByIdForUpdate(70L)).thenReturn(Optional.of(instance));
        when(nodeRepository.findByDefIdOrderBySeqAsc(12L)).thenReturn(List.of(managerNode()));
        when(taskRepository.findByInstanceIdAndNodeSeq(70L, 1)).thenReturn(List.of(own));
        when(instanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.completeApproved(SUPER, "PULL_OFF", BIZ_ID, "通过", true, "店内仅我一人值班");

        assertEquals("APPROVED", instance.getStatus());
        assertTrue(Boolean.TRUE.equals(instance.getSelfApprovedSingleMode()));
    }
}
