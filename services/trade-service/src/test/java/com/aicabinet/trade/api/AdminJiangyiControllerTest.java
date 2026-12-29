package com.aicabinet.trade.api;

import com.aicabinet.common.dto.JiangyiBindingViewDto;
import com.aicabinet.common.dto.JiangyiClassMappingDto;
import com.aicabinet.common.dto.JiangyiDeviceDto;
import com.aicabinet.trade.domain.JiangyiClassMapping;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.service.JiangyiClassMappingService;
import com.aicabinet.trade.service.JiangyiMappingReviewService;
import com.aicabinet.trade.service.JiangyiModelSyncService;
import com.aicabinet.trade.service.JiangyiOnboardingService;
import com.aicabinet.trade.service.JiangyiOrderVideoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 将邑接入运营后台接口（CB-022 收尾）：装配/参数规整/视图组装的单测。
 * 服务层业务规则（幂等、SN 冲突、将邑凭据缺失）在 JiangyiOnboardingService 自身语义里，
 * 由集成链路覆盖；此处钉住 admin 门面的行为契约。
 */
@ExtendWith(MockitoExtension.class)
class AdminJiangyiControllerTest {

    private static final String DEVICE_ID = "100000000001";

    @Mock private JiangyiOnboardingService onboardingService;
    @Mock private JiangyiClassMappingService mappingService;
    @Mock private JiangyiModelSyncService modelSyncService;
    @Mock private JiangyiOrderVideoService orderVideoService;
    @Mock private com.aicabinet.trade.service.JiangyiDeviceOpsService deviceOpsService;
    @Mock private JiangyiMappingReviewService mappingReviewService;
    @Mock private com.aicabinet.trade.service.JiangyiFlowSummaryService flowSummaryService;
    @Mock private com.aicabinet.trade.service.DeviceFaultOrderService deviceFaultOrderService;
    @Mock private com.aicabinet.trade.service.JiangyiRestockService restockService;
    @Mock private com.aicabinet.trade.service.JiangyiCabinetCaptureService cabinetCaptureService;
    @Mock private com.aicabinet.trade.service.JiangyiMultiShelfService multiShelfService;
    @Mock private com.aicabinet.trade.service.AdminAuditService auditService;
    @Mock private com.aicabinet.trade.service.PromotionSkuOptionService skuOptionService;

    private static jakarta.servlet.http.HttpServletRequest req() {
        return org.mockito.Mockito.mock(jakarta.servlet.http.HttpServletRequest.class);
    }

    private AdminJiangyiController controller() {
        return new AdminJiangyiController(onboardingService, mappingService,
                modelSyncService, orderVideoService, deviceOpsService,
                mappingReviewService, flowSummaryService, deviceFaultOrderService,
                restockService, cabinetCaptureService, multiShelfService, auditService, skuOptionService);
    }

    private JiangyiDevice boundDevice() {
        JiangyiDevice d = new JiangyiDevice();
        d.setDeviceId(DEVICE_ID);
        d.setDeviceSn("2b26552554fb7bf9");
        d.setIdentifier("CQYB11253");
        d.setModelName("JY-DOOR-01");
        d.setClassesVersion("v7");
        d.setStatus("BOUND");
        d.setTokenVersion(3L);
        d.setTokenIssuedAt(Instant.parse("2026-10-09T12:00:00Z"));
        d.setLastWsOnlineAt(Instant.parse("2026-10-09T12:30:00Z"));
        d.setCreatedAt(Instant.parse("2026-10-01T08:00:00Z"));
        d.setUpdatedAt(Instant.parse("2026-10-09T12:30:00Z"));
        return d;
    }

    @Test
    void view_unregisteredDeviceReturnsNullBindingAndEmptyMappings() {
        when(onboardingService.findByDeviceId(DEVICE_ID)).thenReturn(null);
        when(mappingService.listByDevice(DEVICE_ID)).thenReturn(List.of());

        JiangyiBindingViewDto view = controller().view(DEVICE_ID).data();

        assertNull(view.binding());
        assertTrue(view.mappings().isEmpty());
    }

    @Test
    void view_registeredDeviceMapsAllFields() {
        when(onboardingService.findByDeviceId(DEVICE_ID)).thenReturn(boundDevice());
        when(mappingService.listByDevice(DEVICE_ID)).thenReturn(List.of());

        JiangyiDeviceDto dto = controller().view(DEVICE_ID).data().binding();

        assertEquals(DEVICE_ID, dto.deviceId());
        assertEquals("2b26552554fb7bf9", dto.deviceSn());
        assertEquals("CQYB11253", dto.identifier());
        assertEquals("BOUND", dto.status());
        assertEquals(3L, dto.tokenVersion());
        assertNotNull(dto.lastWsOnlineAt());
    }

