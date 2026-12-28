package com.aicabinet.trade.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V621：首单漏斗报表骨架——复用现有数据（不建埋点表）：
 * 注册 user_info.created_at → 扫码/开门 shopping_session → 首单（已支付口径订单）
 * → 首单后 7/30 天内二单。队列口径：按注册日期圈人，阶段为该队列至今的转化人数。
 *
 * <p>拆分维度 groupBy：day=注册日 / device=首个会话柜机（无会话归 NULL 桶）/
 * merchant=首单商户（无首单归 NULL 桶）。已支付口径与行为分析一致
 * （PAID/COMPLETED/PARTIAL_REFUNDED/REFUNDED）。二单窗口自首单时刻起算。
 * 已知局限：注册即自动建号的用户与真注册不分；扫码未开门无会话行不计（埋点表后续再补）。
 */
@Service
public class FunnelReportService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final JdbcTemplate jdbc;

    public FunnelReportService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> funnel(LocalDate from, LocalDate to, String groupBy) {
        LocalDate end = to != null ? to : LocalDate.now(ZONE);
        LocalDate start = from != null ? from : end.minusDays(29);
        if (start.isAfter(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "开始日期不能晚于结束日期");
        }
        // 第14轮：窗口无上限时可传 1900→2999 拉全表队列聚合；封顶 366 天，
        // 且结束日不得在未来（未来队列恒 0 会稀释转化率读数）。
        if (end.isAfter(LocalDate.now(ZONE))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结束日期不能晚于今天");
        }
        if (java.time.temporal.ChronoUnit.DAYS.between(start, end) > 365) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "漏斗窗口最长 366 天");
        }
        String dimension = switch (groupBy == null ? "day" : groupBy.trim().toLowerCase()) {
            case "day" -> "reg_day::text";
            case "device" -> "first_device_id";
            // merchant 维度不可算：无首单者无商户归属，只能落 NULL 桶，商户行
            // registered_users 恒等于 first_order_users，首单转化率恒 100% 假值
            case "merchant" -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "groupBy=merchant 分母不可归属（无首单用户无商户），请用 day/device");
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "groupBy 只能是 day/device");
        };
        String sql = """
                WITH cohort AS (
                    SELECT user_id,
                           (created_at AT TIME ZONE 'Asia/Shanghai')::date AS reg_day
                    FROM user_info
                    WHERE (created_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?
                      AND COALESCE(account_type, 'CONSUMER') = 'CONSUMER'
                ),
                first_session AS (
                    SELECT DISTINCT ON (s.user_id) s.user_id, s.device_id AS first_device_id
                    FROM shopping_session s JOIN cohort c ON c.user_id = s.user_id
                    ORDER BY s.user_id, s.created_at, s.session_id
                ),
                paid AS (
                    SELECT o.user_id, o.created_at, o.merchant_id,
                           ROW_NUMBER() OVER (PARTITION BY o.user_id ORDER BY o.created_at, o.order_id) AS rn
                    FROM cabinet_order o JOIN cohort c ON c.user_id = o.user_id
                    WHERE UPPER(o.status) IN ('PAID', 'COMPLETED', 'PARTIAL_REFUNDED', 'REFUNDED')
                ),
                first_order AS (
                    SELECT user_id, created_at AS first_at, merchant_id AS first_merchant_id
                    FROM paid WHERE rn = 1
                ),
                second_order AS (
                    SELECT p.user_id, MIN(p.created_at) AS second_at
                    FROM paid p JOIN first_order f ON f.user_id = p.user_id
                    WHERE p.rn >= 2
                    GROUP BY p.user_id
                )
                SELECT %s AS dimension,
                       COUNT(*) AS registered_users,
                       COUNT(fs.user_id) AS scanned_or_opened_users,
                       COUNT(fo.user_id) AS first_order_users,
                       COUNT(*) FILTER (WHERE so.second_at IS NOT NULL
                           AND so.second_at <= fo.first_at + INTERVAL '7 days') AS second_order_7d_users,
                       COUNT(*) FILTER (WHERE so.second_at IS NOT NULL
                           AND so.second_at <= fo.first_at + INTERVAL '30 days') AS second_order_30d_users
                FROM cohort c
                LEFT JOIN first_session fs ON fs.user_id = c.user_id
                LEFT JOIN first_order fo ON fo.user_id = c.user_id
                LEFT JOIN second_order so ON so.user_id = c.user_id
                GROUP BY dimension
                ORDER BY dimension NULLS LAST
                """.formatted(dimension);
        return jdbc.queryForList(sql, java.sql.Date.valueOf(start), java.sql.Date.valueOf(end));
    }
}
