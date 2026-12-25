package com.aicabinet.trade.service;

import com.aicabinet.trade.config.RopProperties;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class SalesVelocityService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final CabinetOrderLineMapper lineRepository;
    private final RopProperties ropProperties;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final SalesVelocityService self;

    public SalesVelocityService(CabinetOrderLineMapper lineRepository, RopProperties ropProperties, @Lazy SalesVelocityService self) {
        this.lineRepository = lineRepository;
        this.ropProperties = ropProperties;
        this.self = self;
    }

    public record SkuVelocity(int soldQty7d, int soldQty14d, double avgDailySales, int ropPoint) {}

    @Transactional(readOnly = true)
    public Map<String, SkuVelocity> velocityBySku(String deviceId) {
        // V620 指标字典：真 7/14 自然日（含今日），起点=今日-(N-1)天；此前 minusDays(7) 实为 8 天。
        LocalDate today = LocalDate.now(ZONE);
        Instant since7 = com.aicabinet.trade.service.support.MetricsDictionary.windowStart(7, today);
        Instant since14 = com.aicabinet.trade.service.support.MetricsDictionary.windowStart(14, today);
        Map<String, Integer> sold7 = toMap(lineRepository.sumSoldQtyBySkuSince(
                deviceId, since7, CommissionBaseCalc.COUNTABLE_STATUSES));
        Map<String, Integer> sold14 = toMap(lineRepository.sumSoldQtyBySkuSince(
                deviceId, since14, CommissionBaseCalc.COUNTABLE_STATUSES));
        // ROP 分母剔除零销天（售空天销量恒 0，计入会自我强化缺货：越缺越不补）。
        // 无库存历史时以「有销量自然日」为活跃天代理口径。
        Map<String, Integer> active7 = toMap(lineRepository.activeSalesDaysBySkuSince(
                deviceId, since7, CommissionBaseCalc.COUNTABLE_STATUSES));
        Map<String, Integer> active14 = toMap(lineRepository.activeSalesDaysBySkuSince(
                deviceId, since14, CommissionBaseCalc.COUNTABLE_STATUSES));

        Map<String, SkuVelocity> out = new HashMap<>();
        for (String skuId : sold14.keySet()) {
            int qty7 = sold7.getOrDefault(skuId, 0);
            int qty14 = sold14.getOrDefault(skuId, 0);
            out.put(skuId, toVelocity(qty7, qty14,
                    active7.getOrDefault(skuId, 0), active14.getOrDefault(skuId, 0)));
        }
        for (Map.Entry<String, Integer> entry : sold7.entrySet()) {
            out.putIfAbsent(entry.getKey(), toVelocity(entry.getValue(), 0,
                    active7.getOrDefault(entry.getKey(), 0), 0));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public SkuVelocity velocityFor(String deviceId, String skuId) {
        return self.velocityBySku(deviceId).getOrDefault(skuId, new SkuVelocity(0, 0, 0, 0));
    }

    private SkuVelocity toVelocity(int qty7, int qty14, int activeDays7, int activeDays14) {
        double avgDaily = avgDailyExcludingZeroDays(qty7, qty14, activeDays7, activeDays14);
        int ropPoint = avgDaily <= 0 ? 0
                : (int) Math.ceil(avgDaily * ropProperties.coverDays());
        return new SkuVelocity(qty7, qty14, avgDaily, ropPoint);
    }

    /** 活跃天分母：窗口内有销量天数（1..窗口天数钳制）；活跃天缺失回落整窗。 */
    static double avgDailyExcludingZeroDays(int qty7, int qty14, int activeDays7, int activeDays14) {
        if (qty7 > 0) {
            int denom = activeDays7 > 0 ? Math.min(activeDays7, 7) : 7;
            return qty7 / (double) denom;
        }
        if (qty14 > 0) {
            int denom = activeDays14 > 0 ? Math.min(activeDays14, 14) : 14;
            return qty14 / (double) denom;
        }
        return 0;
    }

    private static Map<String, Integer> toMap(List<Object[]> rows) {
        Map<String, Integer> map = new HashMap<>();
        for (Object[] row : rows) {
            map.put((String) row[0], ((Number) row[1]).intValue());
        }
        return map;
    }
}