    @Test
    void registerTrimsSnAndBlankModelNameBecomesNull() {
        when(onboardingService.registerForDevice(eq(DEVICE_ID), eq("2b26552554fb7bf9"), any()))
                .thenReturn(boundDevice());

        var body = new AdminJiangyiController.RegisterRequest(" 2b26552554fb7bf9 ", "  ");
        controller().register(req(), DEVICE_ID, body);

        ArgumentCaptor<String> model = ArgumentCaptor.forClass(String.class);
        verify(onboardingService).registerForDevice(eq(DEVICE_ID), eq("2b26552554fb7bf9"), model.capture());
        assertNull(model.getValue());
    }

    @Test
    void bindDelegatesToDeviceScopedService() {
        when(onboardingService.bindForDevice(any(), eq(DEVICE_ID), eq("https://api.example.com"), any()))
                .thenReturn(boundDevice());

        var body = new AdminJiangyiController.BindRequest(" https://api.example.com ", "");
        controller().bind(req(), DEVICE_ID, body);

        ArgumentCaptor<String> socketUrl = ArgumentCaptor.forClass(String.class);
        verify(onboardingService).bindForDevice(any(), eq(DEVICE_ID), eq("https://api.example.com"), socketUrl.capture());
        assertNull(socketUrl.getValue());
    }

