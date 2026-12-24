package com.aicabinet.trade.service;

import com.aicabinet.common.dto.InventoryAdjustmentDto;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.InventoryAdjustment;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.InventoryAdjustmentMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.ScheduleZones;
import com.aicabinet.trade.util.BizIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 库存盘盈调整单（2026-12-23 混合模式）。
 *
 * <p>采购/调拨入库与原单退款回库之外，只剩「盘点盘盈 / 后台正向调库」可能把货变成可售。
 * 这类入口一律先落 {@link InventoryAdjustment} 调整单并发起审批（bizType=INVENTORY_ADJUSTMENT，
 * maker-checker，禁止提交人自审）；审批通过后才生成盘盈凭据批次并入可售库存，同时留成本快照/原因/
 * 凭证/审批人/前后值审计。审批驳回或未通过前，库存一分不动。</p>
 */
@Service
public class InventoryAdjustmentService {

    public static final String BIZ_TYPE = "INVENTORY_ADJUSTMENT";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String SOURCE_MERCHANT_STOCKTAKE = "MERCHANT_STOCKTAKE";
    public static final String SOURCE_OPS_STOCKTAKE = "OPS_STOCKTAKE";
    public static final String SOURCE_ADMIN_INVENTORY = "ADMIN_INVENTORY";

    private static final Logger log = LoggerFactory.getLogger(InventoryAdjustmentService.class);

    private final InventoryAdjustmentMapper adjustmentRepository;
    private final InventoryLotService inventoryLotService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final AdminAuditService auditService;
    private final SkuCatalogMapper skuCatalogRepository;
    private final MerchantScopeService merchantScopeService;
    private final DeviceSkuInventoryMapper inventoryRepository;

    public InventoryAdjustmentService(InventoryAdjustmentMapper adjustmentRepository,
                                      InventoryLotService inventoryLotService,
                                      ApprovalWorkflowService approvalWorkflowService,
                                      AdminAuditService auditService,
                                      SkuCatalogMapper skuCatalogRepository,
                                      MerchantScopeService merchantScopeService,
                                      DeviceSkuInventoryMapper inventoryRepository) {
        this.adjustmentRepository = adjustmentRepository;
        this.inventoryLotService = inventoryLotService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.auditService = auditService;
        this.skuCatalogRepository = skuCatalogRepository;
        this.merchantScopeService = merchantScopeService;
        this.inventoryRepository = inventoryRepository;
    }

    /** 单行盘盈申请：countedQuantity=实盘/目标数，expectedQuantity 可空（非空时锁内必须与当前可售一致）。 */
    public record GainLine(String skuId, int countedQuantity, Integer expectedQuantity) {}

    /** 后台手工调库目标数量处理结果（2026-12-23 审查 m-1 统一入口）。 */
    public record ManualTargetResult(int quantityBefore, int quantityAfter,
                                     DeviceSkuInventory inventory, String pendingApprovalDocNo) {
        public boolean pendingApproval() {
            return pendingApprovalDocNo != null;
        }
    }

