package com.aicabinet.common.security;

import com.aicabinet.common.constants.InternalApiConstants;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** V595 一机一密转发方凭据提供器：解析、按机取头、缺失回退计数/集合。 */
class DeviceSettlementCredentialProviderTest {

    @Test
    void headersFor_configuredDevice_carriesDeviceIdAndSecret() {
        DeviceSettlementCredentialProvider provider = new DeviceSettlementCredentialProvider(
                new SettlementCredentialProperties(
                        "123456789012:secret-a, 210987654321:secret-b"));

        Map<String, String> headers = provider.headersFor(
                "123456789012", "/internal/v1/sessions/door-event");

        assertEquals("123456789012", headers.get(InternalApiConstants.DEVICE_ID_HEADER));
        assertEquals("secret-a", headers.get(InternalApiConstants.DEVICE_SECRET_HEADER));
        // 头名字面量与 trade 拦截器期望对齐（改名必须同步两侧）
        assertEquals("X-Device-Id", InternalApiConstants.DEVICE_ID_HEADER);
        assertEquals("X-Device-Secret", InternalApiConstants.DEVICE_SECRET_HEADER);
        assertEquals(0, provider.fleetFallbackCount());
        assertTrue(provider.missingDeviceIds().isEmpty());
        assertEquals(2, provider.configuredDeviceCount());
    }

    @Test
    void headersFor_missingDevice_emptyHeadersAndFallbackCounted() {
        DeviceSettlementCredentialProvider provider = new DeviceSettlementCredentialProvider(
                new SettlementCredentialProperties("123456789012:secret-a"));

        assertTrue(provider.headersFor("999999999999",
                "/internal/v1/vision/edge-results").isEmpty());
        assertTrue(provider.headersFor("999999999999",
                "/internal/v1/vision/edge-results").isEmpty());

        assertEquals(2, provider.fleetFallbackCount());
        assertEquals(java.util.Set.of("999999999999"), provider.missingDeviceIds());
    }

    @Test
    void parse_ignoresMalformedEntriesAndLastDuplicateWins() {
        DeviceSettlementCredentialProvider provider = new DeviceSettlementCredentialProvider(
                new SettlementCredentialProperties(
                        "not-a-device:secret;123456789012:;123456789012:first,"
                                + "123456789012:second\n210987654321:secret-b"));

        assertEquals(2, provider.configuredDeviceCount());
        assertEquals("second", provider.secretFor("123456789012").orElseThrow());
        assertEquals("secret-b", provider.secretFor("210987654321").orElseThrow());
        assertTrue(provider.secretFor("not-a-device").isEmpty());
    }

    @Test
    void emptyProperties_everyDeviceFallsBack() {
        DeviceSettlementCredentialProvider provider = DeviceSettlementCredentialProvider.empty();

        assertEquals(0, provider.configuredDeviceCount());
        assertTrue(provider.headersFor("123456789012",
                "/internal/v1/sessions/gravity-deltas").isEmpty());
        assertEquals(1, provider.fleetFallbackCount());
    }
}
