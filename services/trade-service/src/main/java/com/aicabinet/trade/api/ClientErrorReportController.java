package com.aicabinet.trade.api;

import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.service.ClientErrorReportService;
import com.aicabinet.trade.util.ClientIpResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 前端异常上报端点（契约见 packages/shared-uni/src/error-report.ts）。
 *
 * <p>路径刻意不在 /api/v2/** 下：AuthInterceptor 只覆盖 v2，本端点天然免登录
 * （异常可能发生在登录前，前端禁止带 token）。防滥用靠三层：body 64KB 硬上限
 * （流式读、超限即 413，不把整包读进内存）、IP+app 分钟限流、service 层
 * 白名单/截断/二次脱敏/聚合落库。</p>
 *
 * <p>来源 IP 走 {@link ClientIpResolver}：直连对端为可信私网反代时采信网关
 * 覆写的 X-Real-IP（真实客户端），直连公网忽略伪造头（不解析可自填的
 * X-Forwarded-For）。此前只取直连地址，经网关时恒为网关 IP，限流退化为
 * 全站共享配额，单个来源刷满即可让全站异常上报被 429 打盲。</p>
 */
@RestController
public class ClientErrorReportController {

    static final int MAX_BODY_BYTES = 64 * 1024;
    /** 每 IP+app 每分钟批次数上限（正常前端约 4 批/分钟）。 */
    static final int MAX_REPORTS_PER_MINUTE = 30;

    private final ClientErrorReportService service;
    private final ApiRateLimitService rateLimitService;
    private final ObjectMapper objectMapper;

    public ClientErrorReportController(ClientErrorReportService service,
                                       ApiRateLimitService rateLimitService,
                                       ObjectMapper objectMapper) {
        this.service = service;
        this.rateLimitService = rateLimitService;
        this.objectMapper = objectMapper;
    }

    // authz: pre-auth —— 前端异常上报刻意免登录（含登录前异常，禁止带 token）；非 /api/v2 天然不过 AuthInterceptor，
    // 防滥用靠 64KB body 硬上限 + IP+app 分钟限流 + service 白名单/截断/二次脱敏/聚合落库。
    @PostMapping(value = "/api/client-errors", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> report(HttpServletRequest request) throws IOException {
        byte[] body = readBodyCapped(request);
        JsonNode payload;
        try {
            payload = objectMapper.readTree(body);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "body 不是合法 JSON");
        }
        String app = payload.path("app").asText("");
        // app 先做字符集收敛再进限流 key，防任意字符串污染 Redis key 空间；
        // 白名单判定在 service 层，这里只保证 key 安全。
        String appKey = app.replaceAll("[^A-Za-z0-9_-]", "");
        if (appKey.length() > 32) {
            appKey = appKey.substring(0, 32);
        }
        rateLimitService.assertIpAllowed("client_error:" + appKey,
                ClientIpResolver.resolve(request), MAX_REPORTS_PER_MINUTE, "上报过于频繁");
        int accepted = service.ingest(payload, Instant.now());
        return ResponseEntity.ok(Map.of("accepted", accepted));
    }

    /** 流式读 body 并硬限 64KB：Content-Length 可伪造，以实际读到字节为准。 */
    private byte[] readBodyCapped(HttpServletRequest request) throws IOException {
        try (InputStream in = request.getInputStream()) {
            byte[] buf = in.readNBytes(MAX_BODY_BYTES + 1);
            if (buf.length > MAX_BODY_BYTES) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                        "body 超过 64KB 上限");
            }
            return buf;
        }
    }
}
