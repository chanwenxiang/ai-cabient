package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ClientErrorReport;
import com.aicabinet.trade.mapper.ClientErrorReportMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 前端异常上报接收（契约见 packages/shared-uni/src/error-report.ts）。
 *
 * <p>无鉴权端点（异常可能发生在登录前、前端禁止带 token），因此服务端不信任任何
 * 前端自律：app/kind 白名单、events 条数上限、字段截断、二次脱敏（与前端同口径
 * scrub token/Bearer/JWT/手机号/邮箱/URL query）全部在这里再做一遍；落库按
 * (app, fingerprint) 聚合，防刷爆表。限流与 body 上限在控制器层。</p>
 */
@Service
public class ClientErrorReportService {

    private static final Logger log = LoggerFactory.getLogger(ClientErrorReportService.class);

    static final int MAX_EVENTS_PER_REPORT = 20;
    static final long MAX_COUNT_PER_EVENT = 10_000L;
    static final Duration RETENTION = Duration.ofDays(90);

    private static final Set<String> ALLOWED_APPS =
            Set.of("consumer-mp", "merchant-mp", "admin-vue");
    private static final Set<String> ALLOWED_KINDS =
            Set.of("vue", "uni-onError", "unhandledrejection", "window-error", "manual");

    private static final Pattern BEARER =
            Pattern.compile("\\bBearer\\s+[A-Za-z0-9._~+/=-]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECRET_KV = Pattern.compile(
            "\\b(token|authorization|password|passwd|secret|api[_-]?key|access[_-]?token|refresh[_-]?token)"
                    + "\\b\\s*[:=]\\s*[^\\s,;\"']+", Pattern.CASE_INSENSITIVE);
    private static final Pattern JWT =
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b");
    private static final Pattern PHONE = Pattern.compile("\\b1[3-9]\\d{9}\\b");
    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern URL_QUERY =
            Pattern.compile("(https?://[^\\s\"']+?)\\?[^\\s\"']*");

    private static final Pattern COOKIE_KV = Pattern.compile(
            "\\b(cookie|set-cookie|openid|unionid|session[_-]?id)\\b\\s*[:=]\\s*[^\\s,;\"']+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BASIC_AUTH = Pattern.compile(
            "\\bBasic\\s+[A-Za-z0-9+/=]{8,}", Pattern.CASE_INSENSITIVE);
    private static final Pattern ID_CARD = Pattern.compile("\\b[1-9]\\d{16}[0-9Xx]\\b");
    private static final Pattern BANK_CARD = Pattern.compile("\\b\\d{16,19}\\b");
    private static final Pattern VERIFY_CODE = Pattern.compile(
            "(验证码|校验码|otp|verify[_-]?code)\\s*[:：]?\\s*\\d{4,8}",
            Pattern.CASE_INSENSITIVE);

    private final ClientErrorReportMapper mapper;

