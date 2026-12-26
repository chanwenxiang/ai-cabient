package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceSkuLot;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DeviceSkuLotMapper extends BaseTradeMapper<DeviceSkuLot> {

    default List<DeviceSkuLot> findByDeviceIdAndSkuIdOrderByExpiryDateAsc(String deviceId, String skuId) {
        return selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .eq(DeviceSkuLot::getDeviceId, deviceId)
                .eq(DeviceSkuLot::getSkuId, skuId)
                .orderByAsc(DeviceSkuLot::getExpiryDate));
    }

    /**
     * 清仓（滞销）判定用：按**入库时间**升序取该设备该 SKU 的批次，最早入库的在最前。
     *
     * <p>刻意与 {@link #findByDeviceIdAndSkuIdOrderByExpiryDateAsc}（FEFO 用到期日）分开：
     * 「临期」看 {@code expiry_date}，「清仓」看 {@code created_at}，是两个不同维度。
     */
    default List<DeviceSkuLot> findByDeviceIdAndSkuIdOrderByCreatedAtAsc(String deviceId, String skuId) {
        return selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .eq(DeviceSkuLot::getDeviceId, deviceId)
                .eq(DeviceSkuLot::getSkuId, skuId)
                .orderByAsc(DeviceSkuLot::getCreatedAt));
    }

    default List<DeviceSkuLot> findByDeviceId(String deviceId) {
        return selectList(Wrappers.<DeviceSkuLot>lambdaQuery().eq(DeviceSkuLot::getDeviceId, deviceId));
    }

    default Optional<DeviceSkuLot> findByDeviceIdAndSkuIdAndBatchNo(
            String deviceId, String skuId, String batchNo) {
        List<DeviceSkuLot> rows = selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .eq(DeviceSkuLot::getDeviceId, deviceId)
                .eq(DeviceSkuLot::getSkuId, skuId)
                .eq(DeviceSkuLot::getBatchNo, batchNo)
                .orderByDesc(DeviceSkuLot::getUpdatedAt));
        return rows.stream().findFirst();
    }

    default List<DeviceSkuLot> findAllByDeviceIdAndSkuIdAndBatchNo(
            String deviceId, String skuId, String batchNo) {
        return selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .eq(DeviceSkuLot::getDeviceId, deviceId)
                .eq(DeviceSkuLot::getSkuId, skuId)
                .eq(DeviceSkuLot::getBatchNo, batchNo)
                .gt(DeviceSkuLot::getQuantity, 0)
                .orderByAsc(DeviceSkuLot::getExpiryDate));
    }

    int sumSellableQuantity(@Param("deviceId") String deviceId, @Param("skuId") String skuId);

    /** 该柜机所有在售批次的物理库存全量（**运营口径**，不含货道启用过滤）。 */
    List<LinkedHashMap<String, Object>> selectSumSellableBySku(@Param("deviceId") String deviceId);

    default List<Object[]> sumSellableBySku(String deviceId) {
        return ColumnMapRows.toObjectRows(selectSumSellableBySku(deviceId), 2);
    }

    /**
     * 消费者口径的可售量：排除**已禁用货道**上的批次。
     *
     * <p>两个方法只差「货道启用与否」一个条件，但口径用途完全不同，别互相替换：
     * <ul>
     *   <li>{@link #sumSellableBySku}＝运营侧（账面/盘点/补货/资产），禁用的货道照样要算，
     *       否则货在柜里却从报表上消失；</li>
     *   <li>本方法＝消费者侧（小程序商品列表），禁用的货道不再对外可售。</li>
     * </ul>
     * 用错一边就是「禁用开关失效（小程序照旧显示）」或「运营报表凭空少货」。
     */
    List<LinkedHashMap<String, Object>> selectSumSellableBySkuOnEnabledSlots(
            @Param("deviceId") String deviceId);

    default List<Object[]> sumSellableBySkuOnEnabledSlots(String deviceId) {
        return ColumnMapRows.toObjectRows(selectSumSellableBySkuOnEnabledSlots(deviceId), 2);
    }

    /** 批量版（附近柜列表）：与单台版逐字同口径，按 device_id 分组输出 [deviceId, skuId, qty]。 */
    List<LinkedHashMap<String, Object>> selectSumSellableBySkuOnEnabledSlotsByDevices(
            @Param("deviceIds") Collection<String> deviceIds);

    default List<Object[]> sumSellableBySkuOnEnabledSlotsByDevices(Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return List.of();
        }
        return ColumnMapRows.toObjectRows(selectSumSellableBySkuOnEnabledSlotsByDevices(deviceIds), 3);
    }

    /** 这 N 台里哪些有批次账本（决定走 lot 口径还是回退聚合行），一次问清。 */
    default java.util.Set<String> deviceIdsHavingLots(Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return java.util.Set.of();
        }
        return selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                        .select(DeviceSkuLot::getDeviceId)
                        .in(DeviceSkuLot::getDeviceId, deviceIds)
                        .groupBy(DeviceSkuLot::getDeviceId))
                .stream()
                .map(DeviceSkuLot::getDeviceId)
                .collect(java.util.stream.Collectors.toSet());
    }

    long countNearExpiry(@Param("today") LocalDate today, @Param("nearDate") LocalDate nearDate);

    /** 第15轮：范围版（判据与 countNearExpiry 逐字一致，仅多 device_id 范围）。 */
    long countNearExpiryByDeviceIds(@Param("today") LocalDate today,
                                    @Param("nearDate") LocalDate nearDate,
                                    @Param("deviceIds") java.util.Collection<String> deviceIds);

    long countExpiredWithStock(@Param("today") LocalDate today);

    /** 第15轮：范围版（判据与 countExpiredWithStock 逐字一致，仅多 device_id 范围）。 */
    long countExpiredWithStockByDeviceIds(@Param("today") LocalDate today,
                                          @Param("deviceIds") java.util.Collection<String> deviceIds);

    default List<DeviceSkuLot> findByStatusInAndQuantityGreaterThan(List<String> statuses, int quantity) {
        return selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .in(DeviceSkuLot::getStatus, statuses)
                .gt(DeviceSkuLot::getQuantity, quantity));
    }

    /**
     * 临期/过期扫描：按 (expiry_date, lot_id) keyset 游标连续取批次。
     * 状态会随扫描变化，OFFSET 会跳行；游标则保证前一批处理后仍能追到后续批次。
     */
    default List<DeviceSkuLot> findForExpiryScan(List<String> statuses, LocalDate horizonDate,
                                                  LocalDate afterExpiryDate, String afterLotId, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        var query = Wrappers.<DeviceSkuLot>lambdaQuery()
                .in(DeviceSkuLot::getStatus, statuses)
                .gt(DeviceSkuLot::getQuantity, 0)
                .le(DeviceSkuLot::getExpiryDate, horizonDate)
                .orderByAsc(DeviceSkuLot::getExpiryDate, DeviceSkuLot::getLotId);
        if (afterExpiryDate != null) {
            query.and(w -> w.gt(DeviceSkuLot::getExpiryDate, afterExpiryDate)
                    .or(x -> x.eq(DeviceSkuLot::getExpiryDate, afterExpiryDate)
                            .gt(DeviceSkuLot::getLotId, afterLotId)));
        }
        return selectList(query.last("LIMIT " + lim));
    }

    List<LinkedHashMap<String, Object>> selectSumBookQtyBySlot(@Param("deviceId") String deviceId);

    /**
     * N-001：自动报废候选批次（XML 见 DeviceSkuLotMapper.xml）。
     * 条件：已过期（expiry_date &lt; today）、BLOCKED、quantity &gt; 0，且该批次
     * 「无 OPEN 下架任务（已 RESOLVED）」或「OPEN 下架任务创建已超阈值（created_at &lt;= openCutoff）」。
     * 游标 (expiry_date, lot_id) keyset 追平，避免 OFFSET 跳行（同 CB-091）。
     */
    List<DeviceSkuLot> selectExpiredBlockedForAutoWriteOff(@Param("today") LocalDate today,
                                                           @Param("openCutoff") Instant openCutoff,
                                                           @Param("afterExpiryDate") LocalDate afterExpiryDate,
                                                           @Param("afterLotId") String afterLotId,
                                                           @Param("limit") int limit);

    default List<DeviceSkuLot> findExpiredBlockedForAutoWriteOff(LocalDate today, Instant openCutoff,
                                                                 LocalDate afterExpiryDate, String afterLotId,
                                                                 int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectExpiredBlockedForAutoWriteOff(today, openCutoff, afterExpiryDate, afterLotId, lim);
    }

    default List<Object[]> sumBookQtyBySlot(String deviceId) {
        return ColumnMapRows.toObjectRows(selectSumBookQtyBySlot(deviceId), 2);
    }

    /**
     * 集群就绪 P-1：批次量<b>单语句原子扣减</b>（DB 层兜底，勿改回「读→算→写」）。
     *
     * <p>返回影响行数：1 = 扣减成功；0 = 批次现存不足（并发竞争失败/本身不足）。
     * 归零自动置 {@code DEPLETED}；并发时被别人先扣走的量不会重复扣
     * （{@code quantity >= take} 谓词与扣减同一条 UPDATE，无检查-写入间隙）。</p>
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_lot SET quantity = quantity - #{take}, "
                    + "status = CASE WHEN quantity - #{take} <= 0 THEN 'DEPLETED' ELSE status END, "
                    + "cost_remaining_cents = CASE WHEN cost_remaining_cents IS NULL THEN NULL "
                    + "WHEN quantity - #{take} <= 0 THEN 0 "
                    + "ELSE cost_remaining_cents - cost_remaining_cents * #{take} / quantity END, "
                    + "updated_at = NOW() "
                    + "WHERE lot_id = #{lotId} AND quantity >= #{take}")
    int deductQuantityAtomic(@Param("lotId") String lotId, @Param("take") int take);

    /**
     * 销售扣减专用：status 谓词与数量谓词同语句（只扣 ON_SALE/NEAR_EXPIRY）。
     * 堵「读到可售 → 并发被过期扫描置 BLOCKED → 仍按旧快照扣售」的竞态窗口。
     * 下架/报损/盘亏必须能扣 BLOCKED 批次，继续走 {@link #deductQuantityAtomic}，勿合并。
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_lot SET quantity = quantity - #{take}, "
                    + "status = CASE WHEN quantity - #{take} <= 0 THEN 'DEPLETED' ELSE status END, "
                    + "cost_remaining_cents = CASE WHEN cost_remaining_cents IS NULL THEN NULL "
                    + "WHEN quantity - #{take} <= 0 THEN 0 "
                    + "ELSE cost_remaining_cents - cost_remaining_cents * #{take} / quantity END, "
                    + "updated_at = NOW() "
                    + "WHERE lot_id = #{lotId} AND quantity >= #{take} "
                    + "AND status IN ('ON_SALE', 'NEAR_EXPIRY') "
                    + "AND expiry_date > CURRENT_DATE + COALESCE((SELECT block_sale_days_before_expiry "
                    + "FROM sku_catalog WHERE sku_id = device_sku_lot.sku_id), 0)")
    int deductSellableQuantityAtomic(@Param("lotId") String lotId, @Param("take") int take);

    /**
     * R18-2（四端审计 2026-11-12）：批次量<b>单语句原子累加</b>（回补/退款），勿改回
     * 「读→算→写」——实体无 version，{@code save} 是绝对覆盖，与下架/报损/FEFO 扣减并发时
     * 后写者用旧快照覆盖已扣量（账面虚高、可再卖）。
     *
     * <p>status 刻意<b>不在此处恢复</b>：DEPLETED/BLOCKED→ON_SALE/NEAR_EXPIRY 的判定依赖
     * 保质期与 SKU 配置（{@code resolveLotStatus}），SQL CASE 表达不了；恢复由调用方
     * 用 {@link #updateStatusAndSlotById} 二段完成。两段同事务，外部不可见中间态。
     * V644：本入口新增成本未知，混合后 cost_remaining_cents 置 NULL（显式未知）；
     * 已知成本累加走 {@link #increaseQuantityAndCostAtomic}。</p>
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_lot SET quantity = quantity + #{add}, "
                    + "cost_remaining_cents = NULL, updated_at = NOW() "
                    + "WHERE lot_id = #{lotId}")
    int increaseQuantityAtomic(@Param("lotId") String lotId, @Param("add") int add);

    /**
     * V644 带成本累加：空批次以本次成本为始；已有库存与本次任一未知 ⇒ 混合未知（NULL）；
     * 两者已知才累加。addedCostCents 为本次新增数量的总成本（整数分）。
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_lot SET quantity = quantity + #{add}, "
                    + "cost_remaining_cents = CASE WHEN quantity <= 0 THEN #{addedCostCents} "
                    + "WHEN cost_remaining_cents IS NOT NULL AND #{addedCostCents} IS NOT NULL "
                    + "THEN cost_remaining_cents + #{addedCostCents} ELSE NULL END, "
                    + "updated_at = NOW() WHERE lot_id = #{lotId}")
    int increaseQuantityAndCostAtomic(@Param("lotId") String lotId, @Param("add") int add,
                                      @Param("addedCostCents") Long addedCostCents);

    /** 只写 status/slot_id 两列（R18-2 配套）：不触碰 quantity，避免与原子量写互相覆盖。 */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_lot SET status = #{status}, "
                    + "slot_id = COALESCE(#{slotId}, slot_id), updated_at = NOW() "
                    + "WHERE lot_id = #{lotId}")
    int updateStatusAndSlotById(@Param("lotId") String lotId,
                                @Param("status") String status,
                                @Param("slotId") String slotId);
}
