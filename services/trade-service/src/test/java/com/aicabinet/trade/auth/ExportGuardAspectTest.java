package com.aicabinet.trade.auth;

import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.ApiRateLimitService;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 安全路2：导出统一守卫——行数封顶、筛选脱敏、限流与审计留痕。 */
@ExtendWith(MockitoExtension.class)
class ExportGuardAspectTest {

    private static final long OPERATOR = 100000001L;

    @Mock private ApiRateLimitService rateLimitService;
    @Mock private AdminAuditService auditService;
    @Mock private HttpServletRequest request;
    @Mock private ProceedingJoinPoint joinPoint;
    @Mock private Signature signature;

    private ExportGuardAspect aspect;
    private MockedStatic<RequestContextHolder> requestContextHolder;

    @BeforeEach
    void setUp() {
        aspect = new ExportGuardAspect(rateLimitService, auditService);
        requestContextHolder = mockStatic(RequestContextHolder.class);
        ServletRequestAttributes attrs = new ServletRequestAttributes(request);
        requestContextHolder.when(RequestContextHolder::getRequestAttributes).thenReturn(attrs);
    }

    @AfterEach
    void tearDown() {
        requestContextHolder.close();
    }

    @Test
    void capCsv_underLimit_unchanged() {
        byte[] body = "a,b\n1,2\n3,4\n".getBytes(StandardCharsets.UTF_8);
        ExportGuardAspect.CsvCap capped = ExportGuardAspect.capCsv(body);
        assertEquals(2, capped.rows());
        assertFalse(capped.truncated());
        assertEquals(body.length, capped.body().length);
    }

    @Test
    void capCsv_overLimit_truncatesToMaxRows() {
        StringBuilder sb = new StringBuilder("a\n");
        for (int i = 0; i < ExportGuardAspect.MAX_EXPORT_ROWS + 10; i++) {
            sb.append(i).append('\n');
        }
        ExportGuardAspect.CsvCap capped = ExportGuardAspect.capCsv(
                sb.toString().getBytes(StandardCharsets.UTF_8));
        assertEquals(ExportGuardAspect.MAX_EXPORT_ROWS, capped.rows());
        assertTrue(capped.truncated());
        String text = new String(capped.body(), StandardCharsets.UTF_8);
        assertEquals(ExportGuardAspect.MAX_EXPORT_ROWS + 1, text.split("\n").length);
    }

    @Test
    void sanitizeFilter_masksSensitiveParams() {
        when(request.getQueryString()).thenReturn("status=PAID&phone=13900000001&q=secret&from=2026-01-01");
        String filter = ExportGuardAspect.sanitizeFilter(request);
        assertTrue(filter.contains("status=PAID"));
        assertTrue(filter.contains("phone=***"));
        assertTrue(filter.contains("q=***"));
        assertFalse(filter.contains("13900000001"));
        assertFalse(filter.contains("secret"));
    }

    @Test
    void sanitizeFilter_masksSensitiveParamNamesAndEncodedPiiValues() {
        // 参数名变体（contactPhone/merchantName/taxNo）此前漏判；值 URL 编码后按原文也判不出
        when(request.getQueryString()).thenReturn(
                "status=PAID&contactPhone=13900000001&merchantName=%E5%BC%A0%E4%B8%89"
                        + "&taxNo=91310115MA1K3X5678&deviceId=DEV-001&from=2026-01-01"
                        + "&filter=%31%33%39%30%30%30%30%30%30%30%31&orderId=1790508321710280131581");
        String filter = ExportGuardAspect.sanitizeFilter(request);
        assertTrue(filter.contains("status=PAID"), filter);
        assertTrue(filter.contains("contactPhone=***"), filter);
        assertTrue(filter.contains("merchantName=***"), filter);
        assertTrue(filter.contains("taxNo=***"), filter);
        assertTrue(filter.contains("filter=***"), filter);
        assertFalse(filter.contains("13900000001"), filter);
        assertFalse(filter.contains("91310115MA1K3X5678"), filter);
        // 勾稽标识/日期留痕保留
        assertTrue(filter.contains("deviceId=DEV-001"), filter);
        assertTrue(filter.contains("from=2026-01-01"), filter);
        assertTrue(filter.contains("orderId=1790508321710280131581"), filter);
    }

