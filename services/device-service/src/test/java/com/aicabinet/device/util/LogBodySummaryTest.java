package com.aicabinet.device.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3 日志脱敏：MQTT body 进 error 日志前必须遮蔽并截断。 */
class LogBodySummaryTest {

    @Test
    void sensitiveJsonValuesPhoneAndSignedUrlAreMasked() {
        String body = "{\"deviceSn\":\"SN-EXAMPLE-0001\",\"phone\":\"13800001111\","
                + "\"videoUrl\":\"https://example.com/v.mp4?sign=deadbeef\",\"state\":\"CLOSED\"}";

        String summary = LogBodySummary.summarize(body);

        assertFalse(summary.contains("SN-EXAMPLE-0001"));
        assertFalse(summary.contains("13800001111"));
        assertFalse(summary.contains("sign=deadbeef"));
        assertTrue(summary.contains("CLOSED"));
    }

    @Test
    void oversizedBodyIsTruncated() {
        String summary = LogBodySummary.summarize("{\"blob\":\"" + "x".repeat(5000) + "\"}");
        assertTrue(summary.length() < 600, summary);
        assertTrue(summary.contains("truncated"));
    }

    @Test
    void nullBody() {
        assertEquals("null", LogBodySummary.summarize(null));
    }
}
