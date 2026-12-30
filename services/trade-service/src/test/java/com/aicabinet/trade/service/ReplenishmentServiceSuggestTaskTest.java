package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ReplenishmentRouteDto;
import com.aicabinet.common.dto.ReplenishmentSuggestDto;
import com.aicabinet.trade.domain.ReplenishmentRoute;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ReplenishmentTaskLine;
import com.aicabinet.trade.mapper.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CB-018 ①：补货建议一键生成补货任务。口径与建议页一致（fillToPar=false），
 * 空 gap 必须 400 拒绝（复用 REPLENISHMENT_NO_GAP）；所有商品必须绑定分仓并有可用库存（采购/调拨入库），
 * 禁止无出库单草稿行直加柜机库存。
 */
@ExtendWith(MockitoExtension.class)
class ReplenishmentServiceSuggestTaskTest {

    private static final Long ACTOR = 100_000_001L;
    private static final String DEVICE = "CAB-001";

    @Mock
    private ReplenishmentRouteMapper routeRepository;
    @Mock
    private ReplenishmentTaskMapper taskRepository;
    @Mock
    private ReplenishmentTaskLineMapper taskLineRepository;
    @Mock
    private PullOffTaskMapper pullOffTaskRepository;
    @Mock
    private WarehouseService warehouseService;
    @Mock
    private com.aicabinet.trade.mapper.DeviceInfoMapper deviceRepository;
    @Mock
    private DeviceSlotService deviceSlotService;
    @Mock
    private InTransitService inTransitService;
    @Mock
    private SessionService sessionService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private DistributedLockService distributedLockService;

    private ReplenishmentService service;

