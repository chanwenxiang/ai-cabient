package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.RecognitionResult;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.service.view.OrderViewAssembler;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsSessionOrderQueryServiceTest {

    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock CabinetOrderLineMapper orderLineRepository;
    @Mock OrderRevenueSplitMapper splitRepository;
    @Mock SettlementService settlementService;
    @Mock AdminAuditService auditService;
    @Mock PaymentService paymentService;
    @Mock RefundPolicyService refundPolicyService;
    @Mock ConsumerPreauthService consumerPreauthService;
    @Mock DisputeService disputeService;

    private OpsSessionOrderQueryService service;

    @BeforeEach
    void setUp() {
        service = new OpsSessionOrderQueryService(
                permissionService, merchantScopeService, sessionRepository, orderRepository,
                orderLineRepository, splitRepository, settlementService, auditService,
                paymentService, refundPolicyService, new OrderViewAssembler(), null,
                consumerPreauthService, disputeService);
    }

    @Test
    void buildAdminLineSummary_limitsAndSuffix() {
        CabinetOrderLine a = line("A", "牛奶", 1, null);
        CabinetOrderLine b = line("B", "面包", 2, "B1");
        CabinetOrderLine c = line("C", "水", 1, null);
        assertEquals("", OpsSessionOrderQueryService.buildAdminLineSummary(List.of()));
        assertEquals("牛奶 x1、面包 x2 @B1 等3件商品",
                OpsSessionOrderQueryService.buildAdminLineSummary(List.of(a, b, c)));
    }

    /**
     * 识别时长只认识别结束-关门：无结束时刻（未识别完/存量单）必须 null 显暂无，
     * 不得用当前时间/updated_at 假算（历史单曾显 1608m33s 且越旧越大）。
     */
    @Test
    void recognitionDurationMs_usesRecognitionEndNotNow() {
        Instant close = Instant.parse("2026-12-20T02:00:00Z");
        assertEquals(15_600L, OpsSessionOrderQueryService.recognitionDurationMs(
                close, close.plusMillis(15_600)));
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.recognitionDurationMs(close, null));
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.recognitionDurationMs(null, close));
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.recognitionDurationMs(close, close.minusSeconds(1)));
        // 迟到识别跨天如实算（不钳制）：关门次日才落库 = 26h30m
        assertEquals(26 * 3600_000L + 30 * 60_000L,
                OpsSessionOrderQueryService.recognitionDurationMs(
                        close, close.plusSeconds(26 * 3600 + 30 * 60)));
        // 同刻落库 = 0（真零，不与缺失混淆）
        assertEquals(0L, OpsSessionOrderQueryService.recognitionDurationMs(close, close));
    }

    /**
     * 识别结束时刻挑选：demo seed 行与关门前脏行不得污染时长。
     * V222 给无结果的已完成会话补 demo-rec-* 行（created_at=迁移时刻），
     * V344 只清 prod——测试服存量单若混入会显数天假时长。
     */
    @Test
    void pickRecognitionEnds_excludesDemoAndPreCloseRows() {
        Instant close = Instant.parse("2026-12-20T02:00:00Z");
        var closeBySession = java.util.Map.of("S-1", close, "S-2", close, "S-3", close);
        var ends = OpsSessionOrderQueryService.pickRecognitionEnds(closeBySession, List.of(
                // S-1：只有 demo 行 ⇒ 不入表（显暂无），不算迁移时刻假时长
                recognitionRow("demo-rec-S-1", "S-1", "demo-v1", close.plusSeconds(3 * 24 * 3600)),
                // S-2：关门前脏行 + 正常行 ⇒ 用正常行（15.6s），不被脏行拖成负值/暂无
                recognitionRow("T-early", "S-2", "jiangyi-v1", close.minusSeconds(30)),
                recognitionRow("T-real", "S-2", "jiangyi-v1", close.plusMillis(15_600)),
                // S-3：两次落库取最早有效行，迟到二次上报不拉长
                recognitionRow("T-late", "S-3", "jiangyi-v1", close.plusSeconds(3600)),
                recognitionRow("T-first", "S-3", "jiangyi-v1", close.plusSeconds(20))));
        org.junit.jupiter.api.Assertions.assertFalse(ends.containsKey("S-1"));
        assertEquals(close.plusMillis(15_600), ends.get("S-2"));
        assertEquals(close.plusSeconds(20), ends.get("S-3"));
        // 无行/空入参 ⇒ 空表（全显暂无），不抛
        assertTrue(OpsSessionOrderQueryService.pickRecognitionEnds(closeBySession, List.of()).isEmpty());
        assertTrue(OpsSessionOrderQueryService.pickRecognitionEnds(null, null).isEmpty());
    }

    private static RecognitionResult recognitionRow(String taskId, String sessionId,
                                                    String modelVersion, Instant createdAt) {
        RecognitionResult row = new RecognitionResult();
        row.setTaskId(taskId);
        row.setSessionId(sessionId);
        row.setModelVersion(modelVersion);
        row.setCreatedAt(createdAt);
        return row;
    }

    @Test
    void cancelSession_recognizing_conflicts() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-1");
        session.setDeviceId("CAB-001");
        session.setState(SessionState.RECOGNIZING);
        when(sessionRepository.findById("S-1")).thenReturn(Optional.of(session));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancelSession(10001L, "S-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("异常中心"));
        verify(sessionRepository, never()).save(session);
    }

    @Test
    void cancelSession_completed_conflicts() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-2");
        session.setDeviceId("CAB-001");
        session.setState(SessionState.COMPLETED);
        when(sessionRepository.findById("S-2")).thenReturn(Optional.of(session));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancelSession(10001L, "S-2"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(ApiMessages.SESSION_FINISHED, ex.getReason());
    }

    /** 购物中取消：内层释放失败不得 catch 降级（rollback-only 必 500），须上抛整体回滚。 */
    @Test
    void cancelSession_shopping_releaseFailurePropagates() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-3");
        session.setDeviceId("CAB-001");
        session.setState(SessionState.SHOPPING);
        when(sessionRepository.findById("S-3")).thenReturn(Optional.of(session));
        org.mockito.Mockito.doThrow(new IllegalStateException("release failed"))
                .when(consumerPreauthService).releaseIfFrozen(session);

        assertThrows(IllegalStateException.class, () -> service.cancelSession(10001L, "S-3"));

        assertEquals(SessionState.SHOPPING, session.getState());
        verify(disputeService, never()).createTimeoutTicket(any(), anyString());
        verify(auditService, never()).appendLog(any(), anyString(), anyString(), anyString(), anyString());
    }

    /** 购物时长关门早于开门 ⇒ null 显暂无，不钳 0 伪装秒关门；同刻真零保留。 */
    @Test
    void shoppingDurationMs_closeBeforeOpenIsNull() {
        Instant open = Instant.parse("2026-12-20T02:00:00Z");
        assertEquals(90_000L, OpsSessionOrderQueryService.shoppingDurationMs(open, open.plusSeconds(90)));
        assertEquals(0L, OpsSessionOrderQueryService.shoppingDurationMs(open, open));
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.shoppingDurationMs(open, open.minusSeconds(1)));
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.shoppingDurationMs(null, open));
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.shoppingDurationMs(open, null));
    }

    /** 预授权：NONE+0 ⇒ null（无）；FROZEN+0 ⇒ 0 如实可见；负值不藏。 */
    @Test
    void preauthCentsForDisplay_keepsZeroWhenStatusMeaningful() {
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.preauthCentsForDisplay(0, "NONE"));
        org.junit.jupiter.api.Assertions.assertNull(
                OpsSessionOrderQueryService.preauthCentsForDisplay(0, null));
        assertEquals(0, OpsSessionOrderQueryService.preauthCentsForDisplay(0, "FROZEN"));
        assertEquals(5000, OpsSessionOrderQueryService.preauthCentsForDisplay(5000, "CAPTURED"));
        assertEquals(-1, OpsSessionOrderQueryService.preauthCentsForDisplay(-1, "FROZEN"));
    }

    /** 仅滞留 + 终态/争议态无交集 ⇒ 空结果口径；活跃态与无状态筛选不受影响。 */
    @Test
    void stuckFilterMatchesNothing_terminalStateWithStuckOnly() {
        assertTrue(OpsSessionOrderQueryService.stuckFilterMatchesNothing(true, SessionState.COMPLETED));
        assertTrue(OpsSessionOrderQueryService.stuckFilterMatchesNothing(true, SessionState.DISPUTED));
        assertTrue(!OpsSessionOrderQueryService.stuckFilterMatchesNothing(true, SessionState.SHOPPING));
        assertTrue(!OpsSessionOrderQueryService.stuckFilterMatchesNothing(true, null));
        assertTrue(!OpsSessionOrderQueryService.stuckFilterMatchesNothing(false, SessionState.COMPLETED));
    }

    /** 筛选时间范围倒置 ⇒ 400，不静默回空列表误导运营以为无数据。 */
    @Test
    void listSessions_invertedRangeBadRequest() {
        Instant from = Instant.parse("2026-12-20T03:00:00Z");
        Instant to = Instant.parse("2026-12-20T02:00:00Z");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.listSessions(10001L, new OpsSessionOrderQueryService.SessionListQuery(
                        0, 20, null, null, null, null, from, to, null, false, 30, null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void stuckActiveStates_excludesTerminal() {
        assertTrue(OpsSessionOrderQueryService.STUCK_ACTIVE_STATES.contains(SessionState.WAITING_UPLOAD));
        assertTrue(OpsSessionOrderQueryService.STUCK_ACTIVE_STATES.contains(SessionState.SHOPPING));
        assertTrue(!OpsSessionOrderQueryService.STUCK_ACTIVE_STATES.contains(SessionState.COMPLETED));
        assertTrue(!OpsSessionOrderQueryService.STUCK_ACTIVE_STATES.contains(SessionState.CANCELLED));
        assertTrue(!OpsSessionOrderQueryService.STUCK_ACTIVE_STATES.contains(SessionState.FAILED));
        assertTrue(!OpsSessionOrderQueryService.STUCK_ACTIVE_STATES.contains(SessionState.DISPUTED));
    }

    /**
     * R20 P2-14：按行导出必须**一次**批量取行，不能逐单查（原来一页 EXPORT_LIMIT 单就是同样多次查询）。
     * 同时校验 CSV 行序仍按 line id ASC（批量取内建排序，与逐单版同序——导出产物顺序变了就是 diff 变了）。
     */
    @Test
    void exportOrdersCsv_byLines_fetchesAllLinesInOneQueryAndKeepsOrder() {
        CabinetOrder o1 = order("O-1");
        CabinetOrder o2 = order("O-2");
        when(merchantScopeService.intersectDeviceFilter(anyLong(), any())).thenReturn(null);
        when(orderRepository.findByFiltersOrderByCreatedAtDesc(any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(o1, o2)));
        when(orderLineRepository.findByOrderIds(anyCollection())).thenReturn(List.of(
                exportLine("O-1", 1L, "SKU-A", "可乐", 2, 500),
                exportLine("O-1", 2L, "SKU-B", "薯片", 1, 800),
                exportLine("O-2", 3L, "SKU-A", "可乐", 3, 500)));

        byte[] csv = service.exportOrdersCsv(10001L, new OpsSessionOrderQueryService.OrderExportQuery(
                "CAB-001", null, "lines", null, null, null, null, null, null, null, null, false));

        String text = new String(csv, java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(text.contains("O-1,CAB-001,PAID,SKU-A,可乐,2,500,1000"), text);
        assertTrue(text.contains("O-1,CAB-001,PAID,SKU-B,薯片,1,800,800"), text);
        assertTrue(text.contains("O-2,CAB-001,PAID,SKU-A,可乐,3,500,1500"), text);
        assertTrue(text.indexOf("SKU-A,可乐,2") < text.indexOf("SKU-B,薯片"),
                "同一订单的行必须先出现 line id 更小的那条");
        verify(orderLineRepository, never()).findByOrderId(anyString());
        verify(orderLineRepository, times(1)).findByOrderIds(anyCollection());
    }

    private static CabinetOrder order(String orderId) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId(orderId);
        o.setDeviceId("CAB-001");
        o.setStatus("PAID");
        o.setCreatedAt(Instant.parse("2026-11-01T02:00:00Z"));
        return o;
    }

    private static CabinetOrderLine exportLine(String orderId, Long id, String sku, String name,
                                               int qty, int unitCents) {
        CabinetOrderLine l = new CabinetOrderLine();
        l.setId(id);
        l.setOrderId(orderId);
        l.setSkuId(sku);
        l.setSkuName(name);
        l.setQuantity(qty);
        l.setUnitPriceCents(unitCents);
        l.setLineAmountCents(qty * unitCents);
        return l;
    }

    private static CabinetOrderLine line(String sku, String name, int qty, String batch) {
        CabinetOrderLine l = new CabinetOrderLine();
        l.setSkuId(sku);
        l.setSkuName(name);
        l.setQuantity(qty);
        l.setBatchNo(batch);
        return l;
    }
}
