package com.aicabinet.trade.config;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.RequestCorrelation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    /**
     * 2026-11-09 实证：§7.6 建档因厂商「商品名称已存在」失败，运营只看到 500「系统繁忙」。
     * §7.4 明写厂商 msg 可直接展示 ⇒ 必须 409 + 原文。
     */
    @Test
    void handleJiangyiRestock_businessRejectIsConflictWithVendorMsg() {
        ResponseEntity<ApiResponse<Void>> res = handler.handleJiangyiRestock(
                new com.aicabinet.trade.client.JiangyiRestockException(
                        "productCreate", 503, "商品名称已存在"));

        assertEquals(409, res.getStatusCode().value());
        ApiResponse<Void> body = res.getBody();
        assertNotNull(body);
        assertEquals("将邑：商品名称已存在", body.message());
    }

    /** 上游凭据/权限失效不是调用方数据错，落 502 而不是 409（避免运营误以为改数据就能过）。 */
    @Test
    void handleJiangyiRestock_authFailureIsBadGateway() {
        ResponseEntity<ApiResponse<Void>> res = handler.handleJiangyiRestock(
                new com.aicabinet.trade.client.JiangyiRestockException(
                        "productCreate", 401, "token 无效"));

        assertEquals(502, res.getStatusCode().value());
    }

    @Test
    void handleGeneric_includesTraceIdInBodyAndHeader() {
        MDC.put(RequestCorrelation.TRACE_ID, "abcdef0123456789trace");
        MDC.put(RequestCorrelation.SESSION_ID, "sess-1");

        ResponseEntity<ApiResponse<Void>> res =
                handler.handleGeneric(new RuntimeException("boom"));

        assertEquals(500, res.getStatusCode().value());
        assertEquals("abcdef0123456789trace", res.getHeaders().getFirst(GlobalExceptionHandler.TRACE_HEADER));
        ApiResponse<Void> body = res.getBody();
        assertNotNull(body);
        assertTrue(body.message().contains("追踪号 abcdef012345"));
        assertTrue(body.message().startsWith(ApiMessages.INTERNAL_ERROR));
    }

    @Test
    void handleGeneric_withoutTrace_keepsPlainMessage() {
        ResponseEntity<ApiResponse<Void>> res =
                handler.handleGeneric(new RuntimeException("boom"));

        ApiResponse<Void> body = res.getBody();
        assertNotNull(body);
        assertEquals(ApiMessages.INTERNAL_ERROR, body.message());
        assertTrue(res.getHeaders().get(GlobalExceptionHandler.TRACE_HEADER) == null
                || res.getHeaders().get(GlobalExceptionHandler.TRACE_HEADER).isEmpty());
    }

    /** UAT §7.17 ②：钱包只读事务里的 INSERT 失败时，MyBatis 原始报文曾整段回给客户端。 */
    @Test
    void handleResponseStatus_serverErrorWithSqlDetail_isNotEchoedToClient() {
        String raw = "### The error may exist in com/aicabinet/trade/mapper/WalletAccountMapper.java\n"
                + "### SQL: INSERT INTO wallet_account (domain, owner_id) VALUES (?, ?)\n"
                + "### Cause: org.postgresql.util.PSQLException: ERROR: cannot execute INSERT"
                + " in a read-only transaction; SQL state [25006]";
        ResponseEntity<ApiResponse<Void>> res = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, raw));

        assertEquals(500, res.getStatusCode().value());
        ApiResponse<Void> body = res.getBody();
        assertNotNull(body);
        assertEquals(ApiMessages.INTERNAL_ERROR, body.message());
    }

    /** 净化只针对内部诊断；运营需要看到的业务 5xx 原因必须原样保留。 */
    @Test
    void handleResponseStatus_serverErrorWithBusinessCopy_isPreserved() {
        ResponseEntity<ApiResponse<Void>> res = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "微信退款失败：商户配置有误"));

        ApiResponse<Void> body = res.getBody();
        assertNotNull(body);
        assertEquals("微信退款失败：商户配置有误", body.message());
    }

    @Test
    void handleResponseStatus_clientError_isNeverSanitized() {
        ResponseEntity<ApiResponse<Void>> res = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该商户钱包"));

        ApiResponse<Void> body = res.getBody();
        assertNotNull(body);
        assertEquals("无权查看该商户钱包", body.message());
    }

    @Test
    void handleDataIntegrityViolation_mapsTo409_andHidesSqlDetail() {
        MDC.put(RequestCorrelation.TRACE_ID, "fedcba9876543210trace");
        var ex = new org.springframework.dao.DataIntegrityViolationException(
                "### Error updating database. Cause: PSQLException",
                new java.sql.SQLException("violates check constraint \"chk_wh_transfer_loss\""));

        var res = handler.handleDataIntegrityViolation(ex);

        assertEquals(HttpStatus.CONFLICT.value(), res.getStatusCode().value());
        assertEquals("fedcba9876543210trace", res.getHeaders().getFirst(GlobalExceptionHandler.TRACE_HEADER));
        var body = res.getBody();
        assertNotNull(body);
        assertTrue(body.message().startsWith("数据校验未通过"), "客户端只拿可读话术");
        assertTrue(!body.message().contains("chk_wh_transfer_loss"), "约束名不得回落客户端");
    }

    @Test
    void handleResponseStatus_wrappingIntegrityViolation_mapsTo409() {        var integrity = new org.springframework.dao.DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"uk_merchant_withdraw_request_no\"");
        var ex = new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR, "wallet", integrity);

        var res = handler.handleResponseStatus(ex);

        assertEquals(HttpStatus.CONFLICT.value(), res.getStatusCode().value(),
                "锁包装器把 DB 完整性异常包成 500 时，仍应回到全局 409 口径");
        assertNotNull(res.getBody());
        assertTrue(res.getBody().message().startsWith("数据校验未通过"));
        assertTrue(!res.getBody().message().contains("uk_merchant_withdraw_request_no"),
                "约束名不得回落客户端");
    }

    @Test
    void handleMissingHeader_mapsTo400_notFiveHundred() throws Exception {
        var method = GlobalExceptionHandler.class.getDeclaredMethod(
                "handleMissingHeader", org.springframework.web.bind.MissingRequestHeaderException.class);
        var ex = new org.springframework.web.bind.MissingRequestHeaderException(
                "Wechatpay-Timestamp", new org.springframework.core.MethodParameter(method, 0));

        var res = handler.handleMissingHeader(ex);

        assertEquals(HttpStatus.BAD_REQUEST.value(), res.getStatusCode().value(),
                "回调少带 Wechatpay-* 头是请求不合法，不得冒 500");
        assertNotNull(res.getBody());
        assertTrue(res.getBody().message().contains("Wechatpay-Timestamp"));
    }

    /**
     * 2026-12-08 支付宝 IDE 真测定性：IDE 模拟器对非 2xx 响应走 fail 回调（状态码与
     * body 双双丢失）⇒ 412/409/429 业务驳回全被客户端误报「网络不通」。mp 兼容模式
     * （请求带 X-Error-Mode: 200-json）下业务驳回包装为 HTTP 200 + body.code=原状态码。
     */
    @Test
    void withTrace_mpCompatMode_wrapsBusinessRejectsAs200KeepingBodyCode() {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.addHeader("X-Error-Mode", "200-json");
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));

        try {
            var precondition = new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "您有 1 笔待支付账单，请先补缴后再开门");
            var res412 = handler.handleResponseStatus(precondition);
            assertEquals(200, res412.getStatusCode().value(),
                    "mp 兼容模式下 412 业务驳回必须包装为 200（IDE 非 2xx 丢 body）");
            assertEquals(412, res412.getBody().code(),
                    "body.code 必须保留原状态码，客户端按 code!=0 还原真实文案");

            var tooMany = new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    ApiMessages.TOO_MANY_OPENS);
            var res429 = handler.handleResponseStatus(tooMany);
            assertEquals(200, res429.getStatusCode().value());
            assertEquals(429, res429.getBody().code());

            var forbidden = new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问");
            var res403 = handler.handleResponseStatus(forbidden);
            assertEquals(403, res403.getStatusCode().value(),
                    "403 越权语义不得包装为 200（B-04 门禁口径）");
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void withTrace_withoutErrorMode_keepsRealStatusCodes() {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            var precondition = new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "可用余额不足");
            var res = handler.handleResponseStatus(precondition);
            assertEquals(412, res.getStatusCode().value(),
                    "未带 mp 兼容头的调用方保持 412 原状态码");
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    /** 第18轮：上传缺文件/超限/Content-Type 不对是调用方问题，不得冒 500。 */
    @Test
    void handleMultipartFamily_mapsToClientErrors() {
        var missingPart = handler.handleMissingPart(
                new org.springframework.web.multipart.support.MissingServletRequestPartException("file"));
        assertEquals(400, missingPart.getStatusCode().value());
        assertTrue(missingPart.getBody().message().contains("file"));

        var tooLarge = handler.handleMaxUploadSize(
                new org.springframework.web.multipart.MaxUploadSizeExceededException(1024L));
        assertEquals(413, tooLarge.getStatusCode().value());
        assertEquals(413, tooLarge.getBody().code());

        var badMultipart = handler.handleMultipart(
                new org.springframework.web.multipart.MultipartException("bad boundary"));
        assertEquals(400, badMultipart.getStatusCode().value());
        assertTrue(!badMultipart.getBody().message().contains("bad boundary"));

        var mediaType = handler.handleMediaTypeNotSupported(
                new org.springframework.web.HttpMediaTypeNotSupportedException("text/plain"));
        assertEquals(415, mediaType.getStatusCode().value());
    }

    @Test
    void handleOptimisticLocking_mapsTo409() {
        var res = handler.handleOptimisticLocking(
                new org.springframework.dao.OptimisticLockingFailureException("row was updated"));
        assertEquals(409, res.getStatusCode().value());
        assertEquals(ApiMessages.OPTIMISTIC_LOCK_CONFLICT, res.getBody().message());
    }

    @Test
    void handleMethodNotSupported_includesAllowHeader() {
        var ex = new org.springframework.web.HttpRequestMethodNotSupportedException(
                "DELETE", java.util.List.of("GET", "POST"));
        var res = handler.handleMethodNotSupported(ex);
        assertEquals(405, res.getStatusCode().value());
        assertEquals("GET, POST", res.getHeaders().getFirst(org.springframework.http.HttpHeaders.ALLOW));
    }

    /** 4xx reason 里塞 SQL 诊断时同样净化（此前只有 5xx 净化）。 */
    @Test
    void handleResponseStatus_clientErrorWithSqlDetail_isSanitized() {
        var res = handler.handleResponseStatus(new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "### SQL: INSERT INTO t VALUES (?) duplicate key violates unique constraint uk_x"));
        assertEquals(400, res.getStatusCode().value());
        assertEquals(ApiMessages.INVALID_REQUEST, res.getBody().message());
    }

    @Test
    void handleGeneric_wrappingIntegrityViolation_mapsTo409() {
        var integrity = new org.springframework.dao.DataIntegrityViolationException("duplicate key");
        var res = handler.handleGeneric(new RuntimeException("wrap", integrity));
        assertEquals(409, res.getStatusCode().value());
    }

    @Test
    void handleBind_globalErrorMessageIsPreserved() {
        var bind = new org.springframework.validation.BindException(new Object(), "form");
        bind.reject("range", "结束日期不能早于开始日期");
        var res = handler.handleBind(bind);
        assertEquals(400, res.getStatusCode().value());
        assertEquals("结束日期不能早于开始日期", res.getBody().message());
    }

    @Test
    void handleConstraintViolation_mapsTo400WithFieldMessage() {
        jakarta.validation.ConstraintViolation<?> violation =
                org.mockito.Mockito.mock(jakarta.validation.ConstraintViolation.class);
        jakarta.validation.Path path = org.mockito.Mockito.mock(jakarta.validation.Path.class);
        org.mockito.Mockito.when(path.toString()).thenReturn("list.page");
        org.mockito.Mockito.when(violation.getPropertyPath()).thenReturn(path);
        org.mockito.Mockito.when(violation.getMessage())
                .thenReturn("must be greater than or equal to 0");
        var ex = new jakarta.validation.ConstraintViolationException(java.util.Set.of(violation));
        var res = handler.handleConstraintViolation(ex);
        assertEquals(400, res.getStatusCode().value());
        assertEquals("page不能低于0", res.getBody().message());
    }
}
