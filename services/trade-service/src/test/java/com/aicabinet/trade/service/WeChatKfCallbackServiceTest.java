package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 微信客服回调签名校验（SHA-1(sort(token,timestamp,nonce))）与加密报文识别。 */
class WeChatKfCallbackServiceTest {

    // sha1("1700000000" + "nonce123" + "test-token")，三者字典序拼接
    private static final String SIGNATURE = "787af2463edbcb606fed91282e510ec308b14c62";

    @Test
    void verifySignatureAcceptsValidAndRejectsOthers() {
        assertTrue(WeChatKfCallbackService.verifySignature(
                "test-token", "1700000000", "nonce123", SIGNATURE));
        assertFalse(WeChatKfCallbackService.verifySignature(
                "test-token", "1700000000", "nonce123", "deadbeef"));
        assertFalse(WeChatKfCallbackService.verifySignature(
                "", "1700000000", "nonce123", SIGNATURE));
        assertFalse(WeChatKfCallbackService.verifySignature(
                "test-token", null, "nonce123", SIGNATURE));
    }

    @Test
    void freshTimestampWindowRejectsReplayAndGarbage() {
        long now = 1_700_000_000L;
        assertTrue(WeChatKfCallbackService.isFreshTimestamp("1700000000", now));
        assertTrue(WeChatKfCallbackService.isFreshTimestamp("1699999400", now));
        // 超 10 分钟窗：截获的合法签名三元组不得无限重放（明文签名不覆盖 body）
        assertFalse(WeChatKfCallbackService.isFreshTimestamp("1699999399", now));
        assertFalse(WeChatKfCallbackService.isFreshTimestamp("1700000601", now));
        assertFalse(WeChatKfCallbackService.isFreshTimestamp("not-a-number", now));
        assertFalse(WeChatKfCallbackService.isFreshTimestamp(null, now));
        assertFalse(WeChatKfCallbackService.isFreshTimestamp("", now));
    }

    @Test
    void encryptedPayloadDetected() {
        assertTrue(WeChatKfCallbackService.isEncryptedPayload(
                "<xml><Encrypt><![CDATA[abc]]></Encrypt></xml>"));
        assertTrue(WeChatKfCallbackService.isEncryptedPayload("{\"Encrypt\":\"abc\"}"));
        assertFalse(WeChatKfCallbackService.isEncryptedPayload(
                "{\"MsgType\":\"text\",\"Content\":\"hi\"}"));
        assertFalse(WeChatKfCallbackService.isEncryptedPayload(null));
    }
}
