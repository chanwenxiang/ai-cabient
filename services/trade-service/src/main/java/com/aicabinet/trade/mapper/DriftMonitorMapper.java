package com.aicabinet.trade.mapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 库存/识别漂移聚合（V611，只读报表 + 告警扫描共用）。
 *
 * <p>口径见 {@code DriftMonitorReportDto}。争议归因经 dispute_ticket.session_id
 * = cabinet_order.session_id；空单口径与 EmptyOrderRateMapper 一致
 * （0 元且无订单行）。deduct_shortfall_signals 来自 inventory_drift_signal
 * （识别扣减库存不足 409 时独立事务落信号，V611 起）。</p>
 *
 * <p>🔴 deviceId 可空（全局报表空参 / 调度扫描恒传 null）：MyBatis 把两处
 * {@code #{deviceId}} 展开成两个独立的 {@code ?} 占位符，{@code ? IS NULL}
 * 那个在 PostgreSQL 里没有任何类型上下文，null 时报
 * 「could not determine data type of parameter」→ 报表 500、调度扫描被
 * catch 后静默 0 告警。故 IS NULL 侧必须 CAST AS VARCHAR（并带
 * jdbcType=VARCHAR）给参数定型，勿改回裸 {@code #{deviceId} IS NULL}。</p>
 */
@Mapper
public interface DriftMonitorMapper {

    @Select("""
            SELECT o.device_id AS device_id,
                   COUNT(*) AS total_orders,
                   SUM(CASE WHEN o.total_amount_cents = 0 AND NOT EXISTS (
                           SELECT 1 FROM cabinet_order_line l WHERE l.order_id = o.order_id)
                       THEN 1 ELSE 0 END) AS empty_orders,
                   SUM(CASE WHEN EXISTS (SELECT 1 FROM dispute_ticket t
                           WHERE t.session_id = o.session_id)
                       THEN 1 ELSE 0 END) AS dispute_orders,
                   SUM(CASE WHEN o.refunded_cents > 0 THEN 1 ELSE 0 END) AS refunded_orders,
                   SUM(CASE WHEN (o.total_amount_cents = 0 AND NOT EXISTS (
                           SELECT 1 FROM cabinet_order_line l WHERE l.order_id = o.order_id))
                        OR EXISTS (SELECT 1 FROM dispute_ticket t WHERE t.session_id = o.session_id)
                        OR o.refunded_cents > 0
                       THEN 1 ELSE 0 END) AS drift_orders,
                   COALESCE(sig.signal_count, 0) AS deduct_shortfall_signals,
                   COALESCE(card.card_count, 0) AS inventory_mismatch_cards
              FROM cabinet_order o
              LEFT JOIN (SELECT device_id, COUNT(*) AS signal_count
                           FROM inventory_drift_signal
                          WHERE signal_type = 'DEDUCT_INSUFFICIENT'
                            AND created_at >= #{fromInclusive} AND created_at < #{toExclusive}
                          GROUP BY device_id) sig ON sig.device_id = o.device_id
              LEFT JOIN (SELECT device_id, COUNT(*) AS card_count
                           FROM ops_exception
                          WHERE exception_type = 'INVENTORY_MISMATCH' AND device_id IS NOT NULL
                            AND created_at >= #{fromInclusive} AND created_at < #{toExclusive}
                          GROUP BY device_id) card ON card.device_id = o.device_id
             WHERE o.created_at >= #{fromInclusive} AND o.created_at < #{toExclusive}
               AND o.device_id IS NOT NULL
               AND (CAST(#{deviceId,jdbcType=VARCHAR} AS VARCHAR) IS NULL
                    OR o.device_id = #{deviceId,jdbcType=VARCHAR})
             GROUP BY o.device_id, sig.signal_count, card.card_count
             ORDER BY o.device_id
            """)
    List<LinkedHashMap<String, Object>> selectDeviceDrift(
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive,
            @Param("deviceId") String deviceId);

    @Select("""
            SELECT o.device_id AS device_id, l.sku_id AS sku_id,
                   COUNT(DISTINCT o.order_id) AS order_count,
                   SUM(l.quantity) AS quantity,
                   COUNT(DISTINCT CASE WHEN EXISTS (SELECT 1 FROM dispute_ticket t
                           WHERE t.session_id = o.session_id) THEN o.order_id END)
                       AS dispute_order_count,
                   COUNT(DISTINCT CASE WHEN o.refunded_cents > 0 THEN o.order_id END)
                       AS refund_order_count,
                   COALESCE(sig.signal_count, 0) AS deduct_shortfall_signals
              FROM cabinet_order_line l
              INNER JOIN cabinet_order o ON o.order_id = l.order_id
              LEFT JOIN (SELECT device_id, sku_id, COUNT(*) AS signal_count
                           FROM inventory_drift_signal
                          WHERE signal_type = 'DEDUCT_INSUFFICIENT'
                            AND created_at >= #{fromInclusive} AND created_at < #{toExclusive}
                          GROUP BY device_id, sku_id) sig
                     ON sig.device_id = o.device_id AND sig.sku_id = l.sku_id
             WHERE o.created_at >= #{fromInclusive} AND o.created_at < #{toExclusive}
               AND o.device_id IS NOT NULL
               AND (CAST(#{deviceId,jdbcType=VARCHAR} AS VARCHAR) IS NULL
                    OR o.device_id = #{deviceId,jdbcType=VARCHAR})
             GROUP BY o.device_id, l.sku_id, sig.signal_count
            HAVING COUNT(DISTINCT o.order_id) >= #{minSamples}
             ORDER BY o.device_id, l.sku_id
            """)
    List<LinkedHashMap<String, Object>> selectSkuDrift(
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive,
            @Param("deviceId") String deviceId,
            @Param("minSamples") int minSamples);

    /**
     * 批量退款筛选：柜 + 时段内已付且仍可退订单。
     *
     * <p>total_amount_cents 是剩余应付（部分退款后已缩减），但不得超过已付净额
     * paid-refunded（total 被写坏时预览/上限判定会高估，执行却只退净额）；
     * DISPUTED 可能是未扣款的识别争议单，必须有已付净额证据才入批——
     * 否则批量执行会把未付争议单整批免单结案，与「已付订单」口径不符。
     * paid_amount_cents=0 的历史单（无冻结值）按 total 回落，与读侧口径一致，
     * 但 DISPUTED 历史单无已付证据时 fail-closed 排除，走单笔人工处置。</p>
     */
    @Select("""
            SELECT o.order_id AS order_id,
                   CASE WHEN o.paid_amount_cents > 0
                        THEN LEAST(o.total_amount_cents,
                                   GREATEST(o.paid_amount_cents - o.refunded_cents, 0))
                        ELSE o.total_amount_cents END AS amount_cents,
                   o.status AS status
              FROM cabinet_order o
             WHERE o.device_id = #{deviceId}
               AND o.created_at >= #{fromInclusive} AND o.created_at < #{toExclusive}
               AND o.status IN ('PAID', 'COMPLETED', 'DISPUTED', 'PARTIAL_REFUNDED')
               AND o.total_amount_cents > 0
               AND (o.status <> 'DISPUTED'
                    OR o.paid_amount_cents - o.refunded_cents > 0)
               AND (o.paid_amount_cents <= 0
                    OR o.paid_amount_cents - o.refunded_cents > 0)
             ORDER BY o.created_at ASC, o.order_id ASC
             LIMIT #{limit}
            """)
    List<LinkedHashMap<String, Object>> selectBatchRefundCandidates(
            @Param("deviceId") String deviceId,
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive,
            @Param("limit") int limit);

    /** 扣减不足信号落库；dedup_key 非空时同键只记一次（同单同 SKU 重试不重复计数）。 */
    @Insert("""
            INSERT INTO inventory_drift_signal
                (device_id, sku_id, signal_type, ref_id, detail, dedup_key)
            VALUES (#{deviceId}, #{skuId}, #{signalType}, #{refId}, #{detail}, #{dedupKey})
            ON CONFLICT (dedup_key) DO NOTHING
            """)
    int insertSignalIgnore(@Param("deviceId") String deviceId,
                           @Param("skuId") String skuId,
                           @Param("signalType") String signalType,
                           @Param("refId") String refId,
                           @Param("detail") String detail,
                           @Param("dedupKey") String dedupKey);
}
