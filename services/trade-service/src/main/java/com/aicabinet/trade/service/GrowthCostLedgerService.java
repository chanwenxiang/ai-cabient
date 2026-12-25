package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V621：增长成本台账骨架——只记账，不改分账/月结/实付任何现行账目。
 *
 * <p>来源类型：PROMOTION_ACTIVITY 活动（含普通券）/ MEMBER_DISCOUNT 会员折扣 /
 * POINTS_REDEEM_COUPON 积分兑换券 / INVITE 邀请券 / RECALL 召回券。
 * 平台承担比例 platform_bps 来自 growth_cost_share_config，默认 0（商户全担，现状）；
 * 活动/券定义 cost_bearer=PLATFORM（V601）时按 10000 记，维持既有平台承担口径。
 * 金额整数分，platform=floor(total*bps/10000)，merchant=total-platform（余数归商户，合计恒等）。
 *
 * <p>写入点：结算实收确认（SettlementOrderFinalizeService，与平台券成本台账同点），
 * 按订单三类折扣字段入账；(order_id, source_type, source_ref) 唯一索引幂等，重投不双记。
 * 邀请/召回券靠 user_coupon.source_ref 前缀归因（INVITE/RECALL），无标记的存量券归活动类。
 * 退款冲回尚未接入（骨架）：台账为发生额口径，月账单拆分查询同口径，见汇报风险。
 */
@Service
public class GrowthCostLedgerService {

    private static final Logger log = LoggerFactory.getLogger(GrowthCostLedgerService.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static final String PROMOTION_ACTIVITY = "PROMOTION_ACTIVITY";
    public static final String MEMBER_DISCOUNT = "MEMBER_DISCOUNT";
    public static final String POINTS_REDEEM_COUPON = "POINTS_REDEEM_COUPON";
    public static final String INVITE = "INVITE";
    public static final String RECALL = "RECALL";

    private final JdbcTemplate jdbc;

    public GrowthCostLedgerService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Split(long platformCents, long merchantCents) {}

    /** 纯计算：平台份额向下取整，余数归商户，platform+merchant=total 恒成立。 */
    static Split split(long totalCents, int platformBps) {
        long total = Math.max(0, totalCents);
        int bps = Math.max(0, Math.min(10000, platformBps));
        long platform = total * bps / 10000;
        return new Split(platform, total - platform);
    }

    /** 结算实收确认点入账：活动折扣 / 会员折扣 / 券抵扣（按来源归因）各一行，幂等。 */
    public void recordOrderDiscounts(CabinetOrder order) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        if (!OrderCollectionGate.collected(order)) {
            return;
        }
        Instant occurredAt = order.getCreatedAt() != null ? order.getCreatedAt() : Instant.now();
        if (order.getActivityDiscountCents() > 0) {
            int bps = bearerBps("SELECT cost_bearer FROM promotion_activity WHERE activity_id = ?",
                    order.getPromotionId(), PROMOTION_ACTIVITY);
            insert(order, PROMOTION_ACTIVITY, "ACTIVITY:" + order.getPromotionId(),
                    order.getActivityDiscountCents(), bps, null, order.getPromotionId(), occurredAt);
        }
        if (order.getMemberDiscountCents() > 0) {
            insert(order, MEMBER_DISCOUNT, "MEMBER", order.getMemberDiscountCents(),
                    configBps(MEMBER_DISCOUNT), null, null, occurredAt);
        }
        if (order.getCouponId() != null && order.getCouponDiscountCents() > 0) {
            Map<String, Object> coupon = queryOne(
                    "SELECT uc.points_cost, uc.source_ref, uc.coupon_def_id, cd.cost_bearer, cd.activity_id "
                            + "FROM user_coupon uc LEFT JOIN coupon_definition cd "
                            + "ON cd.coupon_def_id = uc.coupon_def_id WHERE uc.coupon_id = ?",
                    order.getCouponId());
            String sourceType = couponSourceType(coupon);
            int bps = coupon != null && "PLATFORM".equalsIgnoreCase(str(coupon.get("cost_bearer")))
                    ? 10000 : configBps(sourceType);
            Long activityId = coupon == null ? null : asLong(coupon.get("activity_id"));
            insert(order, sourceType, "COUPON:" + order.getCouponId(),
                    order.getCouponDiscountCents(), bps, order.getCouponId(), activityId, occurredAt);
        }
    }

