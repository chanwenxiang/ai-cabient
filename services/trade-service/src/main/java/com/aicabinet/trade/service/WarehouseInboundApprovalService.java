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
 * 例外（V637 小额免审）：总成本 ≤¥200 且同提交人当日已批入库累计加本次 ≤¥500、
 * 且每行单位成本已知时，免审自审留痕（approver=submitter + 审计）即时入库；
 * 成本未知/超限仍走审批，防零成本与拆单绕过。金额整数分。
 */
@Service
public class WarehouseInboundApprovalService {

    public static final String BIZ_TYPE = "WAREHOUSE_INBOUND";
    public static final String KIND_MANUAL_INBOUND = "MANUAL_INBOUND";
    public static final String KIND_BIN_INBOUND = "BIN_INBOUND";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    /** 入库小额免审单笔总成本上限（分）：20000 = ¥200。配置 warehouse.inbound.auto_approve_max_cents。 */
    public static final long AUTO_APPROVE_MAX_CENTS = 20_000L;
    /** 入库免审单日累计上限（分，防拆单）：50000 = ¥500。配置 warehouse.inbound.auto_approve_daily_max_cents。 */
    public static final long AUTO_APPROVE_DAILY_MAX_CENTS = 50_000L;
    public static final String KEY_AUTO_APPROVE_MAX_CENTS = "warehouse.inbound.auto_approve_max_cents";
    public static final String KEY_AUTO_APPROVE_DAILY_MAX_CENTS =
            "warehouse.inbound.auto_approve_daily_max_cents";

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

