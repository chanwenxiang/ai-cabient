package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AdminChannelBreakdownDto;
import com.aicabinet.common.dto.AdminChannelStatDto;
import com.aicabinet.common.dto.AdminDailyStatDto;
import com.aicabinet.common.dto.AdminOpsDailyDto;
import com.aicabinet.common.dto.AdminOpsTrendDto;
import com.aicabinet.common.dto.AdminTrendDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运营分析只读查询（原 AdminDashboardService 分析簇）。
 * Pass 3F PR-A：从神类拆出，门面仍可委托本类。
 */
@Service
public class OpsAnalyticsQueryService {

    /** V620 指标字典：自然日窗口统一 Asia/Shanghai，禁止 systemDefault。 */
    private static final ZoneId ZONE =
            com.aicabinet.trade.service.support.MetricsDictionary.ZONE;
    private static final String PERM_OPS_DASHBOARD_VIEW = "ops:dashboard:view";
    private static final String PERM_OPS_ANALYTICS_VIEW = "ops:analytics:view";
    private static final List<SessionState> CLOSED_STATES = List.of(
            SessionState.COMPLETED, SessionState.DISPUTED);
    /** 运营趋势会话样本上限；超限 DTO.truncated=true 明示，不再静默（第15轮）。 */
    static final int OPS_TREND_SAMPLE_LIMIT = 5000;

    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final CabinetOrderMapper orderRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final RechargeOrderMapper rechargeOrderRepository;

    public OpsAnalyticsQueryService(PermissionService permissionService,
                                    MerchantScopeService merchantScopeService,
                                    CabinetOrderMapper orderRepository,
                                    ShoppingSessionMapper sessionRepository,
                                    RechargeOrderMapper rechargeOrderRepository) {
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.orderRepository = orderRepository;
        this.sessionRepository = sessionRepository;
        this.rechargeOrderRepository = rechargeOrderRepository;
    }

    public AdminTrendDto orderTrend(Long operatorId) {
        return orderTrend(operatorId, 7);
    }

