package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.InventoryAdjustment;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.Map;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Mapper
public interface InventoryAdjustmentMapper extends BaseTradeMapper<InventoryAdjustment> {

    default List<InventoryAdjustment> findByDocNoOrderByAdjustmentIdAsc(String docNo) {
        return selectList(Wrappers.<InventoryAdjustment>lambdaQuery()
                .eq(InventoryAdjustment::getDocNo, docNo)
                .orderByAsc(InventoryAdjustment::getAdjustmentId));
    }

    default Optional<InventoryAdjustment> findPendingByDeviceIdAndSkuId(String deviceId, String skuId) {
        return selectList(Wrappers.<InventoryAdjustment>lambdaQuery()
                .eq(InventoryAdjustment::getDeviceId, deviceId)
                .eq(InventoryAdjustment::getSkuId, skuId)
                .eq(InventoryAdjustment::getStatus, "PENDING")
                .orderByDesc(InventoryAdjustment::getAdjustmentId)
                .last("LIMIT 1"))
                .stream()
                .findFirst();
    }

    /**
     * 仓库侧待审批报损去重：V648 前唯一索引建在 (device_id, sku_id) 上，仓库单
     * device_id 为 NULL 不被去重；V648 已换表达式唯一索引
     * uk_inventory_adjustment_pending_location_sku（COALESCE 归一 NULL）作 DB 兜底。
     * 提交前仍按 (warehouse_id, sku_id) 显式查待审批单（与仓库×SKU 锁同临界区，
     * 见 InventoryOpsService），给并发提交友好的冲突提示而非裸唯一键冲突。
     */
    default Optional<InventoryAdjustment> findPendingByWarehouseIdAndSkuId(
            String warehouseId, String skuId) {
        return selectList(Wrappers.<InventoryAdjustment>lambdaQuery()
                .eq(InventoryAdjustment::getWarehouseId, warehouseId)
                .eq(InventoryAdjustment::getSkuId, skuId)
                .eq(InventoryAdjustment::getStatus, "PENDING")
                .orderByDesc(InventoryAdjustment::getAdjustmentId)
                .last("LIMIT 1"))
                .stream()
                .findFirst();
    }

    /** V669 商户报损幂等回放：同提交人同幂等键的既有调整行。 */
    default List<InventoryAdjustment> findBySubmitterIdAndIdempotencyKey(
            Long submitterId, String idempotencyKey) {
        return selectList(Wrappers.<InventoryAdjustment>lambdaQuery()
                .eq(InventoryAdjustment::getSubmitterId, submitterId)
                .eq(InventoryAdjustment::getIdempotencyKey, idempotencyKey)
                .orderByAsc(InventoryAdjustment::getAdjustmentId));
    }

    /**
     * V669 无幂等键旧客户端短窗防重：同提交人同柜同 SKU 同盘亏量同原因分类、
     * 窗口内已有报损行（双击第二下合并回放，不二次扣库存）。
     */
    default Optional<InventoryAdjustment> findRecentLossBySubmitterDeviceSku(
            Long submitterId, String deviceId, String skuId, int delta,
            String reasonCategory, Instant since) {
        return selectList(Wrappers.<InventoryAdjustment>lambdaQuery()
                .eq(InventoryAdjustment::getSubmitterId, submitterId)
                .eq(InventoryAdjustment::getDeviceId, deviceId)
                .eq(InventoryAdjustment::getSkuId, skuId)
                .eq(InventoryAdjustment::getDelta, delta)
                .eq(InventoryAdjustment::getReasonCategory, reasonCategory)
                .ge(InventoryAdjustment::getCreatedAt, since)
                .orderByDesc(InventoryAdjustment::getAdjustmentId)
                .last("LIMIT 1"))
                .stream()
                .findFirst();
    }

    /** E-02：某柜全部待审批盘盈行（按 SKU 挂到设备详情库存行，供商户端展示待审批单号/状态）。 */
    default List<InventoryAdjustment> findPendingByDeviceId(String deviceId) {
        return selectList(Wrappers.<InventoryAdjustment>lambdaQuery()
                .eq(InventoryAdjustment::getDeviceId, deviceId)
                .eq(InventoryAdjustment::getStatus, "PENDING")
                .orderByAsc(InventoryAdjustment::getAdjustmentId));
    }

