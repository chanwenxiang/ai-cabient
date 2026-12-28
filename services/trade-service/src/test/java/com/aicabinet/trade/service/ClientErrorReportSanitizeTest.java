package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClientErrorReportSanitizeTest {

    @Test
    void scrubsCookieOpenidBasicIdCardAndVerifyCode() {
        String out = ClientErrorReportService.sanitize(
                "cookie=abc123 openid=oXYZ Basic dXNlcjpwYXNz id 110101199001011234 code 验证码 123456",
                500);
        assertThat(out).doesNotContain("abc123", "oXYZ", "dXNlcjpwYXNz",
                "110101199001011234", "123456");
    }

    @Test
    void keepsOrdinaryErrorText() {
        assertThat(ClientErrorReportService.sanitize("TypeError: cannot read x of undefined", 500))
                .isEqualTo("TypeError: cannot read x of undefined");
    }
}
