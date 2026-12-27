package com.aicabinet.trade.config;

import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 容器层错误页钉死（2026-12-27）：编码斜杠等连接器层 400 必须回统一 JSON，
 * 不得回 Tomcat 默认 HTML 指纹页；已提交的业务响应不得被 valve 改写。
 */
class TomcatErrorPageConfigTest {

    @Test
    void errorBody_genericJsonWithoutFingerprint() {
        assertEquals("{\"code\":400,\"message\":\"bad request\"}",
                TomcatErrorPageConfig.errorBody(400));
        assertEquals("{\"code\":404,\"message\":\"not found\"}",
                TomcatErrorPageConfig.errorBody(404));
        assertEquals("{\"code\":405,\"message\":\"method not allowed\"}",
                TomcatErrorPageConfig.errorBody(405));
        assertFalse(TomcatErrorPageConfig.errorBody(500).toLowerCase().contains("tomcat"));
    }

    @Test
    void valve_writesJsonForConnectorLevel400() throws Exception {
        TomcatErrorPageConfig.JsonErrorReportValve valve =
                new TomcatErrorPageConfig.JsonErrorReportValve();
        Response response = mock(Response.class);
        StringWriter body = new StringWriter();
        when(response.isCommitted()).thenReturn(false);
        when(response.getStatus()).thenReturn(400);
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        valve.report(mock(Request.class), response, null);

        verify(response).setContentType("application/json");
        assertEquals("{\"code\":400,\"message\":\"bad request\"}", body.toString());
    }

    @Test
    void valve_doesNotTouchCommittedResponse() throws Exception {
        TomcatErrorPageConfig.JsonErrorReportValve valve =
                new TomcatErrorPageConfig.JsonErrorReportValve();
        Response response = mock(Response.class);
        when(response.isCommitted()).thenReturn(true);

        valve.report(mock(Request.class), response, null);

        verify(response, never()).getWriter();
    }
}