    @Test
    void guard_rateLimitsAndAuditsWithRowsAndFilter() throws Throwable {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(OPERATOR);
        when(request.getRequestURI()).thenReturn("/api/v2/ops/admin/orders/export");
        when(request.getQueryString()).thenReturn("status=PAID&phone=13900000001");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getName()).thenReturn("exportOrders");
        byte[] csv = "a\n1\n2\n".getBytes(StandardCharsets.UTF_8);
        when(joinPoint.proceed()).thenReturn(ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv));

        Object result = aspect.guard(joinPoint);

        verify(rateLimitService).assertExportAllowed(OPERATOR);
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLogIndependent(
                org.mockito.ArgumentMatchers.eq(OPERATOR),
                org.mockito.ArgumentMatchers.eq("EXPORT"),
                org.mockito.ArgumentMatchers.eq("EXPORT_CSV"),
                org.mockito.ArgumentMatchers.contains("exportOrders"),
                detail.capture());
        assertTrue(detail.getValue().contains("rows=2"));
        assertTrue(detail.getValue().contains("truncated=false"));
        assertTrue(detail.getValue().contains("phone=***"));
        assertFalse(detail.getValue().contains("13900000001"));
        ResponseEntity<?> entity = (ResponseEntity<?>) result;
        assertEquals("2", entity.getHeaders().getFirst(ExportGuardAspect.HEADER_EXPORT_ROWS));
        assertEquals("false", entity.getHeaders().getFirst(ExportGuardAspect.HEADER_EXPORT_TRUNCATED));
    }

    /**
     * 🔴 补货明细导出回归：端点串「exportReplenishmentRecords + URI」长 73，
     * 超 admin_audit_log.target_id VARCHAR(64)（V6）⇒ 审计插入失败、fail-closed 整单 500。
     * 审计 target_id 必须 ≤64（销售汇总端点串长 57 此前恰好未爆）。
     */
    @Test
    void guard_longEndpointName_auditTargetIdWithin64() throws Throwable {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(OPERATOR);
        when(request.getRequestURI())
                .thenReturn("/api/v2/ops/admin/replenishment-records/export");
        when(request.getQueryString()).thenReturn("fromDate=2026-11-28&toDate=2026-12-27");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getName()).thenReturn("exportReplenishmentRecords");
        byte[] csv = "a\n1\n".getBytes(StandardCharsets.UTF_8);
        when(joinPoint.proceed()).thenReturn(ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv));

        aspect.guard(joinPoint);

        ArgumentCaptor<String> targetId = ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLogIndependent(
                org.mockito.ArgumentMatchers.eq(OPERATOR),
                org.mockito.ArgumentMatchers.eq("EXPORT"),
                org.mockito.ArgumentMatchers.eq("EXPORT_CSV"),
                targetId.capture(),
                org.mockito.ArgumentMatchers.anyString());
        assertTrue(targetId.getValue().length() <= 64,
                "审计 target_id 列宽 64，实际: " + targetId.getValue());
        assertTrue(targetId.getValue().startsWith("exportReplenishmentRecords "));
    }

    /**
     * 欠款名单导出（CB-086）：方法名 exportArrearsCsv 命中切面，超 5000 行必须截断并写响应头 + EXPORT 审计行。
     */
    @Test
    void guard_arrearsCsvOverLimit_truncatesSetsHeadersAndAudits() throws Throwable {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(OPERATOR);
        when(request.getRequestURI()).thenReturn("/api/v2/ops/admin/merchant-wallets/arrears.csv");
        when(request.getQueryString()).thenReturn(null);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getName()).thenReturn("exportArrearsCsv");
        StringBuilder csv = new StringBuilder("\uFEFF商户编号,商户名称,联系电话\n");
        for (int i = 0; i < ExportGuardAspect.MAX_EXPORT_ROWS + 1; i++) {
            csv.append("M-").append(i).append(",商户,138****0000\n");
        }
        when(joinPoint.proceed()).thenReturn(ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv.toString().getBytes(StandardCharsets.UTF_8)));

        Object result = aspect.guard(joinPoint);

        ResponseEntity<?> entity = (ResponseEntity<?>) result;
        assertEquals("5000", entity.getHeaders().getFirst(ExportGuardAspect.HEADER_EXPORT_ROWS));
        assertEquals("true", entity.getHeaders().getFirst(ExportGuardAspect.HEADER_EXPORT_TRUNCATED));
        String body = new String((byte[]) entity.getBody(), StandardCharsets.UTF_8);
        assertEquals(ExportGuardAspect.MAX_EXPORT_ROWS + 1, body.split("\n").length);
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLogIndependent(
                eq(OPERATOR), eq("EXPORT"), eq("EXPORT_CSV"),
                org.mockito.ArgumentMatchers.contains("exportArrearsCsv"), detail.capture());
        assertTrue(detail.getValue().contains("rows=5000"));
        assertTrue(detail.getValue().contains("truncated=true"));
    }

    /** 审计写失败必须 fail-closed：整单抛错，不返回导出内容。 */
    @Test
    void guard_auditFailure_failsClosed() throws Throwable {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(OPERATOR);
        when(request.getRequestURI()).thenReturn("/api/v2/ops/admin/merchant-wallets/arrears.csv");
        when(request.getQueryString()).thenReturn(null);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getName()).thenReturn("exportArrearsCsv");
        byte[] csv = "a\n1\n".getBytes(StandardCharsets.UTF_8);
        when(joinPoint.proceed()).thenReturn(ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv));
        doThrow(new IllegalStateException("audit down")).when(auditService)
                .appendLogIndependent(any(), anyString(), anyString(), anyString(), anyString());

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> aspect.guard(joinPoint));

        verify(auditService).appendLogIndependent(eq(OPERATOR), eq("EXPORT"), eq("EXPORT_CSV"),
                anyString(), anyString());
    }
}
