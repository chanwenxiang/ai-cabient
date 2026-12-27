package com.aicabinet.trade.api;

import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.service.ClientErrorReportService;
import com.aicabinet.trade.util.ClientIpResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * CSP 违规上报接收（宿主 nginx vhost 的 {@code report-uri /api/csp-report}，
 * 见 infra/gateway/host-nginx-cabinet.easygovm.com.conf 分阶段强制说明）。
 *
 * <p>此前策略只有 Report-Only 且无 report-uri，观察期收不到任何上报；本端点是
 * 分阶段推进的判据来源：/admin/ 已强制、其余路径 Report-Only，违规统一落到
 * trade 日志 {@code csp-report} 一行（脱敏+截断），观察无真实违规后再全量强制。
 *
 * <p>只记日志不落库：违规量不可控且无查询面需求，落库只会多一张要治理的表；
 * 日志已有 promtail 采集。恒返回 204——上报端点报错只会让浏览器静默丢弃或
 * 产生无意义重试，畸形/超限 body 同样 204 丢弃，不给探测者错误 oracle。
 *
 * <p>路径刻意不在 /api/v2/** 下（同 ClientErrorReportController）：AuthInterceptor
 * 只覆盖 v2，违规可能发生在登录前页面。防滥用靠网关 auth_ratelimit + 本层
 * 16KB body 硬上限 + IP 分钟限流。来源 IP 走 {@link ClientIpResolver}：直连对端
 * 为可信私网反代时采信网关覆写的 X-Real-IP（真实客户端），直连公网忽略伪造头
 * ——此前只取直连地址，经网关时恒为网关 IP，限流退化为全站共享配额，单个
 * 来源刷满即可让全站 CSP 上报被 429 打盲。
 */
@RestController
public class CspReportController {

    private static final Logger log = LoggerFactory.getLogger(CspReportController.class);

    static final int MAX_BODY_BYTES = 16 * 1024;
    /** 每 IP 每分钟上报上限（单页多条违规会逐条上报，正常量远低于此）。 */
    static final int MAX_REPORTS_PER_MINUTE = 120;

    private final ApiRateLimitService rateLimitService;
    private final ObjectMapper objectMapper;

    public CspReportController(ApiRateLimitService rateLimitService,
                               ObjectMapper objectMapper) {
        this.rateLimitService = rateLimitService;
        this.objectMapper = objectMapper;
    }

    // authz: pre-auth —— CSP 违规上报刻意免登录（登录前页面也会违规，浏览器上报不带 token）；
    // 非 /api/v2 天然不过 AuthInterceptor，防滥用靠网关 auth_ratelimit + 16KB body 硬上限 +
    // IP 分钟限流，只记脱敏日志不落库。
    @PostMapping(value = "/api/csp-report",
            consumes = {"application/csp-report", "application/reports+json",
                    "application/json"})
    public ResponseEntity<Void> report(HttpServletRequest request) {
        rateLimitService.assertIpAllowed("csp_report", ClientIpResolver.resolve(request),
                MAX_REPORTS_PER_MINUTE, "上报过于频繁");
        byte[] body = readBodyCapped(request);
        if (body != null && body.length > 0) {
            logViolation(body);
        }
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    /** 流式读 body 并硬限 16KB；超限/读失败返回 null（丢弃，不报错）。 */
    private byte[] readBodyCapped(HttpServletRequest request) {
        try (InputStream in = request.getInputStream()) {
            byte[] buf = in.readNBytes(MAX_BODY_BYTES + 1);
            return buf.length > MAX_BODY_BYTES ? null : buf;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 解析两种上报形态并记一行日志：
     * report-uri 旧形态 {@code {"csp-report": {document-uri, violated-directive,
     * blocked-uri, source-file, line-number}}}；Reporting API 新形态
     * {@code [{type:"csp-violation", body:{documentURL, effectiveDirective,
     * blockedURL, sourceFile, lineNumber}}]}。字段全部脱敏截断（URL query 可能带
     * token，与 ClientErrorReportService 同口径 scrub）。
     */
    private void logViolation(byte[] body) {
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (IOException e) {
            return;
        }
        if (root == null) {
            return;
        }
        if (root.isArray()) {
            for (JsonNode item : root) {
                JsonNode b = item.path("body");
                if (b.isObject()) {
                    log.warn("csp-report document={} directive={} blocked={} source={}:{}",
                            clean(b, "documentURL"), clean(b, "effectiveDirective"),
                            clean(b, "blockedURL"), clean(b, "sourceFile"),
                            b.path("lineNumber").asInt(0));
                }
            }
            return;
        }
        JsonNode r = root.path("csp-report");
        if (r.isObject()) {
            String directive = clean(r, "effective-directive");
            if (directive == null) {
                directive = clean(r, "violated-directive");
            }
            log.warn("csp-report document={} directive={} blocked={} source={}:{}",
                    clean(r, "document-uri"), directive, clean(r, "blocked-uri"),
                    clean(r, "source-file"), r.path("line-number").asInt(0));
        }
    }

    private static String clean(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual()) {
            return null;
        }
        // 去控制字符防日志注入换行伪造，再走统一脱敏截断
        String s = value.asText().replaceAll("[\\p{Cntrl}]", " ");
        return ClientErrorReportService.sanitize(s, 300);
    }
}
