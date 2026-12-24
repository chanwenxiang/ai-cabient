package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DriftMonitorReportDto;
import com.aicabinet.trade.mapper.DriftMonitorMapper;
import com.aicabinet.trade.support.ScheduleZones;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 库存漂移 + 识别率 SKU×柜日级监控（V611），复用 OpsException 异常卡与
 * EmptyOrderRateMonitor 的阈值/样本下限/同日 dedup 语义。
 *
 * <p>柜级：漂移率（空单/争议/已退款订单占比）超阈值，或扣减不足 409 信号
 * 计数达阈值 → INVENTORY_DRIFT_DEVICE 卡（同柜同日一张）。SKU×柜级：
 * 争议率/退款率超阈值 → RECOGNITION_SKU_DRIFT 卡（同柜同 SKU 同日一张），
 * 详情带前一日同口径率供判断突变。阈值均为配置项，样本下限防小样本误报；
 * 纯告警，不动库存/资金。只读报表 {@link #report} 与扫描共用聚合口径。</p>
 */
@Service
public class DriftMonitorService {

    private static final Logger log = LoggerFactory.getLogger(DriftMonitorService.class);
    static final String DEVICE_DRIFT_TYPE = "INVENTORY_DRIFT_DEVICE";
    static final String SKU_DRIFT_TYPE = "RECOGNITION_SKU_DRIFT";

    private final DriftMonitorMapper driftMonitorMapper;
    private final OpsExceptionService opsExceptionService;
    private final int minSamples;
    private final int deviceDriftThresholdPercent;
    private final int skuDisputeThresholdPercent;
    private final int skuRefundThresholdPercent;
    private final int shortfallSignalThreshold;

    @Autowired
    public DriftMonitorService(DriftMonitorMapper driftMonitorMapper,
                               OpsExceptionService opsExceptionService,
                               @Value("${aicabinet.drift-monitor.min-samples:10}") int minSamples,
                               @Value("${aicabinet.drift-monitor.device-drift-threshold-percent:30}")
                               int deviceDriftThresholdPercent,
                               @Value("${aicabinet.drift-monitor.sku-dispute-threshold-percent:20}")
                               int skuDisputeThresholdPercent,
                               @Value("${aicabinet.drift-monitor.sku-refund-threshold-percent:20}")
                               int skuRefundThresholdPercent,
                               @Value("${aicabinet.drift-monitor.shortfall-signal-threshold:3}")
                               int shortfallSignalThreshold) {
        this.driftMonitorMapper = driftMonitorMapper;
        this.opsExceptionService = opsExceptionService;
        this.minSamples = Math.max(1, minSamples);
        this.deviceDriftThresholdPercent = clampPercent(deviceDriftThresholdPercent);
        this.skuDisputeThresholdPercent = clampPercent(skuDisputeThresholdPercent);
        this.skuRefundThresholdPercent = clampPercent(skuRefundThresholdPercent);
        this.shortfallSignalThreshold = Math.max(1, shortfallSignalThreshold);
    }

    /** 兼容单测构造：默认阈值（样本 10 / 柜漂移 30% / SKU 争议·退款 20% / 409 信号 3）。 */
    DriftMonitorService(DriftMonitorMapper driftMonitorMapper,
                        OpsExceptionService opsExceptionService) {
        this(driftMonitorMapper, opsExceptionService, 10, 30, 20, 20, 3);
    }

    public record Result(int evaluatedDevices, int evaluatedSkus, int alerted) {}

    @Transactional(readOnly = true)
    public DriftMonitorReportDto report(int windowDays, String deviceId) {
        int days = Math.max(1, Math.min(windowDays, 90));
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
        Instant from = today.minusDays(days - 1L).atStartOfDay(ScheduleZones.ZONE).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        String device = deviceId == null || deviceId.isBlank() ? null : deviceId.trim();
        List<DriftMonitorReportDto.DeviceRow> devices = new ArrayList<>();
        for (Map<String, Object> row : nullToEmpty(
                driftMonitorMapper.selectDeviceDrift(from, to, device))) {
            devices.add(toDeviceRow(row));
        }
        List<DriftMonitorReportDto.SkuRow> skus = new ArrayList<>();
        for (Map<String, Object> row : nullToEmpty(
                driftMonitorMapper.selectSkuDrift(from, to, device, 1))) {
            skus.add(toSkuRow(row));
        }
        return new DriftMonitorReportDto(days, from, to, devices, skus);
    }

    public Result runOnce() {
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
        Result yesterday = evaluateDay(today.minusDays(1));
        Result todayResult = evaluateDay(today);
        return new Result(yesterday.evaluatedDevices() + todayResult.evaluatedDevices(),
                yesterday.evaluatedSkus() + todayResult.evaluatedSkus(),
                yesterday.alerted() + todayResult.alerted());
    }

    Result evaluateDay(LocalDate day) {
        Instant from = day.atStartOfDay(ScheduleZones.ZONE).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        int alerted = 0;
        List<LinkedHashMap<String, Object>> deviceRows;
        List<LinkedHashMap<String, Object>> skuRows;
        Map<String, Map<String, Object>> prevSku;
        try {
            deviceRows = nullToEmpty(driftMonitorMapper.selectDeviceDrift(from, to, null));
            skuRows = nullToEmpty(driftMonitorMapper.selectSkuDrift(from, to, null, minSamples));
            prevSku = new LinkedHashMap<>();
            Instant prevFrom = day.minusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
            for (Map<String, Object> row : nullToEmpty(
                    driftMonitorMapper.selectSkuDrift(prevFrom, from, null, 1))) {
                prevSku.put(str(row.get("device_id")) + ":" + str(row.get("sku_id")), row);
            }
        } catch (Exception e) {
            log.warn("drift monitor query failed day={}: {}", day, e.toString());
            return new Result(0, 0, 0);
        }
        for (Map<String, Object> row : deviceRows) {
            if (alertDeviceIfNeeded(day, toDeviceRow(row))) {
                alerted++;
            }
        }
        for (Map<String, Object> row : skuRows) {
            DriftMonitorReportDto.SkuRow sku = toSkuRow(row);
            Map<String, Object> prev = prevSku.get(sku.deviceId() + ":" + sku.skuId());
            if (alertSkuIfNeeded(day, sku, prev == null ? null : toSkuRow(prev))) {
                alerted++;
            }
        }
        return new Result(deviceRows.size(), skuRows.size(), alerted);
    }

    private boolean alertDeviceIfNeeded(LocalDate day, DriftMonitorReportDto.DeviceRow row) {
        boolean rateAlert = row.totalOrders() >= minSamples
                && row.driftOrders() * 100 > (long) deviceDriftThresholdPercent * row.totalOrders();
        boolean shortfallAlert = row.deductShortfallSignals() >= shortfallSignalThreshold;
        if (!rateAlert && !shortfallAlert) {
            return false;
        }
        String severity = row.deductShortfallSignals() >= shortfallSignalThreshold * 3L
                || (row.totalOrders() >= minSamples
                    && row.driftOrders() * 100 >= 50L * row.totalOrders())
                ? "CRITICAL" : "HIGH";
        try {
            opsExceptionService.report(DEVICE_DRIFT_TYPE, severity,
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(row.deviceId(), null, null, null),
                    row.deviceId() + ":" + day,
                    "柜机库存/识别漂移异常",
                    "deviceId=" + row.deviceId() + " date=" + day
                            + " 订单 " + row.totalOrders() + " 漂移单 " + row.driftOrders()
                            + "（空单 " + row.emptyOrders() + " / 争议 " + row.disputeOrders()
                            + " / 已退款 " + row.refundedOrders() + "）漂移率 "
                            + percentText(row.driftRateBps()) + "（阈值 >" + deviceDriftThresholdPercent
                            + "%，样本下限 " + minSamples + "）；扣减不足409信号 "
                            + row.deductShortfallSignals() + "（阈值 ≥" + shortfallSignalThreshold
                            + "）；INVENTORY_MISMATCH 卡 " + row.inventoryMismatchCards()
                            + "。处置：核对柜内实物与账面库存、识别上报，确认漂移来源后结案");
            return true;
        } catch (Exception e) {
            log.warn("report device drift failed device={} day={}: {}", row.deviceId(), day, e.toString());
            return false;
        }
    }

    private boolean alertSkuIfNeeded(LocalDate day, DriftMonitorReportDto.SkuRow row,
                                     DriftMonitorReportDto.SkuRow prev) {
        if (row.orderCount() < minSamples) {
            return false;
        }
        boolean disputeAlert = row.disputeOrderCount() * 100
                > (long) skuDisputeThresholdPercent * row.orderCount();
        boolean refundAlert = row.refundOrderCount() * 100
                > (long) skuRefundThresholdPercent * row.orderCount();
        if (!disputeAlert && !refundAlert) {
            return false;
        }
        String severity = row.disputeOrderCount() * 100 >= 50L * row.orderCount()
                || row.refundOrderCount() * 100 >= 50L * row.orderCount() ? "CRITICAL" : "HIGH";
        try {
            opsExceptionService.report(SKU_DRIFT_TYPE, severity,
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(row.deviceId(), null, null, null),
                    row.deviceId() + ":" + row.skuId() + ":" + day,
                    "SKU识别率漂移异常",
                    "deviceId=" + row.deviceId() + " skuId=" + row.skuId() + " date=" + day
                            + " 含该SKU订单 " + row.orderCount() + " 件数 " + row.quantity()
                            + " 争议单 " + row.disputeOrderCount() + "（争议率 "
                            + percentText(row.disputeRateBps()) + "，阈值 >" + skuDisputeThresholdPercent
                            + "%，前一日 " + (prev == null ? "无样本" : percentText(prev.disputeRateBps()))
                            + "）退款单 " + row.refundOrderCount() + "（退款率 "
                            + percentText(row.refundRateBps()) + "，阈值 >" + skuRefundThresholdPercent
                            + "%，前一日 " + (prev == null ? "无样本" : percentText(prev.refundRateBps()))
                            + "）；扣减不足409信号 " + row.deductShortfallSignals()
                            + "；样本下限 " + minSamples
                            + "。处置：核查该柜该SKU识别模型/货道与实物，确认误识别或库存漂移后结案");
            return true;
        } catch (Exception e) {
            log.warn("report sku drift failed device={} sku={} day={}: {}",
                    row.deviceId(), row.skuId(), day, e.toString());
            return false;
        }
    }

    static DriftMonitorReportDto.DeviceRow toDeviceRow(Map<String, Object> row) {
        long total = num(row.get("total_orders"));
        long empty = num(row.get("empty_orders"));
        long dispute = num(row.get("dispute_orders"));
        long refunded = num(row.get("refunded_orders"));
        long drift = num(row.get("drift_orders"));
        return new DriftMonitorReportDto.DeviceRow(str(row.get("device_id")), total, empty,
                dispute, refunded, num(row.get("deduct_shortfall_signals")),
                num(row.get("inventory_mismatch_cards")), drift,
                rateBps(drift, total), rateBps(empty, total),
                rateBps(dispute, total), rateBps(refunded, total));
    }

    static DriftMonitorReportDto.SkuRow toSkuRow(Map<String, Object> row) {
        long orders = num(row.get("order_count"));
        long dispute = num(row.get("dispute_order_count"));
        long refund = num(row.get("refund_order_count"));
        return new DriftMonitorReportDto.SkuRow(str(row.get("device_id")), str(row.get("sku_id")),
                orders, num(row.get("quantity")), dispute, refund,
                num(row.get("deduct_shortfall_signals")),
                rateBps(dispute, orders), rateBps(refund, orders));
    }

    /** 万分比（四舍五入）；分母 ≤0 返回 null。 */
    static Integer rateBps(long numerator, long denominator) {
        if (denominator <= 0) {
            return null;
        }
        return (int) Math.round(numerator * 10_000.0 / denominator);
    }

    private static String percentText(Integer bps) {
        return bps == null ? "-" : (bps / 100) + "." + String.format("%02d", bps % 100) + "%";
    }

    private static int clampPercent(int v) {
        return Math.max(1, Math.min(99, v));
    }

    private static long num(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static <T> List<T> nullToEmpty(List<T> rows) {
        return rows == null ? List.of() : rows;
    }
}
