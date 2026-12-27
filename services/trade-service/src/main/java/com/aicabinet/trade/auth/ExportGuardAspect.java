package com.aicabinet.trade.auth;

import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.ApiRateLimitService;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;

/**
 * 安全路2：导出统一守卫——所有 api 包内返回 ResponseEntity 的 export / Export 端点
 * 一律（1）按操作人限流（2）CSV 交付行数封顶 {@link #MAX_EXPORT_ROWS} 并以响应头明示
 * 截断（3）审计留痕：谁（operatorId）/何时（at）/行数（rows）/筛选（filter，敏感参数脱敏）。
 *
 * <p>此前仅 sessions/orders 两个导出有审计、无一有限流，黑名单等导出无行数上限；
 * 逐端点补齐易漏新端点，故收口到切面：新增导出端点只要命名含 export 即自动纳管
 * （与 check-export-perm-pairing 门禁的识别口径一致）。
 *
 * <p>审计写失败则整单失败（fail-closed）：宁可导不出，不可无痕拖数据。
 * xlsx 等非 CSV 导出无法按行计数，记 rows=-1 与字节数，行数上限由其业务口径自理
 * （如月结单按 closeId 单张）。
 */
@Aspect
@Component
@Order(90)
public class ExportGuardAspect {

    public static final int MAX_EXPORT_ROWS = 5000;
    public static final String HEADER_EXPORT_ROWS = "X-Export-Rows";
    public static final String HEADER_EXPORT_TRUNCATED = "X-Export-Truncated";

    private static final Set<String> SENSITIVE_PARAMS = Set.of(
            "phone", "phonenumber", "q", "keyword", "name", "token", "password", "captchaid", "captchacode");

    /** 参数名含这些子串即敏感（contactPhone/alertContactEmail/merchantName/taxNo 等此前漏判，
     *  明文进审计 filter）。单号/日期/状态类参数名不含这些子串，留痕不受影响。 */
    private static final java.util.List<String> SENSITIVE_PARAM_PARTS = java.util.List.of(
            "phone", "mobile", "email", "name", "address", "tax", "idcard", "id_card",
            "account", "openid", "open_id", "union", "contact", "keyword", "search",
            "query", "remark", "token", "password", "secret", "webhook", "receiver", "license");

    /** 值形态兜底：参数名不敏感但值本身是 PII（或 URL 编码后是 PII）也整值抹掉。
     *  只判联系方式/证件形态，不判纯长数字——单号/商户号等勾稽标识留痕保留。 */
    private static final java.util.regex.Pattern PII_VALUE = java.util.regex.Pattern.compile(
            "(?<!\\d)(?:\\+?86[ -]?)?1[3-9]\\d(?:[ -]?\\d{4}){2}(?!\\d)"
                    + "|(?<!\\d)0\\d{2,3}[- ]\\d{7,8}(?!\\d)"
                    + "|(?<!\\d)(?:\\d{4}[ -]){3}\\d{4}(?:[ -]\\d{1,3})?(?!\\d)"
                    + "|(?<!\\d)\\d{17}[\\dXx](?![\\dXx])"
                    + "|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"
                    + "|(?<![0-9A-Za-z])(?=[0-9A-HJ-NPQRTUWXYa-hj-npqrtuwxy]*[A-HJ-NPQRTUWXYa-hj-npqrtuwxy])"
                    + "[0-9][0-9A-HJ-NPQRTUWXYa-hj-npqrtuwxy]{17}(?![0-9A-Za-z])");

    private final ApiRateLimitService rateLimitService;
    private final AdminAuditService auditService;

    public ExportGuardAspect(ApiRateLimitService rateLimitService, AdminAuditService auditService) {
        this.rateLimitService = rateLimitService;
        this.auditService = auditService;
    }

    @Around("execution(public org.springframework.http.ResponseEntity com.aicabinet.trade.api..*.*export*(..))"
            + " || execution(public org.springframework.http.ResponseEntity com.aicabinet.trade.api..*.*Export*(..))")
    public Object guard(ProceedingJoinPoint joinPoint) throws Throwable {
        HttpServletRequest request = currentRequest();
        Long operatorId = operatorId(request);
        rateLimitService.assertExportAllowed(operatorId);
        Object result = joinPoint.proceed();
        if (!(result instanceof ResponseEntity<?> entity) || !(entity.getBody() instanceof byte[] body)) {
            return result;
        }
        String endpoint = endpointName(joinPoint, request);
        boolean csv = isCsv(entity);
        CsvCap capped = csv ? capCsv(body) : new CsvCap(body, -1, false);
        auditService.appendLogIndependent(operatorId, "EXPORT", csv ? "EXPORT_CSV" : "EXPORT_FILE",
                endpoint,
                "rows=" + capped.rows() + ",truncated=" + capped.truncated()
                        + ",bytes=" + capped.body().length
                        + ",at=" + Instant.now()
                        + ",filter=" + sanitizeFilter(request));
        return ResponseEntity.status(entity.getStatusCode())
                .headers(headers -> {
                    headers.addAll(entity.getHeaders());
                    headers.set(HEADER_EXPORT_ROWS, String.valueOf(capped.rows()));
                    headers.set(HEADER_EXPORT_TRUNCATED, String.valueOf(capped.truncated()));
                })
                .body(capped.body());
    }