    default List<InventoryAdjustment> search(Collection<String> deviceIds, String status, int limit) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 200));
        var query = Wrappers.<InventoryAdjustment>lambdaQuery();
        if (deviceIds != null) {
            query.in(InventoryAdjustment::getDeviceId, deviceIds);
        }
        if (status != null && !status.isBlank()) {
            query.eq(InventoryAdjustment::getStatus, status.trim().toUpperCase());
        }
        query.orderByDesc(InventoryAdjustment::getCreatedAt)
                .orderByDesc(InventoryAdjustment::getAdjustmentId)
                .last("LIMIT " + safeLimit);
        return selectList(query);
    }

    /**
     * V600 防拆单：某操作人当日已提交待审批盘亏的成本合计（分）= Σ 单位成本快照 × 盘亏数量。
     * 已落账部分由 inventory_write_off 统计，两者相加即单日累计（审批通过落账后从本口径移出，不双计）。
     */
    default long sumPendingLossCostCents(Long submitterId, Instant start, Instant end) {
        if (submitterId == null) {
            return 0L;
        }
        var rows = selectMaps(Wrappers.<InventoryAdjustment>query()
                .select("COALESCE(SUM(COALESCE(total_cost_cents, cost_cents * (-delta))), 0) AS total_cents, "
                        + "COALESCE(SUM(CASE WHEN total_cost_cents IS NULL AND cost_cents IS NULL "
                        + "THEN 1 ELSE 0 END), 0) AS unknown_rows")
                .eq("submitter_id", submitterId)
                .eq("status", "PENDING")
                .lt("delta", 0)
                .ge("created_at", start)
                .lt("created_at", end));
        if (rows == null || rows.isEmpty()) {
            return 0L;
        }
        // 接缝审查：成本未知待审批行此前被 SUM 忽略按 0 计，后续已知小额盘亏
        // 可绕单日累计即时落账。未知价值不可估 ⇒ 返回严档哨兵迫使后续走审批。
        Object unknown = rows.get(0).get("unknown_rows");
        if (unknown instanceof Number u && u.longValue() > 0) {
            return 10_000_000L;
        }
        Object v = rows.get(0).get("total_cents");
        return v instanceof Number n ? n.longValue() : 0L;
    }

    /**
     * V637 盘盈免审防拆单：某提交人当日已批准盘盈成本合计（分）= Σ 单位成本快照 × 盘盈数量
     * （含免审自审与审批通过；成本未知行按 0 计——免审本身已要求成本已知）。
     */
    default long sumApprovedGainCostCents(Long submitterId, Instant start, Instant end) {
        if (submitterId == null) {
            return 0L;
        }
        var rows = selectMaps(Wrappers.<InventoryAdjustment>query()
                .select("COALESCE(SUM(COALESCE(total_cost_cents, COALESCE(cost_cents, 0) * delta)), 0) AS total_cents")
                .eq("submitter_id", submitterId)
                .eq("status", "APPROVED")
                .gt("delta", 0)
                // 按批准落账日计：昨日提交今日批准的盘盈占今日免审额度，
                // 此前按 created_at 计可借跨日待批绕单日免审上限。
                .ge("finished_at", start)
                .lt("finished_at", end));
        if (rows == null || rows.isEmpty()) {
            return 0L;
        }
        Object v = rows.get(0).get("total_cents");
        return v instanceof Number n ? n.longValue() : 0L;
    }

    /**
     * 条件终态写入（2026-12-23）：仅当行仍为 PENDING 才更新，避免并发/重复审批重复入账。
     * @return 更新行数；0=已被他人处理或状态不符
     */
    /** V690 盘盈待核效期标记落库（仅写标记列，不触碰数量/状态/金额）。 */
    default int markExpiryPendingVerify(Long adjustmentId, boolean pending) {
        return update(null, Wrappers.<InventoryAdjustment>lambdaUpdate()
                .eq(InventoryAdjustment::getAdjustmentId, adjustmentId)
                .set(InventoryAdjustment::getExpiryPendingVerify, pending));
    }

    default int markReviewed(Long adjustmentId, String status, Long approverId, String approvalRemark,
                             String batchNo, Instant finishedAt) {
        return update(null, Wrappers.<InventoryAdjustment>lambdaUpdate()
                .eq(InventoryAdjustment::getAdjustmentId, adjustmentId)
                .eq(InventoryAdjustment::getStatus, "PENDING")
                .set(InventoryAdjustment::getStatus, status)
                .set(InventoryAdjustment::getApproverId, approverId)
                .set(InventoryAdjustment::getApprovalRemark, approvalRemark)
                .set(InventoryAdjustment::getBatchNo, batchNo)
                .set(InventoryAdjustment::getFinishedAt, finishedAt));
    }
}
