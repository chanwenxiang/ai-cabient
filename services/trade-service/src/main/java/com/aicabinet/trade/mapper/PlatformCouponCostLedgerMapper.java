package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PlatformCouponCostLedger;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 平台券成本台账（N-002）：幂等入账 + 成本同步 + 报表聚合。
 */
@Mapper
public interface PlatformCouponCostLedgerMapper extends BaseTradeMapper<PlatformCouponCostLedger> {

    @Select("SELECT * FROM platform_coupon_cost_ledger WHERE order_id = #{orderId} LIMIT 1")
    PlatformCouponCostLedger selectByOrderId(@Param("orderId") String orderId);

    /**
     * 幂等入账：同一订单只保留首条（重投/并发回调命中 uk_platform_coupon_cost_order 时静默跳过）。
     */
    @Insert("""
            INSERT INTO platform_coupon_cost_ledger
                (order_id, user_coupon_id, coupon_def_id, activity_id, device_id, merchant_id,
                 coop_mode, cost_type, original_cost_cents, current_cost_cents, refunded_cost_cents,
                 occurred_at, created_at, updated_at)
            VALUES
                (#{orderId}, #{userCouponId}, #{couponDefId}, #{activityId}, #{deviceId}, #{merchantId},
                 #{coopMode}, #{costType}, #{originalCostCents}, #{currentCostCents}, #{refundedCostCents},
                 #{occurredAt}, #{createdAt}, #{updatedAt})
            ON CONFLICT (order_id) DO NOTHING
            """)
    int insertIgnore(PlatformCouponCostLedger row);

    /**
     * 按订单单行同步剩余成本（退款/改单后调用；无台账行时影响 0 行）。
     */
    @Update("UPDATE platform_coupon_cost_ledger "
            + "SET current_cost_cents = #{currentCostCents}, "
            + "    refunded_cost_cents = #{refundedCostCents}, "
            + "    updated_at = #{updatedAt} "
            + "WHERE order_id = #{orderId}")
    int updateCost(@Param("orderId") String orderId,
                   @Param("currentCostCents") int currentCostCents,
                   @Param("refundedCostCents") int refundedCostCents,
                   @Param("updatedAt") Instant updatedAt);

    /**
     * 报表聚合：按 (活动, 券定义) 汇总区间内件数/原始成本/当前成本/已冲回成本。
     */
    @Select("""
            SELECT activity_id, coupon_def_id,
                   COUNT(*) AS order_count,
                   COALESCE(SUM(original_cost_cents), 0) AS original_cost_cents,
                   COALESCE(SUM(current_cost_cents), 0) AS current_cost_cents,
                   COALESCE(SUM(refunded_cost_cents), 0) AS refunded_cost_cents
            FROM platform_coupon_cost_ledger
            WHERE occurred_at >= #{start} AND occurred_at < #{end}
            GROUP BY activity_id, coupon_def_id
            ORDER BY current_cost_cents DESC, original_cost_cents DESC
            """)
    List<Map<String, Object>> sumGroupedByActivityAndCoupon(@Param("start") Instant start,
                                                            @Param("end") Instant end);
}