    /** 拉取柜内视频（§4.3.2.11）：orderNo 去空格后带操作者落到设备控制面服务。 */
    @Test
    void pullOrderVideoTrimsOrderNoAndCarriesOperator() {
        jakarta.servlet.http.HttpServletRequest httpRequest =
                mock(jakarta.servlet.http.HttpServletRequest.class);
        when(httpRequest.getAttribute(com.aicabinet.trade.auth.AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        var body = new AdminJiangyiController.PullVideoRequest(" 1791884161406172652398 ");

        controller().pullOrderVideo(httpRequest, body);

        verify(deviceOpsService).pullOrderVideo(9L, "1791884161406172652398");
    }

    @Test
    void tenantDomainDelegatesToGlobalService() {
        // 租户级 setDomain（2026-10-20）：与 bind 调同一厂商接口，但作用域全局、不带 deviceId
        when(onboardingService.setTenantDomain(any(), eq("https://gate.example.com/jiangyi/api"), any()))
                .thenReturn(new JiangyiOnboardingService.TenantDomainView(
                        "https://gate.example.com/jiangyi/api",
                        "wss://gate.example.com/websocket/device/",
                        "2026-10-20T02:00:00Z"));

        var body = new AdminJiangyiController.TenantDomainRequest(
                "https://gate.example.com/jiangyi/api ", "");
        var result = controller().setTenantDomain(new org.springframework.mock.web.MockHttpServletRequest(), body).data();

        ArgumentCaptor<String> socketUrl = ArgumentCaptor.forClass(String.class);
        verify(onboardingService).setTenantDomain(
                any(), eq("https://gate.example.com/jiangyi/api"), socketUrl.capture());
        assertNull(socketUrl.getValue());
        assertEquals("https://gate.example.com/jiangyi/api", result.domain());
        assertEquals("wss://gate.example.com/websocket/device/", result.socketUrl());
    }

    @Test
    void retireDelegates() {
        when(onboardingService.retire(any(), eq(DEVICE_ID))).thenReturn(boundDevice());

        JiangyiDeviceDto dto = controller().retire(new org.springframework.mock.web.MockHttpServletRequest(), DEVICE_ID).data();

        verify(onboardingService).retire(any(), eq(DEVICE_ID));
        assertEquals("BOUND", dto.status());
    }

    @Test
    void activateDelegatesAndExposesAuthEnabled() {
        // 审计 A1/P0-3 激活制：激活后 DTO.authEnabled=true（前端据此渲染开关态）
        JiangyiDevice activated = boundDevice();
        activated.setAuthEnabled(true);
        when(onboardingService.setDeviceAuthEnabled(DEVICE_ID, true)).thenReturn(activated);

        JiangyiDeviceDto dto = controller().activate(req(), DEVICE_ID).data();

        verify(onboardingService).setDeviceAuthEnabled(DEVICE_ID, true);
        assertTrue(dto.authEnabled());
    }

    @Test
    void deactivateDelegatesWithFalse() {
        JiangyiDevice deactivated = boundDevice();
        deactivated.setAuthEnabled(false);
        when(onboardingService.setDeviceAuthEnabled(DEVICE_ID, false)).thenReturn(deactivated);

        JiangyiDeviceDto dto = controller().deactivate(req(), DEVICE_ID).data();

        verify(onboardingService).setDeviceAuthEnabled(DEVICE_ID, false);
        assertFalse(dto.authEnabled());
    }

    @Test
    void upsertMappingActiveTrueMeansActiveManualSource() {
        JiangyiClassMapping saved = new JiangyiClassMapping();
        saved.setId(7L);
        saved.setDeviceId(DEVICE_ID);
        saved.setClassId(101);
        saved.setSkuId("SKU-WATER-001");
        saved.setTextName("农夫山泉 550ml");
        saved.setStatus("ACTIVE");
        saved.setSource("MANUAL");
        when(mappingService.upsert(any(), any())).thenReturn(saved);

        var body = new AdminJiangyiController.MappingUpsertRequest(
                " SKU-WATER-001 ", "农夫山泉 550ml", null, Boolean.TRUE);
        JiangyiClassMappingDto dto = controller().upsertMapping(req(), DEVICE_ID, 101, body).data();

        ArgumentCaptor<JiangyiClassMapping> captor = ArgumentCaptor.forClass(JiangyiClassMapping.class);
        verify(mappingService).upsert(any(), captor.capture());
        JiangyiClassMapping passed = captor.getValue();
        assertEquals(DEVICE_ID, passed.getDeviceId());
        assertEquals(101, passed.getClassId());
        assertEquals("SKU-WATER-001", passed.getSkuId());
        assertEquals("ACTIVE", passed.getStatus());
        assertEquals("MANUAL", passed.getSource());
        assertEquals(7L, dto.id());
    }

    @Test
    void upsertMappingActiveNullDefaultsToDisabled() {
        JiangyiClassMapping saved = new JiangyiClassMapping();
        saved.setDeviceId(DEVICE_ID);
        saved.setClassId(101);
        saved.setSkuId("SKU-WATER-001");
        saved.setStatus("DISABLED");
        saved.setSource("MANUAL");
        when(mappingService.upsert(any(), any())).thenReturn(saved);

        var body = new AdminJiangyiController.MappingUpsertRequest("SKU-WATER-001", null, null, null);
        controller().upsertMapping(req(), DEVICE_ID, 101, body);

        ArgumentCaptor<JiangyiClassMapping> captor = ArgumentCaptor.forClass(JiangyiClassMapping.class);
        verify(mappingService).upsert(any(), captor.capture());
        assertEquals("DISABLED", captor.getValue().getStatus());
    }

    @Test
    void setMappingStatusPassesThroughBoolean() {
        when(mappingService.setStatus(any(), eq(DEVICE_ID), eq(101), eq(false))).thenReturn(1);

        controller().setMappingStatus(req(), DEVICE_ID, 101,
                new AdminJiangyiController.MappingStatusRequest(Boolean.FALSE));

        verify(mappingService).setStatus(any(), eq(DEVICE_ID), eq(101), eq(false));
    }

    @Test
    void flowSummaryDelegates() {
        when(flowSummaryService.view()).thenReturn(new com.aicabinet.trade.service.JiangyiFlowSummaryService.FlowSummaryView(
                1, 2, 0, 1, 1, 0, null));

        var view = controller().flowSummary().data();

        assertEquals(1, view.linkedSkus());
        assertEquals(1, view.phoneReviewing());
        assertEquals(1, view.readyToRestock());
    }

    @Test
    void shelfCandidatesDelegatesWithOperator() {
        var http = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(http.getAttribute(com.aicabinet.trade.auth.AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        when(multiShelfService.candidates(7L, "100014", null)).thenReturn(
                new com.aicabinet.trade.service.JiangyiMultiShelfService.SkuShelfCandidates(
                        "100014", "矿富泉", "6970000000014", 1, List.of()));

        var result = controller().shelfCandidates(http, "100014", null);

        assertEquals("100014", result.data().skuId());
        assertEquals(0, result.data().devices().size());
    }

    @Test
    void shelfBatchDelegatesConfirmDelistAsBoolean() {
        var http = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(http.getAttribute(com.aicabinet.trade.auth.AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        when(multiShelfService.startShelfBatch(7L, "100014", List.of("D-A"), 1, true, "idem-1")).thenReturn(
                new com.aicabinet.trade.service.JiangyiMultiShelfService.BatchShelfJob(
                        "job-1", "100014", "矿富泉", "6970000000014", 1, 1, "RUNNING", List.of()));

        var result = controller().shelfBatch(http, "100014",
                new AdminJiangyiController.ShelfBatchRequest(List.of("D-A"), 1, true, "idem-1"));

        assertEquals("job-1", result.data().jobId());
        assertEquals(1, result.data().requestedDevices());
        verify(multiShelfService).startShelfBatch(7L, "100014", List.of("D-A"), 1, true, "idem-1");
    }

    @Test
    void shelfBatchJobDelegatesToOwnerScopedService() {
        var http = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(http.getAttribute(com.aicabinet.trade.auth.AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        when(multiShelfService.getShelfJob(7L, "100014", "job-1")).thenReturn(
                new com.aicabinet.trade.service.JiangyiMultiShelfService.BatchShelfJob(
                        "job-1", "100014", "矿富泉", "6970000000014", 1, 1, "COMPLETED", List.of()));

        var result = controller().shelfBatchJob(http, "100014", "job-1");

        assertEquals("COMPLETED", result.data().status());
        verify(multiShelfService).getShelfJob(7L, "100014", "job-1");
    }

    @Test
    void skuOptionsDelegatesToMinimalOptionService() {
        var dto = new com.aicabinet.common.dto.PromotionSkuOptionDto("SKU-1", "水", 200, "ACTIVE");
        org.mockito.Mockito.when(skuOptionService.listOptions()).thenReturn(java.util.List.of(dto));

        var result = controller().skuOptions(req()).data();

        assertEquals(1, result.size());
        assertEquals("SKU-1", result.get(0).skuId());
    }
}
