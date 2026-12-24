package com.aicabinet.trade.auth;

import com.aicabinet.common.constants.InternalApiConstants;
import com.aicabinet.common.security.InternalApiAuthInterceptor;
import com.aicabinet.common.security.InternalApiProperties;
import com.aicabinet.trade.service.DeviceSettlementCredentialService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * 结算端点一机一密兼容层单测（P2）：单机凭据优先命中、错误凭据 401 不回退、
 * 未带单机凭据回退共享 key 放行并计数告警、无凭据 fail-closed 与现状一致、
 * 单机模式 body deviceId 绑定。
 */
@ExtendWith(MockitoExtension.class)
class SettlementDeviceCredentialInterceptorTest {

    private static final String FLEET_KEY = "fleet-shared-key-for-test";
    private static final String DEVICE_ID = "123456789012";

    @Mock
    private DeviceSettlementCredentialService credentialService;

    private SettlementDeviceCredentialInterceptor interceptor(boolean fleetConfigured) {
        InternalApiProperties props = fleetConfigured
                ? new InternalApiProperties(FLEET_KEY, "", "", true)
                : new InternalApiProperties("", "", "", true);
        return new SettlementDeviceCredentialInterceptor(
                credentialService, new InternalApiAuthInterceptor(props));
    }

    private static MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setRemoteAddr("127.0.0.1");
        return request;
    }

    @Test
    void perDeviceCredentialHitPassesWithoutFleetKey() {
        SettlementDeviceCredentialInterceptor interceptor = interceptor(true);
        MockHttpServletRequest request = request("/internal/v1/vision/edge-results");
        request.addHeader(SettlementDeviceCredentialInterceptor.DEVICE_ID_HEADER, DEVICE_ID);
        request.addHeader(SettlementDeviceCredentialInterceptor.DEVICE_SECRET_HEADER, "good");
        when(credentialService.verify(DEVICE_ID, "good")).thenReturn(true);

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()))
                .isTrue();
        assertThat(interceptor.fleetFallbackCount()).isZero();
        // 单机模式 + body deviceId 一致：绑定守卫放行
        assertThatCode(() -> SettlementDeviceCredentialInterceptor
                .assertBindingAndAuditFallback(request, DEVICE_ID)).doesNotThrowAnyException();
    }

    @Test
    void wrongPerDeviceCredentialIs401AndNeverFallsBackToFleetKey() {
        SettlementDeviceCredentialInterceptor interceptor = interceptor(true);
        MockHttpServletRequest request = request("/internal/v1/sessions/door-event");
        request.addHeader(SettlementDeviceCredentialInterceptor.DEVICE_ID_HEADER, DEVICE_ID);
        request.addHeader(SettlementDeviceCredentialInterceptor.DEVICE_SECRET_HEADER, "wrong");
        // 即使同时带了正确的 fleet 共享 key 也不降级放行
        request.addHeader(InternalApiConstants.API_KEY_HEADER, FLEET_KEY);
        when(credentialService.verify(DEVICE_ID, "wrong")).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(interceptor.fleetFallbackCount()).isZero();
    }

    @Test
    void missingDeviceIdWithSecretIs401() {
        SettlementDeviceCredentialInterceptor interceptor = interceptor(true);
        MockHttpServletRequest request = request("/internal/v1/sessions/gravity-deltas");
        request.addHeader(SettlementDeviceCredentialInterceptor.DEVICE_SECRET_HEADER, "good");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void noPerDeviceCredentialFallsBackToFleetKeyAndCounts() {
        SettlementDeviceCredentialInterceptor interceptor = interceptor(true);
        MockHttpServletRequest request = request("/internal/v1/sessions/door-event");
        request.addHeader(InternalApiConstants.API_KEY_HEADER, FLEET_KEY);

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()))
                .isTrue();
        // 回退计数 +1；控制器守卫在回退模式打 WARN（含 body deviceId）且不拦截
        assertThat(interceptor.fleetFallbackCount()).isEqualTo(1);
        assertThatCode(() -> SettlementDeviceCredentialInterceptor
                .assertBindingAndAuditFallback(request, DEVICE_ID)).doesNotThrowAnyException();
    }

    @Test
    void noCredentialsAtAllIs401FailClosed() {
        SettlementDeviceCredentialInterceptor interceptor = interceptor(true);
        MockHttpServletRequest request = request("/internal/v1/vision/edge-results");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(interceptor.fleetFallbackCount()).isZero();
    }

    @Test
    void fleetKeyNotConfiguredIs503FailClosedAsBefore() {
        SettlementDeviceCredentialInterceptor interceptor = interceptor(false);
        MockHttpServletRequest request = request("/internal/v1/sessions/door-event");
        request.addHeader(InternalApiConstants.API_KEY_HEADER, FLEET_KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(503);
    }

    @Test
    void perDeviceCredentialForOtherDeviceBodyIs403DeviceMismatch() {
        SettlementDeviceCredentialInterceptor interceptor = interceptor(true);
        MockHttpServletRequest request = request("/internal/v1/vision/edge-results");
        request.addHeader(SettlementDeviceCredentialInterceptor.DEVICE_ID_HEADER, DEVICE_ID);
        request.addHeader(SettlementDeviceCredentialInterceptor.DEVICE_SECRET_HEADER, "good");
        when(credentialService.verify(DEVICE_ID, "good")).thenReturn(true);
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()))
                .isTrue();

        // 凭据是 A 机的、body 却报 B 机：403 DEVICE_MISMATCH，不进结算链
        assertThatThrownBy(() -> SettlementDeviceCredentialInterceptor
                .assertBindingAndAuditFallback(request, "999999999999"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getReason()).isEqualTo("DEVICE_MISMATCH");
                });
    }

    @Test
    void controllerGuardWithoutAuthMarkIs401FailClosed() {
        MockHttpServletRequest request = request("/internal/v1/sessions/door-event");

        assertThatThrownBy(() -> SettlementDeviceCredentialInterceptor
                .assertBindingAndAuditFallback(request, DEVICE_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }
}
