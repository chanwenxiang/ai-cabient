package com.aicabinet.trade.mapper;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 货损率只读报表聚合查询（口径见 {@code InventoryLossRateRowDto}）。
 * 只 SELECT，不写任何账；金额整数分。
 */
@Mapper
public interface InventoryLossRateMapper {

    /** 按柜报损：仓库侧报损（device_id 为空）不进按柜视图。 */
    @Select("""
            <script>
            SELECT w.device_id AS device_id,
                   COUNT(*) AS write_off_count,
                   COALESCE(SUM(w.quantity), 0) AS write_off_qty,
                   COALESCE(SUM(w.cost_cents), 0) AS write_off_cost_cents,
                   SUM(CASE WHEN w.cost_cents IS NULL THEN 1 ELSE 0 END) AS missing_cost_count
            FROM inventory_write_off w
            WHERE w.created_at >= #{from} AND w.created_at &lt; #{to}
              AND w.device_id IS NOT NULL AND w.device_id != ''
              <if test="deviceIds != null">AND w.device_id IN
                <foreach collection="deviceIds" item="d" open="(" separator="," close=")">#{d}</foreach></if>
            GROUP BY w.device_id
            </script>
            """)
    List<Map<String, Object>> writeOffByDevice(@Param("from") Instant from, @Param("to") Instant to,
                                               @Param("deviceIds") Collection<String> deviceIds);

    /** 按报损操作人（含仓库侧报损；operator_id 为空单独成行暴露未归属）。 */
    @Select("""
            <script>
            SELECT w.operator_id AS operator_id,
                   COUNT(*) AS write_off_count,
                   COALESCE(SUM(w.quantity), 0) AS write_off_qty,
                   COALESCE(SUM(w.cost_cents), 0) AS write_off_cost_cents,
                   SUM(CASE WHEN w.cost_cents IS NULL THEN 1 ELSE 0 END) AS missing_cost_count
            FROM inventory_write_off w
            WHERE w.created_at >= #{from} AND w.created_at &lt; #{to}
              <if test="deviceIds != null">AND w.device_id IN
                <foreach collection="deviceIds" item="d" open="(" separator="," close=")">#{d}</foreach></if>
            GROUP BY w.operator_id
            </script>
            """)
    List<Map<String, Object>> writeOffByOperator(@Param("from") Instant from, @Param("to") Instant to,
                                                 @Param("deviceIds") Collection<String> deviceIds);

    /** 按柜销售出库成本：订单行 quantity × unit_cost_cents，订单状态 ≠ FAILED。 */
    @Select("""
            <script>
            SELECT o.device_id AS device_id,
                   COALESCE(SUM(l.quantity), 0) AS outbound_qty,
                   COALESCE(SUM(l.quantity * COALESCE(l.unit_cost_cents, 0)), 0) AS outbound_cost_cents,
                   COUNT(*) AS outbound_line_count,
                   SUM(CASE WHEN l.unit_cost_cents IS NOT NULL THEN 1 ELSE 0 END) AS costed_line_count
            FROM cabinet_order_line l
            JOIN cabinet_order o ON o.order_id = l.order_id
            WHERE o.created_at >= #{from} AND o.created_at &lt; #{to}
              AND UPPER(COALESCE(o.status, '')) != 'FAILED'
              AND o.device_id IS NOT NULL AND o.device_id != ''
              <if test="deviceIds != null">AND o.device_id IN
                <foreach collection="deviceIds" item="d" open="(" separator="," close=")">#{d}</foreach></if>
            GROUP BY o.device_id
            </script>
            """)
    List<Map<String, Object>> outboundByDevice(@Param("from") Instant from, @Param("to") Instant to,
                                               @Param("deviceIds") Collection<String> deviceIds);

    /** 当月全柜销售出库成本（按人视图的分母，贡献率口径）。 */
    @Select("""
            <script>
            SELECT COALESCE(SUM(l.quantity), 0) AS outbound_qty,
                   COALESCE(SUM(l.quantity * COALESCE(l.unit_cost_cents, 0)), 0) AS outbound_cost_cents,
                   COUNT(*) AS outbound_line_count,
                   SUM(CASE WHEN l.unit_cost_cents IS NOT NULL THEN 1 ELSE 0 END) AS costed_line_count
            FROM cabinet_order_line l
            JOIN cabinet_order o ON o.order_id = l.order_id
            WHERE o.created_at >= #{from} AND o.created_at &lt; #{to}
              AND UPPER(COALESCE(o.status, '')) != 'FAILED'
              <if test="deviceIds != null">AND o.device_id IN
                <foreach collection="deviceIds" item="d" open="(" separator="," close=")">#{d}</foreach></if>
            </script>
            """)
    List<Map<String, Object>> outboundTotal(@Param("from") Instant from, @Param("to") Instant to,
                                            @Param("deviceIds") Collection<String> deviceIds);
}
