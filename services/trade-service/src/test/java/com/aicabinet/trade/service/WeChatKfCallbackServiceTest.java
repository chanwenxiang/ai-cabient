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
    void encryptedPayloadDetected() {
        assertTrue(WeChatKfCallbackService.isEncryptedPayload(
                "<xml><Encrypt><![CDATA[abc]]></Encrypt></xml>"));
        assertTrue(WeChatKfCallbackService.isEncryptedPayload("{\"Encrypt\":\"abc\"}"));
        assertFalse(WeChatKfCallbackService.isEncryptedPayload(
                "{\"MsgType\":\"text\",\"Content\":\"hi\"}"));
        assertFalse(WeChatKfCallbackService.isEncryptedPayload(null));
    }
}
