package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DataConsistencyRecord;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DataChangeLogMapper;
import com.aicabinet.trade.mapper.DataConsistencyRecordMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 数据一致性巡检单测（BE-004）：去重 FAIL、支付口径、显式修复。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DataConsistencyServiceTest {

    @Mock DataChangeLogMapper changeLogRepository;
    @Mock DataConsistencyRecordMapper consistencyRepository;
    @Mock JdbcTemplate jdbcTemplate;
    @Mock DistributedLockService distributedLockService;
    @Mock ScheduledTaskService taskService;
    @Mock CouponService couponService;
    @Mock CabinetOrderMapper cabinetOrderRepository;
    @Mock OrderPaymentService orderPaymentService;
    @Mock AdminAuditService auditService;
    @Mock RevenueSplitService revenueSplitService;

    private static final Long OPERATOR = 9001L;

    DataConsistencyService service;

    private static ResultSetExtractor<Integer> anyIntExtractor() {
        return org.mockito.ArgumentMatchers.<ResultSetExtractor<Integer>>any();
    }

    @BeforeEach
    void setUp() {
        service = new DataConsistencyService(changeLogRepository, consistencyRepository, jdbcTemplate,
                new ObjectMapper(), taskService, distributedLockService, couponService,
                cabinetOrderRepository, orderPaymentService, revenueSplitService, auditService, null);
        ReflectionTestUtils.setField(service, "self", service);
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        when(distributedLockService.tryLock(anyString(), eq(30L), eq(5L))).thenReturn(true);
        // MA-124：修复链现在读 refundOrder 的返回值（false=未确认即不得回报「已退多收」）
        lenient().when(orderPaymentService.refundOrder(any(), anyInt(), anyString())).thenReturn(true);
    }

    @Test
    void recordInconsistency_dedupesOpenFailByTypeAndKey() {
        DataConsistencyRecord existing = new DataConsistencyRecord();
        existing.setId(7L);
        existing.setCheckType("ORDER_AMOUNT");
        existing.setCheckKey("O-1");
        existing.setStatus(DataConsistencyService.STATUS_FAIL);
        existing.setExpectedValue("100");
        existing.setActualValue("90");

        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                "ORDER_AMOUNT", "O-1", DataConsistencyService.STATUS_FAIL))
                .thenReturn(List.of(existing));

        service.recordInconsistency("ORDER_AMOUNT", "cabinet_order", "O-1", "100", "95");

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals(7L, saved.getId());
        assertEquals("95", saved.getActualValue());
        assertEquals(DataConsistencyService.STATUS_FAIL, saved.getStatus());
        assertNotNull(saved.getCheckedAt());
    }

    @Test
    void checkPaymentConsistency_usesNetPaidAgainstOrder() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPaymentConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("LEFT JOIN payment_operation") || sql.contains("LEFT JOIN"));
        assertTrue(sql.contains("COMPLETED"));
        assertTrue(sql.contains("CHARGE"));
        assertTrue(sql.contains("ADJUST_CHARGE"));
        assertTrue(sql.contains("REFUND"));
        assertTrue(sql.contains("net_paid") || sql.contains("-po.amount_cents"));
        assertTrue(sql.contains("REFUNDED"));
        // 期望净额 = 订单头 − 已退：部分退款单净入账必然少一个退款额，
        // 期望不扣已退会恒报假阳性（且本类型可点修复，误导多收退款判断）
        assertTrue(sql.contains("total_amount_cents - COALESCE(o.refunded_cents, 0)"),
                "期望净额须扣已退额，实际 SQL=" + sql);
    }

    @Test
    void checkPaidGrossConsistency_usesInboundSumNotNet() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPaidGrossConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("paid_amount_cents > 0"), "只扫冻结过的单（0=从未扣到款，读侧回落 total）");
        assertTrue(sql.contains("COMPLETED"));
        assertTrue(sql.contains("CHARGE"));
        assertTrue(sql.contains("ADJUST_CHARGE"));
        assertTrue(sql.contains("PREAUTH_CAPTURE"));
        assertFalse(sql.contains("REFUND"), "冻结毛额口径不含退款（退款走 refunded_cents 另算）");
    }

    @Test
    void checkPaidGrossConsistency_recordsBothDirectionsWithDistinctGuidance() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("order_id", "O-OVER", "frozen_gross", 700, "inbound_sum", 500),
                Map.of("order_id", "O-UNDER", "frozen_gross", 1000, "inbound_sum", 1200)));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPaidGrossConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, times(2)).save(captor.capture());
        List<DataConsistencyRecord> saved = captor.getAllValues();
        assertEquals("PAID_GROSS_MISMATCH", saved.get(0).getCheckType());
        assertEquals("O-OVER", saved.get(0).getCheckKey());
        assertEquals("700", saved.get(0).getExpectedValue());
        assertEquals("500", saved.get(0).getActualValue());
        assertTrue(saved.get(0).getErrorMessage().contains("资损方向"),
                "冻结>入账和是流水缺钱方向，提示语必须点名");
        assertTrue(saved.get(1).getErrorMessage().contains("佣金基数偏小"),
                "冻结<入账和（含争议加价已知形态）是欠冻方向，提示语必须区分");
    }

    @Test
    void fixInconsistency_paidGross_isScanOnly() {
        DataConsistencyRecord record = new DataConsistencyRecord();
        record.setId(31L);
        record.setCheckType("PAID_GROSS_MISMATCH");
        record.setCheckKey("O-1");
        record.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(31L)).thenReturn(java.util.Optional.of(record));

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 31L);

        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("仅巡检"));
        assertEquals(DataConsistencyService.STATUS_FAIL, record.getStatus());
        verify(jdbcTemplate, never()).update(anyString(), (Object[]) any());
    }

    @Test
    void fixInconsistency_memberTotalSpent_alignsUserInfoToMember() {
        DataConsistencyRecord record = new DataConsistencyRecord();
        record.setId(41L);
        record.setCheckType("MEMBER_TOTAL_SPENT");
        record.setCheckKey("5");
        record.setExpectedValue("850");
        record.setActualValue("1150");
        record.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(41L)).thenReturn(java.util.Optional.of(record));
        when(jdbcTemplate.queryForList(anyString(), eq("5"))).thenReturn(List.of(
                Map.of("user_id", 1L, "member_cents", 850L)));
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(total_spent_cents"),
                anyIntExtractor(), eq(1L))).thenReturn(1150);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 41L);

        assertTrue(outcome.fixed(), outcome.message());
        assertTrue(outcome.message().contains("850"), "回写目标值必须出现在结果里");
        verify(jdbcTemplate).update(contains("UPDATE user_info SET total_spent_cents"),
                eq(850L), eq(1L));
    }

    @Test
    void fixInconsistency_memberTotalSpent_refusesWhenMemberDriftedAfterScan() {
        DataConsistencyRecord record = new DataConsistencyRecord();
        record.setId(42L);
        record.setCheckType("MEMBER_TOTAL_SPENT");
        record.setCheckKey("5");
        record.setExpectedValue("850");
        record.setActualValue("1150");
        record.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(42L)).thenReturn(java.util.Optional.of(record));
        // 巡检后 member 侧又变了（900 ≠ 记录 850）⇒ 拒修防错对齐
        when(jdbcTemplate.queryForList(anyString(), eq("5"))).thenReturn(List.of(
                Map.of("user_id", 1L, "member_cents", 900L)));

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 42L);

        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("重新巡检"));
        verify(jdbcTemplate, never()).update(anyString(), (Object[]) any());
    }

    @Test
    void fixInconsistency_memberTotalSpent_skipsWhenAlreadyConsistent() {
        DataConsistencyRecord record = new DataConsistencyRecord();
        record.setId(43L);
        record.setCheckType("MEMBER_TOTAL_SPENT");
        record.setCheckKey("5");
        record.setExpectedValue("850");
        record.setActualValue("1150");
        record.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(43L)).thenReturn(java.util.Optional.of(record));
        when(jdbcTemplate.queryForList(anyString(), eq("5"))).thenReturn(List.of(
                Map.of("user_id", 1L, "member_cents", 850L)));
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(total_spent_cents"),
                anyIntExtractor(), eq(1L))).thenReturn(850);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 43L);

        assertTrue(outcome.fixed(), outcome.message());
        assertTrue(outcome.message().contains("无需修复"));
        verify(jdbcTemplate, never()).update(anyString(), (Object[]) any());
    }

    @Test
    void resolveStaleFailures_marksMissingKeysFixed() {
        DataConsistencyRecord stale = new DataConsistencyRecord();
        stale.setId(1793L);
        stale.setCheckType("PAYMENT_AMOUNT");
        stale.setCheckKey("OLD-ORDER");
        stale.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByCheckTypeAndStatus(
                "PAYMENT_AMOUNT", DataConsistencyService.STATUS_FAIL))
                .thenReturn(List.of(stale));

        service.resolveStaleFailures("PAYMENT_AMOUNT", Set.of("OTHER"));

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        // §04#11：自动关闭不再是 FIXED（那是人工核过的语义），改 AUTO_CLOSED + 审计
        assertEquals(DataConsistencyService.STATUS_AUTO_CLOSED, captor.getValue().getStatus());
        assertNotNull(captor.getValue().getFixedAt());
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq((Long) null),
                eq("CONSISTENCY_AUTO_CLOSED"), eq("CONSISTENCY_RECORD"),
                eq(String.valueOf(stale.getId())), org.mockito.ArgumentMatchers.contains("自动关闭"));
    }

    @Test
    void checkOrderConsistency_consistentRowNotReturnedBySql() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOrderConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("coupon_discount_cents"));
        assertTrue(sql.contains("member_discount_cents"));
        assertTrue(sql.contains("payable_from_lines"));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkOrderConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("order_id", "O-9", "total_amount_cents", 100, "line_subtotal", 120,
                        "coupon_discount", 0, "member_discount", 0, "payable_from_lines", 120)
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOrderConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("ORDER_AMOUNT", captor.getValue().getCheckType());
        assertEquals("O-9", captor.getValue().getCheckKey());
        assertEquals("100", captor.getValue().getExpectedValue());
        assertEquals("120", captor.getValue().getActualValue());
    }

    @Test
    void fixInconsistency_whenPaidMatchesHeader_alignsSingleLine() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(3L);
        consistencyRecord.setCheckType("ORDER_AMOUNT");
        consistencyRecord.setCheckKey("O-FIX");
        consistencyRecord.setExpectedValue("150");
        consistencyRecord.setActualValue("350");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);
        // MA-116② 的前值：巡检当时写下的成因，修复后必须仍在
        consistencyRecord.setErrorMessage("头 150 ≠ 行合计 350");

        when(consistencyRepository.findByIdForUpdate(3L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT total_amount_cents"), anyIntExtractor(), eq("O-FIX")))
                .thenReturn(150);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-FIX")))
                .thenReturn(150);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(line_amount_cents)"), anyIntExtractor(), eq("O-FIX")))
                .thenReturn(350);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(coupon_discount_cents"), anyIntExtractor(), eq("O-FIX")))
                .thenReturn(0);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(member_discount_cents"), anyIntExtractor(), eq("O-FIX")))
                .thenReturn(0);
        when(jdbcTemplate.query(startsWith("SELECT COUNT(*)"), anyIntExtractor(), eq("O-FIX")))
                .thenReturn(1);
        when(jdbcTemplate.query(startsWith("SELECT quantity"), anyIntExtractor(), eq("O-FIX")))
                .thenReturn(1);
        when(jdbcTemplate.update(startsWith("UPDATE cabinet_order_line SET line_amount_cents = ?, unit_price_cents"),
                eq(150), eq(150), eq("O-FIX")))
                .thenReturn(1);

        assertTrue(service.fixInconsistency(OPERATOR, 3L));
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
        assertNotNull(consistencyRecord.getFixedAt());
        verify(consistencyRepository).save(consistencyRecord);

        // MA-116①：修复必须留下「谁做的」（原来连 operatorId 都没进服务）
        verify(auditService).appendLog(eq(OPERATOR), eq("CONSISTENCY_FIX"),
                eq("DATA_CONSISTENCY_RECORD"), eq("3"), contains("checkKey=O-FIX"));
        // MA-116②：巡检当时的不一致描述不得被修复结果覆盖
        assertTrue(consistencyRecord.getErrorMessage().startsWith("头 150 ≠ 行合计 350"),
                consistencyRecord.getErrorMessage());
        assertTrue(consistencyRecord.getErrorMessage().contains("[FIX "), consistencyRecord.getErrorMessage());
    }

    @Test
    void fixInconsistency_alreadyFixedRecord_isNotReplayed() {
        // MA-124：FIXED 记录可反复点修复 ⇒ 同一笔多收金额被重复走真实退款分支
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(77L);
        consistencyRecord.setCheckType("ORDER_AMOUNT");
        consistencyRecord.setCheckKey("O-REPLAY");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FIXED);
        when(consistencyRepository.findByIdForUpdate(77L)).thenReturn(java.util.Optional.of(consistencyRecord));

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 77L);

        assertTrue(!outcome.fixed());
        assertTrue(outcome.message().contains("FIXED"), outcome.message());
        verify(consistencyRepository, never()).save(any());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void fixInconsistency_clearsStaleCouponWhenPaidMatchesLineSubtotal() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(9L);
        consistencyRecord.setCheckType("ORDER_AMOUNT");
        consistencyRecord.setCheckKey("O-STALE");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(9L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT total_amount_cents"), anyIntExtractor(), eq("O-STALE")))
                .thenReturn(150);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-STALE")))
                .thenReturn(150);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(line_amount_cents)"), anyIntExtractor(), eq("O-STALE")))
                .thenReturn(150);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(coupon_discount_cents"), anyIntExtractor(), eq("O-STALE")))
                .thenReturn(200);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(member_discount_cents"), anyIntExtractor(), eq("O-STALE")))
                .thenReturn(0);
        when(jdbcTemplate.query(startsWith("SELECT COUNT(*)"), anyIntExtractor(), eq("O-STALE")))
                .thenReturn(1);
        when(jdbcTemplate.update(startsWith("UPDATE cabinet_order SET coupon_id"), eq("O-STALE")))
                .thenReturn(1);
        when(couponService.releaseStaleUsedCouponsForOrder("O-STALE")).thenReturn(1);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 9L);
        assertTrue(outcome.fixed());
        assertTrue(outcome.message().contains("清除未生效"));
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
    }

    @Test
    void buildOrderAmountErrorMessage_flagsStaleCouponHint() {
        String msg = DataConsistencyService.buildOrderAmountErrorMessage(Map.of(
                "total_amount_cents", 150,
                "line_subtotal", 150,
                "coupon_discount", 200,
                "member_discount", 0,
                "payable_from_lines", -50,
                "net_paid", 150));
        assertTrue(msg.contains("券抵扣超过明细"));
        assertTrue(msg.contains("券字段未生效"));
    }

    @Test
    void fixInconsistency_withoutPayment_updatesHeaderToLineSum() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(5L);
        consistencyRecord.setCheckType("ORDER_AMOUNT");
        consistencyRecord.setCheckKey("O-NOPAY");
        consistencyRecord.setActualValue("120");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(5L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT total_amount_cents"), anyIntExtractor(), eq("O-NOPAY")))
                .thenReturn(100);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-NOPAY")))
                .thenReturn(0);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(line_amount_cents)"), anyIntExtractor(), eq("O-NOPAY")))
                .thenReturn(120);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(coupon_discount_cents"), anyIntExtractor(), eq("O-NOPAY")))
                .thenReturn(0);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(member_discount_cents"), anyIntExtractor(), eq("O-NOPAY")))
                .thenReturn(0);
        when(jdbcTemplate.query(startsWith("SELECT COUNT(*)"), anyIntExtractor(), eq("O-NOPAY")))
                .thenReturn(1);
        when(jdbcTemplate.update(
                "UPDATE cabinet_order SET total_amount_cents = ? WHERE order_id = ?",
                120,
                "O-NOPAY")).thenReturn(1);

        assertTrue(service.fixInconsistency(OPERATOR, 5L));
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
    }

    @Test
    void fixInconsistency_paymentAmount_rejectsWhenUnderpaid() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(4L);
        consistencyRecord.setCheckType("PAYMENT_AMOUNT");
        consistencyRecord.setCheckKey("O-PAY");
        consistencyRecord.setExpectedValue("100");
        consistencyRecord.setActualValue("50");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(4L)).thenReturn(java.util.Optional.of(consistencyRecord));

        assertFalse(service.fixInconsistency(OPERATOR, 4L));
        assertEquals(DataConsistencyService.STATUS_FAIL, consistencyRecord.getStatus());
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString());

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 4L);
        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("补扣") || outcome.message().contains("调账"));
    }

    @Test
    void fixInconsistency_paymentAmount_refundsOvercharge() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(12L);
        consistencyRecord.setCheckType("PAYMENT_AMOUNT");
        consistencyRecord.setCheckKey("O-SNACK");
        consistencyRecord.setExpectedValue("1503");
        consistencyRecord.setActualValue("1504");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-SNACK");
        order.setStatus("PAID");

        when(consistencyRepository.findByIdForUpdate(12L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(cabinetOrderRepository.findByIdForUpdate("O-SNACK")).thenReturn(java.util.Optional.of(order));
        when(cabinetOrderRepository.findById("O-SNACK")).thenReturn(java.util.Optional.of(order));
        order.setTotalAmountCents(1503);
        order.setRefundedCents(0);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-SNACK"))).thenReturn(1504);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 12L);
        assertTrue(outcome.fixed());
        assertTrue(outcome.message().contains("1"));
        verify(orderPaymentService).refundOrder(order, 1, "一致性修复退多收");
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
    }

    /** F3b：退款在事务外，失败时记录必须留 FAIL（可重试），不能提前标 FIXED。 */
    @Test
    void fixInconsistency_paymentAmount_refundUnconfirmed_keepsRecordFail() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(13L);
        consistencyRecord.setCheckType("PAYMENT_AMOUNT");
        consistencyRecord.setCheckKey("O-SNACK-2");
        consistencyRecord.setExpectedValue("1503");
        consistencyRecord.setActualValue("1504");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-SNACK-2");
        order.setStatus("PAID");

        when(consistencyRepository.findByIdForUpdate(13L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(cabinetOrderRepository.findByIdForUpdate("O-SNACK-2")).thenReturn(java.util.Optional.of(order));
        when(cabinetOrderRepository.findById("O-SNACK-2")).thenReturn(java.util.Optional.of(order));
        order.setTotalAmountCents(1503);
        order.setRefundedCents(0);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-SNACK-2"))).thenReturn(1504);
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString())).thenReturn(false);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 13L);

        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("未被确认"));
        assertEquals(DataConsistencyService.STATUS_FAIL, consistencyRecord.getStatus());
    }

    @Test
    void fixInconsistencyDetailed_missingRecord() {
        when(consistencyRepository.findByIdForUpdate(99L)).thenReturn(java.util.Optional.empty());
        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 99L);
        assertFalse(outcome.fixed());
        assertEquals("记录不存在", outcome.message());
    }

    @Test
    void resolveStaleFailuresIfComplete_skipsAutoCloseWhenBatchCapHit() {
        service.resolveStaleFailuresIfComplete("POINTS_BALANCE", Set.of("M-1"), 200);
        verify(consistencyRepository, never()).findByCheckTypeAndStatus(anyString(), anyString());
    }

    @Test
    void checkPointsConsistency_usesLedgerSum() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPointsConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("SUM(l.points)"));
        assertTrue(sql.contains("member_points_log"));
    }

    @Test
    void checkCouponIssuedConsistency_recordsMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("coupon_def_id", "CD-1", "expected", 5, "actual", 3)
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponIssuedConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("COUPON_ISSUED", captor.getValue().getCheckType());
        assertEquals("CD-1", captor.getValue().getCheckKey());
        assertEquals("5", captor.getValue().getExpectedValue());
        assertEquals("3", captor.getValue().getActualValue());
    }

    @Test
    void fixInconsistency_inventoryMismatch_updatesSummaryQty() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(8L);
        consistencyRecord.setCheckType("INVENTORY_MISMATCH");
        consistencyRecord.setCheckKey("DEV-1|SKU-9");
        consistencyRecord.setActualValue("12");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(8L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(quantity)"), anyIntExtractor(),
                eq("DEV-1"), eq("SKU-9"))).thenReturn(12);
        when(jdbcTemplate.update(startsWith("UPDATE device_sku_inventory"), eq(12), eq("DEV-1"), eq("SKU-9")))
                .thenReturn(1);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 8L);

        assertTrue(outcome.fixed());
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
        assertTrue(outcome.message().contains("12"));
    }

    @Test
    void fixInconsistency_inventoryMismatch_withChangedLotSum_rejectsStaleSnapshot() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(9L);
        consistencyRecord.setCheckType("INVENTORY_MISMATCH");
        consistencyRecord.setCheckKey("DEV-1|SKU-9");
        consistencyRecord.setActualValue("5");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);
        when(consistencyRepository.findByIdForUpdate(9L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(quantity)"), anyIntExtractor(),
                eq("DEV-1"), eq("SKU-9"))).thenReturn(4);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 9L);

        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("重新巡检"));
        assertEquals(DataConsistencyService.STATUS_FAIL, consistencyRecord.getStatus());
        verify(jdbcTemplate, never()).update(startsWith("UPDATE device_sku_inventory"),
                any(), any(), any());
    }

    @Test
    void checkWalletBalanceConsistency_usesLatestLedger() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWalletBalanceConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        // §04#10 后第一条是主比对 SQL、第二条是孤儿流水 SQL——getValue() 取最后一条
        String sql = sqlCaptor.getAllValues().get(0);
        assertTrue(sql.contains("user_account"));
        assertTrue(sql.contains("balance_after_cents"));
        assertTrue(sql.contains("BALANCE"));
    }

    @Test
    void checkRefundAmountConsistency_recordsMismatch() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(List.of(Map.of("order_id", "O-R1", "expected", 100, "actual", 80)))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRefundAmountConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("REFUND_AMOUNT", captor.getValue().getCheckType());
        assertEquals("O-R1", captor.getValue().getCheckKey());
    }

    @Test
    void checkRefundAmountConsistency_recordsRechargeOverRefund() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(List.of())
                .thenReturn(List.of(Map.of(
                        "order_id", "RCH-9",
                        "expected", 1000,
                        "actual", 1200,
                        "recharge_status", "PAID")));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRefundAmountConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).queryForList(sqlCaptor.capture());
        assertTrue(sqlCaptor.getAllValues().get(1).contains("RECHARGE_REFUND"));
        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("REFUND_AMOUNT", captor.getValue().getCheckType());
        assertEquals("RCH|RCH-9", captor.getValue().getCheckKey());
        assertTrue(captor.getValue().getErrorMessage().contains("超过原单"));
    }

    @Test
    void checkOrderLineSumConsistency_recordsMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("line_key", "O-1|SKU-A", "expected", 150, "actual", 140)
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOrderLineSumConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("ORDER_LINE_SUM", captor.getValue().getCheckType());
    }

    @Test
    void checkCouponUsedLinkConsistency_recordsMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("order_id", "O-C1", "order_discount", 0, "coupon_discount", 200,
                        "order_coupon_id", "", "user_coupon_id", "44")
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponUsedLinkConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("COUPON_USED_LINK", captor.getValue().getCheckType());
    }

    @Test
    void fixInconsistency_orderLineSum_alignsLineToUnitTimesQty() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(10L);
        consistencyRecord.setCheckType("ORDER_LINE_SUM");
        consistencyRecord.setCheckKey("O-L1|SKU-A");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(10L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.queryForList(anyString(), eq("O-L1"), eq("SKU-A")))
                .thenReturn(List.of(Map.of(
                        "quantity", 3,
                        "unit_price_cents", 501,
                        "line_amount_cents", 1504,
                        "total_amount_cents", 1504)));
        when(jdbcTemplate.update(startsWith("UPDATE cabinet_order_line SET line_amount_cents"),
                eq(1503), eq(501), eq("O-L1"), eq("SKU-A")))
                .thenReturn(1);
        when(jdbcTemplate.query(startsWith("SELECT COUNT(*)"), anyIntExtractor(), eq("O-L1")))
                .thenReturn(1);
        when(jdbcTemplate.update(startsWith("UPDATE cabinet_order SET total_amount_cents"),
                eq(1503), eq("O-L1")))
                .thenReturn(1);
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-L1")))
                .thenReturn(1504);
        CabinetOrder paidOrder = new CabinetOrder();
        paidOrder.setOrderId("O-L1");
        paidOrder.setStatus("PAID");
        paidOrder.setTotalAmountCents(1503);
        paidOrder.setRefundedCents(0);
        when(cabinetOrderRepository.findByIdForUpdate("O-L1")).thenReturn(java.util.Optional.of(paidOrder));
        when(cabinetOrderRepository.findById("O-L1")).thenReturn(java.util.Optional.of(paidOrder));

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 10L);
        assertTrue(outcome.fixed());
        assertTrue(outcome.message().contains("1503"));
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
    }

    @Test
    void fixInconsistency_couponUsedLink_releasesStaleCoupons() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(11L);
        consistencyRecord.setCheckType("COUPON_USED_LINK");
        consistencyRecord.setCheckKey("O-COUP");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(11L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(coupon_discount_cents"), anyIntExtractor(), eq("O-COUP")))
                .thenReturn(0);
        when(jdbcTemplate.query(startsWith("SELECT coupon_id"), anyIntExtractor(), eq("O-COUP")))
                .thenReturn(null);
        when(couponService.releaseStaleUsedCouponsForOrder("O-COUP")).thenReturn(6);
        when(jdbcTemplate.update(startsWith("UPDATE cabinet_order SET coupon_id = NULL"), eq("O-COUP")))
                .thenReturn(0);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 11L);
        assertTrue(outcome.fixed());
        assertTrue(outcome.message().contains("6"));
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
    }

    @Test
    void checkOrderConsistency_includesPartialRefunded() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOrderConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        assertTrue(sqlCaptor.getValue().contains("PARTIAL_REFUNDED"));
    }

    @Test
    void checkInventoryOrphanLotConsistency_usesNotExistsInventory() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("device_id", "CAB-1", "sku_id", "SKU-1", "lot_qty", 5)
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryOrphanLotConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        assertTrue(sqlCaptor.getValue().contains("NOT EXISTS"));
        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("INVENTORY_ORPHAN_LOT", captor.getValue().getCheckType());
        assertEquals("CAB-1|SKU-1", captor.getValue().getCheckKey());
    }

    @Test
    void checkInventoryNoLotLedgerConsistency_pinsAllPredicateLegs() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("device_id", "CAB-1", "sku_id", "SKU-1", "expected_qty", 5, "slot_cnt", 2)
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryNoLotLedgerConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        // 缺任何一条腿都不再是「有建档、有汇总、无账本」这个形态（B批 A 档，§7.38）
        assertTrue(sql.contains("NOT EXISTS (SELECT 1 FROM device_sku_lot"),
                "判据必须是「整机一行批次账本都没有」，与 InventoryLotService.deviceUsesLotLedger 同义");
        assertTrue(sql.contains("s.enabled") && sql.contains("s.par_level > 0"),
                "货道口径：启用且 par>0（未启用的空货道不是缺陷）");
        assertTrue(sql.contains("s.assigned_sku_id = i.sku_id"), "货道必须真绑了这条汇总的 SKU");
        assertTrue(sql.contains("i.quantity > 0"), "汇总没货的柜两本账都空，不属于本缺陷");
        assertTrue(sql.contains("d.is_deleted = false"), "已删柜不得报警");

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("INVENTORY_NO_LOT_LEDGER", saved.getCheckType());
        assertEquals("CAB-1|SKU-1", saved.getCheckKey());
        assertEquals("5", saved.getExpectedValue(), "expected 与 INVENTORY_MISMATCH 同口径 = 汇总台账");
        assertEquals("0", saved.getActualValue());
        assertTrue(saved.getErrorMessage().contains("无批次账本行"), "提示语要说清是「无账本」而不是数量不符");
        assertTrue(saved.getErrorMessage().contains("真实补货"), "提示语必须给出正解，否则运营只会来找开发");
    }

    @Test
    void fixInconsistency_noLotLedger_refusesAutoFixAsScanOnly() {
        DataConsistencyRecord record = new DataConsistencyRecord();
        record.setId(31L);
        record.setCheckType("INVENTORY_NO_LOT_LEDGER");
        record.setCheckKey("CAB-1|SKU-1");
        record.setStatus(DataConsistencyService.STATUS_FAIL);
        when(consistencyRepository.findByIdForUpdate(31L)).thenReturn(java.util.Optional.of(record));

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 31L);

        assertFalse(outcome.fixed(), "一键把汇总摊成 lot 行是 B 档（会翻转结算 FEFO 与可售口径），必须拒绝");
        assertTrue(outcome.message().contains("仅巡检记录"),
                "不能落到 default 的「不支持自动修复」——那条文案会把运营推去找开发而不是去补货");
        assertEquals(DataConsistencyService.STATUS_FAIL, record.getStatus());
        verify(consistencyRepository, never()).save(any(DataConsistencyRecord.class));
    }

    @Test
    void checkPointsIdentityConsistency_comparesTriangle() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPointsIdentityConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("available_points"));
        assertTrue(sql.contains("used_points"));
        assertTrue(sql.contains("expired_points"));
        assertTrue(sql.contains("total_points"));
    }

    @Test
    void checkWalletLatestBalanceConsistency_joinsLatestLedgerPerDomain() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWalletLatestBalanceConsistency("MERCHANT");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("wallet_account"));
        assertTrue(sql.contains("wallet_ledger"));
        assertTrue(sql.contains("'MERCHANT'"));
        assertTrue(sql.contains("balance_after"));
    }

    @Test
    void checkRevenueSplitSumAndMissing_coverSettlement() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRevenueSplitSumConsistency();
        service.checkRevenueSplitMissingConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).queryForList(sqlCaptor.capture());
        List<String> sqls = sqlCaptor.getAllValues();
        assertTrue(sqls.get(0).contains("platform_cents"));
        assertTrue(sqls.get(0).contains("merchant_cents"));
        assertTrue(sqls.get(1).contains("order_revenue_split"));
        assertTrue(sqls.get(1).contains("PAID"));
        // 0 元订单在 RevenueSplitService#recordSplit 里是有意跳过记账的，
        // 巡检必须同样排除，否则这类订单每轮都被判 FAIL 且永远无法消解（假阳性）。
        assertTrue(sqls.get(1).contains("total_amount_cents > 0"));
    }

    @Test
    void checkWarehouseCouponWalletChecks_emitExpectedSql() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWarehouseNegativeConsistency();
        service.checkCouponOverQuotaConsistency();
        service.checkWalletLatestBalanceConsistency("LINE");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(3)).queryForList(sqlCaptor.capture());
        List<String> sqls = sqlCaptor.getAllValues();
        assertTrue(sqls.get(0).contains("warehouse_inventory"));
        assertTrue(sqls.get(1).contains("max_issue_count"));
        assertTrue(sqls.get(2).contains("wallet_account"));
        assertTrue(sqls.get(2).contains("'LINE'"));
    }

    @Test
    void fixInconsistency_orphanLot_upsertsInventory() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(21L);
        consistencyRecord.setCheckType("INVENTORY_ORPHAN_LOT");
        consistencyRecord.setCheckKey("CAB-X|SKU-Y");
        consistencyRecord.setActualValue("7");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(21L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(quantity)"), anyIntExtractor(),
                eq("CAB-X"), eq("SKU-Y"))).thenReturn(7);
        when(jdbcTemplate.update(startsWith("INSERT INTO device_sku_inventory"),
                eq("CAB-X"), eq("SKU-Y"), eq(7))).thenReturn(1);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 21L);
        assertTrue(outcome.fixed());
        assertTrue(outcome.message().contains("7"));
        assertEquals(DataConsistencyService.STATUS_FIXED, consistencyRecord.getStatus());
    }

    @Test
    void fixInconsistency_orphanLot_withChangedLotSum_rejectsStaleSnapshot() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(22L);
        consistencyRecord.setCheckType("INVENTORY_ORPHAN_LOT");
        consistencyRecord.setCheckKey("CAB-X|SKU-Y");
        consistencyRecord.setActualValue("7");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);
        when(consistencyRepository.findByIdForUpdate(22L)).thenReturn(java.util.Optional.of(consistencyRecord));
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(quantity)"), anyIntExtractor(),
                eq("CAB-X"), eq("SKU-Y"))).thenReturn(6);

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 22L);

        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("重新巡检"));
        assertEquals(DataConsistencyService.STATUS_FAIL, consistencyRecord.getStatus());
        verify(jdbcTemplate, never()).update(startsWith("INSERT INTO device_sku_inventory"),
                any(), any(), any());
    }

    @Test
    void fixInconsistency_pointsIdentity_isScanOnlyAndNeverOverwritesTotalPoints() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(22L);
        consistencyRecord.setCheckType("POINTS_IDENTITY");
        consistencyRecord.setCheckKey("9");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(22L)).thenReturn(java.util.Optional.of(consistencyRecord));

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 22L);

        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("仅巡检"));
        assertEquals(DataConsistencyService.STATUS_FAIL, consistencyRecord.getStatus());
        // total_points 是「累计发放」，巡检不得回写（CB-058 D）
        verify(jdbcTemplate, never()).update(startsWith("UPDATE member SET total_points"), (Object) any());
    }

    @Test
    void checkCrossLinkConsistency_recordsSaleRefundDisputeAndMerchantDrift() {
        when(jdbcTemplate.queryForList(contains("inventory_deducted")))
                .thenReturn(List.of(Map.of("order_id", "O-SALE", "reason", "INVENTORY_FLAG")));
        when(jdbcTemplate.queryForList(contains("REFUND_KEPT")))
                .thenReturn(List.of(Map.of("order_id", "O-RF")));
        when(jdbcTemplate.queryForList(contains("dispute_ticket")))
                .thenReturn(List.of(Map.of(
                        "ticket_id", "T-1",
                        "ticket_status", "OPEN",
                        "order_id", "O-D",
                        "order_status", "PAID")));
        when(jdbcTemplate.queryForList(contains("device_merchant")))
                .thenReturn(List.of(Map.of(
                        "order_id", "O-M",
                        "order_merchant", "M-OLD",
                        "device_merchant", "M-NEW")));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(eq("CROSS_LINK"), anyString()))
                .thenReturn(List.of());

        service.checkCrossLinkConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, times(4)).save(captor.capture());
        List<String> keys = captor.getAllValues().stream().map(DataConsistencyRecord::getCheckKey).toList();
        assertTrue(keys.contains("SALE|O-SALE"));
        assertTrue(keys.contains("RFINV|O-RF"));
        assertTrue(keys.contains("DSP|T-1"));
        assertTrue(keys.contains("ODV|O-M"));
        assertTrue(captor.getAllValues().stream().allMatch(r -> "CROSS_LINK".equals(r.getCheckType())));
    }

    @Test
    void fixInconsistency_crossLink_isManualOnly() {
        DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
        consistencyRecord.setId(23L);
        consistencyRecord.setCheckType("CROSS_LINK");
        consistencyRecord.setCheckKey("SALE|O-1");
        consistencyRecord.setStatus(DataConsistencyService.STATUS_FAIL);

        when(consistencyRepository.findByIdForUpdate(23L)).thenReturn(java.util.Optional.of(consistencyRecord));

        DataConsistencyService.FixOutcome outcome = service.fixInconsistencyDetailed(OPERATOR, 23L);
        assertFalse(outcome.fixed());
        assertTrue(outcome.message().contains("人工"));
    }

    @Test
    void checkWarehouseLedgerConsistency_recordsBalanceMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("warehouse_id", "WH-1", "sku_id", "SKU-1", "batch_no", "B-1",
                        "movement_sum", 10, "balance", 15)
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWarehouseLedgerConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("WAREHOUSE_LEDGER", captor.getValue().getCheckType());
        assertEquals("WH-1|SKU-1|B-1", captor.getValue().getCheckKey());
        assertEquals("10", captor.getValue().getExpectedValue());
        assertEquals("15", captor.getValue().getActualValue());
        assertTrue(captor.getValue().getErrorMessage().contains("仓账余额"));
    }

    @Test
    void checkDeviceLedgerConsistency_recordsBalanceMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("device_id", "DEV-1", "sku_id", "SKU-2", "batch_no", "B-2",
                        "movement_sum", 7, "balance", 5)
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkDeviceLedgerConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("DEVICE_LEDGER", captor.getValue().getCheckType());
        assertEquals("DEV-1|SKU-2|B-2", captor.getValue().getCheckKey());
        assertEquals("7", captor.getValue().getExpectedValue());
        assertEquals("5", captor.getValue().getActualValue());
        assertTrue(captor.getValue().getErrorMessage().contains("批次余额"));
    }

    @Test
    void checkOutboundHandoverConsistency_recordsBothDriftDirections() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("kind", "ORPHAN_TRANSIT", "outbound_id", 7L, "device_id", "CAB-A"),
                Map.of("kind", "STUCK_HANDOVER", "outbound_id", 8L, "device_id", "CAB-B")
        ));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOutboundHandoverConsistency();

        org.mockito.ArgumentCaptor<DataConsistencyRecord> captor =
                org.mockito.ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, times(2)).save(captor.capture());
        assertEquals("OUTBOUND_HANDOVER", captor.getAllValues().get(0).getCheckType());
        assertEquals("7|CAB-A", captor.getAllValues().get(0).getCheckKey());
        assertEquals("8|CAB-B", captor.getAllValues().get(1).getCheckKey());
        assertTrue(captor.getAllValues().stream().allMatch(r -> r.getErrorMessage() != null));
    }

    @Test
    void checkWarehouseReservationConsistency_consistentRowsProduceNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString())).thenReturn(List.of());

        service.checkWarehouseReservationConsistency();

        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkWarehouseReservationConsistency_recordsOversubscribedBatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of(
                "warehouse_id", "WH-1", "sku_id", "SKU-1", "batch_no", "B1", "actual", 5, "expected", 8)));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString())).thenReturn(List.of());

        service.checkWarehouseReservationConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("WAREHOUSE_RESERVED", captor.getValue().getCheckType());
        assertTrue(captor.getValue().getErrorMessage().contains("出库预留 8 超过仓存 5"));
    }

    @Test
    void checkOutboundHandoverConsistency_flagsCancelledHeaderWithReceivedLine() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of(
                "kind", "CANCELLED_HAS_RECEIVED", "outbound_id", 9L, "device_id", "CAB-A")));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString())).thenReturn(List.of());

        service.checkOutboundHandoverConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertTrue(captor.getValue().getErrorMessage().contains("整单取消状态错误"));
    }

    @Test
    void checkWalletLedgerSumConsistency_recordsBothWalletsMismatch() {
        // V388 后三域共用 wallet_account/ledger，按 WHERE domain='X' 关键字分开打桩
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("'MERCHANT'")))
                .thenReturn(List.of(Map.of("owner_id", "M-1", "expected", 700, "actual", 800)));
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("'LINE'")))
                .thenReturn(List.of(Map.of("owner_id", "9", "expected", 300, "actual", 250)));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWalletLedgerSumConsistency("MERCHANT");
        service.checkWalletLedgerSumConsistency("LINE");

        org.mockito.ArgumentCaptor<DataConsistencyRecord> captor =
                org.mockito.ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, times(2)).save(captor.capture());
        assertEquals("MERCHANT_WALLET_LEDGER_SUM", captor.getAllValues().get(0).getCheckType());
        assertEquals("M-1", captor.getAllValues().get(0).getCheckKey());
        assertEquals("LINE_WALLET_LEDGER_SUM", captor.getAllValues().get(1).getCheckType());
        assertEquals("9", captor.getAllValues().get(1).getCheckKey());

        // 口径钉死：剔除提现冻结/解冻备忘行，且以 balance_cents（非 balance-frozen）为期望值
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).queryForList(sqlCaptor.capture());
        for (String sql : sqlCaptor.getAllValues()) {
            assertTrue(sql.contains("WITHDRAW_FREEZE"), sql);
            assertTrue(sql.contains("WITHDRAW_RELEASE"), sql);
            assertTrue(sql.contains("balance_cents"), sql);
            assertFalse(sql.contains("frozen_cents"), sql);
        }
    }

    @Test
    void runConsistencyCheck_coversAllThreeWalletDomains() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.runConsistencyCheck();

        // 回归钉子：V388 统一后补货员钱包一度完全没有对账判据（只有 MERCHANT/LINE 两个手写副本）。
        // 三域判据必须由 WALLET_DOMAINS 循环生成，新增域自动被覆盖。
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        List<String> walletSqls = sqlCaptor.getAllValues().stream()
                .filter(sql -> sql.contains("wallet_account") || sql.contains("wallet_ledger"))
                .toList();
        for (String domain : List.of("MERCHANT", "LINE", "STAFF")) {
            assertTrue(walletSqls.stream().anyMatch(sql -> sql.contains("'" + domain + "'")),
                    "钱包对账缺少 " + domain + " 域判据");
        }
    }

    @Test
    void checkWalletLedgerChainConsistency_usesLagAndSkewsMemoRows() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWalletLedgerChainConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        // 链判据补的是「Σ 和最近快照同时看不出中间行被改」的盲区
        assertTrue(sql.contains("LAG(l.balance_after) OVER (PARTITION BY l.domain, l.owner_id"), sql);
        // 冻结/解冻备忘行不动总余额 ⇒ 本期影响必须计 0，否则每笔提现都报断链
        assertTrue(sql.contains("THEN 0 ELSE l.amount_cents END AS effect_cents"), sql);
        // 每域首行没有上一行，比较它 = 恒假阳性
        assertTrue(sql.contains("prev_balance IS NOT NULL"), sql);
        // 🔴 单次扫三域：类型共用，按域拆跑会把其它域的在案 FAIL 误判成已修复
        assertFalse(sql.contains("WHERE l.domain"), sql);
    }

    @Test
    void checkWalletLedgerChainConsistency_recordsBrokenMiddleRow() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of(
                "domain", "STAFF", "owner_id", "77", "ledger_id", 501L,
                "prev_balance", 600L, "effect_cents", -200L, "balance_after", 999L)));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(
                anyString(), anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWalletLedgerChainConsistency();

        org.mockito.ArgumentCaptor<DataConsistencyRecord> captor =
                org.mockito.ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("WALLET_LEDGER_CHAIN", captor.getValue().getCheckType());
        assertEquals("STAFF|501", captor.getValue().getCheckKey());
        assertEquals("400", captor.getValue().getExpectedValue());
        assertEquals("999", captor.getValue().getActualValue());
    }

    @Test
    void checkInventoryConsistency_onlyForLotLedgerDevices() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryConsistency();

        // 口径钉死：只对已启用批次账本（存在任意 lot 行）的柜机校验，
        // 否则无批次柜机（演示柜）会永久报「汇总≠批次」假阳性
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        assertTrue(sqlCaptor.getValue().contains("EXISTS (SELECT 1 FROM device_sku_lot"),
                sqlCaptor.getValue());
        assertTrue(sqlCaptor.getValue().contains("device_sku_inventory"));
    }

    // ── S15 欠账修复：18 条巡检规则的正负夹具（2026-11-13，欠账批）──
    // 正例=合法空态不报红 + SQL 形态钉住；负例=构造真违规行 ⇒ save 断言。

    @Test
    void checkPaymentConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPaymentConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("payment_operation"), "SQL 应含 payment_operation（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkPaymentConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("order_id", "O-P", "expected_cents", 100, "net_paid", 90)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPaymentConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("PAYMENT_AMOUNT", saved.getCheckType());
        assertEquals("O-P", saved.getCheckKey());
        assertEquals("100", saved.getExpectedValue());
        assertEquals("90", saved.getActualValue());
    }

    @Test
    void checkInventoryConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("device_sku_lot"), "SQL 应含 device_sku_lot（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkInventoryConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("device_id", "D1", "sku_id", "S1", "expected_qty", 5, "lot_qty", 3)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("INVENTORY_MISMATCH", saved.getCheckType());
        assertEquals("D1|S1", saved.getCheckKey());
        assertEquals("5", saved.getExpectedValue());
        assertEquals("3", saved.getActualValue());
    }

    @Test
    void checkInventoryOrphanLotConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryOrphanLotConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("device_sku_lot"), "SQL 应含 device_sku_lot（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkInventoryOrphanLotConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("device_id", "D2", "sku_id", "S2", "lot_qty", 7)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryOrphanLotConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("INVENTORY_ORPHAN_LOT", saved.getCheckType());
        assertEquals("D2|S2", saved.getCheckKey());
        assertEquals("0", saved.getExpectedValue());
        assertEquals("7", saved.getActualValue());
    }

    @Test
    void checkInventoryNoLotLedgerConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryNoLotLedgerConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("device_sku_inventory"), "SQL 应含 device_sku_inventory（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkInventoryNoLotLedgerConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("device_id", "D3", "sku_id", "S3", "expected_qty", 9, "slot_cnt", 2)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkInventoryNoLotLedgerConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("INVENTORY_NO_LOT_LEDGER", saved.getCheckType());
        assertEquals("D3|S3", saved.getCheckKey());
        assertEquals("9", saved.getExpectedValue());
        assertEquals("0", saved.getActualValue());
    }

    @Test
    void checkPointsConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPointsConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("member_points_log"), "SQL 应含 member_points_log（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkPointsConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("member_id", "M1", "expected", 500, "calculated", 400)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPointsConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("POINTS_BALANCE", saved.getCheckType());
        assertEquals("M1", saved.getCheckKey());
        assertEquals("500", saved.getExpectedValue());
        assertEquals("400", saved.getActualValue());
    }

    @Test
    void checkPointsIdentityConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPointsIdentityConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("member"), "SQL 应含 member（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkPointsIdentityConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("member_id", "M2", "expected", 100, "calculated", 90)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPointsIdentityConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("POINTS_IDENTITY", saved.getCheckType());
        assertEquals("M2", saved.getCheckKey());
        assertEquals("100", saved.getExpectedValue());
        assertEquals("90", saved.getActualValue());
    }

    @Test
    void checkCouponIssuedConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponIssuedConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("user_coupon"), "SQL 应含 user_coupon（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkCouponIssuedConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("coupon_def_id", "C1", "expected", 10, "actual", 8)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponIssuedConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("COUPON_ISSUED", saved.getCheckType());
        assertEquals("C1", saved.getCheckKey());
        assertEquals("10", saved.getExpectedValue());
        assertEquals("8", saved.getActualValue());
    }

    @Test
    void checkWalletBalanceConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWalletBalanceConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("payment_operation"), "SQL 应含 payment_operation（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkWalletBalanceConsistency_recordsTrueMismatch() {
        // §04#10 后本检查跑两条 SQL（主比对 + 孤儿流水），按顺序 stub
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(List.of(Map.of("user_id", "U1", "expected", 50, "actual", 40, "no_flow", false)))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWalletBalanceConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getAllValues().stream()
                .filter(r -> "U1".equals(r.getCheckKey())).findFirst().orElseThrow();
        assertEquals("WALLET_BALANCE", saved.getCheckType());
        assertEquals("50", saved.getExpectedValue());
        assertEquals("40", saved.getActualValue());
    }

    @Test
    void checkOrderLineSumConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOrderLineSumConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("cabinet_order_line"), "SQL 应含 cabinet_order_line（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkOrderLineSumConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("line_key", "O1|S1", "expected", 30, "actual", 40)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOrderLineSumConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("ORDER_LINE_SUM", saved.getCheckType());
        assertEquals("O1|S1", saved.getCheckKey());
        assertEquals("30", saved.getExpectedValue());
        assertEquals("40", saved.getActualValue());
    }

    @Test
    void checkCouponUsedLinkConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponUsedLinkConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("user_coupon"), "SQL 应含 user_coupon（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkCouponUsedLinkConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("order_id", "O2", "order_discount", 20, "coupon_discount", 10, "order_coupon_id", "C1", "user_coupon_id", "C2")));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponUsedLinkConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("COUPON_USED_LINK", saved.getCheckType());
        assertEquals("O2", saved.getCheckKey());
        assertEquals("20", saved.getExpectedValue());
        assertEquals("10", saved.getActualValue());
    }

    @Test
    void checkCouponOverQuotaConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponOverQuotaConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("coupon_definition"), "SQL 应含 coupon_definition（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkCouponOverQuotaConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("coupon_def_id", "C3", "expected", 5, "actual", 8)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCouponOverQuotaConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("COUPON_OVER_QUOTA", saved.getCheckType());
        assertEquals("C3", saved.getCheckKey());
        assertEquals("5", saved.getExpectedValue());
        assertEquals("8", saved.getActualValue());
    }

    @Test
    void checkRevenueSplitSumConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRevenueSplitSumConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("order_revenue_split"), "SQL 应含 order_revenue_split（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkRevenueSplitSumConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("split_id", 1, "order_id", "O3", "expected", 100, "actual", 80)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRevenueSplitSumConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("REVENUE_SPLIT_SUM", saved.getCheckType());
        assertEquals("O3|1", saved.getCheckKey());
        assertEquals("100", saved.getExpectedValue());
        assertEquals("80", saved.getActualValue());
    }

    @Test
    void checkRevenueSplitMissingConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRevenueSplitMissingConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("order_revenue_split"), "SQL 应含 order_revenue_split（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkRevenueSplitMissingConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("order_id", "O4", "expected", 50)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRevenueSplitMissingConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("REVENUE_SPLIT_MISSING", saved.getCheckType());
        assertEquals("O4", saved.getCheckKey());
        assertEquals("50", saved.getExpectedValue());
        assertEquals("0", saved.getActualValue());
    }

    // ---------- MA-270：已退款订单的分账毛额必须按净额回算 ----------

    /** 判据形态锚点：SQL 必须是「冻结毛额 − refunded」的净额式子，不能退回只看 total 或只看 gross。 */
    @Test
    void checkRevenueSplitRefundStaleConsistency_sqlUsesNetExpression() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString())).thenReturn(List.of());

        service.checkRevenueSplitRefundStaleConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("order_revenue_split"), sql);
        assertTrue(sql.contains("paid_amount_cents"), "净额基数必须是冻结毛额列：" + sql);
        assertTrue(sql.contains("refunded_cents"), "净额必须扣 refunded：" + sql);
        assertTrue(sql.contains("GREATEST(0"), "净额须为 max(0, 毛额−已退)：" + sql);
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkRevenueSplitRefundStaleConsistency_recordsStaleGross() {
        // dev 库实锤那单：paid=586、refunded=293 ⇒ 净额 293，分账仍记 586
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("order_id", "O-REFUND", "split_id", "S1", "expected", 293, "actual", 586)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRevenueSplitRefundStaleConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("REVENUE_SPLIT_REFUND_STALE", saved.getCheckType());
        assertEquals("O-REFUND|S1", saved.getCheckKey());
        assertEquals("293", saved.getExpectedValue());
        assertEquals("586", saved.getActualValue());
    }

    /** B3（V485）：退款流水判据——合法空态不报红，且 SQL 双侧都查（流水 LEFT JOIN 订单）。 */
    @Test
    void checkRefundFlowVsOrderConsistency_consistentRowNotReturnedBySql() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString())).thenReturn(List.of());

        service.checkRefundFlowVsOrderConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("refund_flow"), sql);
        assertTrue(sql.contains("cabinet_order"), "必须 JOIN 订单表（FAILED 排除/聚合对照）：" + sql);
        assertTrue(sql.contains("refunded_cents"), "对照真值必须是订单聚合列：" + sql);
        assertTrue(sql.contains("SUM(amount_cents)"), "流水侧必须逐单合计：" + sql);
        verify(consistencyRepository, never()).save(any());
    }

    /** B3：流水合计 ≠ 订单聚合 ⇒ 记 FAIL（埋点漏记/双记）。 */
    @Test
    void checkRefundFlowVsOrderConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("order_id", "O-FLOW", "expected", 500, "actual", 300)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkRefundFlowVsOrderConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("REFUND_FLOW_VS_ORDER_MISMATCH", saved.getCheckType());
        assertEquals("O-FLOW", saved.getCheckKey());
        assertEquals("500", saved.getExpectedValue());
        assertEquals("300", saved.getActualValue());
    }

    /** 退多收成功后必须回算分账 —— 否则「钱退了、分账还按原毛额分」。 */
    @Test
    void fixOrderLineSum_afterOverchargeRefund_adjustsSplit() {
        DataConsistencyRecord record = new DataConsistencyRecord();
        record.setId(31L);
        record.setCheckType("ORDER_LINE_SUM");
        record.setCheckKey("O-MULTI|SKU-1");
        record.setStatus(DataConsistencyService.STATUS_FAIL);
        when(consistencyRepository.findByIdForUpdate(31L)).thenReturn(java.util.Optional.of(record));

        when(jdbcTemplate.queryForList(startsWith("SELECT ol.quantity"), eq("O-MULTI"), eq("SKU-1")))
                .thenReturn(List.of(Map.of("quantity", 1, "unit_price_cents", 100,
                        "line_amount_cents", 150, "total_amount_cents", 200)));
        when(jdbcTemplate.query(startsWith("SELECT COUNT(*) FROM cabinet_order_line WHERE order_id"),
                anyIntExtractor(), eq("O-MULTI"))).thenReturn(1);
        // 净入账 300 > 新头 150 ⇒ 退多收 150
        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-MULTI")))
                .thenReturn(300);

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-MULTI");
        order.setPaidAmountCents(300);
        order.setRefundedCents(0);
        when(cabinetOrderRepository.findByIdForUpdate("O-MULTI"))
                .thenReturn(java.util.Optional.of(order));
        when(cabinetOrderRepository.findById("O-MULTI")).thenReturn(java.util.Optional.of(order));

        assertTrue(service.fixInconsistency(OPERATOR, 31L));

        verify(orderPaymentService).refundOrder(eq(order), eq(150), anyString());
        verify(revenueSplitService).adjustSplitAfterPartialRefund(eq(order), eq(false));
    }

    /** MA-270 真栈复现的缺口：PAYMENT_AMOUNT 退多收同样必须回算分账（此前只接在订单行路径）。 */
    @Test
    void fixPaymentAmount_afterOverchargeRefund_adjustsSplit() {
        DataConsistencyRecord record = new DataConsistencyRecord();
        record.setId(41L);
        record.setCheckType("PAYMENT_AMOUNT");
        record.setCheckKey("O-PAY");
        record.setExpectedValue("800");
        record.setActualValue("1000");
        record.setStatus(DataConsistencyService.STATUS_FAIL);
        when(consistencyRepository.findByIdForUpdate(41L)).thenReturn(java.util.Optional.of(record));

        when(jdbcTemplate.query(startsWith("SELECT COALESCE(SUM(CASE"), anyIntExtractor(), eq("O-PAY")))
                .thenReturn(1000);

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-PAY");
        order.setStatus("PAID");
        order.setPaidAmountCents(1000);
        order.setTotalAmountCents(800);
        order.setRefundedCents(0);
        when(cabinetOrderRepository.findByIdForUpdate("O-PAY"))
                .thenReturn(java.util.Optional.of(order));
        when(cabinetOrderRepository.findById("O-PAY")).thenReturn(java.util.Optional.of(order));

        assertTrue(service.fixInconsistency(OPERATOR, 41L));

        verify(orderPaymentService).refundOrder(eq(order), eq(200), anyString());
        verify(revenueSplitService).adjustSplitAfterPartialRefund(eq(order), eq(false));
    }

    @Test
    void checkWarehouseNegativeConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWarehouseNegativeConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("warehouse_inventory"), "SQL 应含 warehouse_inventory（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkWarehouseNegativeConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("warehouse_id", "W1", "sku_id", "S1", "batch_no", "B1", "expected", 0, "actual", -5)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWarehouseNegativeConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("WAREHOUSE_NEGATIVE", saved.getCheckType());
        assertEquals("W1|S1|B1", saved.getCheckKey());
        assertEquals("0", saved.getExpectedValue());
        assertEquals("-5", saved.getActualValue());
    }

    @Test
    void checkWarehouseLedgerConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWarehouseLedgerConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("warehouse_movement"), "SQL 应含 warehouse_movement（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkWarehouseLedgerConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("warehouse_id", "W2", "sku_id", "S2", "batch_no", "B2", "movement_sum", 10, "balance", 9)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkWarehouseLedgerConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("WAREHOUSE_LEDGER", saved.getCheckType());
        assertEquals("W2|S2|B2", saved.getCheckKey());
        assertEquals("10", saved.getExpectedValue());
        assertEquals("9", saved.getActualValue());
    }

    @Test
    void checkOutboundHandoverConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOutboundHandoverConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("warehouse_in_transit"), "SQL 应含 warehouse_in_transit（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkOutboundHandoverConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("kind", "ORPHAN_TRANSIT", "outbound_id", "OB1", "device_id", "D5")));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkOutboundHandoverConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("OUTBOUND_HANDOVER", saved.getCheckType());
        assertEquals("OB1|D5", saved.getCheckKey());
        assertEquals("ORPHAN_TRANSIT", saved.getExpectedValue());
        assertEquals("MISMATCH", saved.getActualValue());
    }

    @Test
    void checkDeviceLedgerConsistency_consistentNoViolation() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkDeviceLedgerConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("inventory_movement"), "SQL 应含 inventory_movement（判据形态被改则这里红）：" + sql.substring(0, 120));
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkDeviceLedgerConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("device_id", "D6", "sku_id", "S6", "batch_no", "B6", "movement_sum", 12, "balance", 10)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkDeviceLedgerConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("DEVICE_LEDGER", saved.getCheckType());
        assertEquals("D6|S6|B6", saved.getCheckKey());
        assertEquals("12", saved.getExpectedValue());
        assertEquals("10", saved.getActualValue());
    }

    @Test
    void checkCrossLinkConsistency_consistentNoViolation() {
        // crosslink 是 4 个子检查的合集（每个子检查各调一次 queryForList）
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCrossLinkConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        assertTrue(
                sqlCaptor.getAllValues().stream().anyMatch(q -> q.contains("inventory_movement")),
                "任一子检查 SQL 应含 inventory_movement（判据形态被改则这里红）");
        verify(consistencyRepository, never()).save(any());
    }

    @Test
    void checkCrossLinkConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(Map.of("order_id", "O5", "reason", "INVENTORY_FLAG")));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());

        service.checkCrossLinkConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, atLeastOnce()).save(captor.capture());
        // 4 个子检查各按自己的键形落一条：取 SALE|O5 那条（MissingSale 子检查）
        DataConsistencyRecord saved = captor.getAllValues().stream()
                .filter(r -> "SALE|O5".equals(r.getCheckKey()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("应有一条 SALE|O5 的 CROSS_LINK 记录，实际：" + captor.getAllValues()));
        assertEquals("CROSS_LINK", saved.getCheckType());
        assertEquals("SALE|O5", saved.getCheckKey());
        assertEquals("SALE_OK", saved.getExpectedValue());
        assertEquals("INVENTORY_FLAG", saved.getActualValue());
    }

    // —— P1-7 次生风险：INT 金额列逼近上限 ————————————————————————————————

    /**
     * 🔴 P1-7 次生风险回归钉：某 INT 金额列越过阈值必须报出来。
     *
     * <p>报告 §03 P1-7 说「55 个 INT 金额列对聚合列是潜在溢出面」，但实测**真聚合列
     * （gmv / total_sales / total_spent_cents）已全是 BIGINT** —— 54 个 INT 里没有一个是聚合列。
     * 所以本规则不驱动改类型（{@code ALTER TYPE integer→bigint} 会重写整表 + 独占锁），
     * 而是兜「未来有人把聚合值写进单笔列」这种误用。
     */
    @Test
    void checkIntMoneyColumnOverflow_alertsWhenColumnNearsIntLimit() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(
                        List.of(Map.of("t", "cabinet_order", "c", "total_amount_cents")),
                        List.of(Map.of("col_key", "cabinet_order.total_amount_cents", "mx", 200_000_000L)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);

        service.checkIntMoneyColumnOverflow();

        ArgumentCaptor<DataConsistencyRecord> captor =
                ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        DataConsistencyRecord saved = captor.getValue();
        assertEquals("INT_MONEY_OVERFLOW", saved.getCheckType());
        assertEquals("cabinet_order.total_amount_cents", saved.getCheckKey());
        assertEquals("200000000", saved.getActualValue());
    }

    /** 未越阈值不得误报（否则巡检天天刷屏、真告警被淹没）。 */
    @Test
    void checkIntMoneyColumnOverflow_silentWhenBelowThreshold() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(
                        List.of(Map.of("t", "cabinet_order", "c", "total_amount_cents")),
                        List.of(Map.of("col_key", "cabinet_order.total_amount_cents", "mx", 99_999_999L)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);

        service.checkIntMoneyColumnOverflow();

        verify(consistencyRepository, never()).save(any());
    }

    // —— P1-7 主判据：累计消费两套真相对账 ——————————————————————————

    /** 真异常必须先报红：两列漂移就是「同名的累计消费在两个单位上各存一份」。 */
    @Test
    void checkMemberTotalSpentConsistency_recordsTrueMismatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("member_id", "9", "expected", 1999L, "calculated", 1000L)));
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);

        service.checkMemberTotalSpentConsistency();

        ArgumentCaptor<DataConsistencyRecord> captor =
                ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository).save(captor.capture());
        assertEquals("MEMBER_TOTAL_SPENT", captor.getValue().getCheckType());
        assertEquals("1999", captor.getValue().getExpectedValue());
        assertEquals("1000", captor.getValue().getActualValue());
    }

    /** 合法空态不得报红（否则巡检天天刷屏、真告警被淹没）。 */
    @Test
    void checkMemberTotalSpentConsistency_consistentRowNotReturnedBySql() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkMemberTotalSpentConsistency();

        verify(consistencyRepository, never()).save(any());
    }

    /** 动态扫描必须真的拼出 UNION ALL + MAX(ABS(...))：写死清单就失去了「覆盖未来新列」的意义。 */
    @Test
    void checkIntMoneyColumnOverflow_buildsUnionAllQuery() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(
                        List.of(
                                Map.of("t", "cabinet_order", "c", "total_amount_cents"),
                                Map.of("t", "user_account", "c", "balance_cents")),
                        List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);

        service.checkIntMoneyColumnOverflow();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).queryForList(sqlCaptor.capture());
        String unionSql = sqlCaptor.getAllValues().get(1);
        assertTrue(unionSql.contains("UNION ALL"), "必须拼成一条 UNION ALL，避免 N 次往返");
        assertTrue(unionSql.contains("MAX(ABS(total_amount_cents))"));
        assertTrue(unionSql.contains("MAX(ABS(balance_cents))"));
        assertTrue(unionSql.contains("information_schema") == false, "第二条查询不该再扫元数据");
    }

    /**
     * S15 正夹具：合法空态（balance=Σflow 且无负余额）不落任何 FAIL 记录。
     */
    @Test
    void checkPlatformFundIdentityConsistency_consistentRowNotReturnedBySql() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPlatformFundIdentityConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getAllValues().get(0);
        assertTrue(sql.contains("platform_fund_account"), "SQL 应含 platform_fund_account");
        verify(consistencyRepository, never()).save(any());
    }

    /**
     * 审计 §10#72：平台资金池恒等式巡检（balance = Σflow）此前完全缺失——只备付缺口告警，
     * 台账写坏或余额被负向写成天文数字都不会有人知道。这里钉住 SQL 口径与落 FAIL 记录。
     */
    @Test
    void checkPlatformFundIdentityConsistency_recordsBalanceVsFlowGap() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of(
                Map.of("account_id", 1L, "channel", "WECHAT", "balance_cents", 500L,
                        "flow_sum", 400L, "kind", "BALANCE_NE_FLOW_SUM"),
                Map.of("account_id", 2L, "channel", "ALIPAY", "balance_cents", -100L,
                        "flow_sum", -100L, "kind", "NEGATIVE_BALANCE")));
        when(consistencyRepository.findByCheckTypeAndCheckKeyAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        when(consistencyRepository.findByCheckTypeAndStatus(anyString(), anyString()))
                .thenReturn(List.of());

        service.checkPlatformFundIdentityConsistency();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).queryForList(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("platform_fund_account"));
        assertTrue(sql.contains("platform_fund_flow"));
        assertTrue(sql.contains("SUM(f.amount_cents)"), "恒等式基数必须是流水合计");
        assertTrue(sql.contains("balance_cents < 0"), "负余额必须单列检出");

        ArgumentCaptor<DataConsistencyRecord> captor = ArgumentCaptor.forClass(DataConsistencyRecord.class);
        verify(consistencyRepository, times(2)).save(captor.capture());
        assertEquals(DataConsistencyService.PLATFORM_FUND_IDENTITY, captor.getAllValues().get(0).getCheckType());
        assertEquals("1", captor.getAllValues().get(0).getCheckKey());
        assertEquals("balance=-100", captor.getAllValues().get(1).getActualValue());
    }
}
