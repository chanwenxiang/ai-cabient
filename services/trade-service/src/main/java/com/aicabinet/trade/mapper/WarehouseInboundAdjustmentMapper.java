package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseInboundAdjustment;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Optional;

@Mapper
public interface WarehouseInboundAdjustmentMapper extends BaseTradeMapper<WarehouseInboundAdjustment> {

    /**
     * 货位入库待审批单插入（2026-12-23 审查 M-4）：命中部分唯一索引
     * {@code uq_warehouse_inbound_bin_pending}（同仓同内容 PENDING）或 S-06 的
     * {@code uq_warehouse_inbound_adjustment_request}（同 submitter+requestId 并发重放）时
     * DO NOTHING 并返回 0，由调用方回查原单；不在事务里触发约束错误，避免 PG 事务 aborted。
     * 注意：无目标 ON CONFLICT 也会吞 doc_no 唯一碰撞，调用方回查不到原单时须换号重试（M-8）。
     */
    @Insert("""
            INSERT INTO warehouse_inbound_adjustment
              (doc_no, kind, warehouse_id, bin_code, request_id, payload, payload_hash, summary, status,
               submitter_id, created_at)
            VALUES
              (#{row.docNo}, #{row.kind}, #{row.warehouseId}, #{row.binCode}, #{row.requestId},
               #{row.payload}, #{row.payloadHash}, #{row.summary}, #{row.status},
               #{row.submitterId}, #{row.createdAt})
            ON CONFLICT DO NOTHING
            """)
    int insertBinPendingIgnoreConflict(@Param("row") WarehouseInboundAdjustment row);

    default Optional<WarehouseInboundAdjustment> findByDocNo(String docNo) {
        return selectList(Wrappers.<WarehouseInboundAdjustment>lambdaQuery()
                .eq(WarehouseInboundAdjustment::getDocNo, docNo)
                .last("LIMIT 1"))
                .stream()
                .findFirst();
    }

    default Optional<WarehouseInboundAdjustment> findBySubmitterIdAndRequestId(Long submitterId, String requestId) {
        return selectList(Wrappers.<WarehouseInboundAdjustment>lambdaQuery()
                .eq(WarehouseInboundAdjustment::getSubmitterId, submitterId)
                .eq(WarehouseInboundAdjustment::getRequestId, requestId)
                .last("LIMIT 1"))
                .stream()
                .findFirst();
    }

    default Optional<WarehouseInboundAdjustment> findPendingByKindAndWarehouseIdAndPayload(
            String kind, String warehouseId, String payload) {
        return selectList(Wrappers.<WarehouseInboundAdjustment>lambdaQuery()
                .eq(WarehouseInboundAdjustment::getKind, kind)
                .eq(WarehouseInboundAdjustment::getWarehouseId, warehouseId)
                .eq(WarehouseInboundAdjustment::getPayload, payload)
                .eq(WarehouseInboundAdjustment::getStatus, "PENDING")
                .last("LIMIT 1"))
                .stream()
                .findFirst();
    }

    /**
     * 条件终态写入：仅当行仍为 PENDING 才更新，避免并发/重复审批重复入库。
     * @return 更新行数；0=已被他人处理或状态不符
     */
    default int markReviewed(Long adjustmentId, String status, Long approverId,
                             String approvalRemark, Instant finishedAt) {
        return update(null, Wrappers.<WarehouseInboundAdjustment>lambdaUpdate()
                .eq(WarehouseInboundAdjustment::getAdjustmentId, adjustmentId)
                .eq(WarehouseInboundAdjustment::getStatus, "PENDING")
                .set(WarehouseInboundAdjustment::getStatus, status)
                .set(WarehouseInboundAdjustment::getApproverId, approverId)
                .set(WarehouseInboundAdjustment::getApprovalRemark, approvalRemark)
                .set(WarehouseInboundAdjustment::getFinishedAt, finishedAt));
    }
}