    public AdminTrendDto orderTrend(Long operatorId, int days) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DASHBOARD_VIEW, PERM_OPS_ANALYTICS_VIEW);
        int window = normalizeTrendDays(days);
        ZoneId zone = ZONE;
        LocalDate today = LocalDate.now(zone);
        LocalDate start = today.minusDays(window - 1L);
        Instant since = start.atStartOfDay(zone).toInstant();
        Instant until = today.plusDays(1).atStartOfDay(zone).toInstant();

        Map<LocalDate, long[]> buckets = new java.util.LinkedHashMap<>();
        for (int i = 0; i < window; i++) {
            buckets.put(start.plusDays(i), new long[]{0, 0});
        }
        // V620 指标字典对齐：趋势订单数/金额为可计状态营收净额（退款按订单日归期），
        // 与商户分析/财务净额同源；此前 total_amount 毛额且不过滤状态。
        // 7-2：按日净额 SQL 聚合，不再把窗口内全量订单拉进 JVM 分桶
        for (var row : queryNetDailyTrend(operatorId, since, until)) {
            Object dayValue = row.get("c0");
            LocalDate day = dayValue instanceof java.sql.Date d ? d.toLocalDate()
                    : dayValue == null ? null : LocalDate.parse(dayValue.toString());
            long[] bucket = day == null ? null : buckets.get(day);
            if (bucket != null) {
                bucket[0] += ((Number) row.get("c1")).longValue();
                bucket[1] += ((Number) row.get("c2")).longValue();
            }
        }
        List<AdminDailyStatDto> points = buckets.entrySet().stream()
                .map(e -> new AdminDailyStatDto(
                        e.getKey().toString(),
                        e.getValue()[0],
                        e.getValue()[1]))
                .toList();
        return new AdminTrendDto(points);
    }

    public AdminChannelBreakdownDto channelBreakdown(Long operatorId, int days) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DASHBOARD_VIEW, PERM_OPS_ANALYTICS_VIEW);
        int window = normalizeTrendDays(days);
        ZoneId zone = ZONE;
        LocalDate today = LocalDate.now(zone);
        Instant since = today.minusDays(window - 1L).atStartOfDay(zone).toInstant();
        Instant until = today.plusDays(1).atStartOfDay(zone).toInstant();

        Map<String, long[]> orderBuckets = new java.util.LinkedHashMap<>();
        for (var row : queryNetByPayChannel(operatorId, since, until)) {
            String channel = normalizePayChannel(
                    row.get("c0") == null ? null : row.get("c0").toString());
            long[] bucket = orderBuckets.computeIfAbsent(channel, k -> new long[]{0, 0});
            bucket[0] += ((Number) row.get("c1")).longValue();
            bucket[1] += ((Number) row.get("c2")).longValue();
        }

        Map<String, long[]> rechargeBuckets = new java.util.LinkedHashMap<>();
        // 第14轮：订单侧按设备范围下推，充值侧此前恒全平台——域受限账号在同一张
        // 渠道报表里看到别家充值总额。充值无设备归属，无法下推，域受限时整段不下发
        // （空段而非全平台数冒充本域数）。
        boolean unrestricted = merchantScopeService.allowedDeviceIds(operatorId) == null;
        // 按到账时间 paid_at 入窗（findPaidBetween 含事后退款成 REFUNDED 的单）：
        // 旧写法按 created_at + 只认 PAID，跨日到账漏计、已全额退款单整笔消失、
        // 部分退款不扣减，与「已到账」标注和对账口径都对不上。
        for (RechargeOrder recharge : unrestricted
                ? rechargeOrderRepository.findPaidBetween(since, until) : List.<RechargeOrder>of()) {
            if (!"PAID".equalsIgnoreCase(recharge.getStatus())
                    && !"REFUNDED".equalsIgnoreCase(recharge.getStatus())) {
                continue;
            }
            if (recharge.getPaidAt() == null
                    || recharge.getPaidAt().isBefore(since)
                    || !recharge.getPaidAt().isBefore(until)) {
                continue;
            }
            String channel = normalizePayChannel(recharge.getChannel());
            long[] bucket = rechargeBuckets.computeIfAbsent(channel, k -> new long[]{0, 0});
            bucket[0]++;
            // 净额 = 到账 − 已退回；负净额是异常数据，钳 0 会藏掉异常，原样计入由前端明示
            bucket[1] += (long) recharge.getAmountCents() - Math.max(0, recharge.getRefundedCents());
        }

        return new AdminChannelBreakdownDto(
                toChannelStats(orderBuckets),
                // 域受限回 null（未统计）而非空列表：空列表会被前端读成「真实无充值」
                unrestricted ? toChannelStats(rechargeBuckets) : null
        );
    }

    public AdminOpsTrendDto opsTrend(Long operatorId) {
        return opsTrend(operatorId, 7);
    }

    public AdminOpsTrendDto opsTrend(Long operatorId, int days) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DASHBOARD_VIEW, PERM_OPS_ANALYTICS_VIEW);
        int window = normalizeTrendDays(days);
        ZoneId zone = ZONE;
        LocalDate today = LocalDate.now(zone);
        LocalDate start = today.minusDays(window - 1L);
        Instant since = start.atStartOfDay(zone).toInstant();

        Map<LocalDate, long[]> buckets = initDailyCountBuckets(start, window);
        Set<String> scopedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return new AdminOpsTrendDto(toOpsDailyPoints(buckets), false);
        }
        // 第15轮：此前全局 LIMIT 5000 后内存按范围过滤——截断静默（DTO 无标识）且
        // 域受限账号自家会话被别家挤出窗口。现范围下推 SQL、多取 1 行探截断并明示。
        List<ShoppingSession> sessions = scopedDevices == null
                ? sessionRepository.findByStateInAndUpdatedAtAfter(
                        CLOSED_STATES, since, OPS_TREND_SAMPLE_LIMIT + 1)
                : sessionRepository.findByStateInAndUpdatedAtAfterForDevices(
                        CLOSED_STATES, since, scopedDevices, OPS_TREND_SAMPLE_LIMIT + 1);
        boolean truncated = sessions.size() > OPS_TREND_SAMPLE_LIMIT;
        if (truncated) {
            sessions = sessions.subList(0, OPS_TREND_SAMPLE_LIMIT);
        }
        accumulateOpsTrendSessions(buckets, sessions, scopedDevices, zone);
        return new AdminOpsTrendDto(toOpsDailyPoints(buckets), truncated);
    }

    static int normalizeTrendDays(int days) {
        if (days >= 90) {
            return 90;
        }
        if (days >= 30) {
            return 30;
        }
        if (days >= 7) {
            return 7;
        }
        // 前端「今天」传 days=1；不得再抬成 7，否则与顶栏「今日营收」口径打架
        return Math.max(1, days);
    }

    static List<AdminOpsDailyDto> toOpsDailyPoints(Map<LocalDate, long[]> buckets) {
        return buckets.entrySet().stream()
                .map(e -> {
                    long completed = e.getValue()[0];
                    long disputed = e.getValue()[1];
                    long total = completed + disputed;
                    // 零数据日 rate 返回 null，前端渲染为占位符「—」；
                    // 避免 total=0 时被虚报成 100% 识别率 / 0% 争议率。
                    Double recognitionRate = total > 0 ? (double) completed / total : null;
                    Double disputeRate = total > 0 ? (double) disputed / total : null;
                    return new AdminOpsDailyDto(
                            e.getKey().toString(), completed, disputed, recognitionRate, disputeRate);
                })
                .toList();
    }

    private static Map<LocalDate, long[]> initDailyCountBuckets(LocalDate start, int window) {
        Map<LocalDate, long[]> buckets = new java.util.LinkedHashMap<>();
        for (int i = 0; i < window; i++) {
            buckets.put(start.plusDays(i), new long[]{0, 0});
        }
        return buckets;
    }

    private static void accumulateOpsTrendSessions(Map<LocalDate, long[]> buckets,
                                                   List<ShoppingSession> sessions,
                                                   Set<String> scopedDevices, ZoneId zone) {
        for (ShoppingSession session : sessions) {
            if (scopedDevices != null && !scopedDevices.contains(session.getDeviceId())) {
                continue;
            }
            LocalDate day = session.getUpdatedAt().atZone(zone).toLocalDate();
            long[] bucket = buckets.get(day);
            if (bucket != null) {
                if (session.getState() == SessionState.COMPLETED) {
                    bucket[0]++;
                } else if (session.getState() == SessionState.DISPUTED) {
                    bucket[1]++;
                }
            }
        }
    }

    private static List<AdminChannelStatDto> toChannelStats(Map<String, long[]> buckets) {
        return buckets.entrySet().stream()
                // 金额同值时按渠道名定序，避免每次刷新行序漂移。
                .sorted((a, b) -> {
                    int byAmount = Long.compare(b.getValue()[1], a.getValue()[1]);
                    return byAmount != 0 ? byAmount : a.getKey().compareTo(b.getKey());
                })
                .map(e -> new AdminChannelStatDto(e.getKey(), e.getValue()[0], e.getValue()[1]))
                .toList();
    }

    private static String normalizePayChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return "UNKNOWN";
        }
        return channel.trim().toUpperCase();
    }

    private List<java.util.LinkedHashMap<String, Object>> queryNetDailyTrend(
            Long operatorId, Instant since, Instant until) {
        Set<String> scopedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return List.of();
        }
        return orderRepository.selectNetDailyTrend(
                scopedDevices, since, until, CommissionBaseCalc.COUNTABLE_STATUSES);
    }

    private List<java.util.LinkedHashMap<String, Object>> queryNetByPayChannel(
            Long operatorId, Instant since, Instant until) {
        Set<String> scopedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return List.of();
        }
        return orderRepository.selectNetByPayChannel(
                scopedDevices, since, until, CommissionBaseCalc.COUNTABLE_STATUSES);
    }
}
