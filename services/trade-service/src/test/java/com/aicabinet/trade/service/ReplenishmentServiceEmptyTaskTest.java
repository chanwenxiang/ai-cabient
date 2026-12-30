package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ReplenishmentCheckInRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ReplenishmentTaskLine;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.mapper.ReplenishmentRouteMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskLineMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * BUG-010：空任务签到冻柜与 cancel-empty 收口。
 */
@ExtendWith(MockitoExtension.class)
class ReplenishmentServiceEmptyTaskTest {

    @Mock private ReplenishmentRouteMapper routeRepository;
    @Mock private ReplenishmentTaskMapper taskRepository;
    @Mock private ReplenishmentTaskLineMapper taskLineRepository;
    @Mock private PullOffTaskMapper pullOffTaskRepository;
    @Mock private WarehouseService warehouseService;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private DeviceSlotService deviceSlotService;
    @Mock private InTransitService inTransitService;
    @Mock private SessionService sessionService;
    @Mock private NotificationService notificationService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;

    private ReplenishmentService replenishmentService;

    @BeforeAll
    static void initLambdaCache() {
        // 纯 mock 单测不启动 MyBatis-Plus，生产 clearReassignCheckInFields 的
        // lambdaUpdate 构造时需要 ReplenishmentTask 的 TableInfo/lambda cache；
        // 显式初始化（生产由 MP 启动时完成），不改业务语义。
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(
                        new MybatisConfiguration(), ReplenishmentTask.class.getName()),
                ReplenishmentTask.class);
    }

    @BeforeEach
    void setUp() {
        replenishmentService = new ReplenishmentService(
                null, routeRepository, taskRepository, taskLineRepository, null, null, null, pullOffTaskRepository,
                new ObjectMapper(), warehouseService, deviceRepository, deviceSlotService, inTransitService,
                sessionService, notificationService, distributedLockService, systemConfigService, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(replenishmentService, "self", replenishmentService);
        // 转派目标校验闸（可选字段注入）：手工构造须显式装上，否则 fail-closed
        org.springframework.test.util.ReflectionTestUtils.setField(replenishmentService, "userInfoRepository", userInfoRepository);
        org.springframework.test.util.ReflectionTestUtils.setField(replenishmentService, "permissionService", permissionService);
        org.springframework.test.util.ReflectionTestUtils.setField(replenishmentService, "merchantScopeService", merchantScopeService);
        org.springframework.test.util.ReflectionTestUtils.setField(replenishmentService, "merchantFeaturePackService", merchantFeaturePackService);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        // 默认转派目标合法：ACTIVE + 商户补货执行权 + 柜机在范围内（各用例按需覆盖）
        UserInfo activeTarget = new UserInfo();
        activeTarget.setStatus("ACTIVE");
        lenient().when(userInfoRepository.selectById(any())).thenReturn(activeTarget);
        lenient().when(permissionService.hasPermission(any(), eq("merchant:replenishment:request"))).thenReturn(true);
        lenient().when(permissionService.hasPermission(any(), eq("ops:replenishment:edit"))).thenReturn(false);
        lenient().when(merchantScopeService.canAccessDevice(any(), anyString())).thenReturn(true);
    }

    @Test
    void checkInTask_shouldReject_whenNoLinesAndNoOutboundDetail() {
        ReplenishmentTask task = baseTask(7L);
        task.setOutboundId(101L);
        task.setStatus("IN_PROGRESS");
        when(taskRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(task));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(7L)).thenReturn(List.of());
        when(warehouseService.hasOutboundLinesForDevice(101L, "CAB-1")).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.checkInTask(1L, 7L, new ReplenishmentCheckInRequest(null, null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_CHECK_IN_NO_LINES, ex.getReason());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void checkInTask_shouldAllow_whenTaskHasLines() {
        ReplenishmentTask task = baseTask(8L);
        task.setStatus("PLANNED");
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-1");
        // 本用例的考点是「有任务行即可签到」（BUG-010 空任务收口），与位置围栏正交：
        // 显式关掉 require_location，避免坐标必填门禁（见 ReplenishmentCheckInLocationGatesTest）
        // 把这条断言污染成"因为位置才失败/通过"。
        when(systemConfigService.getBoolean(anyString(), anyBoolean())).thenReturn(false);
        when(taskRepository.findByIdForUpdate(8L)).thenReturn(Optional.of(task));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(8L)).thenReturn(List.of(new ReplenishmentTaskLine()));
        when(deviceRepository.findById("CAB-1")).thenReturn(Optional.of(device));
        when(taskRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(8L)).thenReturn(List.of(new ReplenishmentTaskLine()));

        var dto = replenishmentService.checkInTask(1L, 8L, new ReplenishmentCheckInRequest(null, null));

        assertNotNull(dto.checkInAt());
        assertEquals("IN_PROGRESS", dto.status());
        verify(taskRepository, times(1)).save(argThat(t -> t.getCheckInAt() != null));
    }

    @Test
    void cancelEmptyTask_shouldAllow_whenCheckedInButNothingApplied() {
        ReplenishmentTask task = baseTask(9L);
        task.setStatus("IN_PROGRESS");
        task.setCheckInAt(Instant.now());
        when(taskRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(task));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(9L)).thenReturn(List.of());
        when(taskRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var dto = replenishmentService.cancelEmptyTask(1L, 9L);

        assertEquals("CANCELLED", dto.status());
        verify(sessionService).closeRestockSessionsForTask(eq(9L), anyString());
    }

    @Test
    void cancelEmptyTask_shouldReject_whenLineAlreadyApplied() {
        ReplenishmentTask task = baseTask(10L);
        task.setStatus("IN_PROGRESS");
        task.setCheckInAt(Instant.now());
        ReplenishmentTaskLine applied = new ReplenishmentTaskLine();
        applied.setApplied(true);
        when(taskRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(task));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(10L)).thenReturn(List.of(applied));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.cancelEmptyTask(1L, 10L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_CANCEL_NOT_EMPTY, ex.getReason());
        verify(taskRepository, never()).save(any());
    }

    /** 待拍板项4：有未上架明细（含已签收未上柜）可取消，出库走未上架回滚回仓。 */
    @Test
    void cancelEmptyTask_unappliedLinesWithOutbound_rollsBackOutbound() { 
        ReplenishmentTask task = baseTask(13L);
        task.setStatus("IN_PROGRESS");
        task.setOutboundId(101L);
        ReplenishmentTaskLine pending = new ReplenishmentTaskLine();
        pending.setApplied(false);
        when(taskRepository.findByIdForUpdate(13L)).thenReturn(Optional.of(task));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(13L)).thenReturn(List.of(pending));
        when(taskRepository.findByOutboundId(101L)).thenReturn(List.of(task));
        when(taskRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var dto = replenishmentService.cancelEmptyTask(1L, 13L);

        assertEquals("CANCELLED", dto.status());
        verify(warehouseService).cancelOutboundForDeviceForUnappliedTask(101L, "CAB-1", 1L);
        verify(warehouseService, never()).cancelUnreceivedOutboundForDevice(any(), any(), any());
    }

    /** 同出库同柜兄弟任务已上架：取消本任务会把已上架货回仓双计，必须拒绝。 */
    @Test
    void cancelEmptyTask_siblingTaskApplied_rejected() {
        ReplenishmentTask task = baseTask(14L);
        task.setStatus("IN_PROGRESS");
        task.setOutboundId(102L);
        ReplenishmentTask sibling = baseTask(15L);
        sibling.setStatus("IN_PROGRESS");
        sibling.setOutboundId(102L);
        ReplenishmentTaskLine applied = new ReplenishmentTaskLine();
        applied.setApplied(true);
        when(taskRepository.findByIdForUpdate(14L)).thenReturn(Optional.of(task));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(14L)).thenReturn(List.of());
        when(taskRepository.findByOutboundId(102L)).thenReturn(List.of(task, sibling));
        // 中危19：兄弟任务须行锁重读后再查 applied（防并发上架穿透）
        when(taskRepository.findByIdForUpdate(15L)).thenReturn(Optional.of(sibling));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(15L)).thenReturn(List.of(applied));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.cancelEmptyTask(1L, 14L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_CANCEL_NOT_EMPTY, ex.getReason());
        verify(warehouseService, never())
                .cancelOutboundForDeviceForUnappliedTask(any(), any(), any());
        verify(taskRepository, never()).save(any());
    }

    /** AU-111：取消必须持任务锁 + 行锁重查（对齐 completeTask/checkIn 兄弟路径），禁裸 findById。 */
    @Test
    void cancelEmptyTask_usesTaskLockAndRereadsForUpdate() {  
        ReplenishmentTask task = baseTask(11L);
        task.setStatus("PENDING");
        when(taskRepository.findByIdForUpdate(11L)).thenReturn(Optional.of(task));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(11L)).thenReturn(List.of());
        when(taskRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var dto = replenishmentService.cancelEmptyTask(1L, 11L);

        assertEquals("CANCELLED", dto.status());
        verify(distributedLockService).tryLock("replenishment:task:11", 60L, 5L);
        verify(taskRepository).findByIdForUpdate(11L);
        verify(taskRepository, never()).findById(any());
    }

    /** AU-111：任务锁被并发占用 → 409（与 submit/complete 互斥，不再改状态）。 */
    @Test
    void cancelEmptyTask_lockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock("replenishment:task:12", 60L, 5L)).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.cancelEmptyTask(1L, 12L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(taskRepository, never()).save(any());
    }

    private static ReplenishmentTask baseTask(long id) {
        ReplenishmentTask task = new ReplenishmentTask();
        task.setTaskId(id);
        task.setDeviceId("CAB-1");
        task.setRouteId(1L);
        return task;
    }

    /** 批次1转派：已签到卡死任务转派须解冻（清签到/关会话/回 PENDING），新处理人重签。 */
    @Test
    void reassignTask_checkedInTask_unfreezesAndReassigns() {
        ReplenishmentTask task = baseTask(31L);
        task.setStatus("IN_PROGRESS");
        task.setAssigneeUserId(100L);
        task.setCheckInAt(Instant.now());
        task.setLinesConfirmedAt(Instant.now());
        when(taskRepository.findByIdForUpdate(31L)).thenReturn(Optional.of(task));
        when(taskRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var dto = replenishmentService.reassignTask(1L, 31L, 200L, "原处理人离职", null);

        assertEquals(200L, dto.assigneeUserId());
        assertEquals("PENDING", dto.status());
        assertNull(dto.checkInAt());
        verify(sessionService).closeRestockSessionsForTask(eq(31L), anyString());
        // 清签到列须显式 wrapper 落库（updateById 忽略 null），不只改内存对象
        verify(taskRepository).update(isNull(), any());
    }

    @Test
    void reassignTask_terminalOrOutOfScope_rejected() {
        ReplenishmentTask done = baseTask(32L);
        done.setStatus("COMPLETED");
        done.setAssigneeUserId(100L);
        when(taskRepository.findByIdForUpdate(32L)).thenReturn(Optional.of(done));
        assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 32L, 200L, null, null));

        ReplenishmentTask open = baseTask(33L);
        open.setStatus("PENDING");
        open.setAssigneeUserId(100L);
        when(taskRepository.findByIdForUpdate(33L)).thenReturn(Optional.of(open));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 33L, 200L, null, List.of("CAB-OTHER")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(taskRepository, never()).save(any());
    }

    private ReplenishmentTask openTaskForReassign(long id) {
        ReplenishmentTask task = baseTask(id);
        task.setStatus("PENDING");
        task.setAssigneeUserId(100L);
        when(taskRepository.findByIdForUpdate(id)).thenReturn(Optional.of(task));
        return task;
    }

    /** 第9轮残留：转派目标不存在/停用/无补货权限/柜机不在范围/FIELD 包未开通，一律拒绝且不落库。 */
    @Test
    void reassignTask_invalidTarget_rejected() {
        openTaskForReassign(41L);
        when(userInfoRepository.selectById(200L)).thenReturn(null);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 41L, 200L, null, null));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("不存在"));

        openTaskForReassign(42L);
        UserInfo inactive = new UserInfo();
        inactive.setStatus("INACTIVE");
        when(userInfoRepository.selectById(200L)).thenReturn(inactive);
        ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 42L, 200L, null, null));
        assertTrue(ex.getReason().contains("停用"));

        openTaskForReassign(43L);
        UserInfo active = new UserInfo();
        active.setStatus("ACTIVE");
        when(userInfoRepository.selectById(200L)).thenReturn(active);
        when(permissionService.hasPermission(200L, "merchant:replenishment:request")).thenReturn(false);
        ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 43L, 200L, null, null));
        assertTrue(ex.getReason().contains("没有补货权限"));
        verify(taskRepository, never()).save(any());
    }

    @Test
    void reassignTask_targetOutOfScopeOrPackDenied_rejected() {
        openTaskForReassign(44L);
        when(merchantScopeService.canAccessDevice(200L, "CAB-1")).thenReturn(false);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 44L, 200L, null, null));
        assertTrue(ex.getReason().contains("不在该柜机所属商户范围内"));

        openTaskForReassign(45L);
        when(merchantScopeService.canAccessDevice(200L, "CAB-1")).thenReturn(true);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "该商户未开通对应功能包"))
                .when(merchantFeaturePackService).requireDevicePack(200L, "CAB-1", MerchantFeaturePacks.FIELD);
        ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 45L, 200L, null, null));
        assertTrue(ex.getReason().contains("功能包"));
        verify(taskRepository, never()).save(any());
    }

    @Test
    void reassignTask_sameAssigneeAndLongReason_rejected() {
        openTaskForReassign(46L);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 46L, 100L, null, null));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        ex = assertThrows(ResponseStatusException.class,
                () -> replenishmentService.reassignTask(1L, 46L, 200L, "x".repeat(201), null));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(taskRepository, never()).save(any());
    }

    /** S-03：批量清理只处理「无出库单且未上架」的开放任务，已有出库单/已上架逐条失败不阻断其余。 */
    @Test
    void cancelNoOutboundEmptyTasks_cancelsOnlyLegacyNoOutboundAndReportsFailures() {
        ReplenishmentTask ok = baseTask(21L);
        ok.setStatus("IN_PROGRESS");
        ReplenishmentTask hasOutbound = baseTask(22L);
        hasOutbound.setStatus("PENDING");
        hasOutbound.setOutboundId(88L);
        ReplenishmentTask applied = baseTask(23L);
        applied.setStatus("IN_PROGRESS");
        ReplenishmentTaskLine appliedLine = new ReplenishmentTaskLine();
        appliedLine.setApplied(true);
        when(taskRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(ok));
        when(taskRepository.findByIdForUpdate(22L)).thenReturn(Optional.of(hasOutbound));
        when(taskRepository.findByIdForUpdate(23L)).thenReturn(Optional.of(applied));
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(21L)).thenReturn(List.of());
        when(taskLineRepository.findByTaskIdOrderByLineIdAsc(23L)).thenReturn(List.of(appliedLine));
        when(taskRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = replenishmentService.cancelNoOutboundEmptyTasks(1L, List.of(21L, 22L, 23L, 21L));

        assertEquals(1, result.cancelled());
        assertEquals(List.of(21L), result.cancelledTaskIds());
        assertEquals(2, result.failed());
        assertTrue(result.failures().stream().anyMatch(f -> f.taskId().equals(22L)
                && f.message().contains("已有出库单")));
        assertTrue(result.failures().stream().anyMatch(f -> f.taskId().equals(23L)
                && f.message().equals(ApiMessages.REPLENISHMENT_CANCEL_NOT_EMPTY)));
        assertEquals("CANCELLED", ok.getStatus());
        assertEquals("PENDING", hasOutbound.getStatus());
        assertEquals("IN_PROGRESS", applied.getStatus());
    }
}