    static String couponSourceType(Map<String, Object> coupon) {
        if (coupon == null) {
            return PROMOTION_ACTIVITY;
        }
        String ref = str(coupon.get("source_ref"));
        if (ref != null && ref.startsWith("INVITE")) {
            return INVITE;
        }
        if (ref != null && ref.startsWith("RECALL")) {
            return RECALL;
        }
        Object pointsCost = coupon.get("points_cost");
        if (pointsCost instanceof Number n && n.intValue() > 0) {
            return POINTS_REDEEM_COUPON;
        }
        return PROMOTION_ACTIVITY;
    }

    private void insert(CabinetOrder order, String sourceType, String sourceRef, long totalCents,
                        int platformBps, Long couponId, Long activityId, Instant occurredAt) {
        Split s = split(totalCents, platformBps);
        // CONCURRENCY: ON CONFLICT (order_id, source_type, source_ref) DO NOTHING，结算重投幂等
        int rows = jdbc.update("""
                INSERT INTO growth_cost_ledger
                    (source_type, source_ref, order_id, user_id, merchant_id, device_id,
                     coupon_id, activity_id, total_cents, platform_cents, merchant_cents,
                     platform_bps, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (order_id, source_type, source_ref) WHERE order_id IS NOT NULL
                DO NOTHING
                """, sourceType, sourceRef, order.getOrderId(), order.getUserId(),
                order.getMerchantId(), order.getDeviceId(), couponId, activityId,
                totalCents, s.platformCents(), s.merchantCents(), platformBps,
                java.sql.Timestamp.from(occurredAt));
        if (rows > 0) {
            log.info("growth cost recorded order={} source={} total={} platform={} merchant={} bps={}",
                    order.getOrderId(), sourceType, totalCents, s.platformCents(), s.merchantCents(), platformBps);
        }
    }

    private int bearerBps(String sql, Long id, String sourceType) {
        if (id != null) {
            Map<String, Object> row = queryOne(sql, id);
            if (row != null && "PLATFORM".equalsIgnoreCase(str(row.get("cost_bearer")))) {
                return 10000;
            }
        }
        return configBps(sourceType);
    }

    private int configBps(String sourceType) {
        Map<String, Object> row = queryOne(
                "SELECT platform_bps FROM growth_cost_share_config WHERE source_type = ?", sourceType);
        if (row == null || !(row.get("platform_bps") instanceof Number n)) {
            return 0;
        }
        return Math.max(0, Math.min(10000, n.intValue()));
    }

    /**
     * 月账单拆分查询骨架：按商户（可空=全部）× 来源类型汇总当月发生额与平台/商户拆分。
     * 只读台账，不参与 merchant_settlement_bill 计算。
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> monthlyBillSplit(String merchantId, YearMonth month) {
        YearMonth m = month != null ? month : YearMonth.now(ZONE);
        LocalDate start = m.atDay(1);
        Instant from = start.atStartOfDay(ZONE).toInstant();
        Instant to = start.plusMonths(1).atStartOfDay(ZONE).toInstant();
        String sql = """
                SELECT merchant_id, source_type, COUNT(*) AS entry_count,
                       COALESCE(SUM(total_cents), 0) AS total_cents,
                       COALESCE(SUM(platform_cents), 0) AS platform_cents,
                       COALESCE(SUM(merchant_cents), 0) AS merchant_cents
                FROM growth_cost_ledger
                WHERE occurred_at >= ? AND occurred_at < ?
                """ + (merchantId != null && !merchantId.isBlank() ? " AND merchant_id = ?" : "")
                + " GROUP BY merchant_id, source_type ORDER BY merchant_id, source_type";
        Object[] args = merchantId != null && !merchantId.isBlank()
                ? new Object[]{java.sql.Timestamp.from(from), java.sql.Timestamp.from(to), merchantId}
                : new Object[]{java.sql.Timestamp.from(from), java.sql.Timestamp.from(to)};
        return jdbc.queryForList(sql, args);
    }

    private Map<String, Object> queryOne(String sql, Object arg) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, arg);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static Long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }
}
