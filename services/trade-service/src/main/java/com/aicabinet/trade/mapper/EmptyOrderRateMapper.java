package com.aicabinet.trade.mapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 柜机空单率监控（2026-12-24 拍板）聚合查询：按柜统计窗口内完成会话与空单数。
 *
 * <p><b>口径</b>（以现有落库字段为准，explicitEmpty 本身不落会话表）：
 * 分母 = {@code shopping_session.state='COMPLETED'} 且非补货会话
 * （{@code replenishment_task_id IS NULL}）、已关联订单的会话；
 * 分子（空单/零结）= 关联订单 {@code total_amount_cents = 0} 且无订单行——
 * {@code buildOrder} 只在识别 items 为空时落 0 元无行单（见
 * SettlementRecognitionService 零结判定注释），覆盖 explicitEmpty 直通与
 * {@code settlement.empty_auto_complete} 政策零结两类自动零结。
 * 日归属按订单 {@code created_at}（结算落单时刻），窗口由调用方按 Asia/Shanghai 切日。</p>
 */
@Mapper
public interface EmptyOrderRateMapper {

    @Select("""
            SELECT s.device_id AS device_id,
                   COUNT(*) AS total_sessions,
                   SUM(CASE WHEN o.total_amount_cents = 0
                             AND NOT EXISTS (SELECT 1 FROM cabinet_order_line l
                                             WHERE l.order_id = o.order_id)
                            THEN 1 ELSE 0 END) AS empty_sessions
            FROM shopping_session s
            INNER JOIN cabinet_order o ON o.order_id = s.order_id
            WHERE s.state = 'COMPLETED'
              AND s.replenishment_task_id IS NULL
              AND o.created_at >= #{fromInclusive}
              AND o.created_at < #{toExclusive}
            GROUP BY s.device_id
            HAVING COUNT(*) >= #{minSamples}
            ORDER BY s.device_id
            """)
    List<LinkedHashMap<String, Object>> selectDailyEmptyOrderRate(
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive,
            @Param("minSamples") int minSamples);
}
