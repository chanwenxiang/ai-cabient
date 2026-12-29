package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.InventoryWriteOff;
import java.time.Instant;
import java.util.Collection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface InventoryWriteOffMapper extends BaseTradeMapper<InventoryWriteOff> {

        long sumCostCentsSince(@Param("since") Instant since);

        long sumQuantitySince(@Param("since") Instant since);

        long sumCostCentsBetween(@Param("start") Instant start, @Param("end") Instant end);

        long sumCostCentsByDeviceIdsSince( @Param("deviceIds") Collection<String> deviceIds, @Param("since") Instant since);

        long sumQuantityByDeviceIdsSince( @Param("deviceIds") Collection<String> deviceIds, @Param("since") Instant since);

        long sumCostCentsByDeviceIdsBetween( @Param("deviceIds") Collection<String> deviceIds, @Param("start") Instant start, @Param("end") Instant end);

        /** 7-4：报损成本按日聚合（deviceIds=null 不限；空集调用方短路）。返回 day/total_cents 行。 */
        default java.util.List<java.util.Map<String, Object>> sumCostCentsDailyBetween(
                Collection<String> deviceIds, Instant start, Instant end) {
            var q = com.baomidou.mybatisplus.core.toolkit.Wrappers.<InventoryWriteOff>query()
                    .select("DATE(timezone('Asia/Shanghai', created_at)) AS day",
                            "COALESCE(SUM(cost_cents), 0) AS total_cents")
                    .ge("created_at", start).lt("created_at", end)
                    .groupBy("DATE(timezone('Asia/Shanghai', created_at))");
            if (deviceIds != null) {
                q.in("device_id", deviceIds);
            }
            return selectMaps(q);
        }

        /** V600 防拆单：某操作人当日已落账报损成本合计（分）。 */
        default long sumCostCentsByOperatorBetween(Long operatorId, Instant start, Instant end) {
            if (operatorId == null) {
                return 0L;
            }
            var rows = selectMaps(com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<InventoryWriteOff>query()
                    .select("COALESCE(SUM(cost_cents), 0) AS total_cents")
                    .eq("operator_id", operatorId)
                    .ge("created_at", start)
                    .lt("created_at", end));
            if (rows == null || rows.isEmpty()) {
                return 0L;
            }
            Object v = rows.get(0).get("total_cents");
            return v instanceof Number n ? n.longValue() : 0L;
        }

}
