package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UserBehaviorRowDto;
import com.aicabinet.common.dto.UserBehaviorSummaryDto;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.common.util.SensitiveMask;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户行为轻量分析：活跃/新增/复购/沉睡/客单价，全部基于现有订单数据，无额外埋点。
 */
@Service
public class UserBehaviorAnalyticsService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * 沉睡名单返回上限。与 {@link UserRecallService#MAX_RECALL_USERS} 对齐：低于它导出的
     * 名单才完整（MA-002：原 20 条静默截断，KPI 全量而列表/导出/召回弹窗按截断值显示）。
     */
    private static final int MAX_DORMANT_RETURNED = 1000;

    private final CabinetOrderMapper orderRepository;
    private final UserInfoMapper userInfoRepository;

    public UserBehaviorAnalyticsService(CabinetOrderMapper orderRepository,
                                        UserInfoMapper userInfoRepository) {
        this.orderRepository = orderRepository;
        this.userInfoRepository = userInfoRepository;
    }

    /**
     * ⚠️ 口径（MA-001 修复后）：「活跃/新增/复购」是<b>固定窗口</b>指标——7d 恒为近 7 天、
     * 30d 恒为近 30 天（对齐友盟「过去 7 日/30 日活跃用户」的固定窗口语义），<b>不随</b>
     * {@code days} 参数漂移；{@code days} 只圈定「订单数/营收/客单价」这三个窗口指标。
     * 沉睡窗口恒为 30-90 天，也与 days 无关。
     */
    @Transactional(readOnly = true)
    public UserBehaviorSummaryDto summary(int days) {
        // 静默钳制会让调用方按所选窗口标注、实际却拿到另一窗口的数据：越界明示 400
        if (days < 7 || days > 90) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "days 只能是 7~90");
        }
        int window = days;
        LocalDate today = LocalDate.now(ZONE);
        Instant sinceWin = today.minusDays(window - 1L).atStartOfDay(ZONE).toInstant();
        Instant since7 = today.minusDays(6).atStartOfDay(ZONE).toInstant();
        Instant since30 = today.minusDays(29).atStartOfDay(ZONE).toInstant();
        // 沉睡=末单日期距今 30~90 个日历日（含两端，与活跃的整日窗口同口径）：
        // 末单在 [today-90, today-30] 日期内。原 cutoff=today-30 零点 + isBefore
        // 把恰好 30 天前整天排除，实际口径是 31~90 天，与页面标注差一天。
        Instant dormantCutoff = today.minusDays(29).atStartOfDay(ZONE).toInstant();
        Instant dormantFloor = today.minusDays(90).atStartOfDay(ZONE).toInstant();
        // 窗口上界=明日零点：未来时刻订单（时钟漂移/脏数据）不进任何窗口指标
        Instant until = today.plusDays(1).atStartOfDay(ZONE).toInstant();

        // 取三个窗口的并集起点（days>30 时 sinceWin 更早；days<30 时 since30 更早）
        Instant fetchSince = sinceWin.isBefore(since30) ? sinceWin : since30;
        List<CabinetOrder> windowOrders = paid(orderRepository.findByCreatedAtAfter(fetchSince));
        // S-P2-3：按用户 SQL 聚合，禁止 findAll 拉全表订单实体
        Map<Long, UserAgg> agg = loadUserAggFromDb();
        WindowMetrics windowMetrics =
                computeWindowMetrics(windowOrders, agg, sinceWin, since7, since30, until);
        // 先排序截断再组装行：原实现对全部沉睡用户逐个查 user_info（N+1）后才截 1000，
        // 沉睡量大时一次请求上万次查询，且为最终丢弃的行也拉了姓名/手机。
        // 同末单时刻以 userId 升序兜底，截断边界稳定可复现（计数与名单/导出对得上）。
        List<Map.Entry<Long, UserAgg>> dormantEntries = agg.entrySet().stream()
                .filter(e -> e.getValue().lastOrderAt != null
                        && e.getValue().lastOrderAt.isBefore(dormantCutoff)
                        && !e.getValue().lastOrderAt.isBefore(dormantFloor))
                .sorted(Comparator
                        .comparing((Map.Entry<Long, UserAgg> e) -> e.getValue().lastOrderAt)
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .toList();
        int dormantTotal = dormantEntries.size();
        List<Map.Entry<Long, UserAgg>> dormantShown = dormantEntries.size() > MAX_DORMANT_RETURNED
                ? dormantEntries.subList(0, MAX_DORMANT_RETURNED) : dormantEntries;

        // 累计消费并列时以 userId 升序兜底，TOP10 边界稳定（原 HashMap 迭代序随机进出）
        List<Map.Entry<Long, UserAgg>> topEntries = agg.entrySet().stream()
                .filter(e -> e.getValue().totalOrders >= 2)
                .sorted(Comparator
                        .comparingLong((Map.Entry<Long, UserAgg> e) -> e.getValue().totalRevenue)
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(10)
                .toList();

        // 姓名/手机一次批量取回（最多 1010 人一条 IN），禁止逐行 findById
        java.util.Set<Long> shownIds = new java.util.LinkedHashSet<>();
        topEntries.forEach(e -> shownIds.add(e.getKey()));
        dormantShown.forEach(e -> shownIds.add(e.getKey()));
        Map<Long, UserInfo> infos = new HashMap<>();
        if (!shownIds.isEmpty()) {
            for (UserInfo info : userInfoRepository.findAllById(shownIds)) {
                if (info.getUserId() != null) {
                    infos.put(info.getUserId(), info);
                }
            }
        }
        List<UserBehaviorRowDto> topRepeat = topEntries.stream()
                .map(e -> row(e.getKey(), e.getValue(), infos.get(e.getKey())))
                .toList();
        List<UserBehaviorRowDto> dormant = dormantShown.stream()
                .map(e -> row(e.getKey(), e.getValue(), infos.get(e.getKey())))
                .toList();

        // 无样本（窗口 0 单 / 近 7 天 0 活跃）⇒ null 未统计，禁止假 ¥0 / 假 0.0%
        // 客单价四舍五入到整数分：原小数分进前端 yuanText 被截断，系统性少报近 1 分
        Double avgOrder = windowMetrics.orders() > 0
                ? (double) Math.round((double) windowMetrics.revenue() / windowMetrics.orders())
                : null;
        Double repeatRate7 = windowMetrics.active7() > 0
                ? (double) windowMetrics.repeat7() / windowMetrics.active7() : null;

        return new UserBehaviorSummaryDto(
                windowMetrics.active7(),
                windowMetrics.active30(),
                windowMetrics.new7(),
                windowMetrics.new30(),
                windowMetrics.repeat7(),
                repeatRate7,
                dormantTotal,
                agg.size(),
                windowMetrics.orders(),
                windowMetrics.revenue(),
                avgOrder,
                topRepeat,
                dormant
        );
    }

    private Map<Long, UserAgg> loadUserAggFromDb() {
        Map<Long, UserAgg> agg = new HashMap<>();
        for (Object[] row : orderRepository.aggregatePaidOrdersByUser()) {
            Long userId = toLongObj(row[0]);
            if (userId == null) {
                continue;
            }
            UserAgg u = new UserAgg();
            u.totalOrders = toLong(row[1]);
            u.totalRevenue = toLong(row[2]);
            u.firstOrderAt = toInstant(row[3]);
            u.lastOrderAt = toInstant(row[4]);
            agg.put(userId, u);
        }
        return agg;
    }

    private static WindowMetrics computeWindowMetrics(List<CabinetOrder> orders, Map<Long, UserAgg> agg,
                                                      Instant sinceWin, Instant since7, Instant since30,
                                                      Instant until) {
        // 三个固定/窗口各自独立计数；orders 已是并集（fetchSince = min(sinceWin, since30)）
        Map<Long, Integer> count7 = new HashMap<>();
        Map<Long, Integer> count30 = new HashMap<>();
        long windowOrdersCount = 0;
        long windowRevenue = 0;
        for (CabinetOrder o : orders) {
            if (o.getUserId() == null) {
                continue;
            }
            Instant at = o.getCreatedAt();
            if (at == null || !at.isBefore(until)) {
                continue;
            }
            if (!at.isBefore(sinceWin)) {
                windowOrdersCount++;
                windowRevenue += o.getTotalAmountCents();
            }
            if (at != null && !at.isBefore(since7)) {
                count7.merge(o.getUserId(), 1, Integer::sum);
            }
            if (at != null && !at.isBefore(since30)) {
                count30.merge(o.getUserId(), 1, Integer::sum);
            }
        }
        int active7 = count7.size();
        int active30 = count30.size();
        int new7 = 0;
        int new30 = 0;
        int repeat7 = 0;
        for (Map.Entry<Long, Integer> e : count30.entrySet()) {
            UserAgg u = agg.get(e.getKey());
            Instant uFirst = u != null ? u.firstOrderAt : null;
            if (uFirst != null && uFirst.compareTo(since30) >= 0) {
                new30++;
            }
        }
        for (Map.Entry<Long, Integer> e : count7.entrySet()) {
            UserAgg u = agg.get(e.getKey());
            Instant uFirst = u != null ? u.firstOrderAt : null;
            if (uFirst != null && uFirst.compareTo(since7) >= 0) {
                new7++;
            }
            if (e.getValue() >= 2) {
                repeat7++;
            }
        }
        return new WindowMetrics(active7, active30, new7, new30, repeat7, windowOrdersCount, windowRevenue);
    }

    private record WindowMetrics(int active7, int active30, int new7, int new30, int repeat7,
                                 long orders, long revenue) {}

    private UserBehaviorRowDto row(Long userId, UserAgg u, UserInfo info) {
        // 出口脱敏（勿只靠前端遮）：本 DTO 同时喂页面两表与前端 CSV 导出，沉睡名单上限 1000 人，
        // 明文下发等于有查看权即可批量导出手机号/姓名。召回走 userId 系统侧发券，不需要明文。
        String phone = info != null ? PhoneMask.mask(info.getPhoneNumber()) : null;
        String name = info != null ? SensitiveMask.name(info.getName()) : null;
        return new UserBehaviorRowDto(
                userId,
                phone,
                name,
                (int) u.totalOrders,
                BigDecimal.valueOf(u.totalRevenue).movePointLeft(2),
                u.totalRevenue,
                u.lastOrderAt
        );
    }

    /**
     * 与累计聚合 {@code aggregatePaidOrdersByUser} 同一白名单（审计 §14#105）：
     * 原 {@code status <> 'PENDING'} 补集把 CANCELLED/FAILED 与未来新状态算作
     * 已支付，导致窗口活跃/营收与累计消费两套口径同页不一致。
     */
    private static final java.util.Set<String> PAID_STATUSES =
            java.util.Set.of("PAID", "COMPLETED", "PARTIAL_REFUNDED", "REFUNDED");

    static boolean isPaidStatus(String status) {
        return status != null && PAID_STATUSES.contains(status.trim().toUpperCase());
    }

    private static List<CabinetOrder> paid(List<CabinetOrder> orders) {
        List<CabinetOrder> out = new ArrayList<>();
        for (CabinetOrder o : orders) {
            if (o.getUserId() != null && isPaidStatus(o.getStatus())) {
                out.add(o);
            }
        }
        return out;
    }

    private static long toLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static Long toLongObj(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant i) {
            return i;
        }
        if (value instanceof OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (value instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (value instanceof java.util.Date d) {
            return d.toInstant();
        }
        return null;
    }

    private static final class UserAgg {
        long totalOrders;
        long totalRevenue;
        Instant firstOrderAt;
        Instant lastOrderAt;
    }
}
