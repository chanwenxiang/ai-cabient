package com.aicabinet.trade.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ApiMessagesTest {

    @Test
    void formatValidationFieldError_usesChineseLabels() {
        assertEquals("手机号不能为空", ApiMessages.formatValidationFieldError("phoneNumber", "不能为空"));
        assertEquals("密码不能为空", ApiMessages.formatValidationFieldError("password", "不能为空"));
    }

    @Test
    void formatValidationFieldError_keepsExplicitChineseMessage() {
        assertEquals("手机号不能为空", ApiMessages.formatValidationFieldError("phoneNumber", "手机号不能为空"));
        assertEquals("密码错误", ApiMessages.translate(ApiMessages.INVALID_CREDENTIALS));
    }

    @Test
    void formatValidationFieldError_translatesEnglishRangeMessages() {
        // 2026-10-23 实证：@Min(100) 英文 locale 默认消息曾被兜底误报为「amountCents不能为空」
        assertEquals(
                "amountCents不能低于100",
                ApiMessages.formatValidationFieldError("amountCents", "must be greater than or equal to 100"));
        assertEquals(
                "amountCents不能高于500000",
                ApiMessages.formatValidationFieldError("amountCents", "must be less than or equal to 500000"));
    }

    /** 第18轮：批量逐项失败等绕过全局处理器的出口，内部诊断必须换成兜底话术。 */
    @Test
    void sanitizeForClient_hidesInternalDetailKeepsBusinessCopy() {
        assertEquals("审批失败", ApiMessages.sanitizeForClient(
                "### SQL: UPDATE t SET x=? duplicate key violates unique constraint uk_1", "审批失败"));
        assertEquals("审批失败", ApiMessages.sanitizeForClient(null, "审批失败"));
        assertEquals("审批失败", ApiMessages.sanitizeForClient("  ", "审批失败"));
        assertEquals("该审批单已处理", ApiMessages.sanitizeForClient("该审批单已处理", "审批失败"));
        assertEquals(ApiMessages.ORDER_NOT_FOUND,
                ApiMessages.sanitizeForClient("order not found", "审批失败"));
    }
}
