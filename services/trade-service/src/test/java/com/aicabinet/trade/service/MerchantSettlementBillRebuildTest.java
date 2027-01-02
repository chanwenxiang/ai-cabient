package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.MerchantSettlementBillMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CB-020 ②：商户月度结算单。纯函数口径（分组/排除冲正/状态拆分/确定性单号）
 * 负向验证；主流程钉「幂等重建、CONFIRMED 状态保留、陈旧行清理、锁忙不写」。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MerchantSettlementBillRebuildTest {

    static {
        // 服务走 lambda wrapper：纯 Mockito 环境需手动注册两个实体的 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), OrderRevenueSplit.class);
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), MerchantSettlementBill.class);
    }

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final YearMonth MONTH = YearMonth.of(2026, 9);
    private static final Instant COMPUTED = Instant.parse("2026-10-09T00:00:00Z");

    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private MerchantSettlementBillMapper billRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private OpsExceptionService opsExceptionService;

    private MerchantSettlementBillService service;

    @BeforeEach
    void setUp() {
        service = new MerchantSettlementBillService(splitRepository, billRepository, distributedLockService,
                permissionService, merchantScopeService, auditService);
        service.setOpsExceptionService(opsExceptionService);
        org.mockito.Mockito.lenient()
                .when(opsExceptionService.hasOpen(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(false);
        when(distributedLockService.tryLock(
                MerchantSettlementBillService.settlementBillLockKey(MONTH), 120, 5)).thenReturn(true);
        when(splitRepository.findByOrderCreatedAtBetween(any(), any())).thenReturn(List.of());
        when(billRepository.selectList(any())).thenReturn(List.of());
    }

    private static OrderRevenueSplit split(String merchantId, String status,
                                           long gross, long platform, long merchant) {
        OrderRevenueSplit s = new OrderRevenueSplit();
        s.setMerchantId(merchantId);
        s.setStatus(status);
        s.setGrossCents(gross);
        s.setPlatformCents(platform);
        s.setMerchantCents(merchant);
        s.setSettlementBatchNo("9001");
        s.setCreatedAt(MONTH.atDay(15).atStartOfDay(ZONE).toInstant());
        return s;
    }

    // —— 纯函数口径（负向验证：冲正剔除/状态拆分必须算得对） ——

    @Test
    void buildRows_groupsByMerchantExcludesReversedAndSplitsStatuses() {
        List<MerchantSettlementBill> rows = MerchantSettlementBillService.buildRows(MONTH, List.of(
                split("M1", "SUCCESS", 1000, 100, 900),
                split("M1", "LEDGER_ONLY", 500, 50, 450),
                split("M1", "WECHAT_FAILED", 200, 20, 180),
                split("M1", "VOIDED", 999, 99, 900),        // 退款冲正：整行剔除
                split("M2", "SUCCESS", 3000, 600, 2400),
                split(null, "SUCCESS", 1, 0, 1)             // 无商户：剔除
        ), COMPUTED);

        assertEquals(2, rows.size());
        MerchantSettlementBill m1 = rows.get(0);
        assertEquals("M1", m1.getMerchantId());
        assertEquals(3, m1.getOrderCount());
        assertEquals(1700, m1.getGrossCents());
        assertEquals(170, m1.getPlatformCents());
        assertEquals(1530, m1.getMerchantCents());
        // 2026-12-09 复审 #7：结算口径改用 RevenueSplitStatuses.MERCHANT_CREDITED
        // （SUCCESS + SETTLED + LEDGER_ONLY）——钱已进可提现钱包的都算「已结算」。
        assertEquals(1350, m1.getSettledCents());      // SUCCESS 900 + LEDGER_ONLY 450
        // 失败态（WECHAT_FAILED/FAILED）既不进已结算也不进待结算，只进失败笔数：
        // 既进「待结算」又进「失败笔数」会让待结算虚高，且这笔钱永不到账。
        assertEquals(0, m1.getPendingCents());         // WECHAT_FAILED 180 不计入待结算
        assertEquals(1, m1.getFailedCount());          // 只数 WECHAT_FAILED/FAILED
        assertEquals("SB202609-M1", m1.getBillNo());   // 确定性单号
        assertEquals(COMPUTED, m1.getComputedAt());
        MerchantSettlementBill m2 = rows.get(1);
        assertEquals("M2", m2.getMerchantId());
        assertEquals(2400, m2.getSettledCents());
        assertEquals("SB202609-M2", m2.getBillNo());
    }

    @Test
    void buildRows_statusCaseInsensitive() {
        List<MerchantSettlementBill> rows = MerchantSettlementBillService.buildRows(MONTH, List.of(
                split("M1", "success", 100, 10, 90),
                split("M1", "voided", 500, 50, 450)
        ), COMPUTED);
        assertEquals(1, rows.size());
        assertEquals(1, rows.get(0).getOrderCount());
        assertEquals(90, rows.get(0).getSettledCents());
        assertEquals(0, rows.get(0).getPendingCents());
    }

    // —— 主流程 ——

    // —— #4 跨月补结（2026-12-10）——

    private static MerchantSettlementBill confirmedBill(String merchantId, YearMonth month,
                                                        int orderCount, long gross, long merchant, long settled) {
        MerchantSettlementBill bill = new MerchantSettlementBill();
        bill.setMerchantId(merchantId);
        bill.setPeriodMonth(month.atDay(1));
        bill.setBillNo(MerchantSettlementBillService.buildBillNo(month, merchantId));
        bill.setStatus("CONFIRMED");
        bill.setOrderCount(orderCount);
        bill.setGrossCents(gross);
        bill.setMerchantCents(merchant);
        bill.setSettledCents(settled);
        bill.setComputedAt(COMPUTED);
        return bill;
    }

    /** 修复前窗口写死「上月+本月」：−2 月滑出后，迟到落账再不会被吸收。 */
    @Test
    void rebuildWindowMonths_returnsCurrentPlusUnconfirmedHistory() {
        YearMonth current = YearMonth.now(ZONE);
        when(billRepository.existsUnconfirmedByPeriod(current.minusMonths(1).atDay(1))).thenReturn(true);
        when(billRepository.existsUnconfirmedByPeriod(current.minusMonths(2).atDay(1))).thenReturn(true);

        List<YearMonth> months = service.rebuildWindowMonths(3);

        assertEquals(List.of(current, current.minusMonths(1), current.minusMonths(2)), months);
    }

    /** 已全确认的月份跳过但继续往前找；额外月份数受配置上限约束（本例 N=2 ⇒ −4 月不进窗口）。 */
    @Test
    void rebuildWindowMonths_skipsFullyConfirmedMonthAndCapsAtConfiguredExtra() {
        YearMonth current = YearMonth.now(ZONE);
        when(billRepository.existsUnconfirmedByPeriod(current.minusMonths(2).atDay(1))).thenReturn(true);
        when(billRepository.existsUnconfirmedByPeriod(current.minusMonths(3).atDay(1))).thenReturn(true);
        when(billRepository.existsUnconfirmedByPeriod(current.minusMonths(4).atDay(1))).thenReturn(true);

        List<YearMonth> months = service.rebuildWindowMonths(2);

        assertEquals(List.of(current, current.minusMonths(2), current.minusMonths(3)), months);
    }

    /** 已确认账期出现迟到分账（源头多一笔）⇒ 只读重算比对不一致，落 HIGH 异常卡点，不改原行。 */
    @Test
    void detectConfirmedBillDrift_confirmedBillDiffersFromRecomputed_reportsOpsException() {
        YearMonth current = YearMonth.now(ZONE);
        OpsExceptionService ops = org.mockito.Mockito.mock(OpsExceptionService.class);
        service.setOpsExceptionService(ops);
        when(billRepository.listConfirmedByPeriod(current.atDay(1))).thenReturn(List.of(
                confirmedBill("M1", current, 1, 1000, 900, 900)));
        when(splitRepository.findByOrderCreatedAtBetween(any(), any())).thenReturn(List.of(
                split("M1", "SUCCESS", 1000, 100, 900),
                split("M1", "SUCCESS", 500, 50, 450)));

        assertEquals(1, service.detectConfirmedBillDrift(0));

        verify(ops).report(org.mockito.ArgumentMatchers.eq("SETTLEMENT_LATE_SPLIT"),
                org.mockito.ArgumentMatchers.eq("HIGH"), any(),
                org.mockito.ArgumentMatchers.eq("settle:M1:" + current.atDay(1)),
                org.mockito.ArgumentMatchers.contains("迟到分账"),
                org.mockito.ArgumentMatchers.contains("调整单"));
        verify(billRepository, never()).upsertSnapshot(any());
    }

    /**
     * 只有「已结算」列不同 ⇒ 口径回填（旧快照 settled=0，现口径把 LEDGER_ONLY 算已入账），
     * 必须报 LOW + 「无需月结调整单」，不能误导运营做一笔并不存在的调账。
     */
    @Test
    void detectConfirmedBillDrift_settledOnlyDifference_reportsLowBackfillNotAdjustment() {
        YearMonth current = YearMonth.now(ZONE);
        OpsExceptionService ops = org.mockito.Mockito.mock(OpsExceptionService.class);
        service.setOpsExceptionService(ops);
        when(billRepository.listConfirmedByPeriod(current.atDay(1))).thenReturn(List.of(
                confirmedBill("M1", current, 1, 1000, 900, 0)));
        when(splitRepository.findByOrderCreatedAtBetween(any(), any())).thenReturn(List.of(
                split("M1", "LEDGER_ONLY", 1000, 100, 900)));

        assertEquals(1, service.detectConfirmedBillDrift(0));

        verify(ops).report(org.mockito.ArgumentMatchers.eq("SETTLEMENT_LATE_SPLIT"),
                org.mockito.ArgumentMatchers.eq("LOW"), any(),
                org.mockito.ArgumentMatchers.eq("settle:M1:" + current.atDay(1)),
                org.mockito.ArgumentMatchers.contains("口径回填"),
                org.mockito.ArgumentMatchers.contains("无需月结调整单"));
    }

    /**
     * 关键回归：全确认的历史月**不在**重建窗口内（窗口跳过错它们），但必须进漂移检测。
     * 实现初期复用 `rebuildWindowMonths` ⇒ 全确认月全部被跳过 ⇒ 检测形同虚设，此例钉住这个坑。
     */
    @Test
    void detectConfirmedBillDrift_fullyConfirmedHistoryMonth_isStillChecked() {
        YearMonth current = YearMonth.now(ZONE);
        YearMonth previous = current.minusMonths(1);
        OpsExceptionService ops = org.mockito.Mockito.mock(OpsExceptionService.class);
        service.setOpsExceptionService(ops);
        when(billRepository.listConfirmedByPeriod(current.atDay(1))).thenReturn(List.of());
        when(billRepository.listConfirmedByPeriod(previous.atDay(1))).thenReturn(List.of(
                confirmedBill("M2", previous, 1, 1000, 900, 900)));
        when(splitRepository.findByOrderCreatedAtBetween(any(), any())).thenReturn(List.of(
                split("M2", "SUCCESS", 1000, 100, 900),
                split("M2", "LEDGER_ONLY", 500, 50, 450)));

        assertEquals(1, service.detectConfirmedBillDrift(3));

        verify(ops).report(org.mockito.ArgumentMatchers.eq("SETTLEMENT_LATE_SPLIT"),
                org.mockito.ArgumentMatchers.eq("HIGH"), any(),
                org.mockito.ArgumentMatchers.eq("settle:M2:" + previous.atDay(1)), any(), any());
    }

    /** 重算与已确认账单一致 ⇒ 不上报（避免每日刷卡）。 */
    @Test
    void detectConfirmedBillDrift_whenRecomputedMatches_noReport() {
        YearMonth current = YearMonth.now(ZONE);
        OpsExceptionService ops = org.mockito.Mockito.mock(OpsExceptionService.class);
        service.setOpsExceptionService(ops);
        when(billRepository.listConfirmedByPeriod(current.atDay(1))).thenReturn(List.of(
                confirmedBill("M1", current, 1, 1000, 900, 900)));
        when(splitRepository.findByOrderCreatedAtBetween(any(), any())).thenReturn(List.of(
                split("M1", "SUCCESS", 1000, 100, 900)));

        assertEquals(0, service.detectConfirmedBillDrift(0));

        verify(ops, never()).report(any(), any(), any(), any(), any(), any());
    }

    /** MA-287：rebuildMonth 按订单 created_at 窗口取分账（SQL JOIN）⇒ 测试直接给分账集合。 */
    private void givenSplitsInMonth(OrderRevenueSplit... splits) {
        when(splitRepository.findByOrderCreatedAtBetween(any(), any())).thenReturn(List.of(splits));
    }


    @Test
    void rebuildMonth_insertsRowsForNewMerchants() {
        givenSplitsInMonth(
                split("M1", "SUCCESS", 1000, 100, 900),
                split("M2", "LEDGER_ONLY", 500, 50, 450));
        when(billRepository.upsertSnapshot(any())).thenReturn(1);

        int written = service.rebuildMonth(MONTH);

        assertEquals(2, written);
        ArgumentCaptor<MerchantSettlementBill> captor = ArgumentCaptor.forClass(MerchantSettlementBill.class);
        verify(billRepository, times(2)).upsertSnapshot(captor.capture());
        assertEquals(2, captor.getAllValues().size());
        // 审计 §10#62：写入必须是原子 upsert（裸 insert 撞键在 PG 里会把整月打成 aborted）
        verify(billRepository, never()).insert(any(MerchantSettlementBill.class));
        verify(billRepository, never()).update(any(), any());
    }

    /** F5：CONFIRMED 行由 upsert 的 WHERE status<>'CONFIRMED' 挡掉（返回 0，不改金额/状态）。 */
    @Test
    void rebuildMonth_confirmedBillIsFrozen() {
        givenSplitsInMonth(split("M1", "SUCCESS", 1000, 100, 900));
        when(billRepository.upsertSnapshot(any())).thenReturn(0);

        int written = service.rebuildMonth(MONTH);

        assertEquals(0, written);
        verify(billRepository, never()).insert(any(MerchantSettlementBill.class));
        verify(billRepository, never()).update(any(), any());
    }

    @Test
    void rebuildMonth_deletesStaleRowsWithoutCurrentSplits() {
        givenSplitsInMonth(split("M1", "SUCCESS", 1000, 100, 900));
        when(billRepository.upsertSnapshot(any())).thenReturn(1);
        MerchantSettlementBill stale = new MerchantSettlementBill();
        stale.setMerchantId("M3");
        stale.setPeriodMonth(MONTH.atDay(1));
        when(billRepository.selectList(any())).thenReturn(List.of(stale));

        service.rebuildMonth(MONTH);

        // any(Wrapper.class) 消歧：BaseTradeMapper 自定义了 delete(T)，裸 any() 无法在两个重载间选择
        verify(billRepository).delete(any(Wrapper.class));
    }

    /** F5：已确认单不因「本月无 split」被删——整行消失等于抹掉已对账事实。 */
    @Test
    void rebuildMonth_doesNotDeleteConfirmedStaleRow() {
        givenSplitsInMonth(split("M1", "SUCCESS", 1000, 100, 900));
        when(billRepository.upsertSnapshot(any())).thenReturn(1);
        MerchantSettlementBill stale = new MerchantSettlementBill();
        stale.setMerchantId("M3");
        stale.setPeriodMonth(MONTH.atDay(1));
        stale.setStatus("CONFIRMED");
        when(billRepository.selectList(any())).thenReturn(List.of(stale));

        service.rebuildMonth(MONTH);

        verify(billRepository, never()).delete(any(Wrapper.class));
    }

    @Test
    void rebuildMonth_lockBusy_returnsZeroWithoutWrite() {
        when(distributedLockService.tryLock(
                MerchantSettlementBillService.settlementBillLockKey(MONTH), 120, 5)).thenReturn(false);

        int written = service.rebuildMonth(MONTH);

        assertEquals(0, written);
        verify(billRepository, never()).insert(any(MerchantSettlementBill.class));
        verify(billRepository, never()).update(any(), any());
        verify(billRepository, never()).upsertSnapshot(any());
    }

    // —— 审计 §10#63：CONFIRMED 写入点（此前全仓无写入者，调整单链路不可达） ——

    private MerchantSettlementBill pendingBill(long merchantCents) {
        MerchantSettlementBill bill = new MerchantSettlementBill();
        bill.setMerchantId("M1");
        bill.setPeriodMonth(MONTH.atDay(1));
        bill.setBillNo("SB202609-M1");
        bill.setStatus("PENDING");
        bill.setMerchantCents(merchantCents);
        return bill;
    }

    @Test
    void confirm_pendingBill_writesConfirmedStatusAndAudit() {
        MerchantSettlementBill bill = pendingBill(900);
        when(billRepository.selectList(any())).thenReturn(List.of(bill));
        when(billRepository.update(any(), any())).thenReturn(1);

        service.confirm(7L, "SB202609-M1", 900L);

        // P0-1 回归：确认只 set status/confirmed_at，绝不能把 primitive 金额/单数默认 0 写库。
        ArgumentCaptor<Wrapper<MerchantSettlementBill>> wrapper = ArgumentCaptor.forClass(Wrapper.class);
        verify(billRepository).update(org.mockito.ArgumentMatchers.isNull(), wrapper.capture());
        String sqlSet = ((com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<MerchantSettlementBill>)
                wrapper.getValue()).getSqlSet();
        assertTrue(sqlSet.contains("status"), sqlSet);
        assertTrue(sqlSet.contains("confirmed_at"), sqlSet);
        assertFalse(sqlSet.contains("gross_cents"), sqlSet);
        assertFalse(sqlSet.contains("platform_cents"), sqlSet);
        assertFalse(sqlSet.contains("merchant_cents"), sqlSet);
        assertFalse(sqlSet.contains("order_count"), sqlSet);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq("MERCHANT_SETTLEMENT_BILL_CONFIRM"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    /** 金额被重建刷新过（与前端看到的不一致）→ 409，不允许「照着旧数字签字」。 */
    @Test
    void confirm_amountDrift_isRejected() {
        when(billRepository.selectList(any())).thenReturn(List.of(pendingBill(900)));

        org.springframework.web.server.ResponseStatusException error =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.confirm(7L, "SB202609-M1", 800L));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, error.getStatusCode());
        verify(billRepository, never()).update(any(), any());
    }

    /** 状态 CAS 挡并发：WHERE status='PENDING' 未命中（0 行）→ 409，不再重复写审计。 */
    @Test
    void confirm_statusCasMiss_isRejected() {
        when(billRepository.selectList(any())).thenReturn(List.of(pendingBill(900)));
        when(billRepository.update(any(), any())).thenReturn(0);

        org.springframework.web.server.ResponseStatusException error =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.confirm(7L, "SB202609-M1", 900L));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, error.getStatusCode());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    // —— 2026-12-27 月结错单：未到月末不得定版/作废，未来账期不生成 ——

    private MerchantSettlementBill pendingBillIn(YearMonth period) {
        MerchantSettlementBill bill = new MerchantSettlementBill();
        bill.setMerchantId("M1");
        bill.setPeriodMonth(period.atDay(1));
        bill.setBillNo(MerchantSettlementBillService.buildBillNo(period, "M1"));
        bill.setStatus("PENDING");
        bill.setMerchantCents(900);
        return bill;
    }

    /** 本月滚动快照未到月末确认定版 → 409，金额不冻结、剩余天数分账仍可进单。 */
    @Test
    void confirm_currentMonthBill_isRejected() {
        YearMonth current = YearMonth.now(ZONE);
        MerchantSettlementBill bill = pendingBillIn(current);
        when(billRepository.selectList(any())).thenReturn(List.of(bill));

        org.springframework.web.server.ResponseStatusException error =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.confirm(7L, bill.getBillNo(), 900L));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, error.getStatusCode());
        verify(billRepository, never()).update(any(), any());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    /** 本月单作废（永久墓碑）→ 409，不得挡住本月剩余天数自动出账。 */
    @Test
    void voidBill_currentMonthBill_isRejected() {
        YearMonth current = YearMonth.now(ZONE);
        MerchantSettlementBill bill = pendingBillIn(current);
        when(billRepository.selectList(any())).thenReturn(List.of(bill));

        org.springframework.web.server.ResponseStatusException error =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.voidBill(7L, bill.getBillNo(), "本月误作废"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, error.getStatusCode());
        verify(billRepository, never()).update(any(), any());
    }

    /** 未来账期重建 → 400，不生成错月份单据，也不取账期锁。 */
    @Test
    void rebuildMonth_futureMonth_isRejected() {
        YearMonth future = YearMonth.now(ZONE).plusMonths(1);

        org.springframework.web.server.ResponseStatusException error =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.rebuildMonth(future));

        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(billRepository, never()).upsertSnapshot(any());
    }
}