    /**
     * 后台手工调库「目标数量」统一收口（m-1）：正向差额落盘盈调整单待审批（库存暂不变），
     * 负向差额即时 FEFO 报损，持平/未传数量只读现状；调用方仅负责权限校验、容量/阈值元数据持久化与审计。
     * 静态入口便于 AdminDashboard/OpsReplenishment 两处调用共享同一口径。
     */
    public static ManualTargetResult applyManualTargetQuantity(
            String deviceId, String skuId, Integer targetQuantity, String source, Long operatorId,
            String refPrefix, InventoryAdjustmentService adjustmentService,
            InventoryLotService lotService, DeviceSkuInventoryMapper inventoryRepository) {
        String dev = deviceId == null ? "" : deviceId.trim();
        String sku = skuId == null ? "" : skuId.trim();
        if (dev.isEmpty() || sku.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId/skuId 必填");
        }
        // 批次A快赢：负数目标此前无校验，会走负向分支按 current-(-n) 超量 pullOff 报损；
        // 与 requestGains 的 countedQuantity<0 拒绝口径对齐，在读库存/动账前直接 400。
        if (targetQuantity != null && targetQuantity < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "目标数量不能为负：" + sku);
        }
        DeviceSkuInventoryId id = new DeviceSkuInventoryId(dev, sku);
        DeviceSkuInventory inv = inventoryRepository.findById(id).orElse(null);
        int current = lotService.hasLotForSku(dev, sku)
                ? lotService.sellableQuantity(dev, sku)
                : (inv == null ? 0 : inv.getQuantity());
        if (targetQuantity == null || targetQuantity == current) {
            return new ManualTargetResult(current, current, inv, null);
        }
        // 批次A快赢：旧 refId 只有 refPrefix+dev+毫秒——同设备同毫秒调不同 SKU（或并发重试）
        // 会撞同一关联号，盘盈审计/pullOff 流水无法区分。带上 sku 并用 BizIds 的
        // 毫秒+9 位随机（与盘盈 docNo 同源）防碰撞；每次调用仍是独立调库动作，不做重试幂等承诺。
        String refId = refPrefix + dev + "-" + sku + "-" + BizIds.nextNumeric();
        if (targetQuantity > current) {
            int delta = targetQuantity - current;
            String reason = "后台手工调库：台账 " + current + " → 目标 " + targetQuantity
                    + "（盘盈 +" + delta + "）";
            GainRequestResult gain = adjustmentService.requestGains(dev, source, operatorId,
                    reason, null, refId,
                    List.of(new GainLine(sku, targetQuantity, current)));
            // M-9：requestGains 内可能补建批次/同步汇总推进 version，返回最新行供调用方保存元数据
            DeviceSkuInventory latest = inventoryRepository.findById(id).orElse(inv);
            return new ManualTargetResult(current, current, latest,
                    gain == null ? null : gain.docNo());
        }
        int delta = current - targetQuantity;
        lotService.pullOff(dev, sku, null, delta, operatorId, refId);
        DeviceSkuInventory after = inventoryRepository.findById(id).orElse(inv);
        int afterQty = after == null ? targetQuantity : after.getQuantity();
        return new ManualTargetResult(current, afterQty, after, null);
    }

    /** 提交结果：docNo 即后续审批单号。 */
    public record GainRequestResult(String docNo, List<InventoryAdjustmentDto> lines) {}

    /**
     * 提交盘盈调整单（同一次盘点/同一次后台调库作为一个单据，一次审批）。
     * <p>整体在一个事务内：任一行校验失败或审批流不可用均整单回滚，不会出现「一半已调、一半没单」。</p>
     */
    @Transactional
    public GainRequestResult requestGains(String deviceId, String source, Long submitterId,
                                          String reason, String evidenceUrl, String refDocNo,
                                          List<GainLine> lines) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId 必填");
        }
        if (lines == null || lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘盈调整明细不能为空");
        }
        Set<String> seen = new HashSet<>();
        for (GainLine line : lines) {
            if (line == null || line.skuId() == null || line.skuId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘盈调整行缺少 skuId");
            }
            String sku = line.skuId().trim();
            if (!seen.add(sku)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘盈调整同一商品重复：" + sku);
            }
            if (line.countedQuantity() < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "实盘/目标数量不能为负：" + sku);
            }
        }
        String dev = deviceId.trim();
        String docNo = "IA" + BizIds.nextNumeric();
        String trimmedReason = trimToNull(reason);
        String trimmedEvidence = trimToNull(evidenceUrl);
        List<String> skuIdsToLoad = lines.stream().map(l -> l.skuId().trim()).distinct().toList();
        List<SkuCatalog> loadedSkus = skuCatalogRepository.selectBatchIds(skuIdsToLoad);
        List<InventoryAdjustment> saved = inventoryLotService.withDeviceLotLock(dev, () -> {
            java.util.Map<String, SkuCatalog> skuById = loadedSkus == null ? java.util.Map.of()
                    : loadedSkus.stream().collect(Collectors.toMap(
                            SkuCatalog::getSkuId, s -> s, (a, b) -> a));
            List<InventoryAdjustment> rows = new ArrayList<>();
            for (GainLine line : lines) {
                String skuId = line.skuId().trim();
                adjustmentRepository.findPendingByDeviceIdAndSkuId(dev, skuId).ifPresent(existing -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "商品 " + skuId + " 已有待审批的盘盈调整单（单号 " + existing.getDocNo()
                                    + "），请先完成审批");
                });
                InventoryLotService.StocktakeDelta delta = inventoryLotService.inspectStocktake(
                        dev, skuId, line.countedQuantity(), line.expectedQuantity());
                if (delta.delta() <= 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "台账已变化：商品 " + skuId + " 当前可售 " + delta.current()
                                    + "，盘点数 " + line.countedQuantity()
                                    + " 不足以形成盘盈，请刷新后重新提交");
                }
                SkuCatalog sku = skuById.get(skuId);
                InventoryAdjustment row = new InventoryAdjustment();
                row.setDocNo(docNo);
                row.setDeviceId(dev);
                row.setSkuId(skuId);
                row.setQuantityBefore(delta.current());
                row.setCountedQuantity(line.countedQuantity());
                row.setDelta(delta.delta());
                row.setSource(source);
                row.setStatus(STATUS_PENDING);
                row.setReason(trimmedReason);
                row.setEvidenceUrl(trimmedEvidence);
                row.setCostCents(sku == null ? null : sku.unitCostPerPieceCents());
                row.setSubmitterId(submitterId);
                row.setCreatedAt(Instant.now());
                adjustmentRepository.insert(row);
                rows.add(row);
            }
            String title = "库存盘盈调整单 " + docNo + "（设备 " + dev + "，共 " + rows.size() + " 项，盘盈 +"
                    + rows.stream().mapToInt(InventoryAdjustment::getDelta).sum() + "）";
            // fail-closed：审批流未配置/停用/无节点必须整单拒绝，不能静默生成无人可批的孤儿单
            approvalWorkflowService.startRequired(BIZ_TYPE, docNo, submitterId, title);
            if (auditService != null) {
                String detail = "device=" + dev + "；明细=" + rows.stream()
                        .map(r -> r.getSkuId() + " " + r.getQuantityBefore() + "→" + r.getCountedQuantity()
                                + "（+" + r.getDelta() + "）")
                        .collect(Collectors.joining("；"))
                        + (trimmedReason != null ? "；原因=" + trimmedReason : "")
                        + (trimmedEvidence != null ? "；凭证=有" : "；凭证=无")
                        + (refDocNo != null && !refDocNo.isBlank() ? "；关联单=" + refDocNo.trim() : "");
                auditService.appendLog(submitterId, "INVENTORY_ADJUST_REQUEST", BIZ_TYPE, docNo, detail);
            }
            return rows;
        });
        log.info("inventory adjustment requested docNo={} device={} source={} lines={}",
                docNo, dev, source, saved.size());
        return new GainRequestResult(docNo, saved.stream().map(this::toDto).toList());
    }

    /**
     * 审批盘盈调整单：通过后生成盘盈凭据批次并入可售库存；驳回则不改库存。
     * <p>多节点流程未走完时保持 PENDING 并原样返回，等全部节点通过后才落库存。</p>
     */
    @Transactional
    public List<InventoryAdjustmentDto> review(Long operatorId, String docNo, boolean approve, String remark) {
        if (docNo == null || docNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整单号必填");
        }
        String id = docNo.trim();
        List<InventoryAdjustment> rows = adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "库存调整单不存在：" + id);
        }
        if (rows.stream().anyMatch(r -> !STATUS_PENDING.equals(r.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "库存调整单已处理：" + id);
        }
        String dev = rows.get(0).getDeviceId();
        merchantScopeService.requireDeviceAccess(operatorId, dev);
        String trimmedRemark = trimToNull(remark);
        Instant now = Instant.now();
        if (approve) {
            approvalWorkflowService.completeApproved(operatorId, BIZ_TYPE, id, trimmedRemark);
            if (!approvalWorkflowService.isInstanceApproved(BIZ_TYPE, id)) {
                log.info("inventory adjustment still pending multi-node approval docNo={}", id);
                return rows.stream().map(this::toDto).toList();
            }
            LocalDate today = LocalDate.now(ScheduleZones.ZONE);
            List<String> rowSkuIds = rows.stream().map(InventoryAdjustment::getSkuId).distinct().toList();
            List<SkuCatalog> reviewSkus = skuCatalogRepository.selectBatchIds(rowSkuIds);
            java.util.Map<String, SkuCatalog> skuById = reviewSkus == null ? java.util.Map.of()
                    : reviewSkus.stream().collect(Collectors.toMap(
                            SkuCatalog::getSkuId, s -> s, (a, b) -> a));
            // 与 requestGains/盘点/下架共用同一把设备批次锁：在售复核 + 条件占位 + 落批次在同一临界区
            inventoryLotService.withDeviceLotLock(dev, () -> {
                Set<String> inventorySkuIds = inventoryRepository.findByIdDeviceId(dev).stream()
                        .map(i -> i.getSkuId())
                        .collect(Collectors.toSet());
                for (InventoryAdjustment row : rows) {
                    if (!STATUS_PENDING.equals(row.getStatus())) {
                        continue;
                    }
                    // 2026-12-23 审查：待审批期间被下架（删除柜×商品库存行）则不得审批通过把商品复活；
                    // 运营盘点对无历史台账行的新 SKU 允许建单，故该类 quantityBefore=0 不要求已有行。
                    if (requiresExistingInventoryRow(row) && !inventorySkuIds.contains(row.getSkuId())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "商品 " + row.getSkuId() + " 已从柜机下架，盘盈单 " + id
                                        + " 不可通过，请驳回后重新盘点");
                    }
                    SkuCatalog sku = skuById.get(row.getSkuId());
                    int shelfDays = sku != null && sku.getShelfLifeDays() != null && sku.getShelfLifeDays() > 0
                            ? sku.getShelfLifeDays() : 180;
                    LocalDate expiry = today.plusDays(shelfDays);
                    String batchNo = "GAIN-" + id + "-" + row.getAdjustmentId();
                    if (batchNo.length() > 64) {
                        batchNo = batchNo.substring(0, 64);
                    }
                    // 先做条件终态占位（WHERE status='PENDING'），并发/重复审批只有一个能落库存
                    int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_APPROVED,
                            operatorId, trimmedRemark, batchNo, now);
                    if (updated == 0) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "库存调整单状态已变化，请刷新后重试：" + id);
                    }
                    row.setBatchNo(batchNo);
                    row.setStatus(STATUS_APPROVED);
                    row.setApproverId(operatorId);
                    row.setApprovalRemark(trimmedRemark);
                    row.setFinishedAt(now);
                    // S-07：盘盈按调整单快照成本入 RESTOCK 流水。costCents 是单位成本（每支，分），
                    // 流水记成本金额（分）= 单位成本 × 盘盈数量，与 inventory_write_off.cost_cents 同口径。
                    Integer gainCostCents = row.getCostCents() == null
                            ? null
                            : row.getCostCents() * row.getDelta();
                    inventoryLotService.addRestock(row.getDeviceId(), row.getSkuId(),
                            new InventoryLotService.RestockCommand(batchNo, today, expiry, row.getDelta(),
                                    new InventoryLotService.LotMovementRef(BIZ_TYPE, id, operatorId),
                                    gainCostCents));
                }
                return null;
            });
            if (auditService != null) {
                auditService.appendLog(operatorId, "INVENTORY_ADJUST_APPROVE", BIZ_TYPE, id,
                        "通过；" + rows.stream()
                                .map(r -> r.getDeviceId() + "/" + r.getSkuId() + " +" + r.getDelta()
                                        + " batch=" + r.getBatchNo())
                                .collect(Collectors.joining("；"))
                                + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
            }
            log.info("inventory adjustment approved docNo={} operator={} lines={}", id, operatorId, rows.size());
        } else {
            approvalWorkflowService.completeRejected(operatorId, BIZ_TYPE, id, trimmedRemark);
            for (InventoryAdjustment row : rows) {
                int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_REJECTED,
                        operatorId, trimmedRemark, null, now);
                if (updated == 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "库存调整单状态已变化，请刷新后重试：" + id);
                }
                row.setStatus(STATUS_REJECTED);
                row.setApproverId(operatorId);
                row.setApprovalRemark(trimmedRemark);
                row.setFinishedAt(now);
            }
            if (auditService != null) {
                auditService.appendLog(operatorId, "INVENTORY_ADJUST_REJECT", BIZ_TYPE, id,
                        "驳回；行数=" + rows.size()
                                + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
            }
            log.info("inventory adjustment rejected docNo={} operator={}", id, operatorId);
        }
        return rows.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public List<InventoryAdjustmentDto> list(Long operatorId, String deviceId, String status, int limit) {
        var allowed = merchantScopeService.pushdownDeviceIds(operatorId, deviceId);
        return adjustmentRepository.search(allowed, status, limit).stream().map(this::toDto).toList();
    }

    /** 审批前按单号查看盘盈调整单明细（审批待办内联确认展示前后值/原因/凭证）。 */
    @Transactional(readOnly = true)
    public List<InventoryAdjustmentDto> getByDocNo(Long operatorId, String docNo) {
        if (docNo == null || docNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整单号必填");
        }
        List<InventoryAdjustment> rows =
                adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(docNo.trim());
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "库存调整单不存在：" + docNo.trim());
        }
        merchantScopeService.requireDeviceAccess(operatorId, rows.get(0).getDeviceId());
        return rows.stream().map(this::toDto).toList();
    }

    /** 审批通过前是否必须有既有库存行：运营盘点可为全新 SKU（原数量 0）建盘盈单，其余入口都以既有行为准。 */
    private static boolean requiresExistingInventoryRow(InventoryAdjustment row) {
        return !SOURCE_OPS_STOCKTAKE.equals(row.getSource()) || row.getQuantityBefore() > 0;
    }

    /** 下架/删除库存行前校验：有在途盘盈调整单时先阻断，避免审批通过后又把该 SKU 写回可售。 */
    @Transactional(readOnly = true)
    public void requireNoPendingGain(String deviceId, String skuId) {
        adjustmentRepository.findPendingByDeviceIdAndSkuId(deviceId, skuId).ifPresent(existing -> {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "商品 " + skuId + " 有待审批的盘盈调整单（单号 " + existing.getDocNo()
                            + "），请先完成审批或驳回后再下架");
        });
    }

    public InventoryAdjustmentDto toDto(InventoryAdjustment row) {
        return new InventoryAdjustmentDto(
                row.getAdjustmentId(),
                row.getDocNo(),
                row.getDeviceId(),
                row.getSkuId(),
                row.getQuantityBefore(),
                row.getCountedQuantity(),
                row.getDelta(),
                row.getSource(),
                row.getStatus(),
                row.getReason(),
                row.getEvidenceUrl(),
                row.getCostCents(),
                row.getBatchNo(),
                row.getSubmitterId(),
                row.getApproverId(),
                row.getApprovalRemark(),
                row.getCreatedAt(),
                row.getFinishedAt());
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
