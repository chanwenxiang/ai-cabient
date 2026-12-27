package com.aicabinet.trade.config;

import org.apache.catalina.Container;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ErrorReportValve;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/**
 * 容器层错误页收敛（2026-12-27 未登录复测）：{@code /actuator%2Fhealth} 这类
 * 编码斜杠请求在连接器解析阶段就被 Tomcat 拒成 400，根本进不了 Spring，
 * 此前回的是 Tomcat 默认 HTML 错误页（带容器指纹），与全站 JSON 错误体不一致。
 *
 * <p>Spring Boot 自带的 ErrorReportValve 只挂在 Context 管线，管不到连接器层
 * 解析错误；故在本类把同类 valve 挂到 Host 管线，并改写 report 为统一 JSON
 * （只回状态码与通用话术，不回显路径/异常/版本）。正常业务错误已由
 * GlobalExceptionHandler 写好 JSON 并提交响应，本 valve 见已提交即不介入。
 *
 * <p>同时显式 {@code allowTrace=false}：网关层已拒 TRACE/CONNECT，这里是
 * 直连服务端口时的第二道（Allow 头含 TRACE 的问题已由 ApiResponseHeadersFilter
 * 剔除，三处口径一致：方法禁用、Allow 不宣称、错误体 JSON）。
 */
@Configuration
public class TomcatErrorPageConfig {

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> tomcatErrorPages() {
        return factory -> {
            factory.addConnectorCustomizers(connector -> connector.setAllowTrace(false));
            factory.addContextCustomizers(context -> {
                Container host = context.getParent();
                if (host != null) {
                    host.getPipeline().addValve(new JsonErrorReportValve());
                }
            });
        };
    }

    /** 通用话术：只按状态码分档，绝不回显请求路径或异常细节。 */
    static String errorBody(int status) {
        String message = switch (status) {
            case 400 -> "bad request";
            case 404 -> "not found";
            case 405 -> "method not allowed";
            default -> status >= 500 ? "internal error" : "error";
        };
        return "{\"code\":" + status + ",\"message\":\"" + message + "\"}";
    }

    static final class JsonErrorReportValve extends ErrorReportValve {

        JsonErrorReportValve() {
            setShowReport(false);
            setShowServerInfo(false);
        }

        @Override
        protected void report(Request request, Response response, Throwable throwable) {
            if (response.isCommitted() || response.getStatus() < 400) {
                return;
            }
            try {
                response.setContentType("application/json");
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                PrintWriter writer = response.getWriter();
                writer.write(errorBody(response.getStatus()));
                writer.flush();
            } catch (Exception ignored) {
                // 写不出 JSON 时保持空体：宁可无体，也不再回落 Tomcat 默认 HTML 指纹页
            }
        }
    }
}