    @BeforeEach
    void setUp() {
        service = new ReplenishmentService(
                null, routeRepository, taskRepository, taskLineRepository, null, null, null, pullOffTaskRepository,
                new ObjectMapper(), warehouseService, deviceRepository, deviceSlotService, inTransitService,
                sessionService, notificationService, distributedLockService, null, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
    }

    private static ReplenishmentSuggestDto suggest(String skuId, int qty) {
        return new ReplenishmentSuggestDto(DEVICE, skuId, 0, 0, 0, qty, 0, 0, 0, 0, "test");
    }

    @Test
    void createTaskFromSuggestion_withoutHomeWarehouse_rejects400() {
        when(warehouseService.suggestForDevice(DEVICE)).thenReturn(List.of(
                suggest("SKU-A", 5),
                suggest("SKU-B", 0)   // suggestQty=0 必须被过滤
        ));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createTaskFromSuggestion(ACTOR, " " + DEVICE + " ", null));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("未绑定所属分仓"));
        verify(routeRepository, org.mockito.Mockito.never()).save(any());
        verify(taskRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void createTaskFromSuggestion_withHomeWarehouse_createsOutboundInsteadOfDraftLines() {
        // 所有商品必须经所属分仓出库：设备有主仓 ⇒ 同事务生成出库单并立即回填现场补货明细。
        when(warehouseService.suggestForDevice(DEVICE)).thenReturn(List.of(suggest("SKU-A", 5)));
        com.aicabinet.trade.domain.DeviceInfo device = new com.aicabinet.trade.domain.DeviceInfo();
        device.setDeviceId(DEVICE);
        device.setHomeWarehouseId("WH-1");
        when(deviceRepository.findById(DEVICE)).thenReturn(java.util.Optional.of(device));
        when(routeRepository.save(any())).thenAnswer(inv -> {
            ReplenishmentRoute r = inv.getArgument(0);
            r.setRouteId(7L);
            return r;
        });
        when(taskRepository.save(any())).thenAnswer(inv -> {
            ReplenishmentTask t = inv.getArgument(0);
            t.setTaskId(10L);
            return t;
        });
        when(warehouseService.tryCreateOutboundFromLines(
                org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(DEVICE),
                org.mockito.ArgumentMatchers.eq(ACTOR),
                org.mockito.ArgumentMatchers.anyMap(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(88L);
        // generateLinesFromOutbound(88L) 会按 outboundId 查任务；单测无任务行，聚焦出库链路已走。
        when(taskRepository.findByOutboundId(88L)).thenReturn(List.of());

        service.createTaskFromSuggestion(ACTOR, DEVICE, null);

        org.mockito.ArgumentCaptor<java.util.Map<String, Integer>> qtyCaptor =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(warehouseService).tryCreateOutboundFromLines(
                org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(DEVICE),
                org.mockito.ArgumentMatchers.eq(ACTOR), qtyCaptor.capture(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.anyString());
        // 出库按建议页 fillToPar=false 的数量分配，不放大成满货道
        assertEquals(java.util.Map.of("SKU-A", 5), qtyCaptor.getValue());
        verify(warehouseService, org.mockito.Mockito.never()).createOutboundForRoute(any(), any(), any());
        verify(taskRepository).findByOutboundId(88L);
        verify(taskLineRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void createTaskFromSuggestion_explicitAssignee_wins() {
        Long assignee = 100_000_009L;
        when(warehouseService.suggestForDevice(DEVICE)).thenReturn(List.of(suggest("SKU-A", 5)));
        com.aicabinet.trade.domain.DeviceInfo device = new com.aicabinet.trade.domain.DeviceInfo();
        device.setDeviceId(DEVICE);
        device.setHomeWarehouseId("WH-1");
        when(deviceRepository.findById(DEVICE)).thenReturn(java.util.Optional.of(device));
        when(routeRepository.save(any())).thenAnswer(inv -> {
            ReplenishmentRoute r = inv.getArgument(0);
            r.setRouteId(7L);
            return r;
        });
        when(taskRepository.save(any())).thenAnswer(inv -> {
            ReplenishmentTask t = inv.getArgument(0);
            t.setTaskId(10L);
            return t;
        });
        when(warehouseService.tryCreateOutboundFromLines(
                org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(DEVICE),
                org.mockito.ArgumentMatchers.eq(assignee),
                org.mockito.ArgumentMatchers.anyMap(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(88L);
        when(taskRepository.findByOutboundId(88L)).thenReturn(List.of());

        service.createTaskFromSuggestion(ACTOR, DEVICE, assignee);

        ArgumentCaptor<ReplenishmentRoute> routeCaptor = ArgumentCaptor.forClass(ReplenishmentRoute.class);
        verify(routeRepository).save(routeCaptor.capture());
        assertEquals(assignee, routeCaptor.getValue().getAssigneeUserId());
    }

    @Test
    void createTaskFromSuggestion_noGap_rejects400() {
        when(warehouseService.suggestForDevice(DEVICE)).thenReturn(List.of(suggest("SKU-A", 0)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createTaskFromSuggestion(ACTOR, DEVICE, null));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void createTaskFromSuggestion_blankDevice_rejects400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createTaskFromSuggestion(ACTOR, "  ", null));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    /**
     * P1-32：同设备已有「建议生成」的 PENDING 任务时必须复用，不再造第二条路线 + 第二份预留。
     * 反例形态（原实现）：连点两次 → 两份 DRAFT 出库预留 → available 被吃两次 → 真实出库报库存不足。
     */
    @Test
    void createTaskFromSuggestion_reusesActiveSuggestTaskInsteadOfCreatingDuplicate() {
        ReplenishmentTask active = new ReplenishmentTask();
        active.setTaskId(11L);
        active.setRouteId(5L);
        active.setDeviceId(DEVICE);
        active.setStatus("PENDING");
        active.setNotes("from-suggest:" + DEVICE);
        when(taskRepository.findByDeviceIdAndStatusIn(DEVICE, List.of("PENDING", "IN_PROGRESS")))
                .thenReturn(List.of(active));
        ReplenishmentRoute existing = new ReplenishmentRoute();
        existing.setRouteId(5L);
        existing.setStatus("PLANNED");
        when(routeRepository.findByRouteIdInOrderByRouteIdAsc(any())).thenReturn(List.of(existing));

        ReplenishmentRouteDto dto = service.createTaskFromSuggestion(ACTOR, DEVICE, null);

        assertEquals(5L, dto.routeId());
        // 复用路径不得再写库：没有新路线、新任务、新预留
        verify(routeRepository, org.mockito.Mockito.never()).save(any());
        verify(taskRepository, org.mockito.Mockito.never()).save(any());
        verify(warehouseService, org.mockito.Mockito.never()).createOutboundForRoute(any(), any(), any());
        verify(warehouseService, org.mockito.Mockito.never()).tryCreateOutboundFromLines(
                any(), any(), any(), any(), any(), any());
    }

    /** 手工建的并行补货任务（notes 不以 from-suggest: 开头）不参与复用——那是运营有意开的另一条路线。 */
    @Test
    void createTaskFromSuggestion_ignoresManualActiveTask() {
        ReplenishmentTask manual = new ReplenishmentTask();
        manual.setTaskId(12L);
        manual.setRouteId(6L);
        manual.setDeviceId(DEVICE);
        manual.setStatus("PENDING");
        manual.setNotes("手工补货");
        when(taskRepository.findByDeviceIdAndStatusIn(DEVICE, List.of("PENDING", "IN_PROGRESS")))
                .thenReturn(List.of(manual));
        when(warehouseService.suggestForDevice(DEVICE)).thenReturn(List.of(suggest("SKU-A", 3)));
        com.aicabinet.trade.domain.DeviceInfo device = new com.aicabinet.trade.domain.DeviceInfo();
        device.setDeviceId(DEVICE);
        device.setHomeWarehouseId("WH-1");
        when(deviceRepository.findById(DEVICE)).thenReturn(java.util.Optional.of(device));
        when(routeRepository.save(any())).thenAnswer(inv -> {
            ReplenishmentRoute r = inv.getArgument(0);
            r.setRouteId(8L);
            return r;
        });
        when(taskRepository.save(any())).thenAnswer(inv -> {
            ReplenishmentTask t = inv.getArgument(0);
            t.setTaskId(13L);
            return t;
        });
        when(warehouseService.tryCreateOutboundFromLines(
                org.mockito.ArgumentMatchers.eq(8L), org.mockito.ArgumentMatchers.eq(DEVICE),
                org.mockito.ArgumentMatchers.eq(ACTOR),
                org.mockito.ArgumentMatchers.anyMap(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(89L);
        when(taskRepository.findByOutboundId(89L)).thenReturn(List.of());

        ReplenishmentRouteDto dto = service.createTaskFromSuggestion(ACTOR, DEVICE, null);

        assertEquals(8L, dto.routeId());
        verify(routeRepository).save(any());
    }
}
