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
        // 用 '.' 重复而非 'x'：纯字母数字串会被 LONG_TOKEN 规则先掩码成 14 字符，
        // 测不到长度截断分支；'.' 不在 token 字符集内，可专测 512 封顶。
        String summary = LogBodySummary.summarize("{\"blob\":\"" + ".".repeat(5000) + "\"}");
        assertTrue(summary.length() < 600, summary);
        assertTrue(summary.contains("truncated"));
    }

    @Test
    void nullBody() {
        assertEquals("null", LogBodySummary.summarize(null));
    }
}
