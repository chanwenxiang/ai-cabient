package com.aicabinet.trade.service;

import com.aicabinet.common.dto.InventoryAdjustmentDto;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.common.constants.WriteOffReasonCategory;
import com.aicabinet.trade.domain.InventoryAdjustment;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.InventoryAdjustmentMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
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
 * 库存调整单（2026-12-23 盘盈混合模式 + V600 盘亏分级审批）。
 *
 * <p>盘盈：先落 {@link InventoryAdjustment} 调整单并发起审批（bizType=INVENTORY_ADJUSTMENT，
 * maker-checker，禁止提交人自审）；审批通过后才生成盘盈凭据批次并入可售库存。
 * 例外（V637 小额免审）：总成本 ≤¥200 且同提交人当日已批盘盈累计加本次 ≤¥500、
 * 且每行单位成本已知时，免审自审留痕（approver=submitter + 审计）即时入账；
 * 成本未知/超限仍走审批，防零成本与拆单绕过。</p>
 *
 * <p>盘亏/负向调整（V600 用户拍板）：责任方必填（可填 UNDETERMINED 待认定，落账后进待认定
 * 异常卡计时）；单笔报损成本 &gt; {@link #LOSS_SINGLE_APPROVAL_THRESHOLD_CENTS} 分，或同操作人
 * 单日累计（已落账 inventory_write_off + 待审批盘亏单）加本次 &gt;
 * {@link #LOSS_DAILY_APPROVAL_THRESHOLD_CENTS} 分时，先落盘亏调整单走审批
 * （bizType=INVENTORY_LOSS_ADJUSTMENT，maker-checker），审批通过才扣库存并写报损台账；
 * 阈值内即时落账。成本口径：SKU 单位成本 {@code unitCostPerPieceCents()} × 盘亏数量
 * （批次无成本字段）；无采购成本时以售价 priceCents 估算兜底，防零成本绕过阈值，
 * 快照写入调整单 cost_cents 并在审计中注明。</p>
 */
@Service
public class InventoryAdjustmentService {

    public static final String BIZ_TYPE = "INVENTORY_ADJUSTMENT";
    /** V600 盘亏审批类型（定义/节点由迁移种子，maker-checker 禁自审）。 */
    public static final String LOSS_BIZ_TYPE = "INVENTORY_LOSS_ADJUSTMENT";
    /**
     * 放宽档单笔报损成本阈值（分）：50000 分 = ¥500，超过必须审批，等于不触发。
     * 适用：盘亏 SHRINKAGE、破损 DAMAGED、过期 EXPIRED 且带批次证据（batchNo）。
     * 配置 inventory.loss.single_threshold_cents 可调（V637 种子）。
     */
    public static final long LOSS_SINGLE_APPROVAL_THRESHOLD_CENTS = 50_000L;
    /** 放宽档同操作人单日累计阈值（分）：200000 分 = ¥2000。配置 inventory.loss.daily_threshold_cents。 */
    public static final long LOSS_DAILY_APPROVAL_THRESHOLD_CENTS = 200_000L;
    /**
     * 严档单笔阈值（分）：20000 分 = ¥200。适用：THEFT/LOST/OTHER/未知原因、
     * 以及无批次证据的 EXPIRED（无证据不放宽）。配置 inventory.loss.strict_single_threshold_cents。
     */
    public static final long LOSS_STRICT_SINGLE_APPROVAL_THRESHOLD_CENTS = 20_000L;
    /** 严档单日累计阈值（分）：50000 分 = ¥500。配置 inventory.loss.strict_daily_threshold_cents。 */
    public static final long LOSS_STRICT_DAILY_APPROVAL_THRESHOLD_CENTS = 50_000L;
    /** 盘盈小额免审单笔成本上限（分）：20000 分 = ¥200。配置 inventory.gain.auto_approve_max_cents。 */
    public static final long GAIN_AUTO_APPROVE_MAX_CENTS = 20_000L;
    /** 盘盈免审单日累计上限（分，防拆单）：50000 分 = ¥500。配置 inventory.gain.auto_approve_daily_max_cents。 */
    public static final long GAIN_AUTO_APPROVE_DAILY_MAX_CENTS = 50_000L;
    public static final String KEY_LOSS_SINGLE_THRESHOLD_CENTS = "inventory.loss.single_threshold_cents";
    public static final String KEY_LOSS_DAILY_THRESHOLD_CENTS = "inventory.loss.daily_threshold_cents";
    public static final String KEY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS =
            "inventory.loss.strict_single_threshold_cents";
    public static final String KEY_LOSS_STRICT_DAILY_THRESHOLD_CENTS =
            "inventory.loss.strict_daily_threshold_cents";
    public static final String KEY_GAIN_AUTO_APPROVE_MAX_CENTS = "inventory.gain.auto_approve_max_cents";
    public static final String KEY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS =
            "inventory.gain.auto_approve_daily_max_cents";
    /** 仓库侧报损待审批单来源（与设备侧同表同审批类型 INVENTORY_LOSS_ADJUSTMENT）。 */
    public static final String SOURCE_WAREHOUSE_WRITE_OFF = "WAREHOUSE_WRITE_OFF";
    public static final String SOURCE_DEVICE_WRITE_OFF = "DEVICE_WRITE_OFF";
    /** 责任方待认定（现有 V311 口径）：落账后进待认定异常卡，认定后走索赔台账。 */
    public static final String PARTY_UNDETERMINED = "UNDETERMINED";
    private static final Set<String> RESPONSIBLE_PARTIES = Set.of(
            "MERCHANT", "SUPPLIER", "LOGISTICS", "NONE", PARTY_UNDETERMINED);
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
    private final InventoryWriteOffMapper writeOffRepository;
    private final OpsExceptionService opsExceptionService;
    private final DistributedLockService distributedLockService;

    public InventoryAdjustmentService(InventoryAdjustmentMapper adjustmentRepository,
                                      InventoryLotService inventoryLotService,
                                      ApprovalWorkflowService approvalWorkflowService,
                                      AdminAuditService auditService,
                                      SkuCatalogMapper skuCatalogRepository,
                                      MerchantScopeService merchantScopeService,
                                      DeviceSkuInventoryMapper inventoryRepository,
                                      InventoryWriteOffMapper writeOffRepository,
                                      OpsExceptionService opsExceptionService,
                                      DistributedLockService distributedLockService) {
        this.adjustmentRepository = adjustmentRepository;
        this.inventoryLotService = inventoryLotService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.auditService = auditService;
        this.skuCatalogRepository = skuCatalogRepository;
        this.merchantScopeService = merchantScopeService;
        this.inventoryRepository = inventoryRepository;
        this.writeOffRepository = writeOffRepository;
        this.opsExceptionService = opsExceptionService;
        this.distributedLockService = distributedLockService;
    }

    /** 阈值配置（可选注入：未接线时回落代码默认阈值，不放大免审面）。 */
    private volatile SystemConfigService systemConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSystemConfigService(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /** 仓库侧报损审批落账用（可选+懒注入防循环依赖；未接线时仓库单批准 fail-closed）。 */
    private volatile WarehouseService warehouseService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWarehouseService(
            @org.springframework.context.annotation.Lazy WarehouseService warehouseService) {
        this.warehouseService = warehouseService;
    }

    /** 配置阈值（分）：缺失/非正回落默认值。 */
    long configThresholdCents(String key, long fallbackCents) {
        SystemConfigService config = systemConfigService;
        if (config == null) {
            return fallbackCents;
        }
        int value = config.getInt(key, (int) Math.min(fallbackCents, Integer.MAX_VALUE));
        return value > 0 ? value : fallbackCents;
    }

    /**
     * 单行盘盈申请：countedQuantity=实盘/目标数，expectedQuantity 可空（非空时锁内必须与当前可售一致）。
     * productionDate/expiryDate=C9 盘盈实物实际生产/到期日（盘点现场录入）；
     * 未录入到期日时审批通过只入 BLOCKED 待核批次，核实后放行，禁止伪造新鲜效期。
     */
    public record GainLine(String skuId, int countedQuantity, Integer expectedQuantity,
                           LocalDate productionDate, LocalDate expiryDate) {
        public GainLine(String skuId, int countedQuantity, Integer expectedQuantity) {
            this(skuId, countedQuantity, expectedQuantity, null, null);
        }
    }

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
        return applyManualTargetQuantity(deviceId, skuId, targetQuantity, source, operatorId,
                refPrefix, adjustmentService, lotService, inventoryRepository, null);
    }

    /**
     * V600：负向手工调库必须带责任方并过盘亏分级审批（超阈值待审批，库存暂不变，
     * pendingApprovalDocNo 非空）；正向仍走盘盈审批。旧签名负向因缺责任方直接 400，
     * 调用方须改传 responsibleParty（可填 UNDETERMINED 待认定）。
     */
    public static ManualTargetResult applyManualTargetQuantity(
            String deviceId, String skuId, Integer targetQuantity, String source, Long operatorId,
            String refPrefix, InventoryAdjustmentService adjustmentService,
            InventoryLotService lotService, DeviceSkuInventoryMapper inventoryRepository,
            String responsibleParty) {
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
            if (gain != null && gain.autoApproved()) {
                DeviceSkuInventory afterGain = inventoryRepository.findById(id).orElse(latest);
                int afterQty = afterGain == null ? targetQuantity : afterGain.getQuantity();
                return new ManualTargetResult(current, afterQty, afterGain, null);
            }
            return new ManualTargetResult(current, current, latest,
                    gain == null ? null : gain.docNo());
        }
        int delta = current - targetQuantity;
        // V600：负向调库不再即时 pullOff 裸扣——责任方必填 + 分级审批，落账时才 pullOff 并写报损台账
        String reason = "后台手工调库：台账 " + current + " → 目标 " + targetQuantity
                + "（盘亏 -" + delta + "）";
        LossRequestResult loss = adjustmentService.requestLoss(dev, SOURCE_ADMIN_INVENTORY,
                operatorId, reason, null, refId, responsibleParty,
                WriteOffReasonCategory.OTHER, null, null, "OTHER",
                List.of(new LossLine(sku, targetQuantity, current, null)));
        DeviceSkuInventory after = inventoryRepository.findById(id).orElse(inv);
        if (loss != null && loss.pendingApproval()) {
            return new ManualTargetResult(current, current, after, loss.docNo());
        }
        int afterQty = after == null ? targetQuantity : after.getQuantity();
        return new ManualTargetResult(current, afterQty, after, null);
    }

    /** 提交结果：docNo 即调整单号；小额免审时 lines 已 APPROVED 且库存已入账。 */
    public record GainRequestResult(String docNo, List<InventoryAdjustmentDto> lines) {
        /** 小额免审自审已落账（调用方不得再把 docNo 当待审批单号回传）。 */
        public boolean autoApproved() {
            return lines != null && !lines.isEmpty()
                    && lines.stream().allMatch(l -> STATUS_APPROVED.equals(l.status()));
        }
    }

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
            if (line.productionDate() != null && line.expiryDate() != null
                    && !line.expiryDate().isAfter(line.productionDate())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "盘盈实际到期日期必须晚于生产日期：" + sku);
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
                row.setProductionDate(line.productionDate());
                row.setExpiryDate(line.expiryDate());
                row.setSubmitterId(submitterId);
                row.setCreatedAt(Instant.now());
                adjustmentRepository.insert(row);
                rows.add(row);
            }
            String detail = "device=" + dev + "；明细=" + rows.stream()
                    .map(r -> r.getSkuId() + " " + r.getQuantityBefore() + "→" + r.getCountedQuantity()
                            + "（+" + r.getDelta() + "）")
                    .collect(Collectors.joining("；"))
                    + (trimmedReason != null ? "；原因=" + trimmedReason : "")
                    + (trimmedEvidence != null ? "；凭证=有" : "；凭证=无")
                    + (refDocNo != null && !refDocNo.isBlank() ? "；关联单=" + refDocNo.trim() : "");
            // V637 小额盘盈免审：总成本≤¥200 且当日已批盘盈累计+本次≤¥500（防拆单），
            // 每行单位成本必须已知且>0（成本未知不免审，防零成本虚增库存）。
            long gainCostCents = gainTotalCostCents(rows);
            if (gainCostCents >= 0 && submitterId != null
                    && gainCostCents <= configThresholdCents(
                            KEY_GAIN_AUTO_APPROVE_MAX_CENTS, GAIN_AUTO_APPROVE_MAX_CENTS)
                    && dailyApprovedGainCostCents(submitterId, Instant.now()) + gainCostCents
                            <= configThresholdCents(KEY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS,
                                    GAIN_AUTO_APPROVE_DAILY_MAX_CENTS)) {
                String autoRemark = "小额盘盈免审自审留痕（成本" + gainCostCents + "分）";
                applyGainRowsLocked(rows, submitterId, autoRemark, Instant.now());
                if (auditService != null) {
                    auditService.appendLog(submitterId, "INVENTORY_ADJUST_AUTO_APPROVED",
                            BIZ_TYPE, docNo, detail + "；" + autoRemark);
                }
                return rows;
            }
            String title = "库存盘盈调整单 " + docNo + "（设备 " + dev + "，共 " + rows.size() + " 项，盘盈 +"
                    + rows.stream().mapToInt(InventoryAdjustment::getDelta).sum() + "）";
            // fail-closed：审批流未配置/停用/无节点必须整单拒绝，不能静默生成无人可批的孤儿单
            // 带盘盈总成本（分）登记审批金额（成本未知为 null，收件箱不展示伪金额）
            approvalWorkflowService.startRequired(BIZ_TYPE, docNo, submitterId, title,
                    gainCostCents >= 0 ? gainCostCents : null);
            if (auditService != null) {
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
        return review(operatorId, docNo, approve, remark, false);
    }

    /** selfReviewConfirmed 透传审批流自审确认通道（超管提交人二次确认后自审，记审计；盘盈/盘亏同口径）。 */
    @Transactional
    public List<InventoryAdjustmentDto> review(Long operatorId, String docNo, boolean approve, String remark,
                                               boolean selfReviewConfirmed) {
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
        if (rows.stream().anyMatch(r -> r.getWarehouseId() != null && !r.getWarehouseId().isBlank())) {
            return reviewWarehouseLoss(operatorId, id, rows, approve, remark, selfReviewConfirmed);
        }
        String dev = rows.get(0).getDeviceId();
        merchantScopeService.requireDeviceAccess(operatorId, dev);
        if (rows.stream().anyMatch(r -> r.getDelta() < 0)) {
            return reviewLoss(operatorId, id, rows, approve, remark, selfReviewConfirmed);
        }
        String trimmedRemark = trimToNull(remark);
        Instant now = Instant.now();
        if (approve) {
            approvalWorkflowService.completeApproved(operatorId, BIZ_TYPE, id, trimmedRemark,
                    selfReviewConfirmed);
            if (!approvalWorkflowService.isInstanceApproved(BIZ_TYPE, id)) {
                log.info("inventory adjustment still pending multi-node approval docNo={}", id);
                return rows.stream().map(this::toDto).toList();
            }
            // 与 requestGains/盘点/下架共用同一把设备批次锁：在售复核 + 条件占位 + 落批次在同一临界区
            inventoryLotService.withDeviceLotLock(dev, () -> {
                applyGainRowsLocked(rows, operatorId, trimmedRemark, now);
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
            approvalWorkflowService.completeRejected(operatorId, BIZ_TYPE, id, trimmedRemark,
                    selfReviewConfirmed);
            requireInstanceRejected(BIZ_TYPE, id);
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


    /** 盘盈总成本（分）：任一行单位成本未知/非正返回 -1（不免审，防零成本虚增）。 */
    static long gainTotalCostCents(List<InventoryAdjustment> rows) {
        long total = 0L;
        for (InventoryAdjustment row : rows) {
            if (row.getCostCents() == null || row.getCostCents() <= 0) {
                return -1L;
            }
            total += (long) row.getCostCents() * row.getDelta();
        }
        return total;
    }

    /** 同提交人当日已批准盘盈成本累计（分，含免审与审批通过），盘盈免审防拆单口径。 */
    long dailyApprovedGainCostCents(Long submitterId, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ScheduleZones.ZONE);
        return adjustmentRepository.sumApprovedGainCostCents(submitterId,
                today.atStartOfDay(ScheduleZones.ZONE).toInstant(),
                today.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant());
    }

    /**
     * 盘盈落账（调用方须持设备批次锁）：审批通过与小额免审共用同一原语——
     * 条件终态占位（PENDING→APPROVED）+ 效期闸（未录入/临界入 BLOCKED 待核）+ 凭据批次入账。
     */
    private void applyGainRowsLocked(List<InventoryAdjustment> rows, Long operatorId,
                                     String remark, Instant now) {
        String dev = rows.get(0).getDeviceId();
        String docNo = rows.get(0).getDocNo();
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
        List<String> rowSkuIds = rows.stream().map(InventoryAdjustment::getSkuId).distinct().toList();
        List<SkuCatalog> reviewSkus = skuCatalogRepository.selectBatchIds(rowSkuIds);
        java.util.Map<String, SkuCatalog> skuById = reviewSkus == null ? java.util.Map.of()
                : reviewSkus.stream().collect(Collectors.toMap(
                        SkuCatalog::getSkuId, s -> s, (a, b) -> a));
        Set<String> inventorySkuIds = inventoryRepository.findByIdDeviceId(dev).stream()
                .map(i -> i.getSkuId())
                .collect(Collectors.toSet());
        for (InventoryAdjustment row : rows) {
            if (!STATUS_PENDING.equals(row.getStatus())) {
                continue;
            }
            // 待审批期间被下架（删除柜×商品库存行）则不得把商品复活；
            // 运营盘点对无历史台账行的新 SKU 允许建单，故该类 quantityBefore=0 不要求已有行。
            if (requiresExistingInventoryRow(row) && !inventorySkuIds.contains(row.getSkuId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "商品 " + row.getSkuId() + " 已从柜机下架，盘盈单 " + docNo
                                + " 不可通过，请驳回后重新盘点");
            }
            SkuCatalog sku = skuById.get(row.getSkuId());
            // C9 食品安全：盘盈效期只能用盘点录入的实际到期日。未录入/已过期/临界
            // （<= today+block_sale_days，与 FEFO 同闸）一律入 BLOCKED 待核，不可售。
            int blockDays = sku != null ? sku.getBlockSaleDaysBeforeExpiry() : 0;
            boolean expirySellable = row.getExpiryDate() != null
                    && row.getExpiryDate().isAfter(today.plusDays(blockDays));
            String batchNo = "GAIN-" + docNo + "-" + row.getAdjustmentId();
            if (batchNo.length() > 64) {
                batchNo = batchNo.substring(0, 64);
            }
            int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_APPROVED,
                    operatorId, remark, batchNo, now);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "库存调整单状态已变化，请刷新后重试：" + docNo);
            }
            row.setBatchNo(batchNo);
            row.setStatus(STATUS_APPROVED);
            row.setApproverId(operatorId);
            row.setApprovalRemark(remark);
            row.setFinishedAt(now);
            Integer gainCostCents = row.getCostCents() == null
                    ? null
                    : row.getCostCents() * row.getDelta();
            if (expirySellable) {
                inventoryLotService.addRestock(row.getDeviceId(), row.getSkuId(),
                        new InventoryLotService.RestockCommand(batchNo,
                                row.getProductionDate(), row.getExpiryDate(), row.getDelta(),
                                new InventoryLotService.LotMovementRef(BIZ_TYPE, docNo, operatorId),
                                gainCostCents));
                row.setExpiryVerifiedAt(now);
                adjustmentRepository.updateById(row);
            } else {
                inventoryLotService.addBlockedGainLot(row.getDeviceId(), row.getSkuId(), batchNo,
                        row.getProductionDate(), row.getExpiryDate(), row.getDelta(),
                        new InventoryLotService.LotMovementRef(BIZ_TYPE, docNo, operatorId),
                        gainCostCents);
                log.warn("gain approved but BLOCKED pending expiry verify docNo={} sku={} expiry={}",
                        docNo, row.getSkuId(), row.getExpiryDate());
            }
        }
    }

    /** 单行盘亏申请：countedQuantity=实盘/目标数，expectedQuantity 可空（非空时锁内必须与当前可售一致）。 */
    public record LossLine(String skuId, int countedQuantity, Integer expectedQuantity, String batchNo) {}

    /**
     * 盘亏提交结果：pendingApproval=true 时库存未动、docNo 为待审批单号；
     * false 时已即时落账，appliedWriteOffs 为本次写入的报损台账行。
     */
    public record LossRequestResult(String docNo, boolean pendingApproval, long totalCostCents,
                                    List<InventoryAdjustmentDto> lines,
                                    List<InventoryWriteOff> appliedWriteOffs) {}

    /** 责任方必填校验（V600）：缺失/非法直接 400；UNDETERMINED=待认定为合法值。 */
    public static String requireResponsibleParty(String responsibleParty) {
        String party = trimToNull(responsibleParty);
        if (party == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "负向调整必须填写责任方 responsibleParty（MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED 待认定）");
        }
        String normalized = party.toUpperCase(java.util.Locale.ROOT);
        if (!RESPONSIBLE_PARTIES.contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "责任方不合法：" + responsibleParty
                            + "（可选 MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED）");
        }
        return normalized;
    }

    /** 盘亏分级阈值档（分）：relaxed=true 为放宽档 ¥500/¥2000，false 为严档 ¥200/¥500。 */
    record LossThresholds(long singleCents, long dailyCents, boolean relaxed) {}

    /**
     * 原因分级：盘亏 SHRINKAGE / 破损 DAMAGED / 过期 EXPIRED 且带批次证据走放宽档；
     * THEFT/LOST/OTHER/未知原因、以及无批次证据的 EXPIRED 维持严档。
     */
    LossThresholds lossThresholds(String writeOffReason, String reasonCategory,
                                  boolean hasBatchEvidence) {
        String reason = writeOffReason == null ? "" : writeOffReason.trim().toUpperCase(java.util.Locale.ROOT);
        String category = reasonCategory == null ? ""
                : reasonCategory.trim().toUpperCase(java.util.Locale.ROOT);
        boolean relaxed = "SHRINKAGE".equals(category)
                || "DAMAGED".equals(reason) || "DAMAGED".equals(category)
                || (("EXPIRED".equals(reason) || "EXPIRED".equals(category)) && hasBatchEvidence);
        if (relaxed) {
            return new LossThresholds(
                    configThresholdCents(KEY_LOSS_SINGLE_THRESHOLD_CENTS,
                            LOSS_SINGLE_APPROVAL_THRESHOLD_CENTS),
                    configThresholdCents(KEY_LOSS_DAILY_THRESHOLD_CENTS,
                            LOSS_DAILY_APPROVAL_THRESHOLD_CENTS),
                    true);
        }
        return new LossThresholds(
                configThresholdCents(KEY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS,
                        LOSS_STRICT_SINGLE_APPROVAL_THRESHOLD_CENTS),
                configThresholdCents(KEY_LOSS_STRICT_DAILY_THRESHOLD_CENTS,
                        LOSS_STRICT_DAILY_APPROVAL_THRESHOLD_CENTS),
                false);
    }

    /** 分级判定：单笔超阈值，或单日累计（已落账+待审批）加本次超阈值。等于阈值不触发。 */
    static boolean lossNeedsApproval(long totalCostCents, long dailyBeforeCents,
                                     LossThresholds thresholds) {
        return totalCostCents > thresholds.singleCents()
                || dailyBeforeCents + totalCostCents > thresholds.dailyCents();
    }

    /** 仓库侧报损与设备侧同口径判定（InventoryOpsService 调用）。 */
    boolean warehouseLossNeedsApproval(long totalCostCents, long dailyBeforeCents,
                                       String writeOffReason, String reasonCategory,
                                       String batchNo) {
        return lossNeedsApproval(totalCostCents, dailyBeforeCents,
                lossThresholds(writeOffReason, reasonCategory,
                        batchNo != null && !batchNo.isBlank()));
    }

    /** 同操作人当日累计报损成本（分）：已落账 inventory_write_off + 待审批盘亏单，按项目时区自然日。 */
    long dailyLossCostCents(Long operatorId, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ScheduleZones.ZONE);
        Instant start = today.atStartOfDay(ScheduleZones.ZONE).toInstant();
        Instant end = today.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        return writeOffRepository.sumCostCentsByOperatorBetween(operatorId, start, end)
                + adjustmentRepository.sumPendingLossCostCents(operatorId, start, end);
    }

    /**
     * 提交盘亏/负向调整（V600）：责任方必填；超阈值落待审批单（库存不动），阈值内即时扣库存
     * 并写 inventory_write_off 报损台账（含责任方/索赔字段，索赔台账据此追偿）。
     * 整体一个事务 + 操作人日累计锁，防并发拆单绕过单日阈值。
     */
    @Transactional
    public LossRequestResult requestLoss(String deviceId, String source, Long submitterId,
                                         String reason, String evidenceUrl, String refDocNo,
                                         String responsibleParty, String reasonCategory,
                                         String claimNo, Long claimAmountCents, String writeOffReason,
                                         List<LossLine> lines) {
        String party = requireResponsibleParty(responsibleParty);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId 必填");
        }
        if (submitterId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "负向调整必须有操作人（单日累计口径）");
        }
        if (lines == null || lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘亏调整明细不能为空");
        }
        if (claimAmountCents != null && claimAmountCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "claimAmountCents must be >= 0");
        }
        Set<String> seen = new HashSet<>();
        for (LossLine line : lines) {
            if (line == null || line.skuId() == null || line.skuId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘亏调整行缺少 skuId");
            }
            if (!seen.add(line.skuId().trim())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "盘亏调整同一商品重复：" + line.skuId().trim());
            }
            if (line.countedQuantity() < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "实盘/目标数量不能为负：" + line.skuId().trim());
            }
        }
        String dev = deviceId.trim();
        String docNo = "IL" + BizIds.nextNumeric();
        String trimmedReason = trimToNull(reason);
        String trimmedEvidence = trimToNull(evidenceUrl);
        String category = trimToNull(reasonCategory);
        String reasonCode = trimToNull(writeOffReason) == null
                ? "OTHER" : trimToNull(writeOffReason).toUpperCase(java.util.Locale.ROOT);
        if (category == null) {
            category = WriteOffReasonCategory.infer(reasonCode);
        }
        final String resolvedCategory = category;
        List<String> skuIdsToLoad = lines.stream().map(l -> l.skuId().trim()).distinct().toList();
        List<SkuCatalog> loadedSkus = skuCatalogRepository.selectBatchIds(skuIdsToLoad);
        // 操作人日累计锁：同一操作人并发提交串行化，累计口径读+写不被拆单竞态绕过
        String dayLockKey = "inventory-loss-daily:" + submitterId + ":"
                + LocalDate.now(ScheduleZones.ZONE);
        if (!distributedLockService.tryLock(dayLockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "报损处理中，请稍后重试");
        }
        // 盘亏审批临界区（日累计锁内再抢设备批次锁）可能超 60s 租约：心跳续租防过期拆单竞态
        java.util.concurrent.ScheduledFuture<?> dayLockHeartbeat =
                distributedLockService.startHeartbeat(dayLockKey, 60);
        try {
            return inventoryLotService.withDeviceLotLock(dev, () -> {
                java.util.Map<String, SkuCatalog> skuById = loadedSkus == null ? java.util.Map.of()
                        : loadedSkus.stream().collect(Collectors.toMap(
                                SkuCatalog::getSkuId, sku -> sku, (a, b) -> a));
                List<InventoryAdjustment> rows = new ArrayList<>();
                long totalCostCents = 0L;
                boolean costEstimatedByPrice = false;
                for (LossLine line : lines) {
                    String skuId = line.skuId().trim();
                    adjustmentRepository.findPendingByDeviceIdAndSkuId(dev, skuId).ifPresent(existing -> {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "商品 " + skuId + " 已有待审批的库存调整单（单号 " + existing.getDocNo()
                                        + "），请先完成审批");
                    });
                    InventoryLotService.StocktakeDelta delta = inventoryLotService.inspectStocktake(
                            dev, skuId, line.countedQuantity(), line.expectedQuantity());
                    if (delta.delta() >= 0) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "台账已变化：商品 " + skuId + " 当前可售 " + delta.current()
                                        + "，盘点数 " + line.countedQuantity()
                                        + " 不形成盘亏，请刷新后重新提交");
                    }
                    SkuCatalog sku = skuById.get(skuId);
                    if (sku == null) {
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "sku not found: " + skuId);
                    }
                    Integer unitCost = sku.unitCostPerPieceCents();
                    int effectiveUnitCostCents;
                    if (unitCost != null) {
                        effectiveUnitCostCents = unitCost;
                    } else {
                        // 无采购成本兜底：按售价估算（防零成本绕过审批阈值），审计注明
                        effectiveUnitCostCents = Math.max(0, sku.getPriceCents());
                        costEstimatedByPrice = true;
                    }
                    totalCostCents += (long) effectiveUnitCostCents * (-delta.delta());
                    InventoryAdjustment row = new InventoryAdjustment();
                    row.setDocNo(docNo);
                    row.setDeviceId(dev);
                    row.setSkuId(skuId);
                    row.setQuantityBefore(delta.current());
                    row.setCountedQuantity(line.countedQuantity());
                    row.setDelta(delta.delta());
                    row.setSource(source);
                    row.setReason(trimmedReason);
                    row.setEvidenceUrl(trimmedEvidence);
                    row.setCostCents(effectiveUnitCostCents);
                    row.setBatchNo(trimToNull(line.batchNo()));
                    row.setResponsibleParty(party);
                    row.setReasonCategory(resolvedCategory);
                    row.setWriteOffReason(reasonCode);
                    row.setClaimNo(trimToNull(claimNo));
                    row.setClaimAmountCents(claimAmountCents);
                    row.setSubmitterId(submitterId);
                    row.setCreatedAt(Instant.now());
                    rows.add(row);
                }
                long dailyBeforeCents = dailyLossCostCents(submitterId, Instant.now());
                boolean hasBatchEvidence = lines.stream()
                        .allMatch(l -> l.batchNo() != null && !l.batchNo().isBlank());
                LossThresholds thresholds = lossThresholds(reasonCode, resolvedCategory,
                        hasBatchEvidence);
                boolean pending = lossNeedsApproval(totalCostCents, dailyBeforeCents, thresholds);
                Instant now = Instant.now();
                for (InventoryAdjustment row : rows) {
                    row.setStatus(pending ? STATUS_PENDING : STATUS_APPROVED);
                    if (!pending) {
                        row.setFinishedAt(now);
                    }
                    adjustmentRepository.insert(row);
                }
                List<InventoryWriteOff> applied = new ArrayList<>();
                if (pending) {
                    String title = "库存盘亏报损审批 " + docNo + "（设备 " + dev + "，共 " + rows.size()
                            + " 项，盘亏 " + rows.stream().mapToInt(r -> -r.getDelta()).sum()
                            + " 件，成本 " + totalCostCents + " 分，责任方 " + party + "）";
                    // fail-closed：审批流未配置/停用/无节点整单拒绝，不留无人可批的孤儿单
                    approvalWorkflowService.startRequired(LOSS_BIZ_TYPE, docNo, submitterId, title,
                            totalCostCents);
                } else {
                    for (InventoryAdjustment row : rows) {
                        applied.add(applyLossRow(row));
                    }
                }
                if (auditService != null) {
                    String detail = "device=" + dev + "；明细=" + rows.stream()
                            .map(r -> r.getSkuId() + " " + r.getQuantityBefore() + "→"
                                    + r.getCountedQuantity() + "（" + r.getDelta() + "）")
                            .collect(Collectors.joining("；"))
                            + "；成本分=" + totalCostCents
                            + (costEstimatedByPrice ? "（无采购成本，按售价估算）" : "")
                            + "；单日累计前分=" + dailyBeforeCents
                            + "；阈值档=" + (thresholds.relaxed() ? "放宽" : "严")
                            + "(" + thresholds.singleCents() + "/" + thresholds.dailyCents() + ")"
                            + "；责任方=" + party
                            + (pending ? "；超阈值待审批" : "；阈值内即时落账")
                            + (trimmedReason != null ? "；原因=" + trimmedReason : "")
                            + (refDocNo != null && !refDocNo.isBlank()
                                    ? "；关联单=" + refDocNo.trim() : "");
                    auditService.appendLog(submitterId,
                            pending ? "INVENTORY_LOSS_REQUEST" : "INVENTORY_LOSS_APPLIED",
                            LOSS_BIZ_TYPE, docNo, detail);
                }
                log.info("inventory loss {} docNo={} device={} source={} costCents={} dailyBeforeCents={} party={}",
                        pending ? "pending approval" : "applied", docNo, dev, source,
                        totalCostCents, dailyBeforeCents, party);
                return new LossRequestResult(docNo, pending, totalCostCents,
                        rows.stream().map(this::toDto).toList(), applied);
            });
        } finally {
            distributedLockService.stopHeartbeat(dayLockHeartbeat);
            distributedLockService.unlock(dayLockKey);
        }
    }

    /**
     * 按数量报损（设备侧 writeOff 入口）：换算为实盘目标数后走 {@link #requestLoss} 同一分级口径，
     * 批次号保留，落账时按批次核销（无批次 FEFO）。
     */
    @Transactional
    public LossRequestResult requestLossQuantity(String deviceId, String skuId, int quantity,
                                                 String batchNo, Long submitterId, String writeOffReason,
                                                 String responsibleParty, String reasonCategory,
                                                 String claimNo, Long claimAmountCents, String refDocNo) {
        requireResponsibleParty(responsibleParty);
        if (quantity <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报损数量必须大于 0");
        }
        String dev = deviceId == null ? "" : deviceId.trim();
        String sku = skuId == null ? "" : skuId.trim();
        int current = inventoryLotService.availableSellableQuantity(dev, sku);
        int counted = current - quantity;
        if (counted < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "报损数量超过当前可售：sku=" + sku + " current=" + current + " quantity=" + quantity);
        }
        return requestLoss(dev, SOURCE_DEVICE_WRITE_OFF, submitterId,
                "设备报损 " + writeOffReason + " ×" + quantity, null, refDocNo,
                responsibleParty, reasonCategory, claimNo, claimAmountCents, writeOffReason,
                List.of(new LossLine(sku, counted, current, batchNo)));
    }

    /** 盘亏落账：扣库存（按来源原语）+ 写报损台账；待认定责任方另落异常卡计时。调用方须持设备锁/事务。 */
    private InventoryWriteOff applyLossRow(InventoryAdjustment row) {
        // CONCURRENCY: 调用方（盘亏/审批落账链路）均在 inventoryLotService.withDeviceLotLock(dev)
        // 设备锁与事务内调用；库存扣减走 stocktakeAdjust 以 expected 账面复核（台账变化即整单回滚）。
        int quantity = -row.getDelta();
        if (SOURCE_DEVICE_WRITE_OFF.equals(row.getSource())) {
            inventoryLotService.writeOffLots(row.getDeviceId(), row.getSkuId(), row.getBatchNo(),
                    quantity, row.getSubmitterId(), row.getDocNo());
        } else if (SOURCE_ADMIN_INVENTORY.equals(row.getSource())) {
            inventoryLotService.pullOff(row.getDeviceId(), row.getSkuId(), row.getBatchNo(),
                    quantity, row.getSubmitterId(), row.getDocNo());
        } else {
            // 盘点盘亏：以提交时账面为 expected 复核，台账变化则整单回滚待驳回重盘
            inventoryLotService.stocktakeAdjust(row.getDeviceId(), row.getSkuId(),
                    row.getCountedQuantity(), row.getSubmitterId(), row.getDocNo(),
                    row.getQuantityBefore());
        }
        long costCents = (long) (row.getCostCents() == null ? 0 : row.getCostCents()) * quantity;
        InventoryWriteOff entry = new InventoryWriteOff();
        entry.setDeviceId(row.getDeviceId());
        entry.setSkuId(row.getSkuId());
        entry.setBatchNo(row.getBatchNo());
        entry.setQuantity(quantity);
        entry.setReason(row.getWriteOffReason() == null ? "OTHER" : row.getWriteOffReason());
        entry.setReasonCategory(row.getReasonCategory());
        entry.setResponsibleParty(row.getResponsibleParty());
        entry.setClaimNo(row.getClaimNo());
        Long claim = row.getClaimAmountCents();
        if (claim == null && row.getResponsibleParty() != null
                && !PARTY_UNDETERMINED.equals(row.getResponsibleParty())
                && !"NONE".equals(row.getResponsibleParty())) {
            // 已认定可追偿责任方且未填索赔额：默认按成本主张，进待索赔台账（WriteOffClaimLedgerService）
            claim = costCents;
        }
        entry.setClaimAmountCents(claim);
        entry.setCostCents((int) Math.min(costCents, Integer.MAX_VALUE));
        entry.setOperatorId(row.getSubmitterId());
        entry.setCreatedAt(Instant.now());
        entry = writeOffRepository.save(entry);
        if (PARTY_UNDETERMINED.equals(row.getResponsibleParty()) && opsExceptionService != null) {
            // 待认定队列：异常卡 SLA 计时，认定责任方后由运营关闭并走索赔台账
            opsExceptionService.report("WRITE_OFF_UNDETERMINED", "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            row.getDeviceId(), null, null, row.getSubmitterId()),
                    row.getDocNo() + ":" + row.getSkuId(),
                    "报损责任方待认定",
                    "docNo=" + row.getDocNo() + " device=" + row.getDeviceId()
                            + " sku=" + row.getSkuId() + " quantity=" + quantity
                            + " costCents=" + costCents + "，请认定责任方后追偿或确认无责任方");
        }
        return entry;
    }

    /**
     * 审批仓库侧报损单（与设备侧同 bizType/同表）：全部节点通过后才扣仓库库存并写报损台账；
     * 驳回不动库存。多节点未走完保持 PENDING。
     */
    private List<InventoryAdjustmentDto> reviewWarehouseLoss(Long operatorId, String docNo,
                                                             List<InventoryAdjustment> rows,
                                                             boolean approve, String remark,
                                                             boolean selfReviewConfirmed) {
        // 仓库数据范围闸（与入库审批 requireWarehouseInScope 同口径，2026-12-25 补齐）：
        // 审批待办人校验之外再钉归属仓，范围外账号不得批/驳他仓报损单。
        merchantScopeService.requireWarehouseAccess(operatorId, rows.get(0).getWarehouseId());
        String trimmedRemark = trimToNull(remark);
        Instant now = Instant.now();
        if (!approve) {
            approvalWorkflowService.completeRejected(operatorId, LOSS_BIZ_TYPE, docNo, trimmedRemark,
                    selfReviewConfirmed);
            requireInstanceRejected(LOSS_BIZ_TYPE, docNo);
            for (InventoryAdjustment row : rows) {
                int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_REJECTED,
                        operatorId, trimmedRemark, row.getBatchNo(), now);
                if (updated == 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "仓库报损调整单状态已变化，请刷新后重试：" + docNo);
                }
                row.setStatus(STATUS_REJECTED);
                row.setApproverId(operatorId);
                row.setApprovalRemark(trimmedRemark);
                row.setFinishedAt(now);
            }
            if (auditService != null) {
                auditService.appendLog(operatorId, "INVENTORY_LOSS_REJECT", LOSS_BIZ_TYPE, docNo,
                        "仓库报损驳回；行数=" + rows.size()
                                + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
            }
            return rows.stream().map(this::toDto).toList();
        }
        if (warehouseService == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "仓库库存服务未接线，仓库报损单不可批准落账：" + docNo);
        }
        approvalWorkflowService.completeApproved(operatorId, LOSS_BIZ_TYPE, docNo, trimmedRemark,
                selfReviewConfirmed);
        if (!approvalWorkflowService.isInstanceApproved(LOSS_BIZ_TYPE, docNo)) {
            log.info("warehouse loss still pending multi-node approval docNo={}", docNo);
            return rows.stream().map(this::toDto).toList();
        }
        for (InventoryAdjustment row : rows) {
            if (!STATUS_PENDING.equals(row.getStatus())) {
                continue;
            }
            int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_APPROVED,
                    operatorId, trimmedRemark, row.getBatchNo(), now);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仓库报损调整单状态已变化，请刷新后重试：" + docNo);
            }
            row.setStatus(STATUS_APPROVED);
            row.setApproverId(operatorId);
            row.setApprovalRemark(trimmedRemark);
            row.setFinishedAt(now);
            applyWarehouseLossRow(row);
        }
        if (auditService != null) {
            auditService.appendLog(operatorId, "INVENTORY_LOSS_APPROVE", LOSS_BIZ_TYPE, docNo,
                    "仓库报损通过并落账；" + rows.stream()
                            .map(r -> r.getWarehouseId() + "/" + r.getSkuId() + " " + r.getDelta()
                                    + " 责任方=" + r.getResponsibleParty())
                            .collect(Collectors.joining("；"))
                            + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
        }
        log.info("warehouse loss approved docNo={} operator={} lines={}", docNo, operatorId, rows.size());
        return rows.stream().map(this::toDto).toList();
    }

    /** 仓库报损落账：扣仓库库存（防负库存）+ 写报损台账；待认定责任方落异常卡。 */
    private InventoryWriteOff applyWarehouseLossRow(InventoryAdjustment row) {
        int quantity = -row.getDelta();
        warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                row.getWarehouseId(),
                new WarehouseService.LotSpec(row.getSkuId(), row.getBatchNo(), null, null),
                -quantity, row.getBinId(), row.getSubmitterId(), "WRITE_OFF", row.getDocNo()));
        long costCents = (long) (row.getCostCents() == null ? 0 : row.getCostCents()) * quantity;
        InventoryWriteOff entry = new InventoryWriteOff();
        entry.setWarehouseId(row.getWarehouseId());
        entry.setBinId(row.getBinId());
        entry.setSkuId(row.getSkuId());
        entry.setBatchNo(row.getBatchNo());
        entry.setQuantity(quantity);
        entry.setReason(row.getWriteOffReason() == null ? "OTHER" : row.getWriteOffReason());
        entry.setReasonCategory(row.getReasonCategory());
        entry.setResponsibleParty(row.getResponsibleParty());
        entry.setClaimNo(row.getClaimNo());
        Long claim = row.getClaimAmountCents();
        if (claim == null && row.getResponsibleParty() != null
                && !PARTY_UNDETERMINED.equals(row.getResponsibleParty())
                && !"NONE".equals(row.getResponsibleParty())) {
            claim = costCents;
        }
        entry.setClaimAmountCents(claim);
        entry.setCostCents((int) Math.min(costCents, Integer.MAX_VALUE));
        entry.setOperatorId(row.getSubmitterId());
        entry.setCreatedAt(Instant.now());
        entry = writeOffRepository.save(entry);
        if (PARTY_UNDETERMINED.equals(row.getResponsibleParty()) && opsExceptionService != null) {
            opsExceptionService.report("WRITE_OFF_UNDETERMINED", "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, null, row.getSubmitterId()),
                    row.getDocNo() + ":" + row.getSkuId(),
                    "仓库报损责任方待认定",
                    "docNo=" + row.getDocNo() + " warehouse=" + row.getWarehouseId()
                            + " sku=" + row.getSkuId() + " quantity=" + quantity
                            + " costCents=" + costCents + "，请认定责任方后追偿或确认无责任方");
        }
        return entry;
    }

    /** 审批盘亏调整单：全部节点通过后才扣库存并写报损台账；驳回不动库存。多节点未走完保持 PENDING。 */
    private List<InventoryAdjustmentDto> reviewLoss(Long operatorId, String docNo,
                                                    List<InventoryAdjustment> rows,
                                                    boolean approve, String remark,
                                                    boolean selfReviewConfirmed) {
        String trimmedRemark = trimToNull(remark);
        Instant now = Instant.now();
        if (!approve) {
            approvalWorkflowService.completeRejected(operatorId, LOSS_BIZ_TYPE, docNo, trimmedRemark,
                    selfReviewConfirmed);
            requireInstanceRejected(LOSS_BIZ_TYPE, docNo);
            for (InventoryAdjustment row : rows) {
                int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_REJECTED,
                        operatorId, trimmedRemark, row.getBatchNo(), now);
                if (updated == 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "库存盘亏调整单状态已变化，请刷新后重试：" + docNo);
                }
                row.setStatus(STATUS_REJECTED);
                row.setApproverId(operatorId);
                row.setApprovalRemark(trimmedRemark);
                row.setFinishedAt(now);
            }
            if (auditService != null) {
                auditService.appendLog(operatorId, "INVENTORY_LOSS_REJECT", LOSS_BIZ_TYPE, docNo,
                        "驳回；行数=" + rows.size()
                                + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
            }
            log.info("inventory loss rejected docNo={} operator={}", docNo, operatorId);
            return rows.stream().map(this::toDto).toList();
        }
        approvalWorkflowService.completeApproved(operatorId, LOSS_BIZ_TYPE, docNo, trimmedRemark,
                selfReviewConfirmed);
        if (!approvalWorkflowService.isInstanceApproved(LOSS_BIZ_TYPE, docNo)) {
            log.info("inventory loss still pending multi-node approval docNo={}", docNo);
            return rows.stream().map(this::toDto).toList();
        }
        String dev = rows.get(0).getDeviceId();
        inventoryLotService.withDeviceLotLock(dev, () -> {
            for (InventoryAdjustment row : rows) {
                if (!STATUS_PENDING.equals(row.getStatus())) {
                    continue;
                }
                int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_APPROVED,
                        operatorId, trimmedRemark, row.getBatchNo(), now);
                if (updated == 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "库存盘亏调整单状态已变化，请刷新后重试：" + docNo);
                }
                row.setStatus(STATUS_APPROVED);
                row.setApproverId(operatorId);
                row.setApprovalRemark(trimmedRemark);
                row.setFinishedAt(now);
                applyLossRow(row);
            }
            return null;
        });
        if (auditService != null) {
            auditService.appendLog(operatorId, "INVENTORY_LOSS_APPROVE", LOSS_BIZ_TYPE, docNo,
                    "通过并落账；" + rows.stream()
                            .map(r -> r.getDeviceId() + "/" + r.getSkuId() + " " + r.getDelta()
                                    + " 责任方=" + r.getResponsibleParty())
                            .collect(Collectors.joining("；"))
                            + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
        }
        log.info("inventory loss approved docNo={} operator={} lines={}", docNo, operatorId, rows.size());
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
        // 仓库侧报损单无 deviceId：过仓库数据范围闸（2026-12-25 审查补齐，此前仅靠
        // 控制器权限码，有补货列表权限的范围账号可按单号横向查看任意仓报损单）。
        if (rows.get(0).getWarehouseId() == null || rows.get(0).getWarehouseId().isBlank()) {
            merchantScopeService.requireDeviceAccess(operatorId, rows.get(0).getDeviceId());
        } else {
            merchantScopeService.requireWarehouseAccess(operatorId, rows.get(0).getWarehouseId());
        }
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

    /**
     * C9 效期核实放行：已审批盘盈单的 BLOCKED 待核批次，录入实际生产/到期日后放行可售。
     * 已过期/临界效期拒绝放行（走报损）；重复放行 409。
     */
    @Transactional
    public List<InventoryAdjustmentDto> verifyGainExpiry(Long operatorId, String docNo,
                                                         LocalDate productionDate, LocalDate expiryDate) {
        if (docNo == null || docNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整单号必填");
        }
        String id = docNo.trim();
        List<InventoryAdjustment> rows = adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "库存调整单不存在：" + id);
        }
        merchantScopeService.requireDeviceAccess(operatorId, rows.get(0).getDeviceId());
        boolean anyVerified = false;
        for (InventoryAdjustment row : rows) {
            if (row.getDelta() <= 0 || !STATUS_APPROVED.equals(row.getStatus())
                    || row.getBatchNo() == null || row.getExpiryVerifiedAt() != null) {
                continue;
            }
            inventoryLotService.verifyBlockedLotExpiry(row.getDeviceId(), row.getSkuId(),
                    row.getBatchNo(), productionDate, expiryDate, operatorId, id);
            row.setProductionDate(productionDate);
            row.setExpiryDate(expiryDate);
            row.setExpiryVerifiedAt(Instant.now());
            anyVerified = true;
            adjustmentRepository.updateById(row); 
            if (auditService != null) {
                auditService.appendLog(operatorId, "INVENTORY_GAIN_EXPIRY_VERIFIED", BIZ_TYPE, id,
                        row.getDeviceId() + "/" + row.getSkuId() + " batch=" + row.getBatchNo()
                                + " production=" + productionDate + " expiry=" + expiryDate);
            }
        }
        if (!anyVerified) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该调整单无待核盘盈批次（未审批/已放行/非盘盈）：" + id);
        }
        return rows.stream().map(this::toDto).toList(); 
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
                row.getFinishedAt(),
                row.getResponsibleParty(),
                row.getProductionDate(),
                row.getExpiryDate(),
                row.getExpiryVerifiedAt(),
                row.getWarehouseId(),
                row.getBinId());
    }

    /**
     * 驳回后复核审批实例真已 REJECTED（2026-12-25 审查）：completeRejected 对无
     * PENDING 实例静默返回，若不复核就把调整单置 REJECTED，台账与审批实例分叉
     * （实例仍 PENDING/APPROVED 时单据已终态）。不符抛 409 整事务回滚。
     */
    private void requireInstanceRejected(String bizType, String docNo) {
        String status = approvalWorkflowService.instanceStatus(bizType, docNo).orElse(null);
        if (!"REJECTED".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例状态为 " + status + "，与驳回动作不一致，调整单未终态：" + docNo);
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
