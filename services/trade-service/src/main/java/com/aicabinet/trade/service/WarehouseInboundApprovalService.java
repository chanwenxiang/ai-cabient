package com.aicabinet.trade.service;

import com.aicabinet.common.dto.BinInboundRequest;
import com.aicabinet.common.dto.WarehouseInboundApprovalDetailDto;
import com.aicabinet.common.dto.WarehouseInboundApprovalDto;
import com.aicabinet.common.dto.WarehouseInboundLineDto;
import com.aicabinet.common.dto.WarehouseInboundRequest;
import com.aicabinet.trade.domain.WarehouseInboundAdjustment;
import com.aicabinet.trade.mapper.WarehouseInboundAdjustmentMapper;
import com.aicabinet.trade.util.BizIds;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 仓库手工入库审批（2026-12-23）：「其他入库」「入库到货位」不再直接加库存，
 * 提交时只校验并落待审批单（bizType=WAREHOUSE_INBOUND，maker-checker 禁止自审），
 * 审批通过后才真正调用 {@link WarehouseService#inbound} / {@link WarehouseBinService#inboundToBin} 落库存；
 * 驳回或流程未走完前库存一分不动。
 */
@Service
public class WarehouseInboundApprovalService {

    public static final String BIZ_TYPE = "WAREHOUSE_INBOUND";
    public static final String KIND_MANUAL_INBOUND = "MANUAL_INBOUND";
    public static final String KIND_BIN_INBOUND = "BIN_INBOUND";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";

    private static final Logger log = LoggerFactory.getLogger(WarehouseInboundApprovalService.class);

    private final WarehouseInboundAdjustmentMapper adjustmentRepository;
    private final WarehouseService warehouseService;
    private final WarehouseBinService warehouseBinService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final AdminAuditService auditService;
    private final ObjectMapper objectMapper;

    public WarehouseInboundApprovalService(WarehouseInboundAdjustmentMapper adjustmentRepository,
                                           WarehouseService warehouseService,
                                           WarehouseBinService warehouseBinService,
                                           ApprovalWorkflowService approvalWorkflowService,
                                           AdminAuditService auditService,
                                           ObjectMapper objectMapper) {
        this.adjustmentRepository = adjustmentRepository;
        this.warehouseService = warehouseService;
        this.warehouseBinService = warehouseBinService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** 提交「其他入库」审批：只校验并落待审批单，不增加库存。 */
    @Transactional
    public WarehouseInboundApprovalDto submitManualInbound(Long operatorId, WarehouseInboundRequest request) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "request body required");
        }
        if (request.requestId() == null || request.requestId().isBlank() || request.requestId().length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "requestId required and must be at most 128 characters");
        }
        String wh = warehouseService.validateManualInboundWarehouse(operatorId, request.warehouseId());
        WarehouseInboundRequest canonical = new WarehouseInboundRequest(wh, request.refNo(), request.notes(),
                request.lines(), request.requestId(), null);
        String payload = writePayload(canonical);
        Optional<WarehouseInboundAdjustment> replay =
                adjustmentRepository.findBySubmitterIdAndRequestId(operatorId, request.requestId());
        if (replay.isPresent()) {
            WarehouseInboundAdjustment existing = replay.get();
            if (!payload.equals(existing.getPayload())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "requestId 已用于其它入库内容");
            }
            return toDto(existing);
        }
        // 幂等重放优先返回原单；首次提交才校验明细（与旧 inbound 的校验顺序保持一致）
        warehouseService.validateManualInboundLines(request.lines());
        int totalQty = request.lines().stream().mapToInt(WarehouseInboundLineDto::quantity).sum();
        String summary = "其他入库 仓库=" + wh + " 行数=" + request.lines().size() + " 合计=" + totalQty
                + (request.refNo() != null && !request.refNo().isBlank() ? " 参考单号=" + request.refNo().trim() : "");
        String docNo = "WIA" + BizIds.nextNumeric();
        WarehouseInboundAdjustment row = newAdjustment(docNo, KIND_MANUAL_INBOUND, wh, null,
                request.requestId(), payload, summary, operatorId);
        adjustmentRepository.insert(row);
        String title = "仓库其他入库审批单 " + docNo + "（仓库 " + wh + "，共 " + request.lines().size()
                + " 行，合计 " + totalQty + "）";
        approvalWorkflowService.startRequired(BIZ_TYPE, docNo, operatorId, title);
        if (auditService != null) {
            auditService.appendLog(operatorId, "WAREHOUSE_INBOUND_REQUEST", BIZ_TYPE, docNo,
                    summary + "；明细=" + describeLines(request.lines()));
        }
        log.info("warehouse manual inbound approval requested docNo={} warehouse={} lines={}",
                docNo, wh, request.lines().size());
        return toDto(row);
    }

    /** 提交「入库到货位」审批：只校验并落待审批单，不增加货位/总仓库存。 */
    @Transactional
    public WarehouseInboundApprovalDto submitBinInbound(Long operatorId, BinInboundRequest request) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "request body required");
        }
        // S-06：与「其他入库」同口径要求 requestId；同一 submitter+requestId 全生命周期幂等
        if (request.requestId() == null || request.requestId().isBlank()
                || request.requestId().length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "requestId required and must be at most 128 characters");
        }
        warehouseBinService.validateBinInbound(request);
        String wh = request.warehouseId().trim();
        String binCode = request.binCode().trim();
        String skuId = request.skuId().trim();
        String batchNo = request.batchNo().trim();
        String requestId = request.requestId().trim();
        // 幂等载荷不含 requestId：同仓同内容 PENDING 仍由 (kind, warehouse_id, payload_hash)
        // 部分唯一索引去重（不同意图同内容不会双双建单）；requestId 单独落 request_id 列
        // 做 submitter+requestId 的全生命周期幂等（含已审批/已驳回重放）。
        BinInboundRequest content = new BinInboundRequest(wh, binCode, skuId, batchNo,
                request.productionDate(), request.expiryDate(), request.quantity(), null);
        String payload = writePayload(content);
        Optional<WarehouseInboundAdjustment> replay =
                adjustmentRepository.findBySubmitterIdAndRequestId(operatorId, requestId);
        if (replay.isPresent()) {
            WarehouseInboundAdjustment existing = replay.get();
            if (!payload.equals(existing.getPayload())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "requestId 已用于其它入库内容");
            }
            return toDto(existing);
        }
        String summary = "货位入库 仓库=" + wh + " 货位=" + binCode + " SKU=" + skuId + " 批次=" + batchNo
                + " 数量=" + request.quantity();
        // 2026-12-23 审查 M-4：并发相同请求由 DB 部分唯一索引兜底，插入 0 行说明已有 PENDING 原单，直接复用。
        // 2026-12-24 审查 M-8：ON CONFLICT DO NOTHING 无目标会吞任意唯一冲突（含 doc_no 碰撞），
        // 回查 requestId/同内容原单都找不到时只能是单号碰撞，换号重试一次，避免误报「正在处理」。
        WarehouseInboundAdjustment row = null;
        for (int attempt = 0; attempt < 2 && row == null; attempt++) {
            String docNo = "WIA" + BizIds.nextNumeric();
            WarehouseInboundAdjustment candidate = newAdjustment(docNo, KIND_BIN_INBOUND, wh, binCode,
                    requestId, payload, summary, operatorId);
            int inserted = adjustmentRepository.insertBinPendingIgnoreConflict(candidate);
            if (inserted > 0) {
                row = candidate;
                break;
            }
            Optional<WarehouseInboundAdjustment> byRequest =
                    adjustmentRepository.findBySubmitterIdAndRequestId(operatorId, requestId);
            if (byRequest.isPresent()) {
                WarehouseInboundAdjustment existing = byRequest.get();
                if (!payload.equals(existing.getPayload())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "requestId 已用于其它入库内容");
                }
                return toDto(existing);
            }
            Optional<WarehouseInboundAdjustment> byContent =
                    adjustmentRepository.findPendingByKindAndWarehouseIdAndPayload(KIND_BIN_INBOUND, wh, payload);
            if (byContent.isPresent()) {
                return toDto(byContent.get());
            }
            log.warn("warehouse bin inbound doc_no collision, retrying with new docNo attempt={}", attempt);
        }
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "相同货位入库申请正在处理，请稍后刷新重试");
        }
        String docNo = row.getDocNo();
        String title = "货位入库审批单 " + docNo + "（仓库 " + wh + " 货位 " + binCode + "，SKU " + skuId
                + " × " + request.quantity() + "）";
        approvalWorkflowService.startRequired(BIZ_TYPE, docNo, operatorId, title);
        if (auditService != null) {
            auditService.appendLog(operatorId, "WAREHOUSE_BIN_INBOUND_REQUEST", BIZ_TYPE, docNo, summary);
        }
        log.info("warehouse bin inbound approval requested docNo={} warehouse={} bin={} sku={} qty={}",
                docNo, wh, binCode, skuId, request.quantity());
        return toDto(row);
    }

    /** 审批用：按单号取归属仓（范围闸门在调用方先过）。 */
    @Transactional(readOnly = true)
    public String warehouseIdOf(String docNo) {
        return findByDocNo(docNo).getWarehouseId();
    }

    /**
     * 审批前只读明细（批次B 盲批闭合）：按提交快照 payload 还原明细，
     * 前端拉不到/解析失败即取消审批。范围闸门在调用方先过（同 review）。
     */
    @Transactional(readOnly = true)
    public WarehouseInboundApprovalDetailDto detail(String docNo) {
        WarehouseInboundAdjustment row = findByDocNo(docNo);
        if (KIND_BIN_INBOUND.equals(row.getKind())) {
            BinInboundRequest req = readPayload(row.getPayload(), BinInboundRequest.class);
            return new WarehouseInboundApprovalDetailDto(
                    row.getDocNo(), row.getKind(), row.getWarehouseId(), row.getBinCode(),
                    row.getStatus(), row.getSummary(), null, null, List.of(),
                    req.skuId(), req.batchNo(), req.productionDate(), req.expiryDate(),
                    req.quantity(), row.getSubmitterId(), row.getCreatedAt());
        }
        WarehouseInboundRequest req = readPayload(row.getPayload(), WarehouseInboundRequest.class);
        return new WarehouseInboundApprovalDetailDto(
                row.getDocNo(), row.getKind(), row.getWarehouseId(), row.getBinCode(),
                row.getStatus(), row.getSummary(), req.refNo(), req.notes(),
                req.lines() == null ? List.of() : req.lines(),
                null, null, null, null, null, row.getSubmitterId(), row.getCreatedAt());
    }

    /**
     * 审批入库单：通过后按提交快照落真实库存（同事务，落账失败则审批状态一并回滚）；
     * 多节点流程未走完时保持 PENDING；驳回不改库存。
     */
    @Transactional
    public WarehouseInboundApprovalDto review(Long operatorId, String docNo, boolean approve, String remark) {
        if (docNo == null || docNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批单号必填");
        }
        String id = docNo.trim();
        WarehouseInboundAdjustment row = findByDocNo(id);
        if (!STATUS_PENDING.equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仓库入库审批单已处理：" + id);
        }
        String trimmedRemark = trimToNull(remark);
        Instant now = Instant.now();
        if (approve) {
            approvalWorkflowService.completeApproved(operatorId, BIZ_TYPE, id, trimmedRemark);
            if (!approvalWorkflowService.isInstanceApproved(BIZ_TYPE, id)) {
                log.info("warehouse inbound approval still pending multi-node docNo={}", id);
                return toDto(row);
            }
            // CONCURRENCY: markReviewed 条件 UPDATE（WHERE status='PENDING'）+ 审批实例 FOR UPDATE 串行化
            int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_APPROVED,
                    operatorId, trimmedRemark, now);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仓库入库审批单状态已变化，请刷新后重试：" + id);
            }
            applyApprovedInbound(row);
            row.setStatus(STATUS_APPROVED);
            row.setApproverId(operatorId);
            row.setApprovalRemark(trimmedRemark);
            row.setFinishedAt(now);
            if (auditService != null) {
                auditService.appendLog(operatorId, "WAREHOUSE_INBOUND_APPROVE", BIZ_TYPE, id,
                        row.getSummary() + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
            }
            log.info("warehouse inbound approval approved docNo={} kind={} warehouse={} operator={}",
                    id, row.getKind(), row.getWarehouseId(), operatorId);
        } else {
            approvalWorkflowService.completeRejected(operatorId, BIZ_TYPE, id, trimmedRemark);
            int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_REJECTED,
                    operatorId, trimmedRemark, now);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仓库入库审批单状态已变化，请刷新后重试：" + id);
            }
            row.setStatus(STATUS_REJECTED);
            row.setApproverId(operatorId);
            row.setApprovalRemark(trimmedRemark);
            row.setFinishedAt(now);
            if (auditService != null) {
                auditService.appendLog(operatorId, "WAREHOUSE_INBOUND_REJECT", BIZ_TYPE, id,
                        row.getSummary() + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
            }
            log.info("warehouse inbound approval rejected docNo={} kind={} warehouse={} operator={}",
                    id, row.getKind(), row.getWarehouseId(), operatorId);
        }
        return toDto(row);
    }

    /**
     * 审批通过后按提交快照落真实库存（提交人作为经办人记录，审批留痕在审批单与审计）。
     * 走审批专用落账入口：权限与仓库范围已由审批闸校验，不再按提交人重查写权限（M-7）。
     */
    private void applyApprovedInbound(WarehouseInboundAdjustment row) {
        if (KIND_MANUAL_INBOUND.equals(row.getKind())) {
            WarehouseInboundRequest req = readPayload(row.getPayload(), WarehouseInboundRequest.class);
            warehouseService.inboundOnApproved(row.getSubmitterId(),
                    new WarehouseInboundRequest(row.getWarehouseId(), req.refNo(), req.notes(),
                            req.lines(), req.requestId(), null));
            return;
        }
        if (KIND_BIN_INBOUND.equals(row.getKind())) {
            BinInboundRequest req = readPayload(row.getPayload(), BinInboundRequest.class);
            warehouseBinService.inboundToBinOnApproved(row.getSubmitterId(),
                    new BinInboundRequest(row.getWarehouseId(), req.binCode(), req.skuId(), req.batchNo(),
                            req.productionDate(), req.expiryDate(), req.quantity(), req.requestId()));
            return;
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "未知的仓库入库审批类型：" + row.getKind());
    }

    private WarehouseInboundAdjustment findByDocNo(String docNo) {
        return adjustmentRepository.findByDocNo(docNo.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "仓库入库审批单不存在：" + docNo));
    }

    private WarehouseInboundAdjustment newAdjustment(String docNo, String kind, String warehouseId,
                                                     String binCode, String requestId, String payload,
                                                     String summary, Long submitterId) {
        WarehouseInboundAdjustment row = new WarehouseInboundAdjustment();
        row.setDocNo(docNo);
        row.setKind(kind);
        row.setWarehouseId(warehouseId);
        row.setBinCode(binCode);
        row.setRequestId(requestId);
        row.setPayload(payload);
        row.setPayloadHash(sha256Hex(payload));
        row.setSummary(summary);
        row.setStatus(STATUS_PENDING);
        row.setSubmitterId(submitterId);
        row.setCreatedAt(Instant.now());
        return row;
    }

    private WarehouseInboundApprovalDto toDto(WarehouseInboundAdjustment row) {
        return new WarehouseInboundApprovalDto(
                row.getDocNo(),
                row.getKind(),
                row.getWarehouseId(),
                row.getBinCode(),
                row.getStatus(),
                row.getSummary(),
                row.getSubmitterId(),
                row.getApproverId(),
                row.getApprovalRemark(),
                row.getCreatedAt(),
                row.getFinishedAt());
    }

    private String writePayload(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "入库明细序列化失败");
        }
    }

    private <T> T readPayload(String payload, Class<T> type) {
        try {
            return objectMapper.readValue(payload, type);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仓库入库审批单明细解析失败");
        }
    }

    private static String describeLines(List<WarehouseInboundLineDto> lines) {
        return lines.stream()
                .map(l -> l.skuId() + "/" + l.batchNo() + "×" + l.quantity())
                .collect(Collectors.joining("；"));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
