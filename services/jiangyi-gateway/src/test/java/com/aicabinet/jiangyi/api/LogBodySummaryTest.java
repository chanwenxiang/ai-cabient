package com.aicabinet.jiangyi.api;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3 日志脱敏：设备 body 进日志前必须遮蔽敏感值并截断。 */
class LogBodySummaryTest {

    @Test
    void sensitiveKeysAreMasked_shortValuesKept() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("cardNo", "8986000000000000000");
        body.put("deviceSn", "SN-EXAMPLE-0001");
        body.put("token", "abc.def.ghi");
        body.put("lockStatus", "success");

        String summary = LogBodySummary.summarize(body);

        assertFalse(summary.contains("8986000000000000000"));
        assertFalse(summary.contains("SN-EXAMPLE-0001"));
        assertFalse(summary.contains("abc.def.ghi"));
        assertTrue(summary.contains("lockStatus=success"));
        assertTrue(summary.contains("cardNo=<masked"));
    }

    @Test
    void phoneAndSignedUrlAndLongTokenAreMaskedInPlainText() {
        String summary = LogBodySummary.summarize(
                "phone=13800001111 url=https://example.com/v.mp4?sign=deadbeef "
                        + "tok=abcdefghijklmnopqrstuvwxyz0123456789");

        assertFalse(summary.contains("13800001111"));
        assertTrue(summary.contains("138****1111"));
        assertFalse(summary.contains("sign=deadbeef"));
        assertFalse(summary.contains("abcdefghijklmnopqrstuvwxyz0123456789"));
    }

    @Test
    void oversizedBodyIsTruncatedAndNestedCollectionsSummarized() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("cameras", List.of(Map.of("serial", "x"), Map.of("serial", "y")));
        body.put("blob", "x".repeat(5000));

        String summary = LogBodySummary.summarize(body);

        assertTrue(summary.contains("cameras=[size=2]"));
        assertTrue(summary.length() < 700, summary);
    }

    @Test
    void nullAndMaskIdAndMaskUrl() {
        assertEquals("null", LogBodySummary.summarize(null));
        assertEquals("***0001", LogBodySummary.maskId("SN-EXAMPLE-0001"));
        assertEquals("***", LogBodySummary.maskId("ab"));
        assertEquals("https://example.com/a.txt?<masked>",
                LogBodySummary.maskUrl("https://example.com/a.txt?sign=xyz"));
    }
}