    /** 小额免审成本计算（可选注入；未接线时不免审，全部走审批）。 */
    private volatile com.aicabinet.trade.mapper.SkuCatalogMapper skuCatalogRepository;
    private volatile SystemConfigService systemConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSkuCatalogRepository(
            com.aicabinet.trade.mapper.SkuCatalogMapper skuCatalogRepository) {
        this.skuCatalogRepository = skuCatalogRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSystemConfigService(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    private long configThresholdCents(String key, long fallbackCents) {
        SystemConfigService config = systemConfigService;
        if (config == null) {
            return fallbackCents;
        }
        int value = config.getInt(key, (int) Math.min(fallbackCents, Integer.MAX_VALUE));
        return value > 0 ? value : fallbackCents;
    }

    /** 入库总成本（分）：任一 SKU 缺失/单位成本未知或非正返回 null（不免审）。 */
    private Long inboundTotalCostCents(List<WarehouseInboundLineDto> lines) {
        if (skuCatalogRepository == null || lines == null || lines.isEmpty()) {
            return null;
        }
        long total = 0L;
        for (WarehouseInboundLineDto line : lines) {
            Long lineCost = skuLineCostCents(line.skuId(), line.quantity());
            if (lineCost == null) {
                return null;
            }
            total += lineCost;
        }
        return total;
    }

    private Long skuLineCostCents(String skuId, int quantity) {
        if (skuCatalogRepository == null || skuId == null || quantity <= 0) {
            return null;
        }
        var sku = skuCatalogRepository.findById(skuId.trim()).orElse(null);
        if (sku == null || sku.unitCostPerPieceCents() == null
                || sku.unitCostPerPieceCents() <= 0) {
            return null;
        }
        return (long) sku.unitCostPerPieceCents() * quantity;
    }

    /** 小额免审判定：单笔 ≤¥200 且当日已批累计+本次 ≤¥500。 */
    private boolean autoApproveEligible(Long operatorId, Long totalCostCents) {
        if (operatorId == null || totalCostCents == null) {
            return false;
        }
        if (totalCostCents > configThresholdCents(KEY_AUTO_APPROVE_MAX_CENTS, AUTO_APPROVE_MAX_CENTS)) {
            return false;
        }
        java.time.ZoneId zone = java.time.ZoneId.of("Asia/Shanghai");
        java.time.LocalDate today = java.time.LocalDate.now(zone);
        long dailyBefore = adjustmentRepository.sumApprovedInboundCostCents(operatorId,
                today.atStartOfDay(zone).toInstant(),
                today.plusDays(1).atStartOfDay(zone).toInstant());
        return dailyBefore + totalCostCents <= configThresholdCents(
                KEY_AUTO_APPROVE_DAILY_MAX_CENTS, AUTO_APPROVE_DAILY_MAX_CENTS);
    }

    /** 免审自审落账：条件终态占位 + 按快照入库 + 审计留痕（同事务，失败整单回滚）。 */
    private WarehouseInboundApprovalDto autoApproveInbound(Long operatorId,
                                                           WarehouseInboundAdjustment row,
                                                           String summary) {
        String remark = "小额入库免审自审留痕（成本" + row.getTotalCostCents() + "分）";
        Instant now = Instant.now();
        int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_APPROVED,
                operatorId, remark, now);
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "仓库入库审批单状态已变化，请刷新后重试：" + row.getDocNo());
        }
        applyApprovedInbound(row);
        row.setStatus(STATUS_APPROVED);
        row.setApproverId(operatorId);
        row.setApprovalRemark(remark);
        row.setFinishedAt(now);
        if (auditService != null) {
            auditService.appendLog(operatorId, "WAREHOUSE_INBOUND_AUTO_APPROVED", BIZ_TYPE,
                    row.getDocNo(), summary + "；" + remark);
        }
        log.info("warehouse inbound auto-approved docNo={} warehouse={} costCents={}",
                row.getDocNo(), row.getWarehouseId(), row.getTotalCostCents());
        return toDto(row);
    }

    /** 提交「其他入库」审批：只校验并落待审批单，不增加库存。 */
    @Transactional
    public WarehouseInboundApprovalDto submitManualInbound(Long operatorId, WarehouseInboundRequest request) {
        // CONCURRENCY: 幂等由唯一索引 uq_warehouse_inbound_adjustment_request (submitter_id, request_id)
        // 兜底（重放先查原单返回）；免审入账先 markReviewed 条件 UPDATE CAS（0 行即 409）再按快照入库。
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
        row.setTotalCostCents(inboundTotalCostCents(request.lines()));
        adjustmentRepository.insert(row);
        if (autoApproveEligible(operatorId, row.getTotalCostCents())) {
            return autoApproveInbound(operatorId, row,
                    summary + "；明细=" + describeLines(request.lines()));
        }
        String title = "仓库其他入库审批单 " + docNo + "（仓库 " + wh + "，共 " + request.lines().size()
                + " 行，合计 " + totalQty + "）";
        approvalWorkflowService.startRequired(BIZ_TYPE, docNo, operatorId, title,
                row.getTotalCostCents());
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
            candidate.setTotalCostCents(skuLineCostCents(skuId, request.quantity()));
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
        if (autoApproveEligible(operatorId, row.getTotalCostCents())) {
            return autoApproveInbound(operatorId, row, summary);
        }
        String docNo = row.getDocNo();
        String title = "货位入库审批单 " + docNo + "（仓库 " + wh + " 货位 " + binCode + "，SKU " + skuId
                + " × " + request.quantity() + "）";
        approvalWorkflowService.startRequired(BIZ_TYPE, docNo, operatorId, title,
                row.getTotalCostCents());
        if (auditService != null) {
            auditService.appendLog(operatorId, "WAREHOUSE_BIN_INBOUND_REQUEST", BIZ_TYPE, docNo, summary);
        }
        log.info("warehouse bin inbound approval requested docNo={} warehouse={} bin={} sku={} qty={}",
                docNo, wh, binCode, skuId, request.quantity());
        return toDto(row);
    }

    /**
     * 入库调整单列表（后台残留闭合）：此前只有详情/审批，历史单据无处查。
     * warehouseIds=null 全局不限；空集零范围直接空页。status/kind 非法值 400 fail-closed，
     * 不静默当全部。keyword 服务端真筛选（单号/摘要/仓号/货位），与导出同口径。
     */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<WarehouseInboundApprovalDto> listPage(
            java.util.Collection<String> warehouseIds, String warehouseId, String status,
            String kind, String keyword, int page, int size) {
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (st != null && !List.of(STATUS_PENDING, STATUS_APPROVED, STATUS_REJECTED).contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 status：" + st);
        }
        String kd = kind == null || kind.isBlank() ? null : kind.trim().toUpperCase();
        if (kd != null && !List.of(KIND_MANUAL_INBOUND, KIND_BIN_INBOUND).contains(kd)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 kind：" + kd);
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        if (warehouseIds != null && warehouseIds.isEmpty()) {
            return new com.aicabinet.common.dto.PageResult<>(List.of(), p, s, 0L);
        }
        String wh = warehouseId == null || warehouseId.isBlank() ? null : warehouseId.trim();
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();
        var query = com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<WarehouseInboundAdjustment>lambdaQuery()
                .in(warehouseIds != null, WarehouseInboundAdjustment::getWarehouseId, warehouseIds)
                .eq(wh != null, WarehouseInboundAdjustment::getWarehouseId, wh)
                .eq(st != null, WarehouseInboundAdjustment::getStatus, st)
                .eq(kd != null, WarehouseInboundAdjustment::getKind, kd)
                .and(kw != null, w -> w.like(WarehouseInboundAdjustment::getDocNo, kw)
                        .or().like(WarehouseInboundAdjustment::getSummary, kw)
                        .or().like(WarehouseInboundAdjustment::getWarehouseId, kw)
                        .or().like(WarehouseInboundAdjustment::getBinCode, kw))
                .orderByDesc(WarehouseInboundAdjustment::getAdjustmentId);
        var result = adjustmentRepository.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(p + 1L, s), query);
        return new com.aicabinet.common.dto.PageResult<>(
                result.getRecords().stream().map(this::toDto).toList(), p, s, result.getTotal());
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
        return review(operatorId, docNo, approve, remark, false);
    }

    /** selfReviewConfirmed 透传审批流自审确认通道（超管提交人二次确认后自审，记审计）。 */
    @Transactional
    public WarehouseInboundApprovalDto review(Long operatorId, String docNo, boolean approve, String remark,
                                              boolean selfReviewConfirmed) {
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
            approvalWorkflowService.completeApproved(operatorId, BIZ_TYPE, id, trimmedRemark,
                    selfReviewConfirmed);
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
            approvalWorkflowService.completeRejected(operatorId, BIZ_TYPE, id, trimmedRemark,
                    selfReviewConfirmed);
            // completeRejected 对无 PENDING 实例静默返回：实例未真 REJECTED 时不落
            // 入库单终态，防单据与审批实例分叉（2026-12-25 审查）。
            String instanceStatus = approvalWorkflowService.instanceStatus(BIZ_TYPE, id)
                    .orElse(null);
            if (!STATUS_REJECTED.equals(instanceStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例状态为 " + instanceStatus + "，入库单未驳回：" + id);
            }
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