    record CsvCap(byte[] body, int rows, boolean truncated) {
    }

    /**
     * CSV 行数封顶：保留表头 + 前 {@link #MAX_EXPORT_ROWS} 条记录；未超限原样返回。
     *
     * <p>第15轮：按 CSV 记录而非物理行计数——CsvCells 会把含换行的字段引号包裹，
     * 旧 split("\\n") 把引号内换行当新行：行数虚高、截断判定失真，且切点可能落在
     * 引号字段中间把文件切坏。记录边界 = 引号外换行（"" 为转义引号）。
     */
    static CsvCap capCsv(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        if (text.isEmpty()) {
            return new CsvCap(body, 0, false);
        }
        java.util.List<Integer> recordEnds = new java.util.ArrayList<>();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                if (inQuotes && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (c == '\n' && !inQuotes) {
                recordEnds.add(i + 1);
            }
        }
        int records = recordEnds.size();
        if (records == 0 || recordEnds.get(records - 1) < text.length()) {
            records++;
        }
        int rows = Math.max(records - 1, 0);
        if (rows <= MAX_EXPORT_ROWS) {
            return new CsvCap(body, rows, false);
        }
        int cut = recordEnds.get(MAX_EXPORT_ROWS);
        return new CsvCap(text.substring(0, cut).getBytes(StandardCharsets.UTF_8),
                MAX_EXPORT_ROWS, true);
    }

    /** 筛选留痕：保留参数名与非敏感值，手机号/关键词等脱敏，避免审计表反成 PII 副本。 */
    static String sanitizeFilter(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String query = request.getQueryString();
        if (query == null || query.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq > 0 ? pair.substring(0, eq) : pair;
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            String value = eq > 0 ? pair.substring(eq + 1) : "";
            if (isSensitiveParam(key, value)) {
                sb.append(key).append("=***");
            } else {
                sb.append(pair);
            }
        }
        String out = sb.toString();
        return out.length() > 300 ? out.substring(0, 300) : out;
    }

    private static boolean isSensitiveParam(String key, String value) {
        String k = urlDecode(key).toLowerCase(java.util.Locale.ROOT);
        if (SENSITIVE_PARAMS.contains(k)
                || SENSITIVE_PARAM_PARTS.stream().anyMatch(k::contains)) {
            return true;
        }
        return PII_VALUE.matcher(urlDecode(value)).find();
    }

    /** query 串是 URL 编码形态：%31%33%38… 编码后的手机号按原文判不出，先解码再判。 */
    private static String urlDecode(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        try {
            return java.net.URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    private static boolean isCsv(ResponseEntity<?> entity) {
        var contentType = entity.getHeaders().getContentType();
        return contentType != null && "text".equals(contentType.getType())
                && "csv".equals(contentType.getSubtype());
    }

    private static String endpointName(ProceedingJoinPoint joinPoint, HttpServletRequest request) {
        String method = joinPoint.getSignature() instanceof MethodSignature signature
                ? signature.getMethod().getName()
                : joinPoint.getSignature().getName();
        String uri = request == null ? "" : request.getRequestURI();
        String endpoint = method + " " + uri;
        // 审计 target_id 列宽 VARCHAR(64)（V6）：此前截到 128 仍超列宽，
        // 补货明细导出端点串长 73 ⇒ 审计插入 value too long、fail-closed 整单 500
        // （销售汇总端点串长 57 未爆）。AdminAuditService 亦按列宽截断兜底。
        return endpoint.length() > 64 ? endpoint.substring(0, 64) : endpoint;
    }

    private static Long operatorId(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object userId = request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return userId instanceof Long id ? id : null;
    }

    private static HttpServletRequest currentRequest() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes servletAttrs)) {
            return null;
        }
        return servletAttrs.getRequest();
    }
}
