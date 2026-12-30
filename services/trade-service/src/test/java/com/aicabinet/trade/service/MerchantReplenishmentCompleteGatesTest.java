package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ReplenishmentTaskDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantReplenishmentCompleteGatesTest {

    @Mock private PermissionService permissionService;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private MerchantPortalGuard merchantPortalGuard;
    @Mock private ReplenishmentService replenishmentService;
    @Mock private AdminAuditService auditService;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private ReplenishmentTaskMapper taskRepository;
    @Mock private FileAttachmentService fileAttachmentService;
    @Mock private ShoppingSessionMapper shoppingSessionRepository;
    @Mock private SystemConfigService systemConfigService;
    @Mock private MerchantScopeService merchantScopeService;

    private MerchantReplenishmentService service;

    @BeforeEach
    void setUp() {
        service = new MerchantReplenishmentService(
                permissionService, merchantFeaturePackService, merchantPortalGuard, replenishmentService,
                null, null, auditService, deviceRepository, null,
                null, taskRepository, fileAttachmentService,
                null, shoppingSessionRepository, systemConfigService, merchantScopeService, null);
        org.mockito.Mockito.lenient()
                .when(systemConfigService.getBoolean(
                        SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_EVIDENCE, true))
                .thenReturn(true);
        org.mockito.Mockito.lenient()
                .when(systemConfigService.getBoolean(
                        SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_DOOR, true))
                .thenReturn(true);
    }

    private ReplenishmentTask scopedTask() {
        ReplenishmentTask task = new ReplenishmentTask();
        task.setTaskId(9L);
        task.setDeviceId("CAB-001");
        task.setStatus("IN_PROGRESS");
        when(taskRepository.findById(9L)).thenReturn(Optional.of(task));
        return task;
    }

    @Test
    void completeTask_requiresDoorSession() {
        scopedTask();
        when(shoppingSessionRepository.existsByReplenishmentTaskId(9L)).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.completeTask(100L, 9L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_COMPLETE_DOOR_REQUIRED, ex.getReason());
        verify(replenishmentService, never()).completeTask(anyLong(), anyLong());
    }

    @Test
    void completeTask_skipsDoorWhenConfigDisabled() {
        scopedTask();
        when(systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_DOOR, true))
                .thenReturn(false);
        when(fileAttachmentService.countReplenishmentEvidence(9L)).thenReturn(1);
        ReplenishmentTaskDto dto = org.mockito.Mockito.mock(ReplenishmentTaskDto.class);
        when(replenishmentService.completeTask(100L, 9L)).thenReturn(dto);

        service.completeTask(100L, 9L);
        verify(shoppingSessionRepository, never()).existsByReplenishmentTaskId(anyLong());
        verify(replenishmentService).completeTask(100L, 9L);
    }

    /** R-04：有未上架明细时，未确认清单不得直接完成（客户端门闩不是服务端边界）。 */
    @Test
    void completeTask_requiresLinesConfirmedBeforeCompletingPendingLines() {
        ReplenishmentTask task = scopedTask();
        when(shoppingSessionRepository.existsByReplenishmentTaskId(9L)).thenReturn(true);
        when(fileAttachmentService.countReplenishmentEvidence(9L)).thenReturn(1);
        when(replenishmentService.hasPendingUnappliedLines(9L)).thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.completeTask(100L, 9L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("确认商品与数量"));
        verify(replenishmentService, never()).completeTask(anyLong(), anyLong());
    }

    @Test
    void completeTask_allowsWhenLinesConfirmed() {
        ReplenishmentTask task = scopedTask();
        task.setLinesConfirmedAt(java.time.Instant.now());
        when(shoppingSessionRepository.existsByReplenishmentTaskId(9L)).thenReturn(true);
        when(fileAttachmentService.countReplenishmentEvidence(9L)).thenReturn(1);
        when(replenishmentService.hasPendingUnappliedLines(9L)).thenReturn(true);
        ReplenishmentTaskDto dto = org.mockito.Mockito.mock(ReplenishmentTaskDto.class);
        when(replenishmentService.completeTask(100L, 9L)).thenReturn(dto);

        service.completeTask(100L, 9L);

        verify(replenishmentService).completeTask(100L, 9L);
    }

    /** R-03：任务已指派他人时，同商户其他账号不得代为签到/确认/完成。 */
    @Test
    void checkInTask_rejectsNonAssignee() {
        ReplenishmentTask task = scopedTask();
        task.setAssigneeUserId(200L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.checkInTask(100L, 9L, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_TASK_ASSIGNEE, ex.getReason());
        verify(replenishmentService, never()).checkInTask(anyLong(), anyLong(), any());
    }

    /** R-03：确认清单/完成同样走 requireScopedTask，已指派他人的任务一律 403（不能只挡签到）。 */
    @Test
    void confirmTaskLines_and_completeTask_rejectNonAssignee() {
        ReplenishmentTask task = scopedTask();
        task.setAssigneeUserId(200L);

        ResponseStatusException confirmEx = assertThrows(ResponseStatusException.class,
                () -> service.confirmTaskLines(100L, 9L, null));
        assertEquals(HttpStatus.FORBIDDEN, confirmEx.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_TASK_ASSIGNEE, confirmEx.getReason());

        ResponseStatusException completeEx = assertThrows(ResponseStatusException.class,
                () -> service.completeTask(100L, 9L));
        assertEquals(HttpStatus.FORBIDDEN, completeEx.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_TASK_ASSIGNEE, completeEx.getReason());

        verify(replenishmentService, never()).submitTaskLines(anyLong(), anyLong(), any());
        verify(replenishmentService, never()).completeTask(anyLong(), anyLong());
    }

    /** R-03 口径（2026-12-23 用户确认）：未指派负责人的任务沿用同商户范围，有权限账号可代办；指派本人亦可。 */
    @Test
    void checkInTask_allowsUnassignedOrSelfAssignee() {
        ReplenishmentTask unassigned = scopedTask();
        unassigned.setAssigneeUserId(null);
        ReplenishmentTaskDto dto = org.mockito.Mockito.mock(ReplenishmentTaskDto.class);
        when(replenishmentService.checkInTask(100L, 9L, null)).thenReturn(dto);

        assertEquals(dto, service.checkInTask(100L, 9L, null));

        unassigned.setAssigneeUserId(100L);
        assertEquals(dto, service.checkInTask(100L, 9L, null));
        verify(replenishmentService, org.mockito.Mockito.times(2)).checkInTask(100L, 9L, null);
    }

    @Test
    void completeTask_requiresEvidence() {
        scopedTask();
        when(shoppingSessionRepository.existsByReplenishmentTaskId(9L)).thenReturn(true);
        when(fileAttachmentService.countReplenishmentEvidence(9L)).thenReturn(0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.completeTask(100L, 9L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_COMPLETE_EVIDENCE_REQUIRED, ex.getReason());
        verify(replenishmentService, never()).completeTask(anyLong(), anyLong());
    }

    @Test
    void completeTask_skipsEvidenceWhenConfigDisabled() {
        scopedTask();
        when(shoppingSessionRepository.existsByReplenishmentTaskId(9L)).thenReturn(true);
        when(systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_EVIDENCE, true))
                .thenReturn(false);
        ReplenishmentTaskDto dto = org.mockito.Mockito.mock(ReplenishmentTaskDto.class);
        when(replenishmentService.completeTask(100L, 9L)).thenReturn(dto);

        service.completeTask(100L, 9L);
        verify(fileAttachmentService, never()).countReplenishmentEvidence(anyLong());
        verify(replenishmentService).completeTask(100L, 9L);
    }

    @Test
    void completeTask_passesGates() {
        scopedTask();
        when(shoppingSessionRepository.existsByReplenishmentTaskId(9L)).thenReturn(true);
        when(fileAttachmentService.countReplenishmentEvidence(9L)).thenReturn(1);
        ReplenishmentTaskDto dto = org.mockito.Mockito.mock(ReplenishmentTaskDto.class);
        when(replenishmentService.completeTask(100L, 9L)).thenReturn(dto);

        service.completeTask(100L, 9L);
        verify(replenishmentService).completeTask(100L, 9L);
    }

    @Test
    void cancelEmptyTask_delegatesAndAudits() {
        scopedTask();
        ReplenishmentTaskDto dto = org.mockito.Mockito.mock(ReplenishmentTaskDto.class);
        when(replenishmentService.cancelEmptyTask(100L, 9L)).thenReturn(dto);

        service.cancelEmptyTask(100L, 9L);

        verify(replenishmentService).cancelEmptyTask(100L, 9L);
        verify(auditService).appendLog(
                100L, "MERCHANT_REPLENISHMENT_CANCEL", "REPLENISHMENT_TASK", "9", "deviceId=CAB-001");
    }

    /**
     * 作用域门与 completeTask 同款：未指派给本人的任务仍须过 FIELD 包范围，
     * 柜机不在范围内即拒，且绝不落到执行侧。本人指派的开放任务走
     * requireDevicePackOrAssignedOpenTask 的商户范围放行（空柜机范围不吞任务），
     * 本用例 assignee=null，不命中该放行。
     */
    @Test
    void cancelEmptyTask_rejectsDeviceOutsideFieldScope() {
        ReplenishmentTask task = new ReplenishmentTask();
        task.setTaskId(9L);
        task.setDeviceId("CAB-OTHER");
        task.setStatus("PENDING");
        when(taskRepository.findById(9L)).thenReturn(Optional.of(task));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED))
                .when(merchantFeaturePackService)
                .requireDevicePackOrAssignedOpenTask(eq(100L), eq("CAB-OTHER"),
                        org.mockito.ArgumentMatchers.isNull(), eq("PENDING"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancelEmptyTask(100L, 9L));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(replenishmentService, never()).cancelEmptyTask(anyLong(), anyLong());
        verify(auditService, never()).appendLog(
                anyLong(), eq("MERCHANT_REPLENISHMENT_CANCEL"), eq("REPLENISHMENT_TASK"), eq("9"),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void assertDeviceInFieldScope_mapsForbidden() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-X");
        when(deviceRepository.findById("CAB-X")).thenReturn(Optional.of(device));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED))
                .when(merchantFeaturePackService)
                .requireDevicePack(eq(100L), eq("CAB-X"), eq(MerchantFeaturePacks.FIELD));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertDeviceInFieldScope(100L, "CAB-X"));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals(ApiMessages.REPLENISHMENT_DEVICE_OUT_OF_SCOPE, ex.getReason());
    }

    @Test
    void resolveDoorSession_reportsLatestSession() {
        ReplenishmentTask task = new ReplenishmentTask();
        task.setTaskId(9L);
        task.setDeviceId("CAB-001");
        when(taskRepository.findById(9L)).thenReturn(Optional.of(task));
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-RESTOCK-1");
        session.setState(com.aicabinet.common.enums.SessionState.SHOPPING);
        when(shoppingSessionRepository.findLatestByReplenishmentTaskId(9L))
                .thenReturn(Optional.of(session));

        var info = service.resolveDoorSession(100L, 9L);
        assertEquals(true, info.doorOpened());
        assertEquals("S-RESTOCK-1", info.sessionId());
        assertEquals("SHOPPING", info.state());
    }

    @Test
    void resolveDoorSession_emptyWhenNoSession() {
        ReplenishmentTask task = new ReplenishmentTask();
        task.setTaskId(9L);
        task.setDeviceId("CAB-001");
        when(taskRepository.findById(9L)).thenReturn(Optional.of(task));
        when(shoppingSessionRepository.findLatestByReplenishmentTaskId(9L))
                .thenReturn(Optional.empty());

        var info = service.resolveDoorSession(100L, 9L);
        assertEquals(false, info.doorOpened());
    }
}
