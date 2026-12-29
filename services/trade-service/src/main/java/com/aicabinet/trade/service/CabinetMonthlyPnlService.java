package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CabinetMonthlyPnlDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.RevenueSplitStatuses;
import com.aicabinet.trade.mapper.CabinetMonthlyPnlMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 单柜月度 P&amp;L 只读报表 + 连续 3 月为负预警（2026-12-24 拍板，审查第二轮 #15）。
 *
 * <p>公式：销售毛利（成交净额 − 商品成本）− 商户分账 − 点位租金 − 货损成本 − 补货里程成本。
 * 金额整数分；月份按 Asia/Shanghai 切分（订单/分账/货损/补货完成时刻落 [月初, 次月初)，
 * 租金/数据费按 bill_month 对月）。口径同源：净额与 COGS 沿用财务看板
 * （{@link CommissionBaseCalc#COUNTABLE_STATUSES}），分账沿用
 * {@link RevenueSplitStatuses#EARNED}。</p>
 *
 * <p>缺项明示不臆造：里程单价配置 {@code cabinet.pnl.mileage_cents_per_km} 未配（≤0）时
 * 只报里程数、不折钱；数据费账单是向商户收取的流量费，只作备查行不扣减，平台实际
 * SIM/流量成本无数据源，在 missingItems 明示。成本覆盖率 &lt;100% 时 COGS 偏低、P&amp;L 偏高，
 * 预警判定基于已计入口径，读卡时必须连同覆盖率与缺项看。</p>
 *
 * <p>预警复用运营异常卡：type={@value #EXCEPTION_TYPE}，dedupScope=deviceId 同柜去重；
 * 恢复（最近完整月起连续负月 &lt;3）时 resolveSystem 自动关卡。报表接口本身只读、不写卡，
 * 写卡只在调度入口 {@link #evaluateNegativeStreakAlerts(YearMonth)}。</p>
 */
@Service
public class CabinetMonthlyPnlService {

    public static final String EXCEPTION_TYPE = "CABINET_PNL_NEGATIVE_3M";
    public static final String MILEAGE_CENTS_PER_KM_KEY = "cabinet.pnl.mileage_cents_per_km";
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final int NEGATIVE_STREAK_ALERT_MONTHS = 3;
    private static final Logger log = LoggerFactory.getLogger(CabinetMonthlyPnlService.class);

    private final CabinetMonthlyPnlMapper pnlMapper;
    private final DeviceInfoMapper deviceMapper;
    private final MerchantScopeService merchantScopeService;
    private final SystemConfigService systemConfigService;
    private final OpsExceptionService exceptionService;

    public CabinetMonthlyPnlService(CabinetMonthlyPnlMapper pnlMapper,
                                    DeviceInfoMapper deviceMapper,
                                    MerchantScopeService merchantScopeService,
                                    SystemConfigService systemConfigService,
                                    OpsExceptionService exceptionService) {
        this.pnlMapper = pnlMapper;
        this.deviceMapper = deviceMapper;
        this.merchantScopeService = merchantScopeService;
        this.systemConfigService = systemConfigService;
        this.exceptionService = exceptionService;
    }

    /** 列表：范围内全部柜机（含当月零活动柜，租金-only 亏损也要可见），P&amp;L 升序（最差在前）。 */
    @Transactional(readOnly = true)
    public PageResult<CabinetMonthlyPnlDto> list(Long operatorId, String month, int page, int size) {
        YearMonth ym = resolveMonth(month);
        // 7-6：范围以 deviceIds 下推（null=全局不限，空集=无可见柜），
        // 公式/排序/LIMIT/OFFSET 全在 SQL，不再物化全量柜机行进 JVM 组装切片。
        Set<String> deviceIds = merchantScopeService.allowedDeviceIds(operatorId);
        int p = Math.max(page, 1);
        int s = clampSize(size);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new PageResult<>(List.of(), p, s, 0);
        }
        Integer centsPerKm = mileageCentsPerKm();
        long offset = (long) (p - 1) * s;
        List<RowData> rows = pnlRows(deviceIds, ym, centsPerKm, s, offset);
        long total;
        if (!rows.isEmpty()) {
            total = rows.get(0).totalRows;
        } else if (offset == 0) {
            total = 0;
        } else {
            // 空页无窗口总数行，补一次同口径计数（total 不能假 0）
            total = pnlMapper.selectPnlCount(deviceIds);
        }
        return new PageResult<>(rowsWithStreak(rows, ym, centsPerKm), p, s, total);
    }

    /** 单柜：先过设备范围（越权 403，不静默空表），柜不存在 404。 */
    @Transactional(readOnly = true)
    public CabinetMonthlyPnlDto single(Long operatorId, String deviceId, String month) {
        YearMonth ym = resolveMonth(month);
        String dev = deviceId == null ? "" : deviceId.trim();
        merchantScopeService.requireDeviceAccess(operatorId, dev);
        List<DeviceInfo> found = deviceMapper.findByDeviceIdIn(List.of(dev));
        if (found.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "柜机不存在: " + dev);
        }
        Integer centsPerKm = mileageCentsPerKm();
        List<RowData> rows = pnlRows(List.of(dev), ym, centsPerKm, 1, 0L);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "柜机不存在: " + dev);
        }
        return rowsWithStreak(rows, ym, centsPerKm).get(0);
    }

    public record AlertEvaluation(int devicesChecked, int alertsOpen, int alertsResolved) {}

    /**
     * 调度入口：以 {@code month}（应为最近完整月）为终点判连续负月，同步异常卡。
     * 同柜去重靠异常卡 dedupKey；恢复自动关卡。返回本轮计数供调度台摘要。
     *
     * <p>刻意不加方法级事务：逐柜 try/catch 隔离，单柜开/关卡失败不回滚整批、
     * 不阻塞其余柜机（report/resolveSystem 各自带事务）。</p>
     */
    public AlertEvaluation evaluateNegativeStreakAlerts(YearMonth month) {
        // 预警须逐柜开/关卡，全量行不可避免；但公式 SQL 化后一月一查询，
        // 不再全平台柜机 × 3 月 × 7 聚合分块重算（历史月只回溯仍为负的子集）。
        Integer centsPerKm = mileageCentsPerKm();
        List<RowData> current = pnlRows(null, month, centsPerKm, null, 0L);
        if (current.isEmpty()) {
            return new AlertEvaluation(0, 0, 0);
        }
        List<CabinetMonthlyPnlDto> rows = rowsWithStreak(current, month, centsPerKm);
        int open = 0;
        int resolved = 0;
        for (CabinetMonthlyPnlDto row : rows) {
          try {
            if (row.negativeStreakAlert()) {
                exceptionService.report(EXCEPTION_TYPE, "MEDIUM",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                row.deviceId(), null, null, null),
                        row.deviceId(),
                        "单柜连续 " + row.consecutiveNegativeMonths() + " 月 P&L 为负",
                        "deviceId=" + row.deviceId() + " month=" + row.month()
                                + " pnlCents=" + row.pnlCents()
                                + " consecutiveNegativeMonths=" + row.consecutiveNegativeMonths()
                                + " costCoverageBps=" + row.costCoverageBps()
                                + " missingItems=" + row.missingItems()
                                + "（口径见 CabinetMonthlyPnlDto，缺项未计入扣减）");
                open++;
            } else if (exceptionService.hasOpen(EXCEPTION_TYPE, row.deviceId())) {
                exceptionService.resolveSystem(EXCEPTION_TYPE, row.deviceId(),
                        "单柜 P&L 已恢复：截至 " + row.month() + " 连续负月 "
                                + row.consecutiveNegativeMonths() + " < " + NEGATIVE_STREAK_ALERT_MONTHS
                                + "，pnlCents=" + row.pnlCents());
                resolved++;
            }
          } catch (Exception e) {
            log.warn("cabinet pnl streak alert sync failed deviceId={} month={}",
                    row.deviceId(), month, e);
          }
        }
        return new AlertEvaluation(rows.size(), open, resolved);
    }

    /** 最近完整月（Asia/Shanghai）：调度与默认报表月共用，禁止裸 YearMonth.now()。 */
    public static YearMonth lastCompleteMonth() {
        return YearMonth.now(ZONE).minusMonths(1);
    }

    static YearMonth resolveMonth(String month) {
        if (month == null || month.isBlank()) {
            return lastCompleteMonth();
        }
        YearMonth ym;
        try {
            ym = YearMonth.parse(month.trim());
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "month 格式应为 YYYY-MM: " + month);
        }
        if (ym.isAfter(YearMonth.now(ZONE))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month 不能是未来月份: " + month);
        }
        return ym;
    }

    /** 连续负月数：入参为自终点月起倒序的月 P&amp;L，遇非负即停（0 也算恢复）。 */
    static int consecutiveNegativeMonths(List<Long> pnlNewestFirst) {
        int streak = 0;
        for (Long pnl : pnlNewestFirst) {
            if (pnl == null || pnl >= 0) {
                break;
            }
            streak++;
        }
        return streak;
    }

    private Integer mileageCentsPerKm() {
        int perKm = systemConfigService.getInt(MILEAGE_CENTS_PER_KM_KEY, 0);
        return perKm > 0 ? perKm : null;
    }

    private List<RowData> pnlRows(Collection<String> deviceIds, YearMonth ym,
                                  Integer centsPerKm, Integer limit, long offset) {
        Instant start = ym.atDay(1).atStartOfDay(ZONE).toInstant();
        Instant end = ym.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
        return pnlMapper.selectPnlRows(deviceIds, start, end, ym.toString(),
                        CommissionBaseCalc.COUNTABLE_STATUSES, RevenueSplitStatuses.EARNED,
                        centsPerKm, true, limit, offset)
                .stream().map(row -> RowData.from(row, centsPerKm)).toList();
    }

    private List<CabinetMonthlyPnlDto> rowsWithStreak(List<RowData> current, YearMonth ym,
                                                      Integer centsPerKm) {
        // 连续负月遇非负即停：当月非负的柜 streak=0 不必回溯；前一月非负的柜
        // 不必再查前二月。列表页只回溯本页负柜，口径不变。
        List<String> negativeCurrent = current.stream()
                .filter(r -> r.pnlCents < 0).map(r -> r.deviceId).toList();
        Map<String, Long> prev1 = negativeCurrent.isEmpty() ? Map.of()
                : pnlByDevice(negativeCurrent, ym.minusMonths(1), centsPerKm);
        List<String> negativePrev1 = negativeCurrent.stream()
                .filter(id -> prev1.getOrDefault(id, 0L) < 0).toList();
        Map<String, Long> prev2 = negativePrev1.isEmpty() ? Map.of()
                : pnlByDevice(negativePrev1, ym.minusMonths(2), centsPerKm);
        boolean partial = ym.equals(YearMonth.now(ZONE));
        List<CabinetMonthlyPnlDto> out = new ArrayList<>(current.size());
        for (RowData row : current) {
            int streak = consecutiveNegativeMonths(List.of(
                    row.pnlCents,
                    prev1.getOrDefault(row.deviceId, 0L),
                    prev2.getOrDefault(row.deviceId, 0L)));
            out.add(row.toDto(ym, streak, partial));
        }
        return out;
    }

    private Map<String, Long> pnlByDevice(List<String> deviceIds, YearMonth ym,
                                          Integer centsPerKm) {
        Instant start = ym.atDay(1).atStartOfDay(ZONE).toInstant();
        Instant end = ym.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
        Map<String, Long> out = new LinkedHashMap<>();
        // 历史月只取 pnlCents：数据费是备查行、不进 P&L 公式，跳过该聚合。
        for (var r : pnlMapper.selectPnlCents(deviceIds, start, end, ym.toString(),
                CommissionBaseCalc.COUNTABLE_STATUSES, RevenueSplitStatuses.EARNED,
                centsPerKm, false)) {
            String id = str(r, "c0");
            if (id != null) {
                out.put(id, num(r, "c1"));
            }
        }
        return out;
    }

    private static int clampSize(int size) {
        return Math.min(Math.max(size, 1), 200);
    }

    private static String str(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v == null ? null : v.toString();
    }

    private static long num(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static final class RowData {
        final String deviceId;
        final String deviceName;
        final String merchantId;
        long totalRows;
        long orderCount;
        long netRevenueCents;
        long cogsCents;
        long soldQty;
        long costKnownQty;
        long merchantSplitCents;
        long siteRentCents;
        long rentBillCount;
        long writeOffCostCents;
        long writeOffQty;
        long writeOffCostMissingCount;
        long replenishmentTaskCount;
        long mileageMeters;
        long mileageUnknownTaskCount;
        Integer mileageCentsPerKm;
        Long mileageCostCents;
        long dataFeeBilledCents;
        long dataFeeBillCount;
        long pnlCents;

        RowData(String deviceId, String deviceName, String merchantId) {
            this.deviceId = deviceId;
            this.deviceName = deviceName;
            this.merchantId = merchantId;
        }

        static RowData from(Map<String, Object> r, Integer centsPerKm) {
            RowData row = new RowData(str(r, "device_id"), str(r, "device_name"),
                    str(r, "merchant_id"));
            row.totalRows = num(r, "total_rows");
            row.orderCount = num(r, "order_count");
            row.netRevenueCents = num(r, "net_revenue_cents");
            row.cogsCents = num(r, "cogs_cents");
            row.soldQty = num(r, "sold_qty");
            row.costKnownQty = num(r, "cost_known_qty");
            row.merchantSplitCents = num(r, "merchant_split_cents");
            row.siteRentCents = num(r, "site_rent_cents");
            row.rentBillCount = num(r, "rent_bill_count");
            row.writeOffCostCents = num(r, "write_off_cost_cents");
            row.writeOffQty = num(r, "write_off_qty");
            row.writeOffCostMissingCount = num(r, "write_off_cost_missing_count");
            row.replenishmentTaskCount = num(r, "replenishment_task_count");
            row.mileageMeters = num(r, "mileage_meters");
            row.mileageUnknownTaskCount = num(r, "mileage_unknown_task_count");
            row.mileageCentsPerKm = centsPerKm;
            Object mileageCost = r.get("mileage_cost_cents");
            row.mileageCostCents = mileageCost instanceof Number n ? n.longValue() : null;
            row.dataFeeBilledCents = num(r, "data_fee_billed_cents");
            row.dataFeeBillCount = num(r, "data_fee_bill_count");
            row.pnlCents = num(r, "pnl_cents");
            return row;
        }

        CabinetMonthlyPnlDto toDto(YearMonth ym, int streak, boolean partialMonth) {
            Integer coverageBps = soldQty > 0
                    ? (int) Math.round(costKnownQty * 10000.0 / soldQty)
                    : null;
            List<String> missing = new ArrayList<>();
            if (partialMonth) {
                missing.add("PARTIAL_MONTH");
            }
            if (coverageBps != null && coverageBps < 10000) {
                missing.add("COST_COVERAGE_INCOMPLETE");
            }
            if (writeOffCostMissingCount > 0) {
                missing.add("WRITE_OFF_COST_MISSING");
            }
            if (rentBillCount == 0) {
                missing.add("RENT_BILL_NOT_FOUND");
            }
            if (mileageCentsPerKm == null) {
                missing.add("MILEAGE_UNIT_PRICE_NOT_CONFIGURED");
            }
            if (mileageUnknownTaskCount > 0) {
                missing.add("MILEAGE_UNKNOWN_TASKS");
            }
            // 数据费账单是向商户收取项（备查不扣减）；平台实际 SIM/流量成本无数据源。
            missing.add("SIM_CARRIER_COST_NO_SOURCE");
            return new CabinetMonthlyPnlDto(
                    ym.toString(), ZONE.getId(), deviceId, deviceName,
                    merchantId, orderCount, netRevenueCents, cogsCents,
                    netRevenueCents - cogsCents, soldQty, costKnownQty, coverageBps,
                    merchantSplitCents, siteRentCents, rentBillCount,
                    writeOffCostCents, writeOffQty, writeOffCostMissingCount,
                    replenishmentTaskCount, mileageMeters, mileageUnknownTaskCount,
                    mileageCentsPerKm, mileageCostCents,
                    dataFeeBilledCents, dataFeeBillCount, pnlCents,
                    streak, streak >= NEGATIVE_STREAK_ALERT_MONTHS, List.copyOf(missing));
        }
    }
}
