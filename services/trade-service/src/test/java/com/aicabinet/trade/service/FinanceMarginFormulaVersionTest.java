package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.FinanceMarginDailyLock;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.FinanceMarginDailyLockMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 日毛利锁**口径版本**回归钉（V545 / P1-39）。
 *
 * <p>🔴 缺陷（2026-12-04 取证）：{@code finance_margin_daily_lock} 每天 00:05 固化「昨日毛利」，
 * 而 {@code FinanceReportService} 对历史日<b>只读锁定值、不再回算</b>。原实现是
 * {@code findById(day).orElseGet(new)} + {@code save} ⇒ <b>同一天重跑会直接覆盖</b>。
 * 于是「口径切换后重跑历史日」会把旧口径的记录静默换成新口径，而「历史日不回算」是设计约束
 * ⇒ 历史被改写且无人察觉，趋势线断点也看不出来。</p>
 *
 * <p>本类钉住两件事：① 每条固化记录必须带口径版本（否则列是死的）；
 * ② <b>同版本可重跑</b>（不打断日常重试）、<b>跨版本必须拒绝</b>（不污染历史）。</p>
 *
 * <p><b>为什么反射直调 private {@code doSolidifyMargin}</b>：public 入口 {@code solidifyMargin}
 * 外面套着 {@code runWithMarginSolidifyLock}（分布式锁）与权限校验，与本判据无关。
 * 反射能把断言钉在「版本比对」那几行上。</p>
 */
class FinanceMarginFormulaVersionTest {

    private static final String V1 = "v1-gross-no-refund";
    /** P1-24（2026-12-05）口径切换：生产 CURRENT_MARGIN_FORMULA_VERSION 同步改为本值。 */
    private static final String V2 = "v2-net-countable";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 3);

    private FinanceMarginDailyLockMapper marginLockMapper;
    private FundBillService service;
    private Method doSolidifyMargin;

    @BeforeEach
    void setUp() throws Exception {
        marginLockMapper = mock(FinanceMarginDailyLockMapper.class);
        CabinetOrderMapper orderMapper = mock(CabinetOrderMapper.class);
        CabinetOrderLineMapper lineMapper = mock(CabinetOrderLineMapper.class);
        InventoryWriteOffMapper writeOffMapper = mock(InventoryWriteOffMapper.class);

        // operatorId=null ⇒ 全局范围分支；取数都喂 0，让断言只关心版本列。
        // P1-24 切净额口径后固化走 sumNetRevenue/sumCogsCountable/countCountable。
        when(orderMapper.sumNetRevenue(any(), any(), any(), any())).thenReturn(0L);
        when(lineMapper.sumCogsCountable(any(), any(), any(), any())).thenReturn(0L);
        when(writeOffMapper.sumCostCentsBetween(any(), any())).thenReturn(0L);
        when(orderMapper.countCountable(any(), any(), any(), any())).thenReturn(0L);

        service = new FundBillService(
                null, null, null, marginLockMapper, null, orderMapper, lineMapper,
                writeOffMapper, null, null, null, null, null);
        doSolidifyMargin = FundBillService.class.getDeclaredMethod(
                "doSolidifyMargin", Long.class, LocalDate.class);
        doSolidifyMargin.setAccessible(true);
    }

    private FinanceMarginDailyLock existing(String formulaVersion) {
        FinanceMarginDailyLock lock = new FinanceMarginDailyLock();
        lock.setBizDate(DAY);
        lock.setFormulaVersion(formulaVersion);
        lock.setLockedAt(Instant.now());
        return lock;
    }

    private void invoke() {
        try {
            doSolidifyMargin.invoke(service, null, DAY);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 🔴 首次固化必须显式写入版本 —— 不写就永远拿 DB 默认值，口径切换后无法表达「这行是新口径」。 */
    @Test
    void firstSolidify_writesFormulaVersion() {
        when(marginLockMapper.findById(DAY)).thenReturn(Optional.empty());

        invoke();

        ArgumentCaptor<FinanceMarginDailyLock> captor =
                ArgumentCaptor.forClass(FinanceMarginDailyLock.class);
        verify(marginLockMapper).save(captor.capture());
        assertEquals(V2, captor.getValue().getFormulaVersion(),
                "固化记录没有写入口径版本 ⇒ V545 的列是死列，口径切换后历史无法区分");
    }

    /** 同版本重跑必须允许（保持既有行为，不打断日常重试/补跑）。 */
    @Test
    void sameVersion_rerunIsAllowed() {
        when(marginLockMapper.findById(DAY)).thenReturn(Optional.of(existing(V2)));

        assertDoesNotThrow(this::invoke);
        verify(marginLockMapper).save(any());
    }

    /** 🔴 跨版本必须拒绝：历史日不回算是设计约束，用新口径覆盖等于静默改写历史。 */
    @Test
    void differentVersion_rerunIsRejected() {
        when(marginLockMapper.findById(DAY)).thenReturn(Optional.of(existing(V1)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, this::invoke);
        assertEquals(409, ex.getStatusCode().value(), "跨版本覆盖必须 409，实际：" + ex.getStatusCode());
        assertTrue(ex.getReason() != null && ex.getReason().contains(V1),
                "错误信息必须点明存量口径版本，否则运维不知道撞了什么：" + ex.getReason());
        verify(marginLockMapper, never()).save(any());
    }

    /**
     * 🔴 自检：存量行**没有**版本列值时（V545 之前的旧数据经 DEFAULT 回填前的形态）
     * 不得被当成「跨版本」拒绝 —— 否则上线当天所有历史日重跑都会 409。
     */
    @Test
    void legacyRowWithoutVersion_isNotRejected() {
        when(marginLockMapper.findById(DAY)).thenReturn(Optional.of(existing(null)));

        assertDoesNotThrow(this::invoke);
        verify(marginLockMapper).save(any());
    }
}
