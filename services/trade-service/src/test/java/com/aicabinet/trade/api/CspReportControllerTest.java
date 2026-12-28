package com.aicabinet.trade.api;

import com.aicabinet.trade.service.ApiRateLimitService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/** CSP 违规上报：恒 204、畸形/超限丢弃不报错、限流透传。 */
@ExtendWith(MockitoExtension.class)
class CspReportControllerTest {

    @Mock private ApiRateLimitService rateLimitService;

    private CspReportController controller() {
        return new CspReportController(rateLimitService, new ObjectMapper());
    }

    private MockHttpServletRequest request(String body) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("203.0.113.9");
        req.setContent(body.getBytes(StandardCharsets.UTF_8));
        return req;
    }

    @Test
    void legacyReportUriShape_accepted204() {
        String body = """
                {"csp-report":{"document-uri":"https://cabinet.example/admin/",
                 "violated-directive":"script-src 'self'",
                 "effective-directive":"script-src",
                 "blocked-uri":"https://evil.example/x.js?token=abc",
                 "source-file":"https://cabinet.example/admin/assets/index.js",
                 "line-number":12}}
                """;
        assertEquals(HttpStatus.NO_CONTENT, controller().report(request(body)).getStatusCode());
        verify(rateLimitService).assertIpAllowed(
                anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    void reportingApiShape_accepted204() {
        String body = """
                [{"type":"csp-violation","body":{
                  "documentURL":"https://cabinet.example/o/dev1",
                  "effectiveDirective":"img-src",
                  "blockedURL":"http://img.example/a.png",
                  "sourceFile":"","lineNumber":0}}]
                """;
        assertEquals(HttpStatus.NO_CONTENT, controller().report(request(body)).getStatusCode());
    }

    @Test
    void malformedOrOversize_still204() {
        assertEquals(HttpStatus.NO_CONTENT,
                controller().report(request("not json")).getStatusCode());
        assertEquals(HttpStatus.NO_CONTENT,
                controller().report(request("")).getStatusCode());
        String oversize = "x".repeat(CspReportController.MAX_BODY_BYTES + 1);
        assertEquals(HttpStatus.NO_CONTENT,
                controller().report(request(oversize)).getStatusCode());
    }

    @Test
    void rateLimitKey_usesRealIpBehindTrustedProxy_ignoresForgedFromPublicPeer() {
        // 经网关：直连对端为私网反代，限流键取网关覆写的 X-Real-IP（真实客户端），
        // 不再全站共用网关 IP 配额
        MockHttpServletRequest viaGateway = request("{}");
        viaGateway.setRemoteAddr("172.18.0.5");
        viaGateway.addHeader("X-Real-IP", "203.0.113.9");
        controller().report(viaGateway);
        verify(rateLimitService).assertIpAllowed(
                "csp_report", "203.0.113.9", CspReportController.MAX_REPORTS_PER_MINUTE,
                "上报过于频繁");
        // 直连公网伪造 X-Real-IP 不采信，仍按直连地址限流
        MockHttpServletRequest forged = request("{}");
        forged.setRemoteAddr("198.51.100.7");
        forged.addHeader("X-Real-IP", "203.0.113.9");
        controller().report(forged);
        verify(rateLimitService).assertIpAllowed(
                "csp_report", "198.51.100.7", CspReportController.MAX_REPORTS_PER_MINUTE,
                "上报过于频繁");
    }

    @Test
    void rateLimited_propagates429() {
        doThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "上报过于频繁"))
                .when(rateLimitService)
                .assertIpAllowed(anyString(), anyString(), anyInt(), anyString());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller().report(request("{}")));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
    }
}
