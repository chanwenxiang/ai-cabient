package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.EmptyOrderRateMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 柜机空单率监控告警（2026-12-24 拍板）：按柜按日统计空单率
 * （自动零结会话 / 总完成会话，口径见 {@link EmptyOrderRateMapper}），
 * 日空单率超阈值进运营异常卡。
 *
 * <p>背景：空识别自动零结信任厂商「明确空」，单柜识别静默失败（摄像头/模型故障）
 * 会表现为该柜空单率异常抬升；本监控把这种漂移变成运营待办，而非等盘点差异暴露。</p>
 *
 * <p><b>阈值与防误报</b>：{@code aicabinet.empty-order-rate.threshold-percent}
 * （默认 30，严格大于才告警）+ {@code min-samples}（默认 10 单样本下限，
 * 小样本柜不进卡）；空单率达 {@code critical-percent}（默认 50）升 CRITICAL。
 * 每轮评估当日（进行中，样本下限兜底）与昨日（完整日定版）两天。</p>
 *
 * <p><b>幂等</b>：异常卡 dedup 锚定 {@code deviceId:yyyy-MM-dd}，同柜同日一张卡；
 * severity 升级（HIGH→CRITICAL）时同卡就地升级详情，同级重复评估不刷卡
 * （{@link OpsExceptionService} 既有语义）。</p>
 */
@Service
public class EmptyOrderRateMonitorService {

    private static final Logger log = LoggerFactory.getLogger(EmptyOrderRateMonitorService.class);

    static final String EMPTY_ORDER_RATE_TYPE = "DEVICE_EMPTY_ORDER_RATE";
    static final String EMPTY_ORDER_RATE_TITLE = "柜机空单率异常";

    private final EmptyOrderRateMapper emptyOrderRateMapper;
    private final OpsExceptionService opsExceptionService;
    private final int thresholdPercent;
    private final int criticalPercent;
    private final int minSamples;

    @Autowired
    public EmptyOrderRateMonitorService(EmptyOrderRateMapper emptyOrderRateMapper,
                                        OpsExceptionService opsExceptionService,
                                        @Value("${aicabinet.empty-order-rate.threshold-percent:30}")
                                        int thresholdPercent,
                                        @Value("${aicabinet.empty-order-rate.critical-percent:50}")
                                        int criticalPercent,
                                        @Value("${aicabinet.empty-order-rate.min-samples:10}")
                                        int minSamples) {
        this.emptyOrderRateMapper = emptyOrderRateMapper;
        this.opsExceptionService = opsExceptionService;
        this.thresholdPercent = Math.max(1, Math.min(99, thresholdPercent));
        this.criticalPercent = Math.max(this.thresholdPercent + 1, Math.min(100, criticalPercent));
        this.minSamples = Math.max(1, minSamples);
    }

    /** 兼容单测构造：取拍板默认值（30% 阈值 / 50% CRITICAL / 样本下限 10）。 */
    EmptyOrderRateMonitorService(EmptyOrderRateMapper emptyOrderRateMapper,
                                 OpsExceptionService opsExceptionService) {
        this(emptyOrderRateMapper, opsExceptionService, 30, 50, 10);
    }

    /** 本轮执行结果（供调度执行记录 summary 与单测断言）。 */
    public record Result(int evaluatedDevices, int alertedDevices) {
    }

    public Result runOnce() {
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
        int evaluated = 0;
        int alerted = 0;
        for (LocalDate day : List.of(today.minusDays(1), today)) {
            Result dayResult = evaluateDay(day);
            evaluated += dayResult.evaluatedDevices();
            alerted += dayResult.alertedDevices();
        }
        return new Result(evaluated, alerted);
    }

    Result evaluateDay(LocalDate day) {
        Instant from = day.atStartOfDay(ScheduleZones.ZONE).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        List<LinkedHashMap<String, Object>> rows;
        try {
            rows = emptyOrderRateMapper.selectDailyEmptyOrderRate(from, to, minSamples);
        } catch (Exception e) {
            log.warn("empty order rate query failed day={}: {}", day, e.toString());
            return new Result(0, 0);
        }
        if (rows == null || rows.isEmpty()) {
            return new Result(0, 0);
        }
        int alerted = 0;
        for (Map<String, Object> row : rows) {
            String deviceId = row.get("device_id") == null ? null : String.valueOf(row.get("device_id"));
            long total = toLong(row.get("total_sessions"));
            long empty = toLong(row.get("empty_sessions"));
            if (deviceId == null || deviceId.isBlank() || total < minSamples) {
                continue;
            }
            // 整数交叉相乘判阈值，避免浮点误差把临界值判反
            if (empty * 100 <= (long) thresholdPercent * total) {
                continue;
            }
            String severity = empty * 100 >= (long) criticalPercent * total ? "CRITICAL" : "HIGH";
            long ratePercent = empty * 100 / total;
            try {
                opsExceptionService.report(EMPTY_ORDER_RATE_TYPE, severity,
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                deviceId, null, null, null),
                        deviceId + ":" + day,
                        EMPTY_ORDER_RATE_TITLE,
                        "柜机空单率异常（" + severity + "）：deviceId=" + deviceId
                                + " date=" + day
                                + " 空单 " + empty + " / 完成会话 " + total
                                + "，空单率约 " + ratePercent + "%（阈值 >" + thresholdPercent
                                + "%，CRITICAL ≥" + criticalPercent + "%，样本下限 " + minSamples + " 单）；"
                                + "口径：COMPLETED 非补货会话中关联 0 元无行订单（自动零结）占比；"
                                + "处置：核查该柜摄像头/识别上报与重力数据，确认无静默漏识别后结案");
                alerted++;
            } catch (Exception e) {
                log.warn("report empty order rate failed device={} day={}: {}",
                        deviceId, day, e.toString());
            }
        }
        return new Result(rows.size(), alerted);
    }

    private static long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
