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
                .select("COALESCE(SUM(COALESCE(total_cost_cents, cost_cents * (-delta))), 0) AS total_cents")
                .eq("submitter_id", submitterId)
                .eq("status", "PENDING")
                .lt("delta", 0)
                .ge("created_at", start)
                .lt("created_at", end));
        if (rows == null || rows.isEmpty()) {
            return 0L;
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
                .ge("created_at", start)
                .lt("created_at", end));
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