    public ClientErrorReportService(ClientErrorReportMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 校验并落库一批上报，返回实际聚合的事件条数。
     * 结构不合法（schemaVersion/app/events）抛 400；单条事件不合法只跳过该条，
     * 不让一条脏数据毒化整批（前端有限重试后丢弃，整批拒绝等于全丢）。
     */
    @Transactional
    public int ingest(JsonNode payload, Instant receivedAt) {
        if (payload == null || !payload.isObject()
                || payload.path("schemaVersion").asInt(-1) != 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "schemaVersion 不支持");
        }
        String app = text(payload, "app", 32);
        if (app == null || !ALLOWED_APPS.contains(app)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "app 不在白名单");
        }
        JsonNode events = payload.path("events");
        if (!events.isArray() || events.isEmpty() || events.size() > MAX_EVENTS_PER_REPORT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "events 条数须在 1.." + MAX_EVENTS_PER_REPORT);
        }
        String release = sanitize(text(payload, "release", 64), 64);
        int accepted = 0;
        for (JsonNode event : events) {
            ClientErrorReport row = toRow(app, release, event, receivedAt);
            if (row == null) {
                continue;
            }
            mapper.upsertAggregate(row);
            accepted++;
        }
        if (accepted == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "events 全部不合法");
        }
        log.debug("client-error report accepted app={} events={}", app, accepted);
        return accepted;
    }

    /** 保留期清理，返回删除行数。 */
    public int purgeExpired(Instant now) {
        return mapper.deleteLastSeenBefore(now.minus(RETENTION));
    }

    private ClientErrorReport toRow(String app, String release, JsonNode event, Instant receivedAt) {
        if (event == null || !event.isObject()) {
            return null;
        }
        String kind = text(event, "kind", 32);
        String fingerprint = text(event, "fingerprint", 64);
        String message = text(event, "message", 500);
        if (kind == null || !ALLOWED_KINDS.contains(kind)
                || fingerprint == null || fingerprint.isBlank()
                || message == null || message.isBlank()) {
            return null;
        }
        long count = event.path("count").asLong(1L);
        if (count < 1) {
            count = 1;
        }
        if (count > MAX_COUNT_PER_EVENT) {
            count = MAX_COUNT_PER_EVENT;
        }
        Instant occurredAt = parseInstant(text(event, "occurredAt", 40));
        // 客户端时钟不可信：未来时间钳到接收时刻；早于保留窗的旧样本也钳到接收时刻，
        // 否则刚落库就被 90 天清理删掉、或旧事件重放把 first_seen 拉回远古。
        Instant seenAt = occurredAt != null && occurredAt.isBefore(receivedAt)
                && occurredAt.isAfter(receivedAt.minus(RETENTION))
                ? occurredAt : receivedAt;
        ClientErrorReport row = new ClientErrorReport();
        row.setApp(app);
        row.setFingerprint(fingerprint.trim());
        row.setKind(kind);
        row.setName(sanitize(text(event, "name", 100), 100));
        if (row.getName() == null || row.getName().isBlank()) {
            row.setName("Error");
        }
        row.setMessage(sanitize(message, 500));
        row.setStackSample(sanitize(text(event, "stack", 4000), 4000));
        row.setRoute(sanitizeRoute(text(event, "route", 200)));
        row.setInfo(sanitize(text(event, "info", 200), 200));
        row.setRelease(release);
        row.setTotalCount(count);
        row.setFirstSeenAt(seenAt);
        row.setLastSeenAt(seenAt);
        return row;
    }

    private static String text(JsonNode node, String field, int maxLen) {
        JsonNode value = node.path(field);
        if (!value.isTextual()) {
            return null;
        }
        String s = value.asText();
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    private static Instant parseInstant(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** 二次脱敏（与前端 sanitizeErrorText 同口径）：宁可多 scrub，不把凭证落库。
     *  public 供 CspReportController 复用同一脱敏口径，避免两处 scrub 规则漂移。 */
    public static String sanitize(String input, int maxLen) {
        if (input == null) {
            return null;
        }
        String s = BEARER.matcher(input).replaceAll("Bearer [redacted]");
        s = SECRET_KV.matcher(s).replaceAll("$1=[redacted]");
        s = JWT.matcher(s).replaceAll("[redacted-jwt]");
        s = PHONE.matcher(s).replaceAll("[redacted-phone]");
        s = EMAIL.matcher(s).replaceAll("[redacted-email]");
        s = URL_QUERY.matcher(s).replaceAll("$1?[redacted]");
        s = COOKIE_KV.matcher(s).replaceAll("$1=[redacted]");
        s = BASIC_AUTH.matcher(s).replaceAll("Basic [redacted]");
        s = ID_CARD.matcher(s).replaceAll("[redacted-id]");
        s = BANK_CARD.matcher(s).replaceAll("[redacted-card]");
        s = VERIFY_CODE.matcher(s).replaceAll("$1 [redacted]");
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    /** route 只留 path：去 query 与 hash 参数后再脱敏截断。 */
    static String sanitizeRoute(String route) {
        if (route == null || route.isBlank()) {
            return null;
        }
        String path = route.split("[?#]", 2)[0];
        return path.isBlank() ? null : sanitize(path, 200);
    }
}
