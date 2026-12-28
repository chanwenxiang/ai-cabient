package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 财务看板（今日/累计营收、COGS、毛利、每日折线）。
 *
 * <p><b>口径声明（P1-24/P2-91，2026-12-05；MA-658，2026-12-17 同步 topSkus）：</b>营收/毛利是
 * <b>净额对账口径</b>——冻结毛额 (paid>0 优先，回落成交额) − 退款（单笔下限 0），仅计
 * {@code CommissionBaseCalc.COUNTABLE_STATUSES}（与发佣/分账/冲正同源）；商品毛利 TOP 同口径，
 * 全额退款单不再计成本（旧 topSkus 无状态过滤会算出负毛利）。设备毛额趋势口径（不滤状态不减退款）
 * 见 MerchantAnalyticsService 与 AdminDeviceDailyRevenueDto 的声明，两者差异是设计。</p>
 */
@Service
public class FinanceReportService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper lineRepository;
    private final InventoryWriteOffMapper writeOffRepository;
    private final MerchantScopeService merchantScopeService;
    private final FundBillService fundBillService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final FinanceReportService self;

    public FinanceReportService(CabinetOrderMapper orderRepository,
                                CabinetOrderLineMapper lineRepository,
                                InventoryWriteOffMapper writeOffRepository,
                                MerchantScopeService merchantScopeService,
                                @Lazy FundBillService fundBillService, @Lazy FinanceReportService self) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.writeOffRepository = writeOffRepository;
        this.merchantScopeService = merchantScopeService;
        this.fundBillService = fundBillService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public FinanceStatsDto stats(Long operatorId) {
        Instant startOfDay = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant();
        Set<String> deviceIds = merchantScopeService.allowedDeviceIds(operatorId);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return emptyStats();
        }
        // P1-24（2026-12-05）：财务看板营收/COGS 从「SUM(total_amount_cents) 无状态过滤」切换到
        // CommissionBaseCalc 同源净额口径（可计状态 + 冻结毛额 − 退款）。原先把未收到钱的 PENDING
        // 单与已全额退款的单都算成营收（实测同库两口径差 500 = 两张全额退款单），成本侧又不减退款
        // ⇒ 毛利虚高且与机具分成基数（netGmv）永不相等。
        Collection<String> statuses = CommissionBaseCalc.COUNTABLE_STATUSES;
        long revenueToday = deviceIds == null
                ? orderRepository.sumNetRevenue(null, startOfDay, null, statuses)
                : orderRepository.sumNetRevenue(deviceIds, startOfDay, null, statuses);
        long cogsToday = deviceIds == null
                ? lineRepository.sumCogsCountable(null, startOfDay, null, statuses)
                : lineRepository.sumCogsCountable(deviceIds, startOfDay, null, statuses);
        long writeOffToday = deviceIds == null
                ? writeOffRepository.sumCostCentsSince(startOfDay)
                : writeOffRepository.sumCostCentsByDeviceIdsSince(deviceIds, startOfDay);
        long writeOffQty = deviceIds == null
                ? writeOffRepository.sumQuantitySince(startOfDay)
                : writeOffRepository.sumQuantityByDeviceIdsSince(deviceIds, startOfDay);
        // 客单价分母必须与分子（净额营收）同源：原先按 createdAt 无状态过滤计数，PENDING/CANCELLED/
        // FAILED/全额退款单都进了分母 ⇒ 客单价系统性偏低。改走 countCountable（状态集同为
        // CommissionBaseCalc.COUNTABLE_STATUSES，时间窗与 sumNetRevenue 同式 >= startOfDay）。
        long orderToday = deviceIds == null
                ? orderRepository.countCountable(null, startOfDay, null, statuses)
                : orderRepository.countCountable(deviceIds, startOfDay, null, statuses);
        long revenueTotal = deviceIds == null
                ? orderRepository.sumNetRevenue(null, null, null, statuses)
                : orderRepository.sumNetRevenue(deviceIds, null, null, statuses);
        long cogsTotal = deviceIds == null
                ? lineRepository.sumCogsCountable(null, null, null, statuses)
                : lineRepository.sumCogsCountable(deviceIds, null, null, statuses);
        long grossMarginToday = revenueToday - cogsToday;
        return new FinanceStatsDto(
                revenueToday,
                cogsToday,
                grossMarginToday,
                writeOffToday,
                writeOffQty,
                orderToday,
                // 批次3 去假值：无订单/无营收时客单价与毛利率未知（null=未统计），禁止假 0。
                // 客单价四舍五入到分：整数除法截断会系统性低估（与前端 avgCents 浮点均值不一致）。
                orderToday > 0 ? Math.round((double) revenueToday / orderToday) : null,
                revenueToday > 0 ? (double) grossMarginToday / revenueToday : null,
                revenueTotal,
                cogsTotal,
                revenueTotal - cogsTotal,
                com.aicabinet.common.dto.ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND,
                Instant.now()
        );
    }

    @Transactional(readOnly = true)
    public FinanceReportDto report(Long operatorId, int days) {
        int window = Math.min(Math.max(days, 1), 90);
        FinanceStatsDto summary = self.stats(operatorId);
        Set<String> deviceIds = merchantScopeService.allowedDeviceIds(operatorId);
        List<FinanceDailyDto> daily = new ArrayList<>();
        LocalDate today = LocalDate.now(ZONE);
        for (int i = window - 1; i >= 0; i--) {
            daily.add(buildDailyFinance(operatorId, deviceIds, today.minusDays(i), today));
        }
        Instant sinceSkus = today.minusDays(window - 1L).atStartOfDay(ZONE).toInstant();
        Collection<String> statuses = CommissionBaseCalc.COUNTABLE_STATUSES;
        List<Object[]> skuRows;
        if (deviceIds == null) {
            skuRows = lineRepository.financeSkuBreakdownSince(sinceSkus, statuses);
        } else if (deviceIds.isEmpty()) {
            skuRows = List.of();
        } else {
            skuRows = lineRepository.financeSkuBreakdownByDevicesSince(deviceIds, sinceSkus, statuses);
        }
        List<FinanceSkuDto> topSkus = skuRows.stream()
                .limit(20)
                .map(row -> {
                    long qty = ((Number) row[2]).longValue();
                    long revenue = ((Number) row[3]).longValue();
                    long cogs = ((Number) row[4]).longValue();
                    return new FinanceSkuDto(
                            (String) row[0],
                            row[1] != null ? (String) row[1] : (String) row[0],
                            qty,
                            revenue,
                            cogs,
                            revenue - cogs
                    );
                })
                .toList();
        return new FinanceReportDto(summary, daily, topSkus,
                com.aicabinet.common.dto.ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND,
                Instant.now());
    }

    private FinanceDailyDto buildDailyFinance(Long operatorId, Set<String> deviceIds,
                                              LocalDate day, LocalDate today) {
        if (!day.equals(today)) {
            FinanceMarginLockDto locked = fundBillService.marginForDay(operatorId, day);
            if (locked != null && locked.locked()) {
                return new FinanceDailyDto(
                        day.toString(),
                        locked.revenueCents(),
                        locked.cogsCents(),
                        locked.marginCents(),
                        locked.writeOffCents()
                );
            }
        }
        Instant start = day.atStartOfDay(ZONE).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(ZONE).toInstant();
        long revenue = sumDailyRevenue(deviceIds, start, end);
        long cogs = sumDailyCogs(deviceIds, start, end);
        long writeOff = sumDailyWriteOff(deviceIds, start, end);
        return new FinanceDailyDto(day.toString(), revenue, cogs, revenue - cogs, writeOff);
    }

    private long sumDailyRevenue(Set<String> deviceIds, Instant start, Instant end) {
        // P1-24：净额口径（同 stats/固化，状态集合同源 CommissionBaseCalc.COUNTABLE_STATUSES）
        Collection<String> statuses = CommissionBaseCalc.COUNTABLE_STATUSES;
        if (deviceIds == null) {
            return orderRepository.sumNetRevenue(null, start, end, statuses);
        }
        return deviceIds.isEmpty() ? 0 : orderRepository.sumNetRevenue(deviceIds, start, end, statuses);
    }

    private long sumDailyCogs(Set<String> deviceIds, Instant start, Instant end) {
        Collection<String> statuses = CommissionBaseCalc.COUNTABLE_STATUSES;
        if (deviceIds == null) {
            return lineRepository.sumCogsCountable(null, start, end, statuses);
        }
        return deviceIds.isEmpty() ? 0 : lineRepository.sumCogsCountable(deviceIds, start, end, statuses);
    }

    private long sumDailyWriteOff(Set<String> deviceIds, Instant start, Instant end) {
        if (deviceIds == null) {
            return writeOffRepository.sumCostCentsBetween(start, end);
        }
        return deviceIds.isEmpty() ? 0 : writeOffRepository.sumCostCentsByDeviceIdsBetween(deviceIds, start, end);
    }

    private static FinanceStatsDto emptyStats() {
        return new FinanceStatsDto(0, 0, 0, 0, 0, 0, null, null, 0, 0, 0,
                com.aicabinet.common.dto.ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND,
                Instant.now());
    }
}
