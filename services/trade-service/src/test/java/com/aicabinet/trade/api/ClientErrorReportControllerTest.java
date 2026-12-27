package com.aicabinet.trade.api;

import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.service.ClientErrorReportService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 前端异常上报：限流键取真实客户端 IP（可信反代后 X-Real-IP），不全站共用网关配额。 */
@ExtendWith(MockitoExtension.class)
class ClientErrorReportControllerTest {

    @Mock private ClientErrorReportService service;
    @Mock private ApiRateLimitService rateLimitService;

    private ClientErrorReportController controller() {
        return new ClientErrorReportController(service, rateLimitService, new ObjectMapper());
    }

    private MockHttpServletRequest request(String remoteAddr, String realIp) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr(remoteAddr);
        if (realIp != null) {
            req.addHeader("X-Real-IP", realIp);
        }
        req.setContent("{\"app\":\"consumer-mp\",\"events\":[]}"
                .getBytes(StandardCharsets.UTF_8));
        return req;
    }

    @Test
    void rateLimitKey_usesRealIpBehindTrustedProxy_ignoresForgedFromPublicPeer() throws Exception {
        when(service.ingest(any(), any())).thenReturn(0);
        // 经网关：直连对端为私网反代，取网关覆写的 X-Real-IP
        controller().report(request("172.18.0.5", "203.0.113.9"));
        verify(rateLimitService).assertIpAllowed(
                "client_error:consumer-mp", "203.0.113.9",
                ClientErrorReportController.MAX_REPORTS_PER_MINUTE, "上报过于频繁");
        // 直连公网伪造 X-Real-IP 不采信，仍按直连地址限流
        controller().report(request("198.51.100.7", "203.0.113.9"));
        verify(rateLimitService).assertIpAllowed(
                "client_error:consumer-mp", "198.51.100.7",
                ClientErrorReportController.MAX_REPORTS_PER_MINUTE, "上报过于频繁");
    }
}
