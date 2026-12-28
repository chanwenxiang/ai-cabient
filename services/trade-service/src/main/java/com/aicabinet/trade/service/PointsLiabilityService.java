package com.aicabinet.trade.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V621：积分负债报表——总负债积分/面值估算、到期分布（30/60/90 天）、预计核销。
 *
 * <p>负债真值取批次账 Σremaining（member_points_lot，V618），并与 member.available 合计
 * 并列返回供对账（漂移可见）。面值估算按在架兑换项加权「券面额分/积分成本」折算，
 * 无在架兑换项时回落 1 积分=1 分并在 basis 字段明示。预计核销 = 负债 × 历史核销率
 * （used/(used+expired+available)，全会员聚合），是估算不是承诺，口径随响应返回。
 * 待扣积分（pending_clawback）单列——它是未来得积分的抵扣项，不冲减当前负债展示。
 */
@Service
public class PointsLiabilityService {

    private final JdbcTemplate jdbc;

    public PointsLiabilityService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> liabilityReport() {
        Instant now = Instant.now();
        Map<String, Object> buckets = queryOne("""
                SELECT COALESCE(SUM(remaining_points), 0) AS total_points,
                       COALESCE(SUM(remaining_points) FILTER (
                           WHERE expire_at IS NOT NULL AND expire_at <= ?), 0) AS due_30d,
                       COALESCE(SUM(remaining_points) FILTER (
                           WHERE expire_at > ? AND expire_at <= ?), 0) AS due_31_60d,
                       COALESCE(SUM(remaining_points) FILTER (
                           WHERE expire_at > ? AND expire_at <= ?), 0) AS due_61_90d,
                       COALESCE(SUM(remaining_points) FILTER (
                           WHERE expire_at > ?), 0) AS due_after_90d,
                       COALESCE(SUM(remaining_points) FILTER (
                           WHERE expire_at IS NULL), 0) AS non_expiring
                FROM member_points_lot WHERE remaining_points > 0
                """, ts(now.plus(30, ChronoUnit.DAYS)), ts(now.plus(30, ChronoUnit.DAYS)),
                ts(now.plus(60, ChronoUnit.DAYS)), ts(now.plus(60, ChronoUnit.DAYS)),
                ts(now.plus(90, ChronoUnit.DAYS)), ts(now.plus(90, ChronoUnit.DAYS)));
        Map<String, Object> member = queryOne("""
                SELECT COALESCE(SUM(available_points), 0) AS available_points,
                       COALESCE(SUM(used_points), 0) AS used_points,
                       COALESCE(SUM(expired_points), 0) AS expired_points,
                       COALESCE(SUM(pending_clawback_points), 0) AS pending_clawback_points,
                       COUNT(*) FILTER (WHERE pending_clawback_points > 0) AS pending_member_count
                FROM member
                """);
        Map<String, Object> rate = queryOne("""
                SELECT COALESCE(SUM(cd.denomination_cents), 0) AS face_cents,
                       COALESCE(SUM(i.points_cost), 0) AS points_cost
                FROM points_redeem_item i
                JOIN coupon_definition cd ON cd.coupon_def_id = i.coupon_def_id
                WHERE UPPER(i.status) = 'ACTIVE' AND UPPER(cd.status) = 'ACTIVE'
                  AND i.points_cost > 0
                """);
        long totalPoints = asLong(buckets.get("total_points"));
        long faceCents = asLong(rate.get("face_cents"));
        long pointsCost = asLong(rate.get("points_cost"));
        long estimatedFaceCents;
        String basis;
        if (pointsCost > 0 && faceCents > 0) {
            estimatedFaceCents = totalPoints * faceCents / pointsCost;
            basis = "ACTIVE_REDEEM_ITEMS_WEIGHTED";
        } else {
            estimatedFaceCents = totalPoints;
            basis = "FALLBACK_1_POINT_1_CENT";
        }
        long used = asLong(member.get("used_points"));
        long expired = asLong(member.get("expired_points"));
        long available = asLong(member.get("available_points"));
        long denom = used + expired + available;
        long redemptionRateBps = denom > 0 ? used * 10000 / denom : 0;
        long expectedRedeemPoints = totalPoints * redemptionRateBps / 10000;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalLiabilityPoints", totalPoints);
        out.put("memberAvailablePoints", available);
        out.put("lotVsAvailableDrift", totalPoints - available);
        out.put("estimatedFaceCents", estimatedFaceCents);
        out.put("faceValueBasis", basis);
        out.put("dueWithin30dPoints", asLong(buckets.get("due_30d")));
        out.put("due31To60dPoints", asLong(buckets.get("due_31_60d")));
        out.put("due61To90dPoints", asLong(buckets.get("due_61_90d")));
        out.put("dueAfter90dPoints", asLong(buckets.get("due_after_90d")));
        out.put("nonExpiringPoints", asLong(buckets.get("non_expiring")));
        out.put("historicalRedemptionRateBps", redemptionRateBps);
        out.put("expectedRedeemPoints", expectedRedeemPoints);
        out.put("expectedRedeemFaceCents",
                totalPoints > 0 ? estimatedFaceCents * expectedRedeemPoints / totalPoints : 0);
        out.put("pendingClawbackPoints", asLong(member.get("pending_clawback_points")));
        out.put("pendingClawbackMemberCount", asLong(member.get("pending_member_count")));
        out.put("generatedAt", now.toString());
        return out;
    }

    private Map<String, Object> queryOne(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    private static java.sql.Timestamp ts(Instant instant) {
        return java.sql.Timestamp.from(instant);
    }

    private static long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }
}
