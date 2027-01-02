package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UpdateMerchantDeviceSettingsRequest;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceTemperatureReadingMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantDevicePortalServiceTest {
    static {
        // M8/M01：LambdaUpdateWrapper 显式清列需 TableInfo 缓存，纯 Mockito 环境手动注册
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                DeviceInfo.class);
    }


    @Mock PermissionService permissionService;
    @Mock MerchantPortalGuard merchantPortalGuard;
    @Mock MerchantFeaturePackService merchantFeaturePackService;
    @Mock DeviceInfoMapper deviceRepository;
    @Mock DeviceSlotService deviceSlotService;
    @Mock AdminAuditService auditService;
    @Mock DeviceTemperatureReadingMapper temperatureReadingRepository;
    @Mock DeviceServiceClient deviceServiceClient;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock ReplenishmentTaskMapper replenishmentTaskRepository;
    @Mock MerchantMapper merchantRepository;
    @Mock DistributedLockService distributedLockService;
    @Mock InventoryLotService inventoryLotService;
    @Mock MerchantOpsPolicyService merchantOpsPolicyService;
    @Mock DeviceValidationService deviceValidationService;
    @Mock JiangyiDeviceDirectory jiangyiDeviceDirectory;
    @Mock com.aicabinet.trade.mapper.DeviceOpsEventMapper opsEventRepository;
    @Mock com.aicabinet.trade.mapper.DeviceSkuInventoryMapper inventoryRepository;
    @Mock SessionService sessionService;
    @Mock MerchantDevicePortalService self;
    @Mock InventoryAdjustmentService inventoryAdjustmentService;

    private MerchantDevicePortalService service;

    @BeforeEach
    void setUp() {
        service = new MerchantDevicePortalService(
                permissionService, merchantPortalGuard, merchantFeaturePackService,
                deviceRepository, deviceSlotService, auditService, temperatureReadingRepository,
                deviceServiceClient, sessionRepository, orderRepository, replenishmentTaskRepository,
                merchantRepository, distributedLockService,
                inventoryLotService, merchantOpsPolicyService,
                deviceValidationService, jiangyiDeviceDirectory, opsEventRepository,
                inventoryRepository, sessionService, self,
                new DisplaySnapshotHelper(
                        org.mockito.Mockito.mock(com.aicabinet.trade.mapper.DeviceInfoMapper.class),
                        org.mockito.Mockito.mock(com.aicabinet.trade.mapper.MerchantMapper.class)),
                inventoryAdjustmentService);
        // R-07：默认视为存在近期盘点开门会话；缺会话的负向用例单独覆写为 false
        org.mockito.Mockito.lenient().when(sessionRepository.existsRecentStocktakeSession(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);
    }

    /** R-07：未在柜边做过盘点开门（无近期 STOCKTAKE 会话）⇒ 拒绝远程调账。 */
    @Test
    void submitDoorStocktake_withoutRecentStocktakeSession_rejectsBeforeAnyAdjust() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        when(sessionRepository.existsRecentStocktakeSession(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitDoorStocktake(1L, "EG-DOOR",
                        new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                        "SKU-1", 0)), null, null, null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("盘点开门"));
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    /** 盘点串柜 P1：草稿所属柜机与路径柜机不一致 ⇒ 整单 409，任何调账都不发生。 */
    @Test
    void submitDoorStocktake_draftDeviceMismatch_rejectsBeforeAnyAdjust() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitDoorStocktake(1L, "EG-DOOR-B",
                        new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                        "SKU-1", 0, 3)), null, null, null, "EG-DOOR-A", "DST-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("其他柜机"));
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    /** 盘点串柜 P1：A 柜凭证照片不能满足 B 柜盘点必填，整单 409。 */
    @Test
    void submitDoorStocktake_evidenceFromOtherDevice_rejectsBeforeAnyAdjust() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitDoorStocktake(1L, "EG-DOOR-B",
                        new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                        "SKU-1", 0, 3)),
                                "/api/v2/merchant/devices/EG-DOOR-A/stocktake-evidence/42",
                                null, null, "EG-DOOR-B", "DST-2")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("凭证属于其他柜机"));
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    /** 非规范凭证 URL（外链/内嵌同形片段）⇒ 400，不绕过凭证归属校验。 */
    @Test
    void submitDoorStocktake_nonCanonicalEvidenceUrl_rejects400() {
        for (String bad : List.of("https://evil.example/x.png",
                "https://evil.example/foo/devices/EG-DOOR-B/stocktake-evidence/42",
                // 仅取 getPath() 会放行这两类：外链路径同形（host 是外站）、协议相对外链
                "https://evil.example/devices/EG-DOOR-B/stocktake-evidence/42",
                "//evil.example/devices/EG-DOOR-B/stocktake-evidence/42",
                "not-a-url")) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> service.submitDoorStocktake(1L, "EG-DOOR-B",
                            new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                                    List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                            "SKU-1", 0, 3)),
                                    bad, null, null, "EG-DOOR-B", "DST-BAD")));
            assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode(), bad);
        }
    }

    /** 幂等键已被其他柜机的盘点占用 ⇒ 409，不回放、不串记、不调账。 */
    @Test
    void submitDoorStocktake_clientRequestNoUsedByOtherDevice_rejectsBeforeAnyAdjust() {
        com.aicabinet.trade.domain.DeviceOpsEvent prior =
                new com.aicabinet.trade.domain.DeviceOpsEvent();
        prior.setDeviceId("EG-DOOR-A");
        prior.setStocktakeClientRequestNo("DST-3");
        prior.setStocktakeOperatorId(1L);
        prior.setStocktakePayloadFingerprint("prior-fingerprint");
        when(opsEventRepository.selectOne(org.mockito.ArgumentMatchers
                .<com.baomidou.mybatisplus.core.conditions.Wrapper<com.aicabinet.trade.domain.DeviceOpsEvent>>any()))
                .thenReturn(prior);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitDoorStocktake(1L, "EG-DOOR-B",
                        new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                        "SKU-1", 0, 3)), null, null, null, "EG-DOOR-B", "DST-3")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("clientRequestNo"));
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void isTempOutOfRange_whenDiffAbove3() {
        DeviceInfo d = new DeviceInfo();
        d.setTargetTempC(5);
        d.setCurrentTempC(9);
        assertTrue(MerchantDevicePortalService.isTempOutOfRange(d));
        d.setCurrentTempC(7);
        assertFalse(MerchantDevicePortalService.isTempOutOfRange(d));
    }

    @Test
    void updateDeviceSettings_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                DeviceAssetService.deviceAssetLockKey("CAB-MP"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateDeviceSettings(1L, "CAB-MP",
                        new UpdateMerchantDeviceSettingsRequest("name", null, null, null, null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void getTemperatureHistory_clampsHoursAndPassesPointLimit() {
        when(temperatureReadingRepository.findByDeviceIdSince(
                org.mockito.ArgumentMatchers.eq("CAB-T"),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(5000)))
                .thenReturn(List.of());

        var rows = service.getTemperatureHistory(1L, "CAB-T", 999);

        assertTrue(rows.isEmpty());
        org.mockito.Mockito.verify(temperatureReadingRepository).findByDeviceIdSince(
                org.mockito.ArgumentMatchers.eq("CAB-T"),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(5000));
    }

    // ── M8（2026-12-29）：targetTempC 是平台运营参数，商户 PATCH 忽略并明示，不下发/不落库 ──

    @Test
    void updateDeviceSettings_ignoresTargetTempOutOfRange_keepsOtherFields() {
        DeviceInfo device = stubSettingsDevice();
        device.setTargetTempC(4);

        var dto = service.updateDeviceSettings(1L, "CAB-MP",
                new UpdateMerchantDeviceSettingsRequest("新柜名", null, null, 99, null));

        assertEquals("新柜名", device.getDeviceName(), "其余字段照常落库，不得因旧版小程序回传温控整单拒绝");
        assertEquals(4, device.getTargetTempC(), "目标温度为平台参数，商户端不得改动");
        assertFalse(dto.tempCommandSent());
        assertTrue(dto.tempCommandMessage().contains("平台运营参数"), "响应须明示未改温，不静默冒充已设置");
        org.mockito.Mockito.verifyNoInteractions(deviceServiceClient);
    }

    @Test
    void updateDeviceSettings_targetTempOnly_neverDispatchesToDeviceService() {
        DeviceInfo device = stubSettingsDevice();
        device.setOnlineStatus("ONLINE");
        device.setTargetTempC(4);

        var dto = service.updateDeviceSettings(1L, "CAB-MP",
                new UpdateMerchantDeviceSettingsRequest(null, null, null, 5, null));

        assertEquals(4, device.getTargetTempC());
        assertFalse(dto.tempCommandSent());
        assertEquals("目标温度为平台运营参数，本次未修改，请联系平台调整", dto.tempCommandMessage());
        org.mockito.Mockito.verifyNoInteractions(deviceServiceClient);
    }

    // ── 柜级告警联系人：清空须真落库（updateById 跳 null）+ 电话格式校验 ──

    private DeviceInfo stubSettingsDevice() {
        when(distributedLockService.tryLock(
                DeviceAssetService.deviceAssetLockKey("CAB-MP"), 60L, 5L))
                .thenReturn(true);
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-MP");
        device.setDeviceName("柜机");
        when(deviceRepository.findByIdForUpdate("CAB-MP")).thenReturn(java.util.Optional.of(device));
        return device;
    }

    @Test
    void updateDeviceSettings_blankAlertContact_clearsViaWrapper() {
        DeviceInfo device = stubSettingsDevice();
        device.setAlertContactName("张三");
        device.setAlertContactPhone("13800138000");

        var dto = service.updateDeviceSettings(1L, "CAB-MP",
                new UpdateMerchantDeviceSettingsRequest(null, "", "  ", null, null));

        org.junit.jupiter.api.Assertions.assertNull(device.getAlertContactName());
        org.junit.jupiter.api.Assertions.assertNull(device.getAlertContactPhone());
        org.junit.jupiter.api.Assertions.assertNull(dto.alertContactName());
        org.junit.jupiter.api.Assertions.assertNull(dto.alertContactPhone());
        // 缺陷回归：此前只 set null 到内存、save 跳 null ⇒ 库里旧值复活；
        // 必须有一次 lambdaUpdate 显式 set null
        org.mockito.Mockito.verify(deviceRepository)
                .update(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void updateDeviceSettings_setsAlertContactTrimmed() {
        DeviceInfo device = stubSettingsDevice();

        var dto = service.updateDeviceSettings(1L, "CAB-MP",
                new UpdateMerchantDeviceSettingsRequest(null, " 王五 ", " 13900139000 ", null, null));

        assertEquals("王五", device.getAlertContactName());
        assertEquals("13900139000", device.getAlertContactPhone());
        assertEquals("王五", dto.alertContactName());
        assertEquals("13900139000", dto.alertContactPhone());
        org.mockito.Mockito.verify(deviceRepository, org.mockito.Mockito.never())
                .update(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void updateDeviceSettings_invalidAlertPhone_rejectedBeforeSave() {
        stubSettingsDevice();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateDeviceSettings(1L, "CAB-MP",
                        new UpdateMerchantDeviceSettingsRequest(null, "王五", "abc", null, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("告警联系电话"));
        org.mockito.Mockito.verify(deviceRepository, org.mockito.Mockito.never())
                .save(org.mockito.ArgumentMatchers.any());
    }

    // ---------- 盘点开门 / 开门柜盘点（2026-10-28） ----------

    @Test
    void openStocktakeDoor_nonJiangyi_rejectsWithConflict() {
        when(jiangyiDeviceDirectory.isJiangyi("CAB-SPRING")).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.openStocktakeDoor(1L, "CAB-SPRING"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        org.mockito.Mockito.verify(sessionRepository, org.mockito.Mockito.never())
                .save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void openStocktakeDoor_happyPath_persistsStocktakeSessionAndSendsStockCommand() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        when(distributedLockService.tryLock(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(true);
        when(sessionService.getSession(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(null);

        service.openStocktakeDoor(1L, "EG-DOOR");

        // 会话落库经 self 代理（事务边界）；mock 环境只验委托与指令路由
        org.mockito.Mockito.verify(self).persistStocktakeOpeningSession(
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq("EG-DOOR"),
                org.mockito.ArgumentMatchers.anyString());
        // 盘点开门走补货开门真路由（sendOpenStockDoor），非运维开门（将邑不支持）
        org.mockito.Mockito.verify(deviceServiceClient).requestOpenDoorStock(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("EG-DOOR"),
                org.mockito.ArgumentMatchers.eq(1L));
        org.mockito.Mockito.verify(deviceValidationService).ensureOpsRemoteDoorAllowed("EG-DOOR");
    }

    @Test
    void openStocktakeDoor_commandFailure_marksSessionFailed() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        when(distributedLockService.tryLock(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(true);
        org.mockito.Mockito.doThrow(new RuntimeException("device-service down"))
                .when(deviceServiceClient).requestOpenDoorStock(
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyLong());

        assertThrows(ResponseStatusException.class, () -> service.openStocktakeDoor(1L, "EG-DOOR"));

        org.mockito.Mockito.verify(self).markStocktakeSessionFailed(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.contains("开门指令下发失败"));
    }

    @Test
    void submitDoorStocktake_duplicateSku_rejectsFailClosed() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitDoorStocktake(1L, "EG-DOOR", new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                        List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine("SKU-1", 3),
                                new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine("SKU-1", 5)),
                        null, null, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void submitDoorStocktake_positiveGain_goesToPendingAdjustmentWithoutIncreasingStock() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        com.aicabinet.trade.domain.DeviceSkuInventory beforeRow = new com.aicabinet.trade.domain.DeviceSkuInventory();
        beforeRow.setSkuId("SKU-1");
        beforeRow.setQuantity(4);
        when(inventoryRepository.findByIdDeviceId("EG-DOOR")).thenReturn(List.of(beforeRow));
        when(inventoryAdjustmentService.requestGains(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(new InventoryAdjustmentService.GainRequestResult("IA-STK-1", List.of()));

        com.aicabinet.common.dto.MerchantDoorStocktakeResult result = service.submitDoorStocktake(
                1L, "EG-DOOR", new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                        List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine("SKU-1", 7, 4)),
                        "/api/v2/merchant/devices/EG-DOOR/stocktake-evidence/42", null, null));

        // 2026-12-23 混合模式：盘盈不即时调账，落调整单待审批
        assertEquals(0, result.lines().size(), "盘盈行不应出现在即时调账结果");
        assertEquals("IA-STK-1", result.pendingApprovalDocNo());
        assertEquals(1, result.pendingGainLines().size());
        assertEquals(4, result.pendingGainLines().get(0).quantityBefore());
        assertEquals(7, result.pendingGainLines().get(0).countedQuantity());
        assertEquals(3, result.pendingGainLines().get(0).delta());
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(inventoryAdjustmentService).requestGains(
                org.mockito.ArgumentMatchers.eq("EG-DOOR"),
                org.mockito.ArgumentMatchers.eq(InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE),
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("/api/v2/merchant/devices/EG-DOOR/stocktake-evidence/42"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.argThat(lines -> lines != null && lines.size() == 1
                        && "SKU-1".equals(lines.get(0).skuId())
                        && lines.get(0).countedQuantity() == 7
                        && Integer.valueOf(4).equals(lines.get(0).expectedQuantity())));
        org.mockito.Mockito.verify(opsEventRepository).insert(org.mockito.ArgumentMatchers.argThat(
                (com.aicabinet.trade.domain.DeviceOpsEvent e) ->
                        "AISLE_AUDIT".equals(e.getEventType())
                                && e.getDetail() != null
                                && e.getDetail().contains("SKU-1 4→7（盘盈+3 待审批）")
                                && e.getDetail().contains("凭证=有")));
        org.mockito.Mockito.verify(merchantOpsPolicyService).requirePhotoEvidence(
                org.mockito.ArgumentMatchers.eq("EG-DOOR"), org.mockito.ArgumentMatchers.eq(true),
                org.mockito.ArgumentMatchers.eq("/api/v2/merchant/devices/EG-DOOR/stocktake-evidence/42"));
    }

    /**
     * 2026-12-15 审查 P2：乐观并发快照必须原样下传到批次调账（锁内比对在 InventoryLotService）。
     * 这里钉「不丢参」；快照不符时的 409 由 InventoryLotServiceTest 覆盖。
     */
    @Test
    void submitDoorStocktake_passesExpectedQuantitySnapshotThrough() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        when(inventoryLotService.deviceUsesLotLedger("EG-DOOR")).thenReturn(true);
        when(inventoryLotService.hasLotForSku("EG-DOOR", "SKU-1")).thenReturn(true);
        when(inventoryLotService.sellableQuantity("EG-DOOR", "SKU-1")).thenReturn(4);

        service.submitDoorStocktake(1L, "EG-DOOR", new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine("SKU-1", 2, 4)),
                null, null, null, null, null, "MERCHANT"));

        org.mockito.Mockito.verify(inventoryAdjustmentService).requestLoss(
                org.mockito.ArgumentMatchers.eq("EG-DOOR"),
                org.mockito.ArgumentMatchers.eq(InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE),
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("MERCHANT"),
                org.mockito.ArgumentMatchers.eq(com.aicabinet.common.constants.WriteOffReasonCategory.SHRINKAGE),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq("OTHER"),
                org.mockito.ArgumentMatchers.eq(List.of(
                        new InventoryAdjustmentService.LossLine("SKU-1", 2, 4, null))));
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never()).stocktakeAdjust(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(inventoryAdjustmentService, org.mockito.Mockito.never())
                .requestGains(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }

    // ── 柜机卡片「补货中」判据（2026-11-06）：出库明细生成即置的 IN_PROGRESS 不算正在补货 ──
    @Test
    void listDevices_replenishingBadgeRequiresCheckIn() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("DEV-1");
        device.setDeviceName("测试柜");
        device.setOnlineStatus("OFFLINE");
        com.aicabinet.trade.domain.ReplenishmentTask task = new com.aicabinet.trade.domain.ReplenishmentTask();
        task.setDeviceId("DEV-1");
        task.setStatus("IN_PROGRESS");
        when(merchantFeaturePackService.allowedDevicesForPack(7L, MerchantFeaturePacks.FIELD))
                .thenReturn(List.of(device));
        when(replenishmentTaskRepository.findRestockingNowTasks())
                .thenReturn(List.of(task));
        when(sessionRepository.findByStateIn(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of());
        when(merchantRepository.findAll()).thenReturn(List.of());
        when(deviceSlotService.countSkuStock("DEV-1"))
                .thenReturn(DeviceSlotService.SkuStockCounts.EMPTY);

        assertFalse(service.listDevices(7L).get(0).replenishmentInProgress(),
                "补货员没到店（check_in_at 为空）不得显示补货中——否则一条挂着的旧任务会永久占住状态位");

        task.setCheckInAt(java.time.Instant.now());
        assertTrue(service.listDevices(7L).get(0).replenishmentInProgress(),
                "已签到仍要显示补货中：只断言上一条的话，整块判据被删掉也会绿");
    }

    /**
     * 2026-11-10：有批次账本的柜，盘点 before/after/delta 必须与调账同一口径（批次合计），
     * 不能读聚合行——否则雪碧批次 3→1 会被事件/回执记成 1→1（0），运营看不出真实调账幅度。
     */
    @Test
    void submitDoorStocktake_lotLedger_reportsBeforeAfterFromLots() {
        String deviceId = "EG-DOOR";
        when(jiangyiDeviceDirectory.isJiangyi(deviceId)).thenReturn(true);
        when(inventoryLotService.deviceUsesLotLedger(deviceId)).thenReturn(true);
        when(inventoryLotService.hasLotForSku(deviceId, "100013")).thenReturn(true);
        when(inventoryLotService.sellableQuantity(deviceId, "100013")).thenReturn(3, 1);

        var request = new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine("100013", 1)),
                null, null, null, null, null, "MERCHANT");

        var result = service.submitDoorStocktake(1L, deviceId, request);

        assertEquals(1, result.lines().size());
        var line = result.lines().get(0);
        assertEquals(3, line.quantityBefore());
        assertEquals(1, line.quantityAfter());
        assertEquals(-2, line.delta());
        var captor = org.mockito.ArgumentCaptor.forClass(com.aicabinet.trade.domain.DeviceOpsEvent.class);
        org.mockito.Mockito.verify(opsEventRepository).insert(captor.capture());
        assertTrue(captor.getValue().getDetail().contains("100013 3→1（-2）"),
                "事件明细必须记真实批次调账幅度：" + captor.getValue().getDetail());
    }

    @Test
    void submitDoorStocktake_lotLedgerBareSku_usesAggregateBaselineForNegativeDelta() {
        String deviceId = "EG-DOOR";
        when(jiangyiDeviceDirectory.isJiangyi(deviceId)).thenReturn(true);
        when(inventoryLotService.deviceUsesLotLedger(deviceId)).thenReturn(true);
        when(inventoryLotService.hasLotForSku(deviceId, "SKU-OLD")).thenReturn(false);
        when(inventoryLotService.rawAggregateQuantity(deviceId, "SKU-OLD")).thenReturn(3);

        var result = service.submitDoorStocktake(1L, deviceId,
                new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                        List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                "SKU-OLD", 1, 3)),
                        null, null, null, null, null, "MERCHANT"));

        assertEquals(1, result.lines().size());
        assertEquals(3, result.lines().get(0).quantityBefore(), "裸库存 SKU 应按汇总台账 3 为基准");
        assertEquals(1, result.lines().get(0).quantityAfter());
        assertTrue(result.pendingGainLines().isEmpty(), "盘亏不应被当成盘盈申请");
        org.mockito.Mockito.verify(inventoryAdjustmentService, org.mockito.Mockito.never())
                .requestGains(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }

    /** 盘亏责任方此前 DTO 无字段被静默丢弃：现须落事件 detail + 审计，且指纹非空。 */
    @Test
    void submitDoorStocktake_responsibleParty_persistedToEventDetailAndAudit() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        when(inventoryLotService.deviceUsesLotLedger("EG-DOOR")).thenReturn(true);
        when(inventoryLotService.hasLotForSku("EG-DOOR", "SKU-1")).thenReturn(true);
        when(inventoryLotService.sellableQuantity("EG-DOOR", "SKU-1")).thenReturn(4, 2);

        service.submitDoorStocktake(1L, "EG-DOOR", new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine("SKU-1", 2, 4)),
                null, null, null, "EG-DOOR", "DST-RP-1", "LOGISTICS"));

        var captor = org.mockito.ArgumentCaptor.forClass(com.aicabinet.trade.domain.DeviceOpsEvent.class);
        org.mockito.Mockito.verify(opsEventRepository).insert(captor.capture());
        assertTrue(captor.getValue().getDetail().contains("盘亏责任方=LOGISTICS"),
                "事件 detail 必须落责任方：" + captor.getValue().getDetail());
        assertTrue(captor.getValue().getStocktakePayloadFingerprint() != null
                        && captor.getValue().getStocktakePayloadFingerprint().length() == 64,
                "带幂等键提交必须落指纹");
        org.mockito.Mockito.verify(auditService).appendLog(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("MERCHANT_DEVICE_STOCKTAKE"),
                org.mockito.ArgumentMatchers.eq("DEVICE"),
                org.mockito.ArgumentMatchers.eq("EG-DOOR"),
                org.mockito.ArgumentMatchers.argThat(
                        (String s) -> s != null && s.contains("盘亏责任方=LOGISTICS")));
    }

    /** 非法责任方整单 400，任何调账/事件都不发生（不静默丢弃、不落脏值）。 */
    @Test
    void submitDoorStocktake_invalidResponsibleParty_rejectsBeforeAnyAdjust() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitDoorStocktake(1L, "EG-DOOR",
                        new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                        "SKU-1", 2, 4)),
                                null, null, null, "EG-DOOR", "DST-RP-2", "PLATFORM")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("责任方"));
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(opsEventRepository, org.mockito.Mockito.never())
                .insert(org.mockito.ArgumentMatchers.any());
    }

    /** 同键异责任方 = 异意图：指纹必须随责任方变化，否则同键换责任方会被当同一提交。 */
    @Test
    void submitDoorStocktake_fingerprintChangesWithResponsibleParty() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        when(inventoryLotService.deviceUsesLotLedger("EG-DOOR")).thenReturn(true);
        when(inventoryLotService.hasLotForSku("EG-DOOR", "SKU-1")).thenReturn(true);
        when(inventoryLotService.sellableQuantity("EG-DOOR", "SKU-1")).thenReturn(4, 2, 4, 2);

        for (String party : List.of("MERCHANT", "SUPPLIER")) {
            service.submitDoorStocktake(1L, "EG-DOOR", new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                    List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine("SKU-1", 2, 4)),
                    null, null, null, "EG-DOOR", "DST-RP-3", party));
        }

        var captor = org.mockito.ArgumentCaptor.forClass(com.aicabinet.trade.domain.DeviceOpsEvent.class);
        org.mockito.Mockito.verify(opsEventRepository, org.mockito.Mockito.times(2)).insert(captor.capture());
        String first = captor.getAllValues().get(0).getStocktakePayloadFingerprint();
        String second = captor.getAllValues().get(1).getStocktakePayloadFingerprint();
        assertTrue(first != null && second != null && !first.equals(second),
                "异责任方指纹必须不同");
    }

    /** 2026-12-31 盘亏治理：有盘亏行但未选责任方 ⇒ 400 fail-closed，任何调账/事件都不发生。 */
    @Test
    void submitDoorStocktake_lossWithoutResponsibleParty_rejects400() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        com.aicabinet.trade.domain.DeviceSkuInventory beforeRow = new com.aicabinet.trade.domain.DeviceSkuInventory();
        beforeRow.setSkuId("SKU-1");
        beforeRow.setQuantity(4);
        when(inventoryRepository.findByIdDeviceId("EG-DOOR")).thenReturn(List.of(beforeRow));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitDoorStocktake(1L, "EG-DOOR",
                        new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                                List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                        "SKU-1", 2, 4)),
                                null, null, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("责任方"));
        org.mockito.Mockito.verify(inventoryAdjustmentService, org.mockito.Mockito.never())
                .requestLoss(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(opsEventRepository, org.mockito.Mockito.never())
                .insert(org.mockito.ArgumentMatchers.any());
    }

    /** 2026-12-31 盘亏治理：超阈值转审批时库存未动，回执拆出待审批盘亏行与单号。 */
    @Test
    void submitDoorStocktake_lossOverThreshold_returnsPendingLossLines() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        com.aicabinet.trade.domain.DeviceSkuInventory beforeRow = new com.aicabinet.trade.domain.DeviceSkuInventory();
        beforeRow.setSkuId("SKU-1");
        beforeRow.setQuantity(4);
        when(inventoryRepository.findByIdDeviceId("EG-DOOR")).thenReturn(List.of(beforeRow));
        when(inventoryAdjustmentService.requestLoss(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(new InventoryAdjustmentService.LossRequestResult(
                        "IL-STK-1", List.of(), true, 5000L, List.of()));

        var result = service.submitDoorStocktake(1L, "EG-DOOR",
                new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                        List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                "SKU-1", 2, 4)),
                        null, null, null, null, null, "MERCHANT"));

        assertTrue(result.lines().isEmpty(), "待审批盘亏不得出现在即时调账结果");
        assertEquals("IL-STK-1", result.lossDocNo());
        assertTrue(result.lossPendingApproval());
        assertEquals(1, result.pendingLossLines().size());
        assertEquals("IL-STK-1", result.pendingLossLines().get(0).docNo());
        assertEquals(-2, result.pendingLossLines().get(0).delta());
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .stocktakeAdjust(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    /** 2026-12-31 盘盈保质期：生产/到期日原样进调整单，回执区分小额免审与待核保质期。 */
    @Test
    void submitDoorStocktake_gainWithDates_classifiesAutoApprovedAndBlockedExpiry() {
        when(jiangyiDeviceDirectory.isJiangyi("EG-DOOR")).thenReturn(true);
        com.aicabinet.trade.domain.DeviceSkuInventory beforeRow = new com.aicabinet.trade.domain.DeviceSkuInventory();
        beforeRow.setSkuId("SKU-1");
        beforeRow.setQuantity(4);
        com.aicabinet.trade.domain.DeviceSkuInventory beforeRow2 = new com.aicabinet.trade.domain.DeviceSkuInventory();
        beforeRow2.setSkuId("SKU-2");
        beforeRow2.setQuantity(1);
        when(inventoryRepository.findByIdDeviceId("EG-DOOR")).thenReturn(List.of(beforeRow, beforeRow2));
        var okDto = new com.aicabinet.common.dto.InventoryAdjustmentDto(
                11L, "IA-STK-2", "EG-DOOR", "SKU-1", 4, 7, 3, "MERCHANT_STOCKTAKE", "APPROVED",
                "开门柜盘点盘盈", null, null, "GAIN-IA-STK-2-11", 1L, 1L, "小额盘盈免审自审留痕",
                null, null, null, java.time.LocalDate.now().minusDays(1),
                java.time.LocalDate.now().plusDays(30), null, null, null, false);
        var blockedDto = new com.aicabinet.common.dto.InventoryAdjustmentDto(
                12L, "IA-STK-2", "EG-DOOR", "SKU-2", 1, 3, 2, "MERCHANT_STOCKTAKE", "APPROVED",
                "开门柜盘点盘盈", null, null, "GAIN-IA-STK-2-12", 1L, 1L, "小额盘盈免审自审留痕",
                null, null, null, null, null, null, null, null, true);
        when(inventoryAdjustmentService.requestGains(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(new InventoryAdjustmentService.GainRequestResult(
                        "IA-STK-2", List.of(okDto, blockedDto), true));

        var result = service.submitDoorStocktake(1L, "EG-DOOR",
                new com.aicabinet.common.dto.MerchantDoorStocktakeRequest(
                        List.of(new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                "SKU-1", 7, 4, java.time.LocalDate.of(2026, 12, 1),
                                java.time.LocalDate.of(2027, 1, 1)),
                                new com.aicabinet.common.dto.MerchantDoorStocktakeRequest.StocktakeLine(
                                        "SKU-2", 3, 1, null, null)),
                        null, null, null, null, null, null));

        assertEquals(1, result.autoApprovedGainLines().size());
        assertEquals("SKU-1", result.autoApprovedGainLines().get(0).skuId());
        assertEquals("IA-STK-2", result.autoApprovedGainLines().get(0).docNo());
        assertEquals(1, result.blockedExpiryGainLines().size());
        assertEquals("SKU-2", result.blockedExpiryGainLines().get(0).skuId());
        assertEquals(null, result.pendingApprovalDocNo());
        assertTrue(result.pendingGainLines().isEmpty());
        org.mockito.Mockito.verify(inventoryAdjustmentService).requestGains(
                org.mockito.ArgumentMatchers.eq("EG-DOOR"),
                org.mockito.ArgumentMatchers.eq(InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE),
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.argThat(lines -> lines != null && lines.size() == 2
                        && "SKU-1".equals(lines.get(0).skuId())
                        && java.time.LocalDate.of(2026, 12, 1).equals(lines.get(0).productionDate())
                        && java.time.LocalDate.of(2027, 1, 1).equals(lines.get(0).expiryDate())));
    }
}
