package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FinanceMarginLockDto;
import com.aicabinet.trade.domain.FinanceMarginDailyLock;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.FinanceMarginDailyLockMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PaymentReconciliationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Optional;


import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-25 回归钉：财务报表「历史日」不得让受限范围账号读全平台毛利快照。
 *
 * <p>缺陷形态（报告 §03 P1-25）：{@code marginForDay(operatorId, day)} 方法体只做
 * {@code findById(day)}，{@code operatorId} <b>完全没用</b> —— 而日毛利锁是全平台一份的全局键
 * （主键就是 {@code biz_date}）。于是同一张 7/30 天折线里「今天」按设备范围实时算、
 * 「历史日」读全平台快照：受限范围的运营账号能<b>越权读到其他商户的营收/成本/毛利</b>，
 * 且趋势线在「今天」处断崖。
 *
 * <p>修法：非全局范围（{@code !isGlobalScope(operatorId)}）直接返回 {@code null}，
 * 调用方 {@code FinanceReportService.buildDailyFinance} 自动落到实时范围计算分支。
 *
 * <p>🔴 <b>判据必须与写入侧同源</b>：{@code solidifyMargin} 用
 * {@code merchantScopeService.isGlobalScope(operatorId)} 拒绝非全局范围固化。读取侧用
 * {@code allowedDeviceIds != null} 虽然等价，但两侧各用各的 API 迟早漂移 ⇒ 统一用
 * {@code isGlobalScope}。
 *
 * <p>两条用例覆盖语义边界：全局账号读快照 / 非全局范围不读（且**不查库**）。
 */
class FundBillMarginForDayScopeTest {

    private static final Long OPERATOR = 10001L;
    private static final LocalDate DAY = LocalDate.of(2026, 7, 30);

    private FinanceMarginDailyLockMapper marginLockMapper;
    private MerchantScopeService merchantScopeService;
    private FundBillService service;

    @BeforeEach
    void setUp() {
        marginLockMapper = mock(FinanceMarginDailyLockMapper.class);
        merchantScopeService = mock(MerchantScopeService.class);
        service = new FundBillService(
                mock(OrderRevenueSplitMapper.class),
                mock(DeviceInfoMapper.class),
                mock(MerchantMapper.class),
                marginLockMapper,
                mock(PaymentReconciliationMapper.class),
                mock(CabinetOrderMapper.class),
                mock(CabinetOrderLineMapper.class),
                mock(InventoryWriteOffMapper.class),
                merchantScopeService,
                mock(PermissionService.class),
                mock(DistributedLockService.class),
                mock(SystemConfigService.class),
                null);
    }

    private static FinanceMarginDailyLock lock() {
        FinanceMarginDailyLock lock = new FinanceMarginDailyLock();
        lock.setBizDate(DAY);
        lock.setRevenueCents(1050L);
        lock.setCogsCents(400L);
        lock.setMarginCents(650L);
        lock.setWriteOffCents(0L);
        lock.setOrderCount(3);
        return lock;
    }

    /** 全局账号（isGlobalScope = true）⇒ 照旧读快照。 */
    @Test
    void globalOperator_readsLock() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(true);
        when(marginLockMapper.findById(DAY)).thenReturn(Optional.of(lock()));

        FinanceMarginLockDto dto = service.marginForDay(OPERATOR, DAY);

        assertEquals(1050L, dto.revenueCents(), "全局账号应读到全平台快照");
        verify(marginLockMapper).findById(DAY);
    }

    /**
     * 🔴 非全局范围 ⇒ 返回 null，且**不得触碰快照表**。
     *
     * <p>「不查库」这条比「返回 null」更重要：若实现成「先查再判断要不要用」，
     * 越权读的风险面还在（数据已出库，且未来有人可能改回直接用）。
     */
    @Test
    void scopedOperator_returnsNullWithoutTouchingLockTable() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);

        assertNull(service.marginForDay(OPERATOR, DAY),
                "非全局范围账号不得读全平台毛利快照（P1-25 越权读）");
        verify(marginLockMapper, never()).findById(any());
    }
}
