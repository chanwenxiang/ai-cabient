package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UpdateDeviceRequest;
import com.aicabinet.common.dto.UpsertDeviceRequest;
import com.aicabinet.common.enums.RefundPolicy;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceLifecycleEvent;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceDailyOnlineRateMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceLifecycleEventMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsDeviceAdminServiceTest {

    static {
        // 2026-12-25：updateDevice 清空告警联系人走 LambdaUpdateWrapper 条件更新（eq deviceId/set null），
        // 纯 Mockito 不启动 MyBatis，需手动初始化 DeviceInfo 的 TableInfo 缓存（同 DisputeOrderRefundTest 惯例）。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                DeviceInfo.class);
    }

    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock DeviceInfoMapper deviceRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock MerchantMapper merchantRepository;
    @Mock ReplenishmentTaskMapper replenishmentTaskRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock DeviceIdService deviceIdService;
    @Mock DeviceIdRenameService deviceIdRenameService;
    @Mock AdminAuditService auditService;
    @Mock RefundPolicyService refundPolicyService;
    @Mock WarehouseMapper warehouseRepository;
    @Mock DeviceDailyOnlineRateMapper onlineRateRepository;
    @Mock DeviceLifecycleEventMapper lifecycleEventMapper;
    @Mock JiangyiDeviceDirectory jiangyiDeviceDirectory;
    @Mock SkuSceneLimitService skuSceneLimitService;

    private OpsDeviceAdminService service;

    /** V404 建档字典门桩：字典恒空 ⇒ 回落 KNOWN_SCENES（旧行为） */
    private static SysDictService builtinSceneDict() {
        SysDictService stub = org.mockito.Mockito.mock(SysDictService.class);
        org.mockito.Mockito.lenient().when(stub.isKnownDictValue(
                org.mockito.ArgumentMatchers.eq(SysDictService.DEVICE_SCENE_TYPE),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anySet()))
            .thenAnswer(inv -> {
                String v = inv.getArgument(1);
                @SuppressWarnings("unchecked")
                java.util.Set<String> fb = (java.util.Set<String>) inv.getArgument(2);
                return v != null && fb.contains(v.trim());
            });
        return stub;
    }

    @BeforeEach
    void setUp() {
        service = new OpsDeviceAdminService(
                permissionService, merchantScopeService, deviceRepository, sessionRepository,
                merchantRepository, replenishmentTaskRepository, orderRepository,
                deviceIdService, deviceIdRenameService, auditService, refundPolicyService,
                warehouseRepository, onlineRateRepository, lifecycleEventMapper, jiangyiDeviceDirectory,
                skuSceneLimitService, builtinSceneDict());
    }

    @Test
    void appendRenumberRemark_emptyExisting() {
        assertEquals("编号已由 CAB-OLD 更换为 CAB-NEW",
                OpsDeviceAdminService.appendRenumberRemark(null, "CAB-OLD", "CAB-NEW"));
        assertEquals("编号已由 CAB-OLD 更换为 CAB-NEW",
                OpsDeviceAdminService.appendRenumberRemark("  ", "CAB-OLD", "CAB-NEW"));
    }

    @Test
    void appendRenumberRemark_appendsToExisting() {
        assertEquals("入库备注；编号已由 A 更换为 B",
                OpsDeviceAdminService.appendRenumberRemark("入库备注", "A", "B"));
    }

    @Test
    void regenerateDeviceId_rejectsNonInbound() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-001");
        device.setLifecycleStatus("DEPLOYED");

        when(deviceRepository.findByIdForUpdate("CAB-001")).thenReturn(Optional.of(device));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.regenerateDeviceId(10001L, "CAB-001"));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("入库"));
        verify(deviceIdRenameService, never()).renameInPlace(anyString(), anyString());
        verify(deviceIdService, never()).allocateRandomDeviceId();
    }

    /**
     * 坐标必填：选商户 = 直接部署，此时没有点位坐标的柜机会产出「永久免定位」的签到，
     * 因此在建柜阶段就 fail-closed（这是本判据生效的负向证明）。
     */
    @Test
    void createDevice_rejectsDeployWithoutCoords() {
        when(deviceIdService.resolveForCreate(any())).thenReturn("CAB-NEW");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createDevice(10001L,
                        new UpsertDeviceRequest(null, "柜A", null, "M-1", null, null, null, null, "OFFICE", null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals(ApiMessages.DEVICE_LOCATION_REQUIRED, ex.getReason());
        verify(deviceRepository, never()).save(any(DeviceInfo.class));
    }

    /** 投放场景新建必填：未选场景直接拒写，避免新柜落库即「未分类」。 */
    @Test
    void createDevice_rejectsMissingSceneType() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createDevice(10001L,
                        new UpsertDeviceRequest(null, "柜A", null, "M-1", 30.1, 120.2, null, null, "  ", null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("请选择投放场景", ex.getReason());
        verify(deviceRepository, never()).save(any(DeviceInfo.class));
    }

    /** 坐标范围非法同样拒写，避免落半截点位数据。 */
    @Test
    void createDevice_rejectsOutOfRangeCoords() {
        when(deviceIdService.resolveForCreate(any())).thenReturn("CAB-NEW");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createDevice(10001L,
                        new UpsertDeviceRequest(null, "柜A", null, null, 91.0, 121.0, null, null, "OFFICE", null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals(ApiMessages.DEVICE_LOCATION_INVALID, ex.getReason());
        verify(deviceRepository, never()).save(any(DeviceInfo.class));
    }

    /** 只入库：补一条 fromStatus 为空的初始流水，详情「投放流水」不再是空页。 */
    @Test
    void createDevice_inbound_recordsInitialLifecycleEvent() {
        when(deviceIdService.resolveForCreate(any())).thenReturn("CAB-NEW");
        when(refundPolicyService.resolveForDevice("CAB-NEW")).thenReturn(RefundPolicy.AUTO_REFUND);

        service.createDevice(10001L,
                new UpsertDeviceRequest(null, "柜A", null, null, null, null, null, null, "OFFICE", null));

        var captor = org.mockito.ArgumentCaptor.forClass(DeviceLifecycleEvent.class);
        verify(lifecycleEventMapper).insert(captor.capture());
        DeviceLifecycleEvent event = captor.getValue();
        assertEquals("CAB-NEW", event.getDeviceId());
        assertNull(event.getFromStatus());
        assertEquals("INBOUND", event.getToStatus());
        assertEquals("INBOUND", event.getAction());
        assertEquals(10001L, event.getOperatorId());
    }

    /** 绑定商户即投放：流水从入库态迁到投放态，行动词与手工投放保持一致。 */
    @Test
    void createDevice_deployed_recordsDeployLifecycleEvent() {
        when(deviceIdService.resolveForCreate(any())).thenReturn("CAB-NEW");
        when(merchantRepository.existsById("M-1")).thenReturn(true);
        when(refundPolicyService.resolveForDevice("CAB-NEW")).thenReturn(RefundPolicy.AUTO_REFUND);

        service.createDevice(10001L,
                new UpsertDeviceRequest(null, "柜A", null, "M-1", 30.1, 120.2, null, null, "OFFICE", null));

        var captor = org.mockito.ArgumentCaptor.forClass(DeviceLifecycleEvent.class);
        verify(lifecycleEventMapper).insert(captor.capture());
        DeviceLifecycleEvent event = captor.getValue();
        assertEquals("INBOUND", event.getFromStatus());
        assertEquals("DEPLOYED", event.getToStatus());
        assertEquals("DEPLOY", event.getAction());
    }

    /** 列表回填将邑厂商 SN：一次批量查询，前端 IMEI 列据此区分「厂商未提供」与「无」。 */
    @Test
    void listDevicesPaged_fillsJiangyiSnFromDirectory() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-001");
        device.setDeviceName("柜A");
        device.setDeviceType("VISUAL");
        device.setOnlineStatus("OFFLINE");
        when(merchantScopeService.allowedDevices(10001L)).thenReturn(List.of(device));
        when(replenishmentTaskRepository.findRestockingNowTasks()).thenReturn(List.of());
        when(sessionRepository.findByStateIn(any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of());
        when(jiangyiDeviceDirectory.deviceSnByDeviceIds(List.of("CAB-001")))
                .thenReturn(java.util.Map.of("CAB-001", "YPKJ-SN-1"));
        when(refundPolicyService.resolveForDevice("CAB-001")).thenReturn(RefundPolicy.AUTO_REFUND);

        var result = service.listDevicesPaged(10001L, 0, 50, null, null);

        assertEquals(1, result.items().size());
        assertEquals("YPKJ-SN-1", result.items().get(0).jiangyiSn());
    }

    // ===== CB-018①：柜机×日营收序列 =====
    @Test
    @org.junit.jupiter.api.DisplayName("CB-018①：聚合行转 DTO（含 BigDecimal→long 收敛），窗口与设备透传正确")
    void deviceDailyRevenue_mapsRowsToDto() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(null);
        java.util.LinkedHashMap<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("c0", "CAB-001");
        row.put("c1", java.sql.Date.valueOf("2026-10-08"));
        row.put("c2", new java.math.BigDecimal("350"));
        row.put("c3", 3L);
        when(orderRepository.selectRevenueDailyByDeviceSince(any(), any()))
                .thenReturn(List.of(row));

        var result = service.deviceDailyRevenue(10001L, null, 7);

        assertEquals(1, result.size());
        assertEquals("CAB-001", result.get(0).deviceId());
        assertEquals("2026-10-08", result.get(0).date());
        assertEquals(350L, result.get(0).revenueCents());
        assertEquals(3L, result.get(0).orderCount());
        var idsCaptor = org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(orderRepository).selectRevenueDailyByDeviceSince(idsCaptor.capture(), any());
        assertTrue(idsCaptor.getValue() == null); // scope null ⇒ 全量（deviceIds=null 不过滤）
    }

    @Test
    @org.junit.jupiter.api.DisplayName("CB-018①：scope 空集合 ⇒ 空列表且不查库")
    void deviceDailyRevenue_emptyScope_returnsEmpty() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(java.util.Set.of());

        assertTrue(service.deviceDailyRevenue(10001L, null, 7).isEmpty());
        verify(orderRepository, never()).selectRevenueDailyByDeviceSince(any(), any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("CB-018①：scope 外设备号深链 ⇒ 空列表不 404（防探测），不查库")
    void deviceDailyRevenue_outOfScopeDeepLink_returnsEmpty() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(java.util.Set.of("D-1"));

        assertTrue(service.deviceDailyRevenue(10001L, "D-OTHER", 7).isEmpty());
        verify(orderRepository, never()).selectRevenueDailyByDeviceSince(any(), any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("CB-018①：scope 内设备号深链 ⇒ mapper 只收该设备")
    void deviceDailyRevenue_inScopeDeepLink_filtersToDevice() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(java.util.Set.of("D-1", "D-2"));
        when(orderRepository.selectRevenueDailyByDeviceSince(any(), any())).thenReturn(List.of());

        service.deviceDailyRevenue(10001L, "D-1", 30);

        @SuppressWarnings("unchecked")
        var idsCaptor = (org.mockito.ArgumentCaptor<java.util.Collection<String>>)
                (org.mockito.ArgumentCaptor<?>) org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(orderRepository).selectRevenueDailyByDeviceSince(idsCaptor.capture(), any());
        assertEquals(List.of("D-1"), idsCaptor.getValue());
    }

    /**
     * 2026-12-28 审查：进行中报真实条数（非 0/1）、客单四舍五入、服务端降序、
     * 在线率窗为 [今天-7, 今天-1] 上海自然日。
     */
    @Test
    void deviceReports_activeCountAvgRoundingSortDescAndOnlineWindow() {
        DeviceInfo a = new DeviceInfo();
        a.setDeviceId("CAB-001");
        a.setDeviceName("柜A");
        DeviceInfo b = new DeviceInfo();
        b.setDeviceId("CAB-002");
        b.setDeviceName("柜B");
        // 7-3：SQL 分页（desc 由 mapper 排序，本页顺序即降序）+ 本页预取
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(null);
        var reportPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<DeviceInfo>(1, 20, 2);
        reportPage.setRecords(List.of(b, a));
        when(deviceRepository.searchReportPage(any(), any(), any(), any(), eq(false), eq(0), eq(20)))
                .thenReturn(reportPage);
        var fromCaptor = org.mockito.ArgumentCaptor.forClass(java.time.LocalDate.class);
        var toCaptor = org.mockito.ArgumentCaptor.forClass(java.time.LocalDate.class);
        when(onlineRateRepository.avgRateByDeviceBetweenForDevices(any(), fromCaptor.capture(), toCaptor.capture()))
                .thenReturn(java.util.Map.of("CAB-001", 0.5));
        java.util.Map<String, Object> active = new java.util.LinkedHashMap<>();
        active.put("device_id", "CAB-001");
        active.put("active_count", 3L);
        when(sessionRepository.countActiveGroupByDeviceIds(any(), any())).thenReturn(List.of(active));
        java.util.LinkedHashMap<String, Object> agg = new java.util.LinkedHashMap<>();
        agg.put("c0", "CAB-001");
        agg.put("c1", 3L);
        agg.put("c2", 1000L);
        agg.put("c3", 3L);
        agg.put("c4", 1000L);
        when(orderRepository.selectDeviceReportOrderAgg(any(), any())).thenReturn(List.of(agg));
        when(sessionRepository.countGroupByDeviceIds(any())).thenReturn(List.of());

        var page = service.deviceReports(10001L, 0, 20, null, null, null, "desc");

        assertEquals("CAB-002", page.items().get(0).deviceId(), "降序须服务端全量排序");
        var rowA = page.items().get(1);
        assertEquals(3L, rowA.sessionActive(), "进行中是条数不是存在标记");
        assertEquals(333L, rowA.avgOrderValueTotalCents(), "1000/3 四舍五入到分");
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        assertEquals(today.minusDays(7), fromCaptor.getValue());
        assertEquals(today.minusDays(1), toCaptor.getValue());
        // 7-3：不得再全平台预取商户/活跃会话/在线率
        verify(merchantRepository, never()).findAll();
        verify(sessionRepository, never()).countActiveGroupByDevice(any());
        verify(onlineRateRepository, never()).avgRateByDeviceBetween(any(), any());
    }

    // ===== 柜级告警联系人（运营 PATCH） =====

    /** 只带告警联系人两字段的 PATCH 请求，其余字段 null=不改。 */
    private static UpdateDeviceRequest alertContactPatch(String name, String phone) {
        return new UpdateDeviceRequest(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null,
                name, phone);
    }

    private DeviceInfo stubUpdateDevice() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-001");
        device.setDeviceName("柜A");
        // updateDevice 行锁读（防整行 save 盖心跳/锁机）+ 末尾 fresh 普通读
        when(deviceRepository.findByIdForUpdate("CAB-001")).thenReturn(Optional.of(device));
        org.mockito.Mockito.lenient().when(deviceRepository.findById("CAB-001"))
                .thenReturn(Optional.of(device));
        // lenient：非法电话用例在组 DTO 前就抛错，不会走到 resolve
        org.mockito.Mockito.lenient().when(refundPolicyService.resolveForDevice("CAB-001"))
                .thenReturn(RefundPolicy.AUTO_REFUND);
        return device;
    }

    @Test
    void updateDevice_setsAlertContactAndEchoesInDto() {
        DeviceInfo device = stubUpdateDevice();

        var dto = service.updateDevice(10001L, "CAB-001",
                alertContactPatch(" 张三 ", " 13800138000 "));

        assertEquals("张三", device.getAlertContactName());
        assertEquals("13800138000", device.getAlertContactPhone());
        assertEquals("张三", dto.alertContactName());
        assertEquals("13800138000", dto.alertContactPhone());
        // 2-3：指定列 wrapper 更新，不整行 save（派生字段不回写）
        verify(deviceRepository, never()).save(any(DeviceInfo.class));
        verify(deviceRepository).update(any(), any());
    }

    @Test
    void updateDevice_blankAlertContact_clearsViaWrapper() {
        DeviceInfo device = stubUpdateDevice();
        device.setAlertContactName("张三");
        device.setAlertContactPhone("13800138000");

        var dto = service.updateDevice(10001L, "CAB-001", alertContactPatch("", "  "));

        assertNull(device.getAlertContactName());
        assertNull(device.getAlertContactPhone());
        assertNull(dto.alertContactName());
        assertNull(dto.alertContactPhone());
        // updateById 跳 null：必须有一次 lambdaUpdate 显式 set null 才真落库
        verify(deviceRepository).update(any(), any());
    }

    @Test
    void updateDevice_invalidAlertPhone_rejectedBeforeSave() {
        stubUpdateDevice();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateDevice(10001L, "CAB-001",
                        alertContactPatch("张三", "12345")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("告警联系电话"));
        verify(deviceRepository, never()).save(any(DeviceInfo.class));
    }

    @Test
    void updateDevice_maskedAlertContact_keepsExisting() {
        // 脱敏车道：列表掩码被编辑表单原样回传时保原值，不把掩码写回库
        DeviceInfo device = stubUpdateDevice();
        device.setAlertContactName("李四");
        device.setAlertContactPhone("13900139000");

        var dto = service.updateDevice(10001L, "CAB-001",
                alertContactPatch("李*", "139****9000"));

        assertEquals("李四", device.getAlertContactName());
        assertEquals("13900139000", device.getAlertContactPhone());
        assertEquals("李四", dto.alertContactName());
        assertEquals("13900139000", dto.alertContactPhone());
    }

    @Test
    void updateDevice_nullAlertContact_keepsExisting() {
        DeviceInfo device = stubUpdateDevice();
        device.setAlertContactName("李四");
        device.setAlertContactPhone("13900139000");

        var dto = service.updateDevice(10001L, "CAB-001", alertContactPatch(null, null));

        assertEquals("李四", dto.alertContactName());
        assertEquals("13900139000", dto.alertContactPhone());
        // 2-3：仍走指定列 wrapper（回写现值），不整行 save
        verify(deviceRepository, never()).save(any(DeviceInfo.class));
        verify(deviceRepository).update(any(), any());
    }
}
