package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceTemperatureReading;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceTemperatureReadingMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DevicePresenceServiceTest {

    private DistributedLockService lockService() {
        DistributedLockService lock = mock(DistributedLockService.class);
        when(lock.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        return lock;
    }

    @Test
    void heartbeatFromOfflineRecordsOnlineSince() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-002");
        device.setOnlineStatus("OFFLINE");
        when(devices.findByIdForUpdate("CAB-002")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("CAB-002", "0.9.0", null, null);

        assertNotNull(device.getOnlineSince());
        assertEquals("ONLINE", device.getOnlineStatus());
    }

    @Test
    void heartbeatWhileOnlineKeepsOnlineSince() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        Instant since = Instant.now().minusSeconds(300);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-003");
        device.setOnlineStatus("ONLINE");
        device.setOnlineSince(since);
        when(devices.findByIdForUpdate("CAB-003")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("CAB-003", "0.9.0", null, null);

        assertEquals(since, device.getOnlineSince());
    }

    @Test
    void repeatedHeartbeatRefreshesLivenessEvenWhenStatusDoesNotChange() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-001");
        device.setDeviceName("Demo");
        device.setDeviceType("AI_CABINET_V1");
        device.setOnlineStatus("ONLINE");
        Instant before = Instant.now();
        when(devices.findByIdForUpdate("CAB-001")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("CAB-001", "0.9.0", null, null);

        assertTrue(device.getUpdatedAt() != null && !device.getUpdatedAt().isBefore(before));
        verify(devices).save(device);
        verify(exceptions).resolveSystem("DEVICE_OFFLINE", "CAB-001", "设备心跳恢复，已自动上线");
        verify(exceptions).resolveOfflineAutoLockFault(eq("CAB-001"), anyString());
    }

    /**
     * 2026-11-14 拍板：超温告警这条腿退役（现役将邑柜不报温度，dev 里看到的 `current_temp_c`
     * 全部来自 device-simulator 的默认值 ⇒ 告警只能对模拟器编造的读数报警）。
     *
     * <p>本例是**退役哨兵**：温度故意给到 99℃（旧上限 8 的十几倍），断言
     * ① 读数仍照记（自有柜 MQTT 协议还有温度通道，数据面不跟着退役）、
     * ② 既不报 `TEMP_ABNORMAL` 也不替它结案。谁把告警腿接回来，这一条就会红——
     * 接回来必须带着「温度源可信」的新证据，而不是顺手恢复一个旋钮。</p>
     */
    @Test
    void heartbeatStillRecordsTemperatureButNeverRaisesTempAlert() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-TEMP");
        device.setOnlineStatus("ONLINE");
        when(devices.findByIdForUpdate("CAB-TEMP")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("CAB-TEMP", "0.9.0", null, 99);

        assertEquals(99, device.getCurrentTempC(), "温度读数仍要落库（退役的是告警，不是数据面）");
        verify(temperatures).save(any(DeviceTemperatureReading.class));
        verify(exceptions, never()).report(
                eq("TEMP_ABNORMAL"), anyString(), any(), anyString(), anyString());
        verify(exceptions, never()).resolveSystem(eq("TEMP_ABNORMAL"), anyString(), anyString());
    }

    @Test
    void heartbeatWhileSalesLockedDoesNotClearOfflineAutoLockFault() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-LOCKED");
        device.setOnlineStatus("OFFLINE");
        device.setSalesLocked(true);
        when(devices.findByIdForUpdate("CAB-LOCKED")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("CAB-LOCKED", "0.9.0", null, null);

        verify(exceptions).resolveSystem("DEVICE_OFFLINE", "CAB-LOCKED", "设备心跳恢复，已自动上线");
        org.mockito.Mockito.verify(exceptions, org.mockito.Mockito.never())
                .resolveOfflineAutoLockFault(anyString(), anyString());
    }

    /** 边沿触发：离线→在线的确切心跳应清除离线「已告警」标记，使下次再离线重新计一次告警。 */
    @Test
    void heartbeatRecoveryFromOfflineClearsOfflineIncidentAlert() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        MerchantDeviceIncidentNotifyService incident = mock(MerchantDeviceIncidentNotifyService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-RECOVER");
        device.setOnlineStatus("OFFLINE");
        when(devices.findByIdForUpdate("CAB-RECOVER")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(inv -> inv.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, mock(DeviceTemperatureReadingMapper.class), metrics, exceptions,
                mock(SystemConfigService.class), mock(AdminAuditService.class), lockService(), null, null, incident);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("CAB-RECOVER", "0.9.0", null, null);

        verify(incident).clearIncidentAlert("CAB-RECOVER", MerchantDeviceIncidentNotifyService.ALERT_DEVICE_OFFLINE);
    }

    /** 已在线的常规心跳不是「恢复」边沿，不应清除标记（避免每轮心跳都打 Redis）。 */
    @Test
    void heartbeatWhileAlreadyOnlineDoesNotClearIncidentAlert() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        MerchantDeviceIncidentNotifyService incident = mock(MerchantDeviceIncidentNotifyService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-ALREADY");
        device.setOnlineStatus("ONLINE");
        device.setOnlineSince(Instant.now().minusSeconds(600));
        when(devices.findByIdForUpdate("CAB-ALREADY")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(inv -> inv.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, mock(DeviceTemperatureReadingMapper.class), metrics, exceptions,
                mock(SystemConfigService.class), mock(AdminAuditService.class), lockService(), null, null, incident);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("CAB-ALREADY", "0.9.0", null, null);

        verify(incident, never()).clearIncidentAlert(anyString(), anyString());
    }

    /** WS 上线（将邑柜无 MQTT 心跳的主恢复路径）同样清除离线「已告警」标记。 */
    @Test
    void wsOnlineClearsOfflineIncidentAlert() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        MerchantDeviceIncidentNotifyService incident = mock(MerchantDeviceIncidentNotifyService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-WS-ON");
        device.setOnlineStatus("OFFLINE");
        when(devices.findByIdForUpdate("CAB-WS-ON")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(inv -> inv.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, mock(DeviceTemperatureReadingMapper.class), mock(CabinetMetrics.class), exceptions,
                mock(SystemConfigService.class), mock(AdminAuditService.class), lockService(), null, null, incident);
        service.setWsPresence("CAB-WS-ON", true);

        verify(exceptions).resolveSystem("DEVICE_OFFLINE", "CAB-WS-ON", "设备已上线，自动结案");
        verify(incident).clearIncidentAlert("CAB-WS-ON", MerchantDeviceIncidentNotifyService.ALERT_DEVICE_OFFLINE);
    }

    @Test
    void heartbeatBindsImeiWhenEmpty() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("100001");
        device.setOnlineStatus("OFFLINE");
        when(devices.findByIdForUpdate("100001")).thenReturn(Optional.of(device));
        when(devices.findByImei("860000000000001")).thenReturn(Optional.empty());
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.heartbeat("100001", "1.0.0", null, null, "860000000000001", null);

        assertEquals("860000000000001", device.getImei());
    }

    @Test
    void heartbeatWritesLastHeartbeatAt() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-HB");
        device.setOnlineStatus("OFFLINE");
        when(devices.findByIdForUpdate("CAB-HB")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        Instant before = Instant.now().minusSeconds(1);
        service.heartbeat("CAB-HB", "1.0.0", null, null);

        assertNotNull(device.getLastHeartbeatAt());
        assertTrue(!device.getLastHeartbeatAt().isBefore(before));
    }

    @Test
    void markStaleReportsPersistentWsOfflineDeviceAfterThreshold() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        MerchantDeviceIncidentNotifyService incident = mock(MerchantDeviceIncidentNotifyService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo offline = new DeviceInfo();
        offline.setDeviceId("CAB-WS-OFFLINE");
        offline.setOnlineStatus("OFFLINE");
        offline.setOnlineSince(Instant.now().minusSeconds(600));
        offline.setUpdatedAt(Instant.now().minusSeconds(300));
        when(devices.findOfflineUpdatedBefore(any(Instant.class))).thenReturn(java.util.List.of(offline));
        when(devices.findByIdForUpdate("CAB-WS-OFFLINE")).thenReturn(Optional.of(offline));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, incident);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        verify(exceptions).report(eq("DEVICE_OFFLINE"), eq("CRITICAL"), any(), eq("设备离线"),
                org.mockito.ArgumentMatchers.contains("2 分钟"));
        verify(incident).notifyDeviceOffline(eq("CAB-WS-OFFLINE"),
                org.mockito.ArgumentMatchers.contains("2 分钟"));
    }

    @Test
    void markStaleReportsPersistentOfflineForWsOnlyDeviceWithLastOfflineEvidence() {
        // MA-535：将邑柜走 WS 通道无 MQTT 心跳（last_heartbeat_at 恒 null），ws-offline 会写
        // last_offline_at 但 online_since 被清成 null。判据收紧后「有离线证据」= 曾经在线，
        // 持续离线超阈值应补报 DEVICE_OFFLINE，运维侧可见（此前被判据跳过，永不告警）。
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        MerchantDeviceIncidentNotifyService incident = mock(MerchantDeviceIncidentNotifyService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo jiangyi = new DeviceInfo();
        jiangyi.setDeviceId("CAB-JIANGYI-WS-ALERT");
        jiangyi.setOnlineStatus("OFFLINE");
        // 将邑柜：online_since 被 ws-offline 清成 null、无 MQTT 心跳，但有 last_offline_at
        jiangyi.setUpdatedAt(Instant.now().minusSeconds(300));
        jiangyi.setLastOfflineAt(Instant.now().minusSeconds(300));
        when(devices.findOfflineUpdatedBefore(any(Instant.class))).thenReturn(java.util.List.of(jiangyi));
        when(devices.findByIdForUpdate("CAB-JIANGYI-WS-ALERT")).thenReturn(Optional.of(jiangyi));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, incident);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        verify(exceptions).report(eq("DEVICE_OFFLINE"), eq("CRITICAL"), any(), eq("设备离线"),
                org.mockito.ArgumentMatchers.contains("WS 心跳"));
        verify(incident).notifyDeviceOffline(eq("CAB-JIANGYI-WS-ALERT"),
                org.mockito.ArgumentMatchers.contains("WS 心跳"));
    }

    @Test
    void markStaleSkipsNeverConnectedOfflineDevice() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        MerchantDeviceIncidentNotifyService incident = mock(MerchantDeviceIncidentNotifyService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo neverConnected = new DeviceInfo();
        neverConnected.setDeviceId("CAB-NEVER-CONNECTED");
        neverConnected.setOnlineStatus("OFFLINE");
        neverConnected.setUpdatedAt(Instant.now().minusSeconds(300));
        when(devices.findOfflineUpdatedBefore(any(Instant.class))).thenReturn(java.util.List.of(neverConnected));
        when(devices.findByIdForUpdate("CAB-NEVER-CONNECTED")).thenReturn(Optional.of(neverConnected));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, incident);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        verify(exceptions, never()).report(eq("DEVICE_OFFLINE"), anyString(), any(), anyString(), anyString());
        verify(incident, never()).notifyDeviceOffline(anyString(), anyString());
    }

    @Test
    void markStaleDoesNotReportRecentWsOfflineDevice() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        MerchantDeviceIncidentNotifyService incident = mock(MerchantDeviceIncidentNotifyService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo recent = new DeviceInfo();
        recent.setDeviceId("CAB-WS-RECENT");
        recent.setOnlineStatus("OFFLINE");
        recent.setUpdatedAt(Instant.now());
        when(devices.findOfflineUpdatedBefore(any(Instant.class))).thenReturn(java.util.List.of(recent));
        when(devices.findByIdForUpdate("CAB-WS-RECENT")).thenReturn(Optional.of(recent));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, incident);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        verify(exceptions, never()).report(eq("DEVICE_OFFLINE"), anyString(), any(), anyString(), anyString());
        verify(incident, never()).notifyDeviceOffline(anyString(), anyString());
    }

    @Test
    void wsDisconnectDoesNotReportBeforeThresholdScan() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-WS-DISCONNECT");
        device.setOnlineStatus("ONLINE");
        when(devices.findByIdForUpdate("CAB-WS-DISCONNECT")).thenReturn(Optional.of(device));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, null, null);
        service.setWsPresence("CAB-WS-DISCONNECT", false);

        assertEquals("OFFLINE", device.getOnlineStatus());
        verify(exceptions, never()).report(eq("DEVICE_OFFLINE"), anyString(), any(), anyString(), anyString());
    }

    @Test
    void markStaleDoesNotAutoLockNeverHeartbeatedDevice() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_AUTO_LOCK_MINUTES, 10)).thenReturn(10);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES, 45))
                .thenReturn(45);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo neverOnline = new DeviceInfo();
        neverOnline.setDeviceId("NEW-CAB");
        neverOnline.setOnlineStatus("OFFLINE");
        neverOnline.setSalesLocked(false);
        neverOnline.setLastHeartbeatAt(null);
        neverOnline.setUpdatedAt(Instant.now().minusSeconds(3600));
        when(devices.findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(eq("OFFLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        org.mockito.Mockito.verify(devices, org.mockito.Mockito.never()).findByIdForUpdate("NEW-CAB");
        org.mockito.Mockito.verify(audit, org.mockito.Mockito.never())
                .appendLog(eq(0L), eq("DEVICE_AUTO_LOCK_OFFLINE"), anyString(), anyString(), anyString());
    }

    @Test
    void markStaleAutoLocksOfflineDeviceAfterLastHeartbeatCutoff() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_AUTO_LOCK_MINUTES, 10)).thenReturn(10);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES, 45))
                .thenReturn(45);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo stale = new DeviceInfo();
        stale.setDeviceId("CAB-STALE");
        stale.setOnlineStatus("OFFLINE");
        stale.setSalesLocked(false);
        stale.setLastHeartbeatAt(Instant.now().minusSeconds(3600));
        stale.setUpdatedAt(Instant.now().minusSeconds(3600));
        when(devices.findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(eq("OFFLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of(stale));
        when(devices.findByIdForUpdate("CAB-STALE")).thenReturn(Optional.of(stale));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        assertTrue(stale.salesLockedEnabled());
        assertTrue(stale.getSalesLockReason() != null && stale.getSalesLockReason().contains("离线超时"));
        verify(audit).appendLog(eq(0L), eq("DEVICE_AUTO_LOCK_OFFLINE"), eq("DEVICE"), eq("CAB-STALE"), anyString());
    }

    @Test
    void markStaleSkipsCandidateWithoutLastHeartbeatEvenIfReturned() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_AUTO_LOCK_MINUTES, 10)).thenReturn(10);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES, 45))
                .thenReturn(45);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo neverHb = new DeviceInfo();
        neverHb.setDeviceId("CAB-NEVER");
        neverHb.setOnlineStatus("OFFLINE");
        neverHb.setSalesLocked(false);
        neverHb.setLastHeartbeatAt(null);
        when(devices.findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(eq("OFFLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of(neverHb));
        when(devices.findByIdForUpdate("CAB-NEVER")).thenReturn(Optional.of(neverHb));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        org.junit.jupiter.api.Assertions.assertFalse(neverHb.salesLockedEnabled());
        org.mockito.Mockito.verify(audit, org.mockito.Mockito.never())
                .appendLog(eq(0L), eq("DEVICE_AUTO_LOCK_OFFLINE"), anyString(), anyString(), anyString());
    }

    @Test
    void markStaleAutoLocksWsOnlyOfflineDeviceWithLastOfflineEvidence() {
        // MA-534：将邑柜走 WS 通道、无 MQTT 心跳（last_heartbeat_at 恒 null），但 ws-offline
        // 会写 last_offline_at。判据收紧后，「有离线证据」= 曾经在线，应纳入离线超时停售，
        // 不再因 last_heartbeat_at 为空被跳过——否则将邑柜离线永不锁机、上线无从自动复机。
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_AUTO_LOCK_MINUTES, 10)).thenReturn(10);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES, 45))
                .thenReturn(45);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DeviceInfo jiangyi = new DeviceInfo();
        jiangyi.setDeviceId("CAB-JIANGYI-WS");
        jiangyi.setOnlineStatus("OFFLINE");
        jiangyi.setSalesLocked(false);
        jiangyi.setLastHeartbeatAt(null);
        jiangyi.setLastOfflineAt(Instant.now().minusSeconds(3600));
        jiangyi.setUpdatedAt(Instant.now().minusSeconds(3600));
        when(devices.findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(eq("OFFLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of(jiangyi));
        when(devices.findByIdForUpdate("CAB-JIANGYI-WS")).thenReturn(Optional.of(jiangyi));
        when(devices.save(any(DeviceInfo.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        assertTrue(jiangyi.salesLockedEnabled());
        assertTrue(jiangyi.getSalesLockReason() != null && jiangyi.getSalesLockReason().contains("离线超时"));
        verify(audit).appendLog(eq(0L), eq("DEVICE_AUTO_LOCK_OFFLINE"), eq("DEVICE"), eq("CAB-JIANGYI-WS"), anyString());
    }

    /**
     * MA-390：阈值可配 —— 一次扫描只解析一次；0/越界回落默认 2（fail-closed）。
     *
     * <p>🔴 判据必须钉「实际传给查询的 cutoff」，不能只钉「没报错」：阈值解析坏掉时
     * 最典型的表现是**永远用代码默认值**或**永不判离线**，两者都不会抛异常。
     */
    @Test
    void markStaleUsesConfiguredOfflineThreshold() {
        long minutes = cutoffMinutesAgo(7);
        assertTrue(Math.abs(minutes - 7) <= 1, "配置 7 分钟 ⇒ cutoff 应约 7 分钟前，实际 " + minutes);
    }

    /** 配置被填 0 / 越界 ⇒ 必须回落默认 2（而不是「不限制」或 0 分钟）。 */
    @Test
    void markStaleIllegalThresholdFallsBackToTwoMinutes() {
        long zero = cutoffMinutesAgo(0);
        assertTrue(Math.abs(zero - 2) <= 1, "配置 0 ⇒ 应回落 2 分钟，实际 " + zero);
        long tooLarge = cutoffMinutesAgo(999);
        assertTrue(Math.abs(tooLarge - 2) <= 1, "配置 999（>30）⇒ 应回落 2 分钟，实际 " + tooLarge);
    }

    @Test
    void markStaleSkipsDeviceThatReceivedHeartbeatBeforePresenceLock() {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_THRESHOLD_MINUTES,
                SystemConfigService.DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES)).thenReturn(2);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_AUTO_LOCK_MINUTES, 10)).thenReturn(0);

        DeviceInfo candidate = new DeviceInfo();
        candidate.setDeviceId("CAB-RACE");
        candidate.setOnlineStatus("ONLINE");
        candidate.setUpdatedAt(Instant.now().minusSeconds(600));
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of(candidate));
        DeviceInfo fresh = new DeviceInfo();
        fresh.setDeviceId("CAB-RACE");
        fresh.setOnlineStatus("ONLINE");
        fresh.setUpdatedAt(Instant.now());
        when(devices.findByIdForUpdate("CAB-RACE")).thenReturn(Optional.of(fresh));
        when(devices.findOfflineUpdatedBefore(any(Instant.class))).thenReturn(java.util.List.of());
        when(devices.findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(eq("OFFLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit, lockService(), null, tasks, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        verify(devices, never()).save(any(DeviceInfo.class));
        verify(exceptions, never()).report(eq("DEVICE_OFFLINE"), anyString(), any(), anyString(), anyString());
        assertEquals("ONLINE", fresh.getOnlineStatus());
    }

    /**
     * 跑一次扫描，返回「查询 cutoff 距现在多少分钟」。
     *
     * <p>判据取**实际传给查询的 cutoff**：阈值解析坏掉时最典型的表现是永远用代码默认值
     * 或永不判离线，两者都不抛异常 ⇒ 只断言「没报错」等于没测。
     */
    private long cutoffMinutesAgo(int configuredValue) {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        DeviceTemperatureReadingMapper temperatures = mock(DeviceTemperatureReadingMapper.class);
        CabinetMetrics metrics = mock(CabinetMetrics.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        SystemConfigService systemConfig = mock(SystemConfigService.class);
        AdminAuditService audit = mock(AdminAuditService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(eq("device-presence"), eq(600L))).thenReturn(true);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_THRESHOLD_MINUTES,
                SystemConfigService.DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES))
                .thenReturn(configuredValue);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_AUTO_LOCK_MINUTES, 10)).thenReturn(0);
        when(systemConfig.getInt(SystemConfigService.DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES, 45))
                .thenReturn(45);
        when(devices.findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), any(Instant.class)))
                .thenReturn(java.util.List.of());

        DevicePresenceService service = new DevicePresenceService(
                devices, temperatures, metrics, exceptions, systemConfig, audit,
                lockService(), null, tasks, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.markStaleDevicesOffline();

        ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(devices).findByOnlineStatusAndUpdatedAtBefore(eq("ONLINE"), cutoff.capture());
        return java.time.Duration.between(cutoff.getValue(), Instant.now()).toMinutes();
    }
}
