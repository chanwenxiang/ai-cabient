package com.aicabinet.trade.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 安全修复路1：审计 detail / DB 错误日志 PII 脱敏（纯逻辑，不连库）。
 */
class AuditPiiMaskTest {

    @Test
    void duplicateKeyDetail_columnValuesMasked_columnNamesKept() {
        String pg = "ERROR: duplicate key value violates unique constraint \"uk_user_phone\" "
                + "Detail: Key (phone_number)=(13812345678) already exists.";
        String masked = AuditPiiMask.maskText(pg);
        assertFalse(masked.contains("13812345678"), masked);
        assertTrue(masked.contains("Key (phone_number)=(138****5678)"), masked);
        assertTrue(masked.contains("uk_user_phone"), masked);
    }

    @Test
    void duplicateKeyDetail_compositeAndNonPiiValuesMasked() {
        String pg = "Key (wx_open_id, account_no)=(oAbCdEfGhIjKlMnOp, 6222021234567890) already exists.";
        String masked = AuditPiiMask.maskText(pg);
        assertFalse(masked.contains("oAbCdEfGhIjKlMnOp"), masked);
        assertFalse(masked.contains("6222021234567890"), masked);
        assertTrue(masked.contains("****7890"), masked);
    }

    @Test
    void freeText_phoneIdCardEmailBankCardMasked() {
        String masked = AuditPiiMask.maskText(
                "联系人 13900001111 证件 110101199001011234 邮箱 zhangsan@example.com 卡 6222021234567890");
        assertFalse(masked.contains("13900001111"), masked);
        assertFalse(masked.contains("110101199001011234"), masked);
        assertFalse(masked.contains("zhangsan@example.com"), masked);
        assertFalse(masked.contains("6222021234567890"), masked);
        assertTrue(masked.contains("139****1111"), masked);
        assertTrue(masked.contains("z***@example.com"), masked);
    }

    @Test
    void sensitiveAssignment_masked_businessAssignmentKept() {
        String masked = AuditPiiMask.maskText(
                "phone_number=13812345678->13900001111, status=OPEN->CLOSED, template_code=ORDER_PAID");
        assertFalse(masked.contains("13812345678"), masked);
        assertFalse(masked.contains("13900001111"), masked);
        assertTrue(masked.contains("status=OPEN->CLOSED"), masked);
        assertTrue(masked.contains("template_code=ORDER_PAID"), masked);
    }

    @Test
    void columnValue_secretWholeMasked_piiTailKept() {
        assertEquals("***", AuditPiiMask.maskColumnValue("wx_open_id", "oAbCdEfGhIjKlMnOp"));
        assertEquals("***", AuditPiiMask.maskColumnValue("code", "123456"));
        assertEquals("***", AuditPiiMask.maskColumnValue("password_hash", "$2a$10$abcdef"));
        assertEquals("138****5678", AuditPiiMask.maskColumnValue("contact_phone", "13812345678"));
        assertEquals("****7890", AuditPiiMask.maskColumnValue("account_no", "6222021234567890"));
        assertEquals("张*", AuditPiiMask.maskColumnValue("legal_person", "张三"));
        assertEquals("OPEN", AuditPiiMask.maskColumnValue("status", "OPEN"));
    }

    @Test
    void webhookAndApiKey_wholeMaskedInColumnAndFreeText() {
        assertEquals("***", AuditPiiMask.maskColumnValue(
                "ops_alert_webhook", "https://example.com/hook?token=abc123"));
        assertEquals("***", AuditPiiMask.maskColumnValue("api_key", "sk-live-123456"));
        assertEquals("***", AuditPiiMask.maskColumnValue("wechat_receiver_id", "receiver-123456"));
        assertEquals("***", AuditPiiMask.maskColumnValue(
                "license_image_url", "https://example.com/license/secret.png"));
        String masked = AuditPiiMask.maskText(
                "webhook_url=https://example.com/hook?token=abc123 api_key=sk-live-123456");
        assertFalse(masked.contains("abc123"), masked);
        assertFalse(masked.contains("sk-live-123456"), masked);
        assertTrue(AuditPiiMask.isSensitiveColumn("alert_contact_email"));
        assertTrue(AuditPiiMask.isSensitiveColumn("business_license_no"));
    }

    @Test
    void rawDetailColumn_billLineMaskedInAudit() {
        String masked = AuditPiiMask.maskColumnValue("raw_detail",
                "`oAbCdEfGhIjKlMnOpQrStUv`,`SUCCESS`,`3.50`,`备注 13800138000`");
        assertFalse(masked.contains("oAbCdEfGhIjKlMnOpQrStUv"), masked);
        assertFalse(masked.contains("13800138000"), masked);
        assertTrue(masked.contains("SUCCESS"), masked);
        assertTrue(AuditPiiMask.isSensitiveColumn("raw_detail"));
    }

    @Test
    void freeText_phoneVariantsLandlineGroupedCardMasked() {
        String masked = AuditPiiMask.maskText(
                "手机 +8613900000001 备用 138 0000 0002 座机 021-87654321 卡 6222-0212-3456-7890");
        assertFalse(masked.contains("13900000001"), masked);
        assertFalse(masked.contains("138 0000 0002"), masked);
        assertFalse(masked.contains("87654321"), masked);
        assertFalse(masked.contains("6222"), masked);
        assertTrue(masked.contains("139****0001"), masked);
        assertTrue(masked.contains("138****0002"), masked);
        assertTrue(masked.contains("021-****4321"), masked);
        assertTrue(masked.contains("****7890"), masked);
    }

    @Test
    void nullAndPlainText_unchanged() {
        assertEquals(null, AuditPiiMask.maskText(null));
        assertEquals("mode=硬删; pk=user_id", AuditPiiMask.maskText("mode=硬删; pk=user_id"));
    }
}
