package com.aicabinet.trade.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * WA-035：{@code PlatformBillLine.unwrapRawDetail} 读侧反解纯函数。
 *
 * <p>写侧 {@link PlatformBillLine#jsonRawDetail(String)} 把 CSV 行序列化成 JSON 字符串
 * 字面量进 JSONB（正确性由 PaymentPlatformBillLineJsonSqlIT 真库往返钉住）；读侧展示/
 * 比对时必须反解回原文，运营肉眼比对才不看见引号转义。本测试三例钉住纯函数行为。</p>
 */
class PlatformBillLineRawDetailTest {

    @Test
    @DisplayName("带引号：JSON 字符串字面量反解回原始 CSV 行")
    void quotedJsonLiteral_unwrapsToOriginalCsvLine() throws Exception {
        String rawLine = "`2024-01-15 10:00:00,`,`,IT-ORDER-1,收入,3.50,0.00`";
        String stored = new ObjectMapper().writeValueAsString(rawLine);
        assertEquals("\"" + rawLine + "\"", stored, "写侧必须是 JSON 字符串字面量");
        assertEquals(rawLine, PlatformBillLine.unwrapRawDetail(stored));
    }

    @Test
    @DisplayName("不带引号：历史数据/已反解值原样返回")
    void plainValue_returnedAsIs() {
        String rawLine = "`2024-01-15 10:00:00,`,`,IT-ORDER-2,收入,10.00,0.50`";
        assertEquals(rawLine, PlatformBillLine.unwrapRawDetail(rawLine));
        assertNull(PlatformBillLine.unwrapRawDetail(null));
        assertEquals("", PlatformBillLine.unwrapRawDetail(""));
        // 单个引号不构成字面量（长度 < 2 或无配对），原样返回
        assertEquals("\"", PlatformBillLine.unwrapRawDetail("\""));
    }

    @Test
    @DisplayName("含逗号与引号的 CSV 行：JSON 转义后反解仍逐字还原")
    void csvLineWithCommasAndQuotes_roundTripsExactly() throws Exception {
        String rawLine = "`2024-01-15 10:00:00`,`4200001234202`,`\"备注,含逗号\"`,收入,3.50,0.00`";
        String stored = new ObjectMapper().writeValueAsString(rawLine);
        assertEquals(rawLine, PlatformBillLine.unwrapRawDetail(stored));
    }

    @Test
    @DisplayName("首尾引号但非合法 JSON 字符串字面量：不抛，原样返回")
    void malformedQuotedValue_returnedAsIs() {
        String odd = "\"unclosed";
        assertEquals(odd, PlatformBillLine.unwrapRawDetail(odd));
    }
}
