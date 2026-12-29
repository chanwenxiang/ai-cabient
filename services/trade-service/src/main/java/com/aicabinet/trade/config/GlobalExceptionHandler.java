package com.aicabinet.trade.config;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.client.JiangyiRestockException;
import com.aicabinet.trade.service.BalanceInsufficientException;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.AuditPiiMask;
import com.aicabinet.trade.support.RequestCorrelation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    public static final String TRACE_HEADER = "X-Trace-Id";

    /** 判定「这段 5xx 文本是内部诊断而非业务话术」的特征串（小写比对，W-9 含内部服务名）。 */
    private static final List<String> SERVER_DETAIL_MARKERS = List.of(
            "### the error may", "### sql:", "### cause:", "sql state [", "nested exception",
            "org.springframework", "java.sql", "mapper.java", "cause: ", "stacktrace",
            "device-service", "trade-service", "jiangyi-gateway", "com.aicabinet",
            "java.lang.", "nullpointerexception");

    /**
     * MA-037/MA-038 教训：DB 约束/完整性冲突此前直接冒成 **500「系统繁忙」**，
     * 两个真实现场是「调拨行违反 loss 约束」和「收货时 expiry_date 非空」。
     * 这类错误是**请求数据不合法**，不是服务端故障，统一映射 409 + 可读话术，
     * 原始 SQL/约束名只进日志（不回落客户端），并保留 trace 便于定位。
     */
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(
            org.springframework.dao.DataIntegrityViolationException ex) {
        String root = ex.getMostSpecificCause() != null ? ex.getMostSpecificCause().getMessage() : ex.getMessage();
        // 安全修复路1：duplicate key 等 DB Detail 带列值（Key (phone_number)=(138...)），
        // 只以脱敏形态进日志且不打堆栈——堆栈 cause message 同样带未脱敏 Detail。
        log.error("data integrity violation {} {}", RequestCorrelation.summary(), AuditPiiMask.maskText(root));
        return withTrace(ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.error(HttpStatus.CONFLICT.value(), "数据校验未通过：请检查必填项与唯一性后重试")));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleResponseStatus(ResponseStatusException ex) {
        String raw = ex.getReason() != null ? ex.getReason() : ex.getStatusCode().toString();
        if (ex.getStatusCode().is5xxServerError()) {
            // 锁包装器统一 catch (Exception e) → ResponseStatusException(500, e)，
            // 会把 DataIntegrityViolation 从全局 409 通道里“截胡”成 500。
            // 在统一出口按 cause 链还原成 409，避免逐个改几十个 wrapper。
            org.springframework.dao.DataIntegrityViolationException integrity =
                    findIntegrityViolation(ex.getCause());
            if (integrity != null) {
                return handleDataIntegrityViolation(integrity);
            }
            // 原始 reason（可能带 mapper/SQL/SQLSTATE）落日志，客户端只拿通用话术。
            // reason 先脱敏（可能拼了 duplicate key 列值）；cause 链含 DB 异常时不打堆栈，
            // 否则堆栈里的 Detail 列值绕过脱敏。
            if (findSqlException(ex.getCause()) != null) {
                log.error("response status error {} {}", RequestCorrelation.summary(), AuditPiiMask.maskText(raw));
            } else {
                log.error("response status error {} {}", RequestCorrelation.summary(), AuditPiiMask.maskText(raw), ex);
            }
            String clientMessage = looksLikeInternalDetail(raw) ? internalErrorMessage() : ApiMessages.translate(raw);
            return withTrace(ResponseEntity.status(ex.getStatusCode())
                    .body(ApiResponse.error(ex.getStatusCode().value(), clientMessage)));
        }
        // 4xx 同样净化内部诊断：第18轮实证批量/包装路径会把 SQL 约束报文塞进 400 reason，
        // 此前只有 5xx 分支净化，4xx 原样回落客户端。业务话术不受影响。
        String clientMessage = ApiMessages.sanitizeForClient(raw, ApiMessages.INVALID_REQUEST);
        return withTrace(ResponseEntity.status(ex.getStatusCode())
                .body(ApiResponse.error(ex.getStatusCode().value(), clientMessage)));
    }

    private static java.sql.SQLException findSqlException(Throwable cause) {
        Throwable current = cause;
        while (current != null) {
            if (current instanceof java.sql.SQLException sqlEx) {
                return sqlEx;
            }
            current = current.getCause();
        }
        return null;
    }

    private static org.springframework.dao.DataIntegrityViolationException findIntegrityViolation(Throwable cause) {
        Throwable current = cause;
        while (current != null) {
            if (current instanceof org.springframework.dao.DataIntegrityViolationException integrity) {
                return integrity;
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * 判定 5xx 的 reason 是不是底层原始异常报文：MyBatis 会把 mapper 名 / 原始 SQL / SQLSTATE 写进 message，
     * 这类内容不得回给客户端；业务自陈的话术（含「微信退款失败：xxx」这类运营要看的原因）原样保留。
     */
    private static boolean looksLikeInternalDetail(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return SERVER_DETAIL_MARKERS.stream().anyMatch(lower::contains);
    }

    private static String internalErrorMessage() {
        String shortTrace = RequestCorrelation.shortTraceForClient();
        return shortTrace.isEmpty()
                ? ApiMessages.INTERNAL_ERROR
                : ApiMessages.INTERNAL_ERROR + "（追踪号 " + shortTrace + "）";
    }

    /** 余额不足：与账本扣款口径一致返回 412，避免未捕获 RuntimeException 落成 500（BUG-007）。 */
    @ExceptionHandler(BalanceInsufficientException.class)
    public ResponseEntity<ApiResponse<Void>> handleBalanceInsufficient(BalanceInsufficientException ex) {
        String message = ApiMessages.translate(ex.getMessage());
        log.warn("balance insufficient {} {}", RequestCorrelation.summary(), message);
        return withTrace(ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
                .body(ApiResponse.error(HttpStatus.PRECONDITION_FAILED.value(), message)));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("bad request {} {}", RequestCorrelation.summary(), AuditPiiMask.maskText(ex.getMessage()));
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(),
                        ApiMessages.sanitizeForClient(ex.getMessage(), ApiMessages.INVALID_REQUEST))));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotReadable(HttpMessageNotReadableException ex) {
        log.warn(
                "unreadable request body {} {}",
                RequestCorrelation.summary(),
                ex.getMostSpecificCause().getMessage());
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), "请求体格式错误")));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        return validationResponse(ex.getBindingResult());
    }

    /**
     * 表单/查询串绑定校验（@ModelAttribute @Valid）抛 BindException 而非
     * MethodArgumentNotValidException，此前落通用 500。第18轮补齐，口径与 JSON 体校验一致。
     */
    @ExceptionHandler(org.springframework.validation.BindException.class)
    public ResponseEntity<ApiResponse<Void>> handleBind(org.springframework.validation.BindException ex) {
        return validationResponse(ex);
    }

    private ResponseEntity<ApiResponse<Void>> validationResponse(
            org.springframework.validation.BindingResult result) {
        // 字段错误优先；只有类级（全局）约束失败时此前只回一句泛化话术，成因丢失。
        String message = result.getFieldErrors().stream()
                .findFirst()
                .map(error -> ApiMessages.formatValidationFieldError(error.getField(), error.getDefaultMessage()))
                .orElseGet(() -> result.getGlobalErrors().stream()
                        .findFirst()
                        .map(error -> ApiMessages.sanitizeForClient(
                                error.getDefaultMessage(), "请求参数校验失败"))
                        .orElse("请求参数校验失败"));
        log.warn("validation failed {} {}", RequestCorrelation.summary(), message);
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), ApiMessages.translate(message))));
    }

    /**
     * 方法参数约束（@Validated 控制器上的 @Min/@Max 等，如分页参数）抛
     * ConstraintViolationException，此前落通用 500「系统繁忙」——参数不合法不是服务端故障。
     */
    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(
            jakarta.validation.ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .findFirst()
                .map(violation -> {
                    String path = String.valueOf(violation.getPropertyPath());
                    String field = path.substring(path.lastIndexOf('.') + 1);
                    return ApiMessages.formatValidationFieldError(field, violation.getMessage());
                })
                .orElse("请求参数校验失败");
        log.warn("constraint violation {} {}", RequestCorrelation.summary(), message);
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), ApiMessages.translate(message))));
    }

    /**
     * Spring 6.1+ 方法参数校验（无 @Validated 时 @RequestParam 上的约束）抛
     * HandlerMethodValidationException；其 reason 为英文框架文案，必须换成中文成因。
     */
    @ExceptionHandler(org.springframework.web.method.annotation.HandlerMethodValidationException.class)
    public ResponseEntity<ApiResponse<Void>> handleHandlerMethodValidation(
            org.springframework.web.method.annotation.HandlerMethodValidationException ex) {
        String message = "请求参数校验失败";
        for (var result : ex.getAllValidationResults()) {
            if (!result.getResolvableErrors().isEmpty()) {
                message = ApiMessages.formatValidationFieldError(
                        result.getMethodParameter().getParameterName(),
                        result.getResolvableErrors().get(0).getDefaultMessage());
                break;
            }
        }
        log.warn("method validation failed {} {}", RequestCorrelation.summary(), message);
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), ApiMessages.translate(message))));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        String message = "缺少参数: " + ex.getParameterName();
        log.warn("missing request parameter {} {}", RequestCorrelation.summary(), ex.getParameterName());
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), message)));
    }

    /**
     * 缺请求头同样是「请求不合法」而非服务端故障：微信/支付宝回调少了 `Wechatpay-Timestamp`
     * 这类头时会落到这里（本地重启实测：修复前 500、修复后 400），避免渠道探测刷 ERROR 日志。
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingHeader(MissingRequestHeaderException ex) {
        String message = "缺少请求头: " + ex.getHeaderName();
        log.warn("missing request header {} {}", RequestCorrelation.summary(), ex.getHeaderName());
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), message)));
    }

    /** 查询参数类型不匹配（如 userId=abc）应 400，避免落入通用 500「系统繁忙」。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String name = Objects.toString(ex.getName(), "参数");
        String message = "参数格式错误: " + name;
        log.warn(
                "argument type mismatch {} {} value={}",
                RequestCorrelation.summary(),
                name,
                ex.getValue());
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), message)));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalState(IllegalStateException ex) {
        log.warn("illegal state {} {}", RequestCorrelation.summary(), AuditPiiMask.maskText(ex.getMessage()));
        return withTrace(ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.error(HttpStatus.CONFLICT.value(),
                        ApiMessages.sanitizeForClient(ex.getMessage(), "当前状态不允许此操作，请刷新后重试"))));
    }

    /**
     * 第18轮：框架层 4xx 此前被通用 Exception 处理器截胡成 500「系统繁忙」——
     * 上传缺文件、文件超限、Content-Type 不对都是调用方问题，状态码与话术必须如实。
     * mp 证据照片上传超限是真实消费面（商户端现场凭证）。
     */
    @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingPart(
            org.springframework.web.multipart.support.MissingServletRequestPartException ex) {
        String message = "缺少上传文件: " + ex.getRequestPartName();
        log.warn("missing request part {} {}", RequestCorrelation.summary(), ex.getRequestPartName());
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), message)));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSize(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
        log.warn("upload too large {} max={}", RequestCorrelation.summary(), ex.getMaxUploadSize());
        return withTrace(ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiResponse.error(HttpStatus.PAYLOAD_TOO_LARGE.value(), "文件过大，请压缩后重试")));
    }

    @ExceptionHandler(org.springframework.web.multipart.MultipartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMultipart(
            org.springframework.web.multipart.MultipartException ex) {
        log.warn("multipart parse failed {} {}", RequestCorrelation.summary(),
                AuditPiiMask.maskText(ex.getMessage()));
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), "文件上传格式错误，请重新选择文件后重试")));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotSupported(
            HttpMediaTypeNotSupportedException ex) {
        log.warn("unsupported media type {} {}", RequestCorrelation.summary(), ex.getContentType());
        return withTrace(ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.error(HttpStatus.UNSUPPORTED_MEDIA_TYPE.value(), "不支持的请求内容类型")));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotAcceptable(
            HttpMediaTypeNotAcceptableException ex) {
        log.warn("media type not acceptable {} {}", RequestCorrelation.summary(),
                AuditPiiMask.maskText(ex.getMessage()));
        // 显式 JSON：Accept 本身不可协商时，若再走内容协商选转换器，错误体会被
        // 吞成空 body（2026-12-27 实测 Accept: text/yaml → 406 空响应）。
        return withTrace(ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(HttpStatus.NOT_ACCEPTABLE.value(), "不支持的响应格式")));
    }

    /** 缺 Cookie/矩阵变量等绑定失败（MissingServletRequestParameter/Header 已有专属处理）。 */
    @ExceptionHandler(org.springframework.web.bind.ServletRequestBindingException.class)
    public ResponseEntity<ApiResponse<Void>> handleServletRequestBinding(
            org.springframework.web.bind.ServletRequestBindingException ex) {
        log.warn("request binding failed {} {}", RequestCorrelation.summary(),
                AuditPiiMask.maskText(ex.getMessage()));
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), "请求参数不完整")));
    }

    @ExceptionHandler(org.springframework.web.bind.UnsatisfiedServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnsatisfiedParameter(
            org.springframework.web.bind.UnsatisfiedServletRequestParameterException ex) {
        log.warn("unsatisfied request parameter {} {}", RequestCorrelation.summary(),
                AuditPiiMask.maskText(ex.getMessage()));
        return withTrace(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), "请求参数不完整")));
    }

    /** 乐观锁冲突是可重试的并发冲突（409），不是服务端故障；文案与 ApiMessages 既有口径一致。 */
    @ExceptionHandler(org.springframework.dao.OptimisticLockingFailureException.class)
    public ResponseEntity<ApiResponse<Void>> handleOptimisticLocking(
            org.springframework.dao.OptimisticLockingFailureException ex) {
        log.warn("optimistic locking conflict {} {}", RequestCorrelation.summary(),
                AuditPiiMask.maskText(ex.getMessage()));
        return withTrace(ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.error(HttpStatus.CONFLICT.value(), ApiMessages.OPTIMISTIC_LOCK_CONFLICT)));
    }

    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestTimeoutException.class)
    public ResponseEntity<ApiResponse<Void>> handleAsyncTimeout(
            org.springframework.web.context.request.async.AsyncRequestTimeoutException ex) {
        log.warn("async request timeout {}", RequestCorrelation.summary());
        return withTrace(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.error(HttpStatus.SERVICE_UNAVAILABLE.value(), "请求处理超时，请稍后重试")));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException ex,
                                                              jakarta.servlet.http.HttpServletRequest request) {
        // M22（外部82条）：已下线商户接口此前落入通用无权限/不存在报文，旧版小程序
        // 无从判断是没权限还是功能退场。已知退场路径（将邑 gather 采集链、货道面）
        // 明确 410 Gone + 升级指引；其余未知路径仍 404。
        String uri = request == null ? "" : String.valueOf(request.getRequestURI());
        if (isRetiredMerchantPath(uri)) {
            return withTrace(ResponseEntity.status(HttpStatus.GONE)
                    .body(ApiResponse.error(HttpStatus.GONE.value(),
                            "该接口已下线，请升级小程序后使用新入口")));
        }
        return withTrace(ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(HttpStatus.NOT_FOUND.value(), "资源不存在")));
    }

    /** 已退场的商户端路径族（gather 采集链仅 status 兼容入口保留、货道写面已摘除）。 */
    static boolean isRetiredMerchantPath(String uri) {
        if (uri == null) {
            return false;
        }
        return uri.matches(".*/api/v2/merchant/devices/[^/]+/jiangyi/gather/(?!status$).*")
                || uri.matches(".*/api/v2/merchant/devices/[^/]+/slots(/.*)?$")
                || uri.matches(".*/api/v2/merchant/slots(/.*)?$");
    }

    /** OBS-026：不支持的 HTTP 方法应返回 405，避免落入通用 500「系统繁忙」。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        String method = Objects.toString(ex.getMethod(), "UNKNOWN");
        log.warn("method not allowed {} {} {}", RequestCorrelation.summary(), method, ex.getMessage());
        // RFC 9110：405 必须带 Allow 头列出可用方法，此前丢弃，调用方无从自纠。
        var builder = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON);
        if (ex.getSupportedHttpMethods() != null && !ex.getSupportedHttpMethods().isEmpty()) {
            builder.header(HttpHeaders.ALLOW, ex.getSupportedHttpMethods().stream()
                    .map(org.springframework.http.HttpMethod::name)
                    .collect(java.util.stream.Collectors.joining(", ")));
        }
        return withTrace(builder
                .body(ApiResponse.error(HttpStatus.METHOD_NOT_ALLOWED.value(), "不支持的请求方法: " + method)));
    }

    /**
     * 将邑第七章业务失败（envelope.status != 200）：文档 §7.4 明写「msg 为可直接展示给用户的
     * 原因」，所以必须原样透出，不能落进通用 500「系统繁忙」。
     * 2026-11-09 实证：§7.6 建档因厂商「商品名称已存在」失败，运营侧只看到「系统繁忙」。
     * 401/403 视为上游凭据/权限问题（不是调用方数据错）→ 502；429 原样；其余 → 409。
     */
    @ExceptionHandler(JiangyiRestockException.class)
    public ResponseEntity<ApiResponse<Void>> handleJiangyiRestock(JiangyiRestockException ex) {
        HttpStatus status = switch (ex.status()) {
            case 401, 403 -> HttpStatus.BAD_GATEWAY;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            default -> HttpStatus.CONFLICT;
        };
        String msg = ex.vendorMsg() == null || ex.vendorMsg().isBlank() ? "将邑接口调用失败" : ex.vendorMsg();
        log.warn("jiangyi restock rejected {} vendorStatus={} msg={}",
                RequestCorrelation.summary(), ex.status(), msg);
        return withTrace(ResponseEntity.status(status)
                .body(ApiResponse.error(status.value(), "将邑：" + msg)));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneric(Exception ex) {
        // 被普通 RuntimeException 包装的完整性冲突同样还原 409（与 ResponseStatus 包装同口径，
        // 此前只有后者还原，前者落 500）。
        org.springframework.dao.DataIntegrityViolationException integrity =
                findIntegrityViolation(ex.getCause());
        if (integrity != null) {
            return handleDataIntegrityViolation(integrity);
        }
        // S-P2-2：通用 500 必须带 traceId/sessionId，便于对照网关与日志。
        // cause 链含 DB 异常（如 MyBatis 包装的 PSQLException）时只记脱敏报文不打堆栈，
        // 防 duplicate key 列值经堆栈进日志（安全修复路1）。
        java.sql.SQLException sqlEx = findSqlException(ex);
        if (sqlEx != null) {
            log.error("unhandled db error {} sqlState={} {}",
                    RequestCorrelation.summary(), sqlEx.getSQLState(),
                    AuditPiiMask.maskText(sqlEx.getMessage()));
        } else {
            log.error("unhandled error {}", RequestCorrelation.summary(), ex);
        }
        return withTrace(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, internalErrorMessage())));
    }

    private static ResponseEntity<ApiResponse<Void>> withTrace(ResponseEntity<ApiResponse<Void>> response) {
        String traceId = RequestCorrelation.traceId();
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(response.getHeaders());
        if (!"-".equals(traceId)) {
            headers.set(TRACE_HEADER, traceId);
        }
        // X-Error-Mode: 200-json —— mp 客户端兼容模式（2026-12-08 支付宝 IDE 真测定性：
        // IDE 模拟器对非 2xx 响应走 fail 回调，状态码与 body 双双丢失 ⇒ 412/409/429 等
        // 业务驳回全部被客户端误报成「网络不通」）。带此头的调用方（shared-uni mpRequest
        // 统一注入）业务驳回包装为 HTTP 200 + body.code=原状态码 + message，客户端在
        // success 分支按 code!=0 还原；401/403/404/5xx 语义敏感（auth/越权/路由/故障）
        // 保持真实状态码不包装。不带头的调用方（admin-vue/e2e/第三方）行为完全不变。
        Integer wrapped = mpCompatWrappedCode(response.getStatusCode());
        if (wrapped != null) {
            return new ResponseEntity<>(response.getBody(), headers, HttpStatus.OK);
        }
        return new ResponseEntity<>(response.getBody(), headers, response.getStatusCode());
    }

    /** mp 兼容模式下需要包装为 200 的业务驳回状态码；null 表示保持原状态码。 */
    private static Integer mpCompatWrappedCode(org.springframework.http.HttpStatusCode status) {
        try {
            jakarta.servlet.http.HttpServletRequest req = ((org.springframework.web.context.request.ServletRequestAttributes)
                            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes())
                    .getRequest();
            if (!"200-json".equals(req.getHeader("X-Error-Mode"))) {
                return null;
            }
        } catch (IllegalStateException | NullPointerException e) {
            return null; // 非请求上下文（测试直调等）保持原样
        }
        int code = status.value();
        // 413 同属用户可自纠的业务驳回（mp 证据照片超限），与 412/429 同口径包装（第18轮）。
        if (code == 400 || code == 409 || code == 412 || code == 413 || code == 422 || code == 429) {
            return code;
        }
        return null;
    }
}
