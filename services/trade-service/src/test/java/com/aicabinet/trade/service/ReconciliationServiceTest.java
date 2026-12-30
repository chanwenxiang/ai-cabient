package com.aicabinet.trade.service;

import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.reconciliation.PlatformBillLine;
import com.aicabinet.trade.reconciliation.PlatformBillProviderRegistry;
import com.aicabinet.trade.service.support.ReconciliationServiceSupport;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.PaymentPlatformBillLineMapper;
import com.aicabinet.trade.mapper.PaymentReconciliationMapper;
import com.aicabinet.trade.domain.PaymentReconciliation;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceTest {

    @Mock private PaymentReconciliationMapper reconRepository;
    @Mock private PaymentPlatformBillLineMapper billLineRepository;
    @Mock private PaymentOperationMapper paymentOperationRepository;
    @Mock private RechargeOrderMapper rechargeRepository;
    @Mock private PlatformBillProviderRegistry billProviderRegistry;
    @Mock private CabinetMetrics cabinetMetrics;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private AdminAuditService auditService;
    @Mock private ChannelFeeLedgerService channelFeeLedgerService;

    private ReconciliationService service;

    @BeforeEach
    void setUp() {
        ReconciliationServiceSupport support = new ReconciliationServiceSupport(
                billLineRepository, paymentOperationRepository, rechargeRepository,
                billProviderRegistry, new ObjectMapper(), cabinetMetrics, distributedLockService);
        service = new ReconciliationService(reconRepository, support, null, null, systemConfigService, auditService,
                channelFeeLedgerService);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        org.mockito.Mockito.lenient().when(paymentOperationRepository.sumGatewayRechargeRefundBetween(any(), any()))
                .thenReturn(0L);
        org.mockito.Mockito.lenient().when(paymentOperationRepository.sumRechargeRefundByChannel(any(), any(), anyString()))
                .thenReturn(0L);
        org.mockito.Mockito.lenient().when(paymentOperationRepository.findRechargeRefundOrderIdsBetween(any(), any(), any()))
                .thenReturn(List.of());
        // 2026-12-10 复审 #23：advisory xact lock 改 try 版本（拿不到立刻 409），未桩时 mock 返回 null
        // 会被判成「已被别的事务持有」⇒ 所有 runDaily 用例 409。
        org.mockito.Mockito.lenient().when(reconRepository.tryLockDailyRecon(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
    }

    /** 2026-12-30：FAILED 批次详情须透传 errorMessage，运营不用翻审计。 */
    @Test
    void getDetail_failedBatch_exposesErrorMessage() {
        PaymentReconciliation recon = new PaymentReconciliation();
        recon.setReconId(9L);
        recon.setReconDate(LocalDate.of(2026, 12, 28));
        recon.setChannel("ALIPAY");
        recon.setStatus("FAILED");
        recon.setDetail("{\"error\":\"failed to unzip alipay bill [httpStatus=200;contentType=application/zip]\"}");
        when(reconRepository.findById(9L)).thenReturn(Optional.of(recon));
        when(billLineRepository.findByReconId(9L)).thenReturn(List.of());

        var detail = service.getDetail(1L, 9L);

        assertNotNull(detail.summary().errorMessage());
        assertTrue(detail.summary().errorMessage().contains("failed to unzip alipay bill"));
        assertTrue(detail.summary().errorMessage().contains("httpStatus=200"));
    }

    /** 重跑失败：状态/金额不动，失败原因合并进 detail.error 供详情页展示。 */
    @Test
    void recordFailedRun_existingBatch_mergesErrorKeepsStatus() throws Exception {
        PaymentReconciliation existing = new PaymentReconciliation();
        existing.setReconId(9L);
        existing.setReconDate(LocalDate.of(2026, 12, 28));
        existing.setChannel("ALIPAY");
        existing.setStatus("MATCHED");
        existing.setDetail("{\"platformLineCount\":3}");
        LocalDate date = LocalDate.of(2026, 12, 28);
        when(reconRepository.findByReconDateAndChannel(date, "ALIPAY"))
                .thenReturn(Optional.of(existing));
        when(reconRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        ReconciliationServiceSupport support = new ReconciliationServiceSupport(
                billLineRepository, paymentOperationRepository, rechargeRepository,
                billProviderRegistry, new ObjectMapper(), cabinetMetrics, distributedLockService);
        ReconciliationService withAlert = new ReconciliationService(reconRepository, support,
                null, mock(OpsAlertDispatcher.class), systemConfigService, auditService,
                channelFeeLedgerService);

        withAlert.recordFailedRun(date, "ALIPAY", "failed to unzip alipay bill [httpStatus=200]");

        assertEquals("MATCHED", existing.getStatus());
        var detail = new ObjectMapper().readTree(existing.getDetail());
        assertEquals(3, detail.get("platformLineCount").asInt());
        assertTrue(detail.get("error").asText().contains("failed to unzip"));
        verify(reconRepository).save(existing);
    }

    @Test
    void runDaily_matchedWhenPlatformEqualsLedger() {        LocalDate date = LocalDate.of(2024, 6, 1);
        ZoneId zone = ZoneId.systemDefault();
        Instant start = date.atStartOfDay(zone).toInstant();

        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(350L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of("ORD-1"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of(
                new PlatformBillLine("P1", "ORD-1", 350, start, "PAY", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) {
                r.setReconId(1L);
            }
            return r;
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        assertEquals("MATCHED", result.status());
        assertEquals(350, result.platformTotal());
        assertEquals(350, result.ledgerTotal());
        assertEquals(1, result.matchedCount());
        verify(cabinetMetrics, never()).recordReconciliationMismatch();
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(100000001L),
                org.mockito.ArgumentMatchers.eq("RECONCILIATION_RUN"),
                org.mockito.ArgumentMatchers.eq("PAYMENT_RECONCILIATION"),
                org.mockito.ArgumentMatchers.eq("1"),
                org.mockito.ArgumentMatchers.contains("rebuilt=false"));
    }

    /** R22 §8.4：两侧都无数据 ⇒ EMPTY，不再冒充 MATCHED。 */
    @Test
    void runDaily_bothSidesEmpty_marksEmpty() {
        LocalDate date = LocalDate.of(2024, 6, 3);
        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(0L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of());
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(4L);
            return r;
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        assertEquals("EMPTY", result.status());
        assertEquals(0, result.platformTotal());
        assertEquals(0, result.ledgerTotal());
        verify(cabinetMetrics, never()).recordReconciliationMismatch();
    }

    /**
     * 2026-12-15：平台「未提供账单」（支付宝零交易日返回 HTML 错误页）不是故障。
     *
     * <p>台账侧也为空 ⇒ 落 {@code EMPTY}、不告警、metric 不点；detail 里留 {@code platformBillMissing}
     * 与原始摘要，运营仍能看出「当天没拿到账单」。</p>
     */
    @Test
    void runDaily_platformBillNotProvidedAndLedgerEmpty_marksEmptyWithoutAlert() throws Exception {
        LocalDate date = LocalDate.of(2024, 6, 4);
        when(reconRepository.findByReconDateAndChannel(date, "ALIPAY")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("ALIPAY"))).thenReturn(0L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("ALIPAY")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("ALIPAY", date)).thenThrow(
                new com.aicabinet.trade.reconciliation.PlatformBillNotProvidedException(
                        "alipay bill download is markup", "<h1>Error</h1> <p>"));
        // ALIPAY 走渠道手续费台账；未桩时 mock 返回 null，detail 构建期会 NPE 被 catch 吞掉
        when(channelFeeLedgerService.recordDailyFee(any(), any(), any(), anyLong()))
                .thenReturn(new ChannelFeeLedgerService.FeePosting(0L, "NONE"));
        java.util.List<String> details = new java.util.ArrayList<>();
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(7L);
            if (r.getDetail() != null) details.add(r.getDetail());
            return r;
        });

        var result = service.runDaily(100000001L, date, "ALIPAY");

        assertEquals("EMPTY", result.status(), "平台没给账单 + 台账也空 = 零交易日，不是失败");
        assertEquals(0, result.platformTotal());
        verify(cabinetMetrics, never()).recordReconciliationMismatch();
        String detail = details.isEmpty() ? "" : details.get(details.size() - 1);
        assertTrue(detail.contains("\"platformBillMissing\":true"), "detail 须标注平台未提供账单：" + detail);
        assertTrue(detail.contains("h1"), "detail 须保留原始摘要便于回溯：" + detail);
    }

    /**
     * 2026-12-15：平台没给账单但**台账侧有交易** ⇒ 不能当平账，必须落 MISMATCH 并告警。
     *
     * <p>这是「平台说无账单、我们却收了钱」的真问题（下载失败 / 账单未生成 / 渠道漏单）。</p>
     */
    @Test
    void runDaily_platformBillNotProvidedButLedgerHasOrders_marksMismatch() {
        LocalDate date = LocalDate.of(2024, 6, 5);
        when(reconRepository.findByReconDateAndChannel(date, "ALIPAY")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("ALIPAY"))).thenReturn(500L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("ALIPAY")))
                .thenReturn(List.of("ORD-ALIPAY-1"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("ALIPAY", date)).thenThrow(
                new com.aicabinet.trade.reconciliation.PlatformBillNotProvidedException(
                        "alipay bill download is markup", "<h1>Error</h1> <p>"));
        when(channelFeeLedgerService.recordDailyFee(any(), any(), any(), anyLong()))
                .thenReturn(new ChannelFeeLedgerService.FeePosting(0L, "NONE"));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(8L);
            return r;
        });

        var result = service.runDaily(100000001L, date, "ALIPAY");

        assertEquals("MISMATCH", result.status(), "台账有交易却没账单 ⇒ 必须显性判差异");
        assertEquals(-500L, result.diffCents());
        verify(cabinetMetrics).recordReconciliationMismatch();
    }

    /// P3-待定②（口径 C，拍板材料 docs/PENDING_DECISIONS_5_2026-11-13.md）：重跑原地更新——
    /// reconId/createdAt 承接旧行（audit 处置痕迹不脱链），不物理删除主行，仅明细行清后重写。
    @Test
    void runDaily_rerun_reusesReconIdInPlaceWithoutDeletingRow() {
        LocalDate date = LocalDate.of(2024, 6, 2);
        ZoneId zone = ZoneId.systemDefault();
        Instant start = date.atStartOfDay(zone).toInstant();
        Instant firstRunAt = Instant.parse("2024-06-02T09:00:00Z");

        PaymentReconciliation existing = new PaymentReconciliation();
        existing.setReconId(99L);
        existing.setReconDate(date);
        existing.setChannel("MOCK");
        existing.setCreatedAt(firstRunAt);

        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.of(existing));
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(350L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of("ORD-1"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of(
                new PlatformBillLine("P1", "ORD-1", 350, start, "PAY", null, "{}")
        ));
        java.util.concurrent.atomic.AtomicReference<PaymentReconciliation> saved =
                new java.util.concurrent.atomic.AtomicReference<>();
        when(reconRepository.save(any())).thenAnswer(inv -> {
            saved.set(inv.getArgument(0, PaymentReconciliation.class));
            return saved.get();
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        verify(reconRepository, never()).delete(any(PaymentReconciliation.class));
        verify(billLineRepository).deleteByReconId(99L);
        org.junit.jupiter.api.Assertions.assertNotNull(saved.get());
        assertEquals(99L, saved.get().getReconId());
        assertEquals(firstRunAt, saved.get().getCreatedAt());
        assertEquals("MATCHED", result.status());
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(100000001L),
                org.mockito.ArgumentMatchers.eq("RECONCILIATION_RUN"),
                org.mockito.ArgumentMatchers.eq("PAYMENT_RECONCILIATION"),
                org.mockito.ArgumentMatchers.eq("99"),
                org.mockito.ArgumentMatchers.contains("rebuilt=true"));
    }

    @Test
    void runDaily_recordsMismatchMetricWhenDiff() {
        LocalDate date = LocalDate.now();
        when(reconRepository.findByReconDateAndChannel(date, "WECHAT")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("WECHAT"))).thenReturn(100L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("WECHAT", date)).thenReturn(List.of(
                new PlatformBillLine("P9", "ORD-X", 500, Instant.now(), "WECHAT", null, "raw")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(2L);
            return r;
        });

        var result = service.runDaily(100000001L, date, "WECHAT");

        assertEquals("MISMATCH", result.status());
        assertEquals(1, result.unmatchedCount());
        verify(cabinetMetrics).recordReconciliationMismatch();
        verify(billLineRepository).save(argThat(line -> !line.isMatched()));
    }

    @Test
    void runDaily_flagsLedgerOnlyOrdersAsMismatch() {
        LocalDate date = LocalDate.now();
        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(100L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of("ORD-LEDGER-ONLY"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of());
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(3L);
            return r;
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        assertEquals("MISMATCH", result.status());
        assertEquals(-100, result.diffCents());
        verify(cabinetMetrics).recordReconciliationMismatch();
        verify(reconRepository, atLeastOnce()).save(argThat(r ->
                r.getDetail() != null && r.getDetail().contains("ORD-LEDGER-ONLY")));
    }

    @Test
    void runDaily_includesRechargeInLedgerTotal() {
        LocalDate date = LocalDate.of(2024, 6, 2);
        when(reconRepository.findByReconDateAndChannel(date, "WECHAT")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("WECHAT"))).thenReturn(200L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(150L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of("ORD-1"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of("RCH-1"));
        when(billProviderRegistry.fetchBill("WECHAT", date)).thenReturn(List.of(
                new PlatformBillLine("P1", "ORD-1", 200, Instant.now(), "PAY", null, "{}"),
                new PlatformBillLine("P2", "RCH-1", 150, Instant.now(), "PAY", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) {
                r.setReconId(11L);
            }
            return r;
        });

        var result = service.runDaily(100000001L, date, "WECHAT");

        assertEquals("MATCHED", result.status());
        assertEquals(350, result.ledgerTotal());
        assertEquals(350, result.platformTotal());
    }

    @Test
    void runDaily_mockLedgerNetsGatewayRechargeRefunds() {
        LocalDate date = LocalDate.of(2024, 6, 3);
        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(0L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(2700L);
        when(paymentOperationRepository.sumGatewayRechargeRefundBetween(any(), any())).thenReturn(450L);
        when(paymentOperationRepository.sumRechargeRefundByChannel(any(), any(), eq("MOCK"))).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of("RCH-1"));
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of(
                new PlatformBillLine("P-R1", "RCH-1", 2700, Instant.now(), "RECHARGE", null, "{}"),
                new PlatformBillLine("P-RF1", "RCH-1", -450, Instant.now(), "REFUND", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) {
                r.setReconId(12L);
            }
            return r;
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        assertEquals("MATCHED", result.status());
        assertEquals(2250, result.platformTotal());
        assertEquals(2250, result.ledgerTotal());
        assertEquals(0, result.diffCents());
    }

    @Test
    void runDaily_wechatDoesNotDoubleSubtractRechargeRefund() {
        LocalDate date = LocalDate.of(2024, 6, 4);
        when(reconRepository.findByReconDateAndChannel(date, "WECHAT")).thenReturn(Optional.empty());
        // 净流入已含本渠道 RECHARGE_REFUND -450
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("WECHAT"))).thenReturn(-450L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(2700L);
        // R20-P2-7 起单渠道不再读「全量网关退款」；留桩只为固定「若有人改回读全量，账本会变 1450 而失败」
        lenient().when(paymentOperationRepository.sumGatewayRechargeRefundBetween(any(), any())).thenReturn(450L);
        when(paymentOperationRepository.sumRechargeRefundByChannel(any(), any(), eq("WECHAT"))).thenReturn(450L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of("RCH-1"));
        when(billProviderRegistry.fetchBill("WECHAT", date)).thenReturn(List.of(
                new PlatformBillLine("P-R1", "RCH-1", 2700, Instant.now(), "RECHARGE", null, "{}"),
                new PlatformBillLine("P-RF1", "RCH-1", -450, Instant.now(), "REFUND", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) {
                r.setReconId(13L);
            }
            return r;
        });

        var result = service.runDaily(100000001L, date, "WECHAT");

        assertEquals("MATCHED", result.status());
        assertEquals(2250, result.ledgerTotal());
        assertEquals(0, result.diffCents());
    }

    @Test
    void runDaily_wechatMatchesCrossPeriodRechargeRefundByOriginalOrder() {
        LocalDate date = LocalDate.of(2026, 11, 27);
        when(reconRepository.findByReconDateAndChannel(date, "WECHAT")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("WECHAT"))).thenReturn(-100L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), eq("WECHAT"))).thenReturn(100L);
        when(paymentOperationRepository.sumRechargeRefundByChannel(any(), any(), eq("WECHAT"))).thenReturn(100L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of("RCH-NEW"));
        when(paymentOperationRepository.findRechargeRefundOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of("RCH-OLD"));
        when(billProviderRegistry.fetchBill("WECHAT", date)).thenReturn(List.of(
                new PlatformBillLine("P-R1", "RCH-NEW", 100, Instant.now(), "WECHAT", null, "{}"),
                new PlatformBillLine("P-RF1", "RCH-OLD", -100, Instant.now(), "WECHAT", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(16L);
            return r;
        });

        var result = service.runDaily(100000001L, date, "WECHAT");

        assertEquals("MATCHED", result.status());
        assertEquals(0, result.platformTotal());
        assertEquals(0, result.ledgerTotal());
        assertEquals(2, result.matchedCount());
        assertEquals(0, result.unmatchedCount());
    }

    /**
     * R20-P2-7 钉测（2026-11-12）：单渠道对账不得把**别家渠道**的充值退款扣进本账。
     *
     * <p>修前口径是「扣全部网关退款 + 加回本渠道已计入部分」——对微信对账来说，
     * 支付宝那 800 分退款也被扣了（-450 + 2700 - 1250 + 450 = 1450），
     * 与真差异互相抵消：既可能把「真差异」压成 MATCHED，也可能凭空造出差异。
     * 修后只扣本渠道 ⇒ 微信口径 = 购物净流水 + 本渠道充值毛额。</p>
     */
    @Test
    void runDaily_wechatIgnoresOtherChannelRechargeRefund() {
        LocalDate date = LocalDate.of(2024, 6, 5);
        when(reconRepository.findByReconDateAndChannel(date, "WECHAT")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("WECHAT"))).thenReturn(-450L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), eq("WECHAT"))).thenReturn(2700L);
        // 网关退款全量 = 微信 450 + 支付宝 800；单渠道不得用这个数
        lenient().when(paymentOperationRepository.sumGatewayRechargeRefundBetween(any(), any())).thenReturn(1250L);
        when(paymentOperationRepository.sumRechargeRefundByChannel(any(), any(), eq("WECHAT"))).thenReturn(450L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), eq("WECHAT"))).thenReturn(List.of("RCH-1"));
        when(billProviderRegistry.fetchBill("WECHAT", date)).thenReturn(List.of(
                new PlatformBillLine("P-R1", "RCH-1", 2700, Instant.now(), "RECHARGE", null, "{}"),
                new PlatformBillLine("P-RF1", "RCH-1", -450, Instant.now(), "REFUND", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) {
                r.setReconId(14L);
            }
            return r;
        });

        var result = service.runDaily(100000001L, date, "WECHAT");

        assertEquals(2250, result.ledgerTotal(), "只扣本渠道退款：-450 + 2700");
        assertEquals("MATCHED", result.status());
        assertEquals(0, result.diffCents());
        // 毛额与单号都必须按本渠道查（不过滤会把支付宝充值算进微信账）
        verify(rechargeRepository).sumPaidAmountBetween(any(), any(), eq("WECHAT"));
        verify(rechargeRepository).findPaidOrderIdsBetween(any(), any(), eq("WECHAT"));
        // 单渠道不再走「扣全量再补回」那条路
        verify(paymentOperationRepository, never()).sumGatewayRechargeRefundBetween(any(), any());
    }

    /**
     * Mock 账单是**三渠道聚合视图**（{@code MockPlatformBillProvider.GATEWAY_PAY_CHANNELS}），
     * 不是单一渠道 ⇒ 充值必须保持全量口径。若跟着单渠道一起过滤成 MOCK，
     * 充值（只可能记在 WECHAT/ALIPAY）会全被滤空，账单每一笔都变 LEDGER_ONLY 差异。
     */
    @Test
    void runDaily_mockKeepsAggregateScopeForRecharge() {
        LocalDate date = LocalDate.of(2024, 6, 6);
        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(0L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), isNull())).thenReturn(2700L);
        when(paymentOperationRepository.sumGatewayRechargeRefundBetween(any(), any())).thenReturn(450L);
        when(paymentOperationRepository.sumRechargeRefundByChannel(any(), any(), eq("MOCK"))).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), isNull())).thenReturn(List.of("RCH-1"));
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of(
                new PlatformBillLine("P-R1", "RCH-1", 2700, Instant.now(), "RECHARGE", null, "{}"),
                new PlatformBillLine("P-RF1", "RCH-1", -450, Instant.now(), "REFUND", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) {
                r.setReconId(15L);
            }
            return r;
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        assertEquals(2250, result.ledgerTotal(), "聚合口径：0 + 2700 - 450");
        assertEquals("MATCHED", result.status());
        verify(rechargeRepository).sumPaidAmountBetween(any(), any(), isNull());
    }

    @Test
    void runDaily_recomputesExistingReconciliation() {
        // P3-待定②（口径 C，2026-11-13）：重跑改为「原地更新」——不再删除重建主行（audit 按
        // reconId 关联的处置痕迹不脱链），仅明细行清后重写；reconId 承接旧行。
        LocalDate date = LocalDate.now();
        var existing = new com.aicabinet.trade.domain.PaymentReconciliation();
        existing.setReconId(9L);
        existing.setReconDate(date);
        existing.setChannel("MOCK");
        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.of(existing));
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(0L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of());
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of());
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            return r;
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        // R22 §8.4：两侧都无数据的重算场景现在是 EMPTY（不再冒充 MATCHED）
        assertEquals("EMPTY", result.status());
        assertEquals(9L, result.reconId(), "原地更新：reconId 承接旧行");
        verify(billLineRepository).deleteByReconId(9L);
        verify(reconRepository, never()).delete(any(com.aicabinet.trade.domain.PaymentReconciliation.class));
        verify(reconRepository, never()).flush();
    }

    @Test
    void runDaily_feeAggregatedIntoRecon() throws Exception {
        // CB-020③：微信账单行手续费 100+50=150 应聚合写入 recon.channelFeeCents，金额对平时 status 不受费率影响
        LocalDate date = LocalDate.of(2024, 6, 5);
        when(reconRepository.findByReconDateAndChannel(date, "WECHAT")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("WECHAT"))).thenReturn(1000L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of("ORD-1", "ORD-2"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("WECHAT", date)).thenReturn(List.of(
                new PlatformBillLine("P1", "ORD-1", 600, Instant.now(), "PAY", 100L, "{}"),
                new PlatformBillLine("P2", "ORD-2", 400, Instant.now(), "PAY", 50L, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(20L);
            return r;
        });
        when(channelFeeLedgerService.recordDailyFee(date, "WECHAT", 150L, 1000L))
                .thenReturn(new ChannelFeeLedgerService.FeePosting(150L, "ACTUAL"));

        var result = service.runDaily(100000001L, date, "WECHAT");

        assertEquals("MATCHED", result.status());
        verify(channelFeeLedgerService).recordDailyFee(date, "WECHAT", 150L, 1000L);
        verify(reconRepository, atLeastOnce()).save(argThat(r ->
                Long.valueOf(150L).equals(r.getChannelFeeCents())));
        ArgumentCaptor<PaymentReconciliation> reconCaptor = ArgumentCaptor.forClass(PaymentReconciliation.class);
        verify(reconRepository, atLeastOnce()).save(reconCaptor.capture());
        var detail = new ObjectMapper().readTree(reconCaptor.getValue().getDetail());
        assertEquals(150L, detail.path("channelFeeLedgerCents").asLong());
        assertEquals("ACTUAL", detail.path("channelFeeLedgerSource").asText());
        assertEquals(850L, detail.path("cashNetCents").asLong());
        verify(billLineRepository, atLeastOnce()).save(argThat(line ->
                line.getFeeCents() != null && line.getFeeCents() == 100L));
    }

    @Test
    void runDaily_feeNotProvidedStoresNullNotZero() {
        // CB-020③：通道不提供手续费（Mock/支付宝未映射）⇒ 存 null（估算兜底信号），与「实结 0」严格区分
        LocalDate date = LocalDate.of(2024, 6, 6);
        when(reconRepository.findByReconDateAndChannel(date, "MOCK")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("MOCK"))).thenReturn(350L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("MOCK")))
                .thenReturn(List.of("ORD-1"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("MOCK", date)).thenReturn(List.of(
                new PlatformBillLine("P1", "ORD-1", 350, Instant.now(), "PAY", null, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(21L);
            return r;
        });

        var result = service.runDaily(100000001L, date, "MOCK");

        assertEquals("MATCHED", result.status());
        verify(reconRepository, atLeastOnce()).save(argThat(r -> r.getChannelFeeCents() == null));
    }

    @Test
    void runDaily_feeRateAnomalyAlertsButKeepsMatchedStatus() {
        // CB-020③：实结费率 1000bps vs 配置 60bps——告警+指标，但 status 仍 MATCHED（MISMATCH 语义只留给金额/单据不平）
        LocalDate date = LocalDate.of(2024, 6, 7);
        when(systemConfigService.getInt("fund.channel_fee_bps", 60)).thenReturn(60);
        when(reconRepository.findByReconDateAndChannel(date, "WECHAT")).thenReturn(Optional.empty());
        when(paymentOperationRepository.sumNetCashflowBetween(any(), any(), eq("WECHAT"))).thenReturn(1000L);
        when(rechargeRepository.sumPaidAmountBetween(any(), any(), any())).thenReturn(0L);
        when(paymentOperationRepository.findDistinctCabinetOrderIdsBetween(any(), any(), eq("WECHAT")))
                .thenReturn(List.of("ORD-1"));
        when(rechargeRepository.findPaidOrderIdsBetween(any(), any(), any())).thenReturn(List.of());
        when(billProviderRegistry.fetchBill("WECHAT", date)).thenReturn(List.of(
                new PlatformBillLine("P1", "ORD-1", 1000, Instant.now(), "PAY", 100L, "{}")
        ));
        when(reconRepository.save(any())).thenAnswer(inv -> {
            var r = inv.getArgument(0, com.aicabinet.trade.domain.PaymentReconciliation.class);
            if (r.getReconId() == null) r.setReconId(22L);
            return r;
        });

        var result = service.runDaily(100000001L, date, "WECHAT");

        assertEquals("MATCHED", result.status());
        verify(cabinetMetrics, atLeastOnce()).recordReconciliationMismatch();
    }
}
