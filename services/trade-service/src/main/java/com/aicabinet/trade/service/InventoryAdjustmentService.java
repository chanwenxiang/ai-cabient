package com.aicabinet.trade.service;

import com.aicabinet.common.dto.InventoryAdjustmentDto;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.InventoryAdjustment;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.InventoryAdjustmentMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.IdempotencyKeys;
import com.aicabinet.trade.support.ScheduleZones;
import com.aicabinet.trade.util.BizIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.util.concurrent.ScheduledFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 库存调整单（盘盈 V589 / 盘亏分级审批 V600 / 阈值放宽与仓库报损同表 V637；
 * 第10轮批次1补齐此前只有调用方/领域/测试、服务层缺失的签名与实现）。
 *
 * <p>盘盈：小额（总成本≤¥200 且同提交人当日累计≤¥500、成本已知）免审自审留痕即时入账，
 * 其余落调整单审批；入账效期只用实物实际生产/到期日期，未知/已过期/临近禁售线入
 * BLOCKED 待核，禁止审批日+保质期伪造新鲜效期。</p>
 *
 * <p>盘亏/报损：责任方必填（可 UNDETERMINED 待认定并落异常卡）；按原因分级阈值
 * （放宽档单笔¥500/单日¥2000：盘亏/破损/带批次证据过期；严档¥200/¥500：
 * THEFT/OTHER/无批次证据过期）超限先落单审批、批准后才扣库存并写报损台账，
 * 阈值内即时落账。金额一律整数分。</p>
 */
@Service
public class InventoryAdjustmentService {

    public static final String BIZ_TYPE = "INVENTORY_ADJUSTMENT";
    public static final String LOSS_BIZ_TYPE = "INVENTORY_LOSS_ADJUSTMENT";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String SOURCE_MERCHANT_STOCKTAKE = "MERCHANT_STOCKTAKE";
    public static final String SOURCE_OPS_STOCKTAKE = "OPS_STOCKTAKE";
    public static final String SOURCE_ADMIN_INVENTORY = "ADMIN_INVENTORY";
    public static final String SOURCE_DEVICE_WRITE_OFF = "DEVICE_WRITE_OFF";
    public static final String SOURCE_WAREHOUSE_WRITE_OFF = "WAREHOUSE_WRITE_OFF";

    public static final String PARTY_MERCHANT = "MERCHANT";
    public static final String PARTY_SUPPLIER = "SUPPLIER";
    public static final String PARTY_LOGISTICS = "LOGISTICS";
    public static final String PARTY_NONE = "NONE";
    public static final String PARTY_UNDETERMINED = "UNDETERMINED";
    private static final Set<String> RESPONSIBLE_PARTIES = Set.of(
            PARTY_MERCHANT, PARTY_SUPPLIER, PARTY_LOGISTICS, PARTY_NONE, PARTY_UNDETERMINED);

    // V637 阈值配置键（与 SystemConfigService.INVENTORY_* 同值单源）与默认值（分）。
    public static final String KEY_LOSS_SINGLE_THRESHOLD_CENTS =
            "inventory.loss.single_threshold_cents";
    public static final String KEY_LOSS_DAILY_THRESHOLD_CENTS =
            "inventory.loss.daily_threshold_cents";
    public static final String KEY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS =
            "inventory.loss.strict_single_threshold_cents";
    public static final String KEY_LOSS_STRICT_DAILY_THRESHOLD_CENTS =
            "inventory.loss.strict_daily_threshold_cents";
    public static final String KEY_GAIN_AUTO_APPROVE_MAX_CENTS =
            "inventory.gain.auto_approve_max_cents";
    public static final String KEY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS =
            "inventory.gain.auto_approve_daily_max_cents";
    static final long LOSS_SINGLE_THRESHOLD_CENTS = 50_000L;
    static final long LOSS_DAILY_THRESHOLD_CENTS = 200_000L;
    static final long LOSS_STRICT_SINGLE_THRESHOLD_CENTS = 20_000L;
    static final long LOSS_STRICT_DAILY_THRESHOLD_CENTS = 50_000L;
    static final long GAIN_AUTO_APPROVE_MAX_CENTS = 20_000L;
    static final long GAIN_AUTO_APPROVE_DAILY_MAX_CENTS = 50_000L;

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

    /** 仓库报损审批通过后扣仓存；setter 注入避免与 WarehouseService 构造循环。 */
    private volatile WarehouseService warehouseService;
    private volatile SystemConfigService systemConfigService;

    @Autowired(required = false)
    public void setWarehouseService(WarehouseService warehouseService) {
        this.warehouseService = warehouseService;
    }

    @Autowired(required = false)
    public void setSystemConfigService(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    @Autowired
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

    /** 兼容旧构造（存量单测/调用方）；盘亏落账台账与日累计锁在该形态下不可用。 */
    public InventoryAdjustmentService(InventoryAdjustmentMapper adjustmentRepository,
                                      InventoryLotService inventoryLotService,
                                      ApprovalWorkflowService approvalWorkflowService,
                                      AdminAuditService auditService,
                                      SkuCatalogMapper skuCatalogRepository,
                                      MerchantScopeService merchantScopeService,
                                      DeviceSkuInventoryMapper inventoryRepository) {
        this(adjustmentRepository, inventoryLotService, approvalWorkflowService, auditService,
                skuCatalogRepository, merchantScopeService, inventoryRepository, null, null, null);
    }

    /** 责任方校验并归一（大写）：盘亏/报损必填，可填 UNDETERMINED 待认定，缺失/非法 400。 */
    public static String requireResponsibleParty(String responsibleParty) {
        String party = responsibleParty == null ? "" : responsibleParty.trim().toUpperCase();
        if (!RESPONSIBLE_PARTIES.contains(party)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "责任方必填且须为 MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED（待认定）");
        }
        return party;
    }

    /**
     * L-03：提交人必填。submitterId 为 null 时日累计锁键退化为共享的
     * {@code inventory:<kind>:daily:null:<date>}、日累计查询恒 0、审批发起人为空，
     * 免审/阈值口径整体失真——入口直接 400，不许落单。盘盈/盘亏/设备报损/
     * 仓库报损日锁（{@link #withDailyLossLock}）共用本校验；手工调库经
     * requestGains/requestLoss 间接受控（持平无差额的只读路径不落单，不拦）。
     */
    private static Long requireSubmitterId(Long submitterId) {
        if (submitterId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "提交人不能为空（submitterId 必填）");
        }
        return submitterId;
    }

    /**
     * 单行盘盈申请：countedQuantity=实盘/目标数，expectedQuantity 可空（非空时锁内必须与当前可售一致）；
     * productionDate/expiryDate=实物实际日期（可空=未录入，入账入 BLOCKED 待核）。
     */
    public record GainLine(String skuId, int countedQuantity, Integer expectedQuantity,
                           LocalDate productionDate, LocalDate expiryDate) {
        public GainLine(String skuId, int countedQuantity, Integer expectedQuantity) {
            this(skuId, countedQuantity, expectedQuantity, null, null);
        }
    }

    /** 单行盘亏申请：countedQuantity=实盘数，expectedQuantity=账面快照（锁内复核），batchNo=指定批次（可空=FEFO）。 */
    public record LossLine(String skuId, int countedQuantity, Integer expectedQuantity, String batchNo) {}

    /** 后台手工调库目标数量处理结果。 */
    public record ManualTargetResult(int quantityBefore, int quantityAfter,
                                     DeviceSkuInventory inventory, String pendingApprovalDocNo) {
        public boolean pendingApproval() {
            return pendingApprovalDocNo != null;
        }
    }

    public static ManualTargetResult applyManualTargetQuantity(
            String deviceId, String skuId, Integer targetQuantity, String source, Long operatorId,
            String refPrefix, InventoryAdjustmentService adjustmentService,
            InventoryLotService lotService, DeviceSkuInventoryMapper inventoryRepository) {
        return applyManualTargetQuantity(deviceId, skuId, targetQuantity, source, operatorId,
                refPrefix, adjustmentService, lotService, inventoryRepository, null);
    }

    /**
     * 后台手工调库「目标数量」统一收口：正向差额落盘盈单（小额免审即时入账）；
     * 负向差额带责任方时走盘亏分级审批/即时落账并写报损台账，未带责任方保持旧
     * pullOff 即时下架口径（存量调用方）；持平/未传数量只读现状。
     */
    public static ManualTargetResult applyManualTargetQuantity(
            String deviceId, String skuId, Integer targetQuantity, String source, Long operatorId,
            String refPrefix, InventoryAdjustmentService adjustmentService,
            InventoryLotService lotService, DeviceSkuInventoryMapper inventoryRepository,
            String responsibleParty) {
        return applyManualTargetQuantity(deviceId, skuId, targetQuantity, source, operatorId,
                refPrefix, adjustmentService, lotService, inventoryRepository, responsibleParty, null);
    }

    /**
     * 运营纠错调账（后台编辑库存）带原因版本：原因原文随调整单 reason 落库可追溯；
     * 缺省 reason=null 保持旧文案（存量调用方兼容）。
     */
    public static ManualTargetResult applyManualTargetQuantity(
            String deviceId, String skuId, Integer targetQuantity, String source, Long operatorId,
            String refPrefix, InventoryAdjustmentService adjustmentService,
            InventoryLotService lotService, DeviceSkuInventoryMapper inventoryRepository,
            String responsibleParty, String reasonText) {
        String dev = deviceId == null ? "" : deviceId.trim();
        String sku = skuId == null ? "" : skuId.trim();
        if (dev.isEmpty() || sku.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId/skuId 必填");
        }
        if (targetQuantity != null && targetQuantity < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标数量不能为负：" + sku);
        }
        DeviceSkuInventoryId id = new DeviceSkuInventoryId(dev, sku);
        DeviceSkuInventory inv = inventoryRepository.findById(id).orElse(null);
        int current = lotService.hasLotForSku(dev, sku)
                ? lotService.sellableQuantity(dev, sku)
                : (inv == null ? 0 : inv.getQuantity());
        if (targetQuantity == null || targetQuantity == current) {
            return new ManualTargetResult(current, current, inv, null);
        }
        String refId = refPrefix + dev + "-" + sku + "-" + BizIds.nextNumeric();
        String reasonNote = trimToNull(reasonText);
        if (targetQuantity > current) {
            int delta = targetQuantity - current;
            String reason = "运营纠错调账：台账 " + current + " → 目标 " + targetQuantity
                    + "（盘盈 +" + delta + "）"
                    + (reasonNote == null ? "" : "；原因：" + reasonNote);
            GainRequestResult gain = adjustmentService.requestGains(dev, source, operatorId,
                    reason, null, refId,
                    List.of(new GainLine(sku, targetQuantity, current)));
            DeviceSkuInventory latest = inventoryRepository.findById(id).orElse(inv);
            int afterQty = gain != null && gain.autoApproved()
                    ? lotService.sellableQuantity(dev, sku) : current;
            return new ManualTargetResult(current, afterQty, latest,
                    gain == null || gain.autoApproved() ? null : gain.docNo());
        }
        int delta = current - targetQuantity;
        // 第10轮批次3 下架治理旁路收口：未带责任方不再即时 pullOff 无声消失，
        // 默认 UNDETERMINED 走盘亏分级审批/报损台账（成本未知严档）。
        if (adjustmentService == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "手工调库负向差额须走盘亏治理（审批/台账通道未接线）：" + sku);
        }
        {
            String party = responsibleParty == null ? PARTY_UNDETERMINED : responsibleParty;
            LossRequestResult loss = adjustmentService.requestLoss(dev, source, operatorId,
                    "运营纠错调账盘亏：台账 " + current + " → 目标 " + targetQuantity
                            + (reasonNote == null ? "" : "；原因：" + reasonNote),
                    null, refId, party,
                    com.aicabinet.common.constants.WriteOffReasonCategory.SHRINKAGE,
                    null, null, "OTHER",
                    List.of(new LossLine(sku, targetQuantity, current, null)));
            DeviceSkuInventory after = inventoryRepository.findById(id).orElse(inv);
            int afterQty = loss.pendingApproval() ? current
                    : (after == null ? targetQuantity : after.getQuantity());
            return new ManualTargetResult(current, afterQty, after,
                    loss.pendingApproval() ? loss.docNo() : null);
        }
    } 

    /** 盘盈提交结果：autoApproved=true 表示小额免审已即时入账。 */
    public record GainRequestResult(String docNo, List<InventoryAdjustmentDto> lines,
                                    boolean autoApproved) {
        public GainRequestResult(String docNo, List<InventoryAdjustmentDto> lines) {
            this(docNo, lines, false);
        }
    }

    /** 盘亏提交结果：pendingApproval=true 时库存未动；即时落账时 appliedWriteOffs 为报损台账行。 */
    public record LossRequestResult(String docNo, List<InventoryAdjustmentDto> lines,
                                    boolean pendingApproval, long totalCostCents,
                                    List<InventoryWriteOff> appliedWriteOffs) {}

    @Transactional
    public GainRequestResult requestGains(String deviceId, String source, Long submitterId,
                                          String reason, String evidenceUrl, String refDocNo,
                                          List<GainLine> lines) {
        requireSubmitterId(submitterId);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId 必填");
        }
        if (lines == null || lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘盈调整明细不能为空");
        }
        Set<String> seen = new HashSet<>();
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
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
            if (line.productionDate() != null && line.productionDate().isAfter(today)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "实际生产日期不能在未来：" + sku);
            }
            if (line.productionDate() != null && line.expiryDate() != null
                    && !line.expiryDate().isAfter(line.productionDate())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "实际到期日期须晚于生产日期：" + sku);
            }
        }
        String dev = deviceId.trim();
        String docNo = "IA" + BizIds.nextNumeric();
        String trimmedReason = trimToNull(reason);
        String trimmedEvidence = trimToNull(evidenceUrl);
        List<String> skuIdsToLoad = lines.stream().map(l -> l.skuId().trim()).distinct().toList();
        List<SkuCatalog> loadedSkus = skuCatalogRepository.selectBatchIds(skuIdsToLoad);
        // 日累计防拆锁先于设备锁（与盘亏同序，避免锁序反转）；拿不到锁只放弃免审、走审批。
        DailyLock dailyLock = tryDailyLock("gain", submitterId);
        boolean dailyLocked = dailyLock.locked();
        try {
            GainRequestResult result = inventoryLotService.withDeviceLotLock(dev, () -> {
                java.util.Map<String, SkuCatalog> skuById = loadedSkus == null ? java.util.Map.of()
                        : loadedSkus.stream().collect(Collectors.toMap(
                                SkuCatalog::getSkuId, s -> s, (a, b) -> a));
                List<InventoryAdjustment> rows = new ArrayList<>();
                long totalCostCents = 0L;
                boolean costKnown = true;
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
                    Integer unitCost = sku == null ? null : sku.unitCostPerPieceCents();
                    // V644：总成本按每件采购价精确分摊（余数不丢），无采购价=未知不回退售价。
                    Long lineTotalCost = sku == null || sku.getPurchaseCostCents() == null
                            || sku.getPurchaseCostCents() <= 0 ? null
                            : com.aicabinet.trade.support.BatchCostAllocator.caseCostForPieces(
                                    sku.getPurchaseCostCents(), sku.getPackQty(), delta.delta());
                    if (lineTotalCost == null) {
                        costKnown = false;
                    } else {
                        totalCostCents += lineTotalCost;
                    }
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
                    row.setCostCents(unitCost);
                    row.setTotalCostCents(lineTotalCost);
                    row.setProductionDate(line.productionDate());
                    row.setExpiryDate(line.expiryDate());
                    row.setSubmitterId(submitterId);
                    row.setCreatedAt(Instant.now());
                    adjustmentRepository.insert(row);
                    rows.add(row);
                }
                boolean autoApproved = dailyLocked && costKnown
                        && totalCostCents <= configCents(KEY_GAIN_AUTO_APPROVE_MAX_CENTS,
                                GAIN_AUTO_APPROVE_MAX_CENTS)
                        && approvedGainDailyCents(submitterId) + totalCostCents
                                <= configCents(KEY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS,
                                        GAIN_AUTO_APPROVE_DAILY_MAX_CENTS);
                Instant now = Instant.now();
                if (autoApproved) {
                    for (InventoryAdjustment row : rows) {
                        String batchNo = gainBatchNo(docNo, row.getAdjustmentId());
                        int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(),
                                STATUS_APPROVED, submitterId, "小额盘盈免审自审留痕", batchNo, now);
                        if (updated == 0) {
                            throw new ResponseStatusException(HttpStatus.CONFLICT,
                                    "库存调整单状态已变化，请刷新后重试：" + docNo);
                        }
                        row.setBatchNo(batchNo);
                        row.setStatus(STATUS_APPROVED);
                        row.setApproverId(submitterId);
                        row.setApprovalRemark("小额盘盈免审自审留痕");
                        row.setFinishedAt(now);
                        applyGainLot(row, skuById.get(row.getSkuId()), submitterId);
                    }
                    if (auditService != null) {
                        auditService.appendLog(submitterId, "INVENTORY_ADJUST_AUTO_APPROVED",
                                BIZ_TYPE, docNo,
                                "小额盘盈免审自审留痕；总成本分=" + totalCostCents + "；明细="
                                        + rows.stream().map(r -> r.getSkuId() + " +" + r.getDelta())
                                                .collect(Collectors.joining("；")));
                    }
                    return new GainRequestResult(docNo,
                            rows.stream().map(this::toDto).toList(), true);
                }
                String title = "库存盘盈调整单 " + docNo + "（设备 " + dev + "，共 " + rows.size()
                        + " 项，盘盈 +" + rows.stream().mapToInt(InventoryAdjustment::getDelta).sum() + "）";
                approvalWorkflowService.startRequired(BIZ_TYPE, docNo, submitterId, title,
                        costKnown ? totalCostCents : null);
                if (auditService != null) {
                    String detail = "device=" + dev + "；明细=" + rows.stream()
                            .map(r -> r.getSkuId() + " " + r.getQuantityBefore() + "→"
                                    + r.getCountedQuantity() + "（+" + r.getDelta() + "）")
                            .collect(Collectors.joining("；"))
                            + (trimmedReason != null ? "；原因=" + trimmedReason : "")
                            + (trimmedEvidence != null ? "；凭证=有" : "；凭证=无")
                            + (refDocNo != null && !refDocNo.isBlank()
                                    ? "；关联单=" + refDocNo.trim() : "");
                    auditService.appendLog(submitterId, "INVENTORY_ADJUST_REQUEST",
                            BIZ_TYPE, docNo, detail);
                }
                return new GainRequestResult(docNo,
                        rows.stream().map(this::toDto).toList(), false);
            });
            log.info("inventory adjustment requested docNo={} device={} source={} autoApproved={}",
                    docNo, dev, source, result.autoApproved());
            return result;
        } finally {
            unlockDaily(dailyLock);
        }
    }

    /** 设备报损按数量入口：换算实盘数后走盘亏分级审批统一口径。 */
    @Transactional
    public LossRequestResult requestLossQuantity(String deviceId, String skuId, int quantity,
                                                 String batchNo, Long operatorId, String reason,
                                                 String responsibleParty, String reasonCategory,
                                                 String claimNo, Long claimAmountCents, String refId) {
        return requestLossQuantityInternal(deviceId, skuId, quantity, batchNo, operatorId,
                reason, responsibleParty, reasonCategory, claimNo, claimAmountCents, refId, null);
    }

    private LossRequestResult requestLossQuantityInternal(String deviceId, String skuId, int quantity,
                                                 String batchNo, Long operatorId, String reason,
                                                 String responsibleParty, String reasonCategory,
                                                 String claimNo, Long claimAmountCents, String refId,
                                                 String idempotencyKey) {
        requireSubmitterId(operatorId);
        String party = requireResponsibleParty(responsibleParty);
        if (quantity <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报损数量必须大于 0");
        }
        int current = inventoryLotService.hasLotForSku(deviceId, skuId)
                ? inventoryLotService.sellableQuantity(deviceId, skuId)
                : inventoryRepository.findById(new DeviceSkuInventoryId(deviceId, skuId))
                        .map(DeviceSkuInventory::getQuantity).orElse(0);
        if (quantity > current) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "报损数量超过当前可售库存：sku=" + skuId + " 当前=" + current + " 报损=" + quantity);
        }
        // V672 载荷指纹：柜/SKU/量/批次/原因码/说明（reason=原因码+说明）任一变化即异载荷。
        String payloadFingerprint = idempotencyKey == null ? null
                : IdempotencyKeys.fingerprint(deviceId.trim(), skuId.trim(),
                        String.valueOf(quantity), blankToNull(batchNo),
                        trimToNull(reasonCategory), trimToNull(reason));
        return requestLossInternal(deviceId, SOURCE_DEVICE_WRITE_OFF, operatorId,
                "设备报损 " + reason + " ×" + quantity, null, refId, party, reasonCategory,
                claimNo, claimAmountCents, reason,
                List.of(new LossLine(skuId, current - quantity, current, blankToNull(batchNo))),
                idempotencyKey, payloadFingerprint); 
    }

    /**
     * 商户自助报损/临期下架发起：仅本人商户柜机，原因限 DAMAGED/EXPIRED，
     * 责任方强制 UNDETERMINED 待运营认定（商户不得自选供应商/物流甩责），
     * 走既有盘亏分级审批/报损台账（超阈值待审批、库存未动）。
     */
    @Transactional
    public LossRequestResult requestLossQuantityMine(Long userId, String deviceId, String skuId,
                                                     int quantity, String batchNo,
                                                     String reasonCode, String note) {
        return requestLossQuantityMine(userId, deviceId, skuId, quantity, batchNo,
                reasonCode, note, null);
    }

    /**
     * @param idempotencyKey 客户端幂等键（低危：此前无键双击即两单二次扣库存）；
     *                       同提交人同键回放原单。无键旧客户端走短窗同载荷防重。
     */
    @Transactional
    public LossRequestResult requestLossQuantityMine(Long userId, String deviceId, String skuId,
                                                     int quantity, String batchNo,
                                                     String reasonCode, String note,
                                                     String idempotencyKey) {
        requireSubmitterId(userId);
        String dev = deviceId == null ? "" : deviceId.trim();
        String sku = skuId == null ? "" : skuId.trim();
        if (dev.isEmpty() || sku.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId/skuId 必填");
        }
        if (merchantScopeService == null || !merchantScopeService.isDeviceInMerchantScope(userId, dev)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该柜机");
        }
        String code = reasonCode == null ? "" : reasonCode.trim().toUpperCase();
        if (!com.aicabinet.common.constants.WriteOffReasonCategory.DAMAGED.equals(code)
                && !com.aicabinet.common.constants.WriteOffReasonCategory.EXPIRED.equals(code)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "商户报损原因仅支持 DAMAGED（破损）/EXPIRED（过期临期）");
        }
        String key = IdempotencyKeys.normalize(idempotencyKey);
        String reason = code + (note == null || note.isBlank() ? "" : " " + note.trim());
        String payloadFingerprint = key == null ? null : IdempotencyKeys.fingerprint(
                dev, sku, String.valueOf(quantity), blankToNull(batchNo), code, reason);
        // 幂等回放预检（库存已被首单扣减时第二下不得先撞「超过可售库存」409）；
        // 并发双提的最终判定在 requestLoss 日锁+柜锁内复检。
        LossRequestResult replay = replayMerchantWriteOff(userId, dev, sku, quantity, code, key,
                payloadFingerprint, blankToNull(batchNo), reason);
        if (replay != null) {
            return replay;
        }
        String refId = "MWO-" + dev + "-" + sku + "-" + BizIds.nextNumeric(); 
        if (reason.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报损说明最多 200 字");
        }
        return requestLossQuantityInternal(dev, sku, quantity, batchNo, userId, reason,
                PARTY_UNDETERMINED, code, null, null, refId, key);
    }

    /**
     * 商户报损幂等回放：有键按 (提交人,键)+V672 载荷指纹（柜/SKU/量/批次/
     * 原因码/说明任一变化 409；V671 存量带键行指纹为 null 时回落字段比对），
     * 无键按 120 秒内同载荷短窗防重。
     */
    private LossRequestResult replayMerchantWriteOff(Long userId, String dev, String sku,
                                                     int quantity, String code, String key,
                                                     String payloadFingerprint, String batchNo,
                                                     String reason) {
        List<InventoryAdjustment> existing;
        if (key != null) {
            existing = adjustmentRepository.findBySubmitterIdAndIdempotencyKey(userId, key);
            if (!existing.isEmpty()) {
                boolean samePayload = existing.stream().allMatch(row -> {
                    if (row.getPayloadFingerprint() != null) {
                        return row.getPayloadFingerprint().equals(payloadFingerprint);
                    }
                    // V671 存量行无指纹：按落行字段比对（含批次/原因码/说明），
                    // row.reason 为「设备报损 <原因码+说明> ×<量>」落行形态。
                    return dev.equals(row.getDeviceId()) && sku.equals(row.getSkuId())
                            && row.getDelta() == -quantity
                            && code.equals(row.getWriteOffReason())
                            && java.util.Objects.equals(batchNo, row.getBatchNo())
                            && (reason.equals(row.getReason())
                                    || ("设备报损 " + reason + " ×" + quantity)
                                            .equals(row.getReason()));
                });
                if (!samePayload) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "idempotencyKey 已用于不同报损内容，请更换后重新提交");
                }
                return toReplayResult(existing);
            }
            return null;
        } 
        return adjustmentRepository.findRecentLossBySubmitterDeviceSku(userId, dev, sku,
                        -quantity, code, Instant.now().minusSeconds(120))
                .map(row -> toReplayResult(
                        adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(row.getDocNo())))
                .orElse(null);
    }

    private LossRequestResult toReplayResult(List<InventoryAdjustment> rows) {
        long total = rows.stream()
                .mapToLong(row -> row.getTotalCostCents() == null ? 0L : row.getTotalCostCents())
                .sum();
        boolean pending = rows.stream().anyMatch(row -> STATUS_PENDING.equals(row.getStatus()));
        return new LossRequestResult(rows.get(0).getDocNo(),
                rows.stream().map(this::toDto).toList(), pending, total, List.of());
    }

    @Transactional
    public LossRequestResult requestLoss(String deviceId, String source, Long submitterId,
                                         String reason, String evidenceUrl, String refDocNo,
                                         String responsibleParty, String reasonCategory,
                                         String claimNo, Long claimAmountCents, String writeOffReason,
                                         List<LossLine> lines) {
        return requestLossInternal(deviceId, source, submitterId, reason, evidenceUrl, refDocNo,
                responsibleParty, reasonCategory, claimNo, claimAmountCents, writeOffReason,
                lines, null, null); 
    }

    private LossRequestResult requestLossInternal(String deviceId, String source, Long submitterId,
                                         String reason, String evidenceUrl, String refDocNo,
                                         String responsibleParty, String reasonCategory,
                                         String claimNo, Long claimAmountCents, String writeOffReason,
                                         List<LossLine> lines, String idempotencyKey,
                                         String payloadFingerprint) { 
        requireSubmitterId(submitterId);
        String party = requireResponsibleParty(responsibleParty);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId 必填");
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
                        "实盘数量不能为负：" + line.skuId().trim());
            }
        }
        String dev = deviceId.trim();
        String docNo = "IL" + BizIds.nextNumeric();
        String trimmedReason = trimToNull(reason);
        String category = trimToNull(reasonCategory);
        String reasonCode = trimToNull(writeOffReason) == null
                ? "OTHER" : writeOffReason.trim().toUpperCase();
        List<String> skuIds = lines.stream().map(l -> l.skuId().trim()).distinct().toList();
        List<SkuCatalog> loadedSkus = skuCatalogRepository.selectBatchIds(skuIds);
        DailyLock dailyLock = tryDailyLock("loss", submitterId);
        if (distributedLockService != null && !dailyLock.locked()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "盘亏处理中，请稍后重试");
        }
        try {
            return inventoryLotService.withDeviceLotLock(dev, () -> {
                // 商户报损幂等复检：日锁+柜锁串行后，第二笔必见首单并回放，
                // 不二次扣库存（预检在入口，竞态在此收口；唯一索引 V671 兜底）。
                if (refDocNo != null && refDocNo.startsWith("MWO-") && lines.size() == 1
                        && lines.get(0).expectedQuantity() != null) {
                    LossLine only = lines.get(0);
                    int quantity = only.expectedQuantity() - only.countedQuantity();
                    LossRequestResult replay = replayMerchantWriteOff(submitterId, dev,
                            only.skuId().trim(), quantity, category, idempotencyKey,
                            payloadFingerprint, blankToNull(only.batchNo()), trimmedReason); 
                    if (replay != null) {
                        return replay;
                    }
                }
                java.util.Map<String, SkuCatalog> skuById = loadedSkus == null ? java.util.Map.of()
                        : loadedSkus.stream().collect(Collectors.toMap(
                                SkuCatalog::getSkuId, s -> s, (a, b) -> a));
                List<InventoryAdjustment> rows = new ArrayList<>();
                long totalCostCents = 0L;
                boolean costKnown = true;
                for (LossLine line : lines) {
                    String skuId = line.skuId().trim();
                    adjustmentRepository.findPendingByDeviceIdAndSkuId(dev, skuId).ifPresent(existing -> {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "商品 " + skuId + " 已有待审批的库存调整单（单号 "
                                        + existing.getDocNo() + "），请先完成审批");
                    });
                    InventoryLotService.StocktakeDelta delta = inventoryLotService.inspectStocktake(
                            dev, skuId, line.countedQuantity(), line.expectedQuantity());
                    if (delta.delta() >= 0) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "台账已变化：商品 " + skuId + " 当前可售 " + delta.current()
                                        + "，实盘 " + line.countedQuantity() + " 不构成盘亏，请刷新后重新提交");
                    }
                    // 指定批次报损：批次量不足整单拒绝，不许成本按指定批次估值、
                    // 落账却 FEFO 扣别的批次（applyLossRow 按批扣减，见 stocktakeAdjustBatch）。
                    if (line.batchNo() != null && !line.batchNo().isBlank()
                            && inventoryLotService.batchQuantity(dev, skuId, line.batchNo().trim())
                                    < -delta.delta()) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "指定批次库存不足：商品 " + skuId + " 批次 " + line.batchNo().trim()
                                        + " 在柜量小于盘亏量 " + (-delta.delta())
                                        + "，请核对批次后重新提交");
                    }
                    SkuCatalog sku = skuById.get(skuId);
                    // 第10轮批次3：批次实际成本优先（柜机批次剩余成本精确分摊），
                    // 缺席回落目录采购价精确分摊；皆无=未知（null），禁止回退售价/记 0。
                    Long lineTotalCost = inventoryLotService.resolveDeviceBatchCostCents(
                            dev, skuId, blankToNull(line.batchNo()), -delta.delta());
                    Integer unitCost = sku == null ? null : sku.unitCostPerPieceCents();
                    if (lineTotalCost == null) {
                        costKnown = false;
                    } else {
                        totalCostCents += lineTotalCost;
                    }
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
                    row.setEvidenceUrl(trimToNull(evidenceUrl));
                    row.setCostCents(unitCost);
                    row.setTotalCostCents(lineTotalCost);
                    row.setBatchNo(blankToNull(line.batchNo()));
                    row.setResponsibleParty(party);
                    row.setReasonCategory(category);
                    row.setWriteOffReason(reasonCode);
                    row.setClaimNo(blankToNull(claimNo));
                    row.setClaimAmountCents(claimAmountCents);
                    row.setSubmitterId(submitterId);
                    row.setIdempotencyKey(idempotencyKey);
                    row.setPayloadFingerprint(payloadFingerprint); 
                    row.setCreatedAt(Instant.now());
                    rows.add(row);
                }
                long dailyBefore = dailyLossCostCents(submitterId, Instant.now());
                boolean hasBatchEvidence = lines.stream()
                        .allMatch(l -> l.batchNo() != null && !l.batchNo().isBlank());
                // 成本未知走严档且必审批：已知部分按严档阈值判，未知部分价值不可估，
                // 不得以已知小额免审放行整单。审批金额未知传 null，引擎按最严走。
                if (!costKnown || lossNeedsApproval(totalCostCents, dailyBefore, reasonCode, category,
                        hasBatchEvidence && costKnown)) {
                    rows.forEach(adjustmentRepository::insert);
                    String title = "库存盘亏调整单 " + docNo + "（设备 " + dev + "，共 " + rows.size()
                            + " 项，成本 " + (costKnown ? totalCostCents + " 分" : "未知（严档审批）")
                            + "，责任方 " + party + "）";
                    approvalWorkflowService.startRequired(LOSS_BIZ_TYPE, docNo, submitterId,
                            title, costKnown ? totalCostCents : null);
                    if (auditService != null) {
                        auditService.appendLog(submitterId, "INVENTORY_LOSS_REQUEST",
                                LOSS_BIZ_TYPE, docNo,
                                "device=" + dev + "；成本分=" + totalCostCents
                                        + "；单日累计前分=" + dailyBefore + "；责任方=" + party
                                        + "；超阈值待审批");
                    }
                    return new LossRequestResult(docNo,
                            rows.stream().map(this::toDto).toList(), true, totalCostCents, List.of());
                }
                // H-06：阈值内即时落账也必须落 inventory_adjustment 台账行（先 PENDING
                // 落库再条件占位 APPROVED，与盘盈免审同口径）——此前只扣库存写报损台账，
                // 回传的 docNo 用 getByDocNo 查不到，调整单台账整段缺失。
                rows.forEach(adjustmentRepository::insert);
                Instant appliedAt = Instant.now();
                List<InventoryWriteOff> applied = new ArrayList<>();
                for (InventoryAdjustment row : rows) {
                    int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(),
                            STATUS_APPROVED, submitterId, "阈值内即时落账留痕",
                            row.getBatchNo(), appliedAt);
                    if (updated == 0) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "库存调整单状态已变化，请刷新后重试：" + docNo);
                    }
                    row.setStatus(STATUS_APPROVED);
                    row.setApproverId(submitterId);
                    row.setApprovalRemark("阈值内即时落账留痕");
                    row.setFinishedAt(appliedAt);
                    applied.add(applyLossRow(row, docNo));
                }
                if (auditService != null) {
                    auditService.appendLog(submitterId, "INVENTORY_LOSS_APPLIED",
                            LOSS_BIZ_TYPE, docNo,
                            "device=" + dev + "；成本分=" + totalCostCents + "；责任方=" + party
                                    + "；阈值内即时落账");
                }
                return new LossRequestResult(docNo,
                        rows.stream().map(this::toDto).toList(), false, totalCostCents, applied);
            });
        } finally {
            unlockDaily(dailyLock);
        }
    }

    /**
     * 仓库报损日累计临界区（与设备盘亏同一把日锁）：仓库侧此前只读 dailyLossCostCents
     * 不持锁，并发拆单可双双读到旧累计绕单日阈值。锁带心跳并延后到事务完成才释放，
     * 下一笔读到的必是已提交累计。
     */
    public <T> T withDailyLossLock(Long operatorId, Supplier<T> action) {
        requireSubmitterId(operatorId);
        DailyLock dailyLock = tryDailyLock("loss", operatorId);
        if (distributedLockService != null && !dailyLock.locked()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "盘亏处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            unlockDaily(dailyLock);
        }
    }

    /** 某操作人当日盘亏/报损累计成本（分）= 已落账报损台账 + 待审批盘亏单。 */
    public long dailyLossCostCents(Long operatorId, Instant now) {
        if (operatorId == null) {
            return 0L;
        }
        Instant[] window = dayWindow(now == null ? Instant.now() : now);
        long applied = writeOffRepository == null ? 0L
                : writeOffRepository.sumCostCentsByOperatorBetween(operatorId, window[0], window[1]);
        long pending = adjustmentRepository.sumPendingLossCostCents(operatorId, window[0], window[1]);
        return applied + pending;
    }

    /** 仓库报损是否超分级阈值须审批（与设备侧同口径）。 */
    public boolean warehouseLossNeedsApproval(long totalCostCents, long dailyBeforeCents,
                                              String reason, String category, String batchNo) {
        return warehouseLossNeedsApproval(totalCostCents, dailyBeforeCents, reason, category,
                batchNo, true);
    }

    /** 成本未知（costKnown=false）走严档且必审批，与设备侧同口径。 */
    public boolean warehouseLossNeedsApproval(long totalCostCents, long dailyBeforeCents,
                                              String reason, String category, String batchNo,
                                              boolean costKnown) {
        return !costKnown || lossNeedsApproval(totalCostCents, dailyBeforeCents, reason, category,
                costKnown && batchNo != null && !batchNo.isBlank());
    }

    private boolean lossNeedsApproval(long totalCostCents, long dailyBeforeCents, String reason,
                                      String category, boolean hasBatchEvidence) {
        boolean strict = isStrictLossTier(reason, category, hasBatchEvidence);
        long single = strict
                ? configCents(KEY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS,
                        LOSS_STRICT_SINGLE_THRESHOLD_CENTS)
                : configCents(KEY_LOSS_SINGLE_THRESHOLD_CENTS, LOSS_SINGLE_THRESHOLD_CENTS);
        long daily = strict
                ? configCents(KEY_LOSS_STRICT_DAILY_THRESHOLD_CENTS,
                        LOSS_STRICT_DAILY_THRESHOLD_CENTS)
                : configCents(KEY_LOSS_DAILY_THRESHOLD_CENTS, LOSS_DAILY_THRESHOLD_CENTS);
        return totalCostCents > single || dailyBeforeCents + totalCostCents > daily;
    }

    private static boolean isStrictLossTier(String reason, String category, boolean hasBatchEvidence) {
        String code = reason == null ? "" : reason.trim().toUpperCase();
        String cat = category == null ? "" : category.trim().toUpperCase();
        if ("THEFT".equals(code)) {
            return true;
        }
        if ("EXPIRED".equals(code)) {
            return !hasBatchEvidence;
        }
        if ("OTHER".equals(code)) {
            // 盘点盘亏（SHRINKAGE）属放宽档；无分类的 OTHER 报损维持严档
            return !"SHRINKAGE".equals(cat);
        }
        if ("DAMAGED".equals(code)) {
            // 破损属放宽档（单笔¥500/单日¥2000）
            return false;
        }
        // 未知/拼错原因码默认严档：此前默认放宽，任意新码/脏码自动享受放宽阈值
        return true;
    }

    @Transactional
    public List<InventoryAdjustmentDto> review(Long operatorId, String docNo, boolean approve,
                                               String remark) {
        return review(operatorId, docNo, approve, remark, false);
    }

    @Transactional
    public List<InventoryAdjustmentDto> review(Long operatorId, String docNo, boolean approve,
                                               String remark, boolean selfReviewConfirmed) {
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
        boolean loss = rows.stream().anyMatch(r -> r.getDelta() < 0 || r.getWarehouseId() != null);
        String bizType = loss ? LOSS_BIZ_TYPE : BIZ_TYPE;
        String dev = rows.get(0).getDeviceId();
        // 仓库报损单 deviceId 为空：只查设备范围等于无范围闸，范围账号可审全平台任意仓单
        requireRowScope(operatorId, rows);
        String trimmedRemark = trimToNull(remark);
        Instant now = Instant.now();
        if (!approve) {
            if (trimmedRemark == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "驳回原因不能为空");
            }
            approvalWorkflowService.completeRejected(operatorId, bizType, id, trimmedRemark,
                    selfReviewConfirmed);
            // completeRejected 无 PENDING 实例时静默 no-op（实例已 APPROVED/已终态）：
            // 不验实例真驳回就标调整单 REJECTED，会与已批准实例分叉（库存按批准口径、
            // 台账按驳回口径）。实例未真驳回整笔 409 回滚，调整单保持 PENDING。
            String instanceStatus = approvalWorkflowService.instanceStatus(bizType, id)
                    .orElse(null);
            if (!STATUS_REJECTED.equals(instanceStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例未驳回（当前状态 " + (instanceStatus == null ? "无实例" : instanceStatus)
                                + "），库存调整单不得先行驳回：" + id);
            }
            for (InventoryAdjustment row : rows) {
                int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(),
                        STATUS_REJECTED, operatorId, trimmedRemark, null, now);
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
                auditService.appendLog(operatorId, "INVENTORY_ADJUST_REJECT", bizType, id,
                        "驳回；行数=" + rows.size() + "；备注=" + trimmedRemark);
            }
            return rows.stream().map(this::toDto).toList();
        }
        if (loss && rows.stream().anyMatch(r -> r.getWarehouseId() != null)
                && warehouseService == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "仓库报损审批通道未接线，无法过账：" + id);
        }
        approvalWorkflowService.completeApproved(operatorId, bizType, id,
                trimmedRemark == null ? "同意" : trimmedRemark, selfReviewConfirmed);
        if (!approvalWorkflowService.isInstanceApproved(bizType, id)) {
            String instanceStatus = approvalWorkflowService.instanceStatus(bizType, id)
                    .orElse(null);
            if (!STATUS_PENDING.equals(instanceStatus)) {
                // 实例已驳回/取消/不存在却来批准：completeApproved 同样静默 no-op，
                // 不得把调整单留成永远 PENDING 的孤儿单，整笔 409 说清状态。
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例未批准（当前状态 " + (instanceStatus == null ? "无实例" : instanceStatus)
                                + "），库存调整单不可批准落账：" + id);
            }
            log.info("inventory adjustment still pending multi-node approval docNo={}", id);
            return rows.stream().map(this::toDto).toList();
        }
        if (loss) {
            applyApprovedLoss(rows, id, operatorId, trimmedRemark, now);
        } else {
            applyApprovedGain(rows, id, dev, operatorId, trimmedRemark, now);
        }
        if (auditService != null) {
            auditService.appendLog(operatorId, "INVENTORY_ADJUST_APPROVE", bizType, id,
                    "通过；" + rows.stream()
                            .map(r -> (r.getDeviceId() != null ? r.getDeviceId() : r.getWarehouseId())
                                    + "/" + r.getSkuId() + " "
                                    + (r.getDelta() > 0 ? "+" : "") + r.getDelta())
                            .collect(Collectors.joining("；"))
                            + (trimmedRemark != null ? "；备注=" + trimmedRemark : ""));
        }
        log.info("inventory adjustment approved docNo={} operator={} lines={}",
                id, operatorId, rows.size());
        return rows.stream().map(this::toDto).toList();
    }

    private void applyApprovedGain(List<InventoryAdjustment> rows, String docNo, String dev,
                                   Long operatorId, String remark, Instant now) {
        List<String> skuIds = rows.stream().map(InventoryAdjustment::getSkuId).distinct().toList();
        List<SkuCatalog> reviewSkus = skuCatalogRepository.selectBatchIds(skuIds);
        java.util.Map<String, SkuCatalog> skuById = reviewSkus == null ? java.util.Map.of()
                : reviewSkus.stream().collect(Collectors.toMap(
                        SkuCatalog::getSkuId, s -> s, (a, b) -> a));
        inventoryLotService.withDeviceLotLock(dev, () -> {
            Set<String> inventorySkuIds = inventoryRepository.findByIdDeviceId(dev).stream()
                    .map(DeviceSkuInventory::getSkuId)
                    .collect(Collectors.toSet());
            for (InventoryAdjustment row : rows) {
                if (requiresExistingInventoryRow(row) && !inventorySkuIds.contains(row.getSkuId())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "商品 " + row.getSkuId() + " 已从柜机下架，盘盈单 " + docNo
                                    + " 不可通过，请驳回后重新盘点");
                }
                String batchNo = gainBatchNo(docNo, row.getAdjustmentId());
                int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(),
                        STATUS_APPROVED, operatorId, remark, batchNo, now);
                if (updated == 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "库存调整单状态已变化，请刷新后重试：" + docNo);
                }
                row.setBatchNo(batchNo);
                row.setStatus(STATUS_APPROVED);
                row.setApproverId(operatorId);
                row.setApprovalRemark(remark);
                row.setFinishedAt(now);
                applyGainLot(row, skuById.get(row.getSkuId()), operatorId);
            }
            return null;
        });
    }

    /**
     * 盘盈入账：实际效期可售才入可售批次，否则 BLOCKED 待核（不伪造效期）。
     * 同步落 expiry_pending_verify 显式标记，供后台待核效期列表/商户结果区分
     * 「小额免审已可售」「待核保质期」，不再靠批次状态逐条反推。
     */
    private boolean applyGainLot(InventoryAdjustment row, SkuCatalog sku, Long operatorId) {
        // 三元混 null/int 会按数值提升拆箱 Integer ⇒ costCents 为 null 时 NPE；显式分支保持 null=未知语义
        Integer gainCostCents = null;
        if (row.getTotalCostCents() != null) {
            gainCostCents = (int) Math.min(row.getTotalCostCents(), Integer.MAX_VALUE);
        } else if (row.getCostCents() != null) {
            gainCostCents = row.getCostCents() * row.getDelta();
        }
        InventoryLotService.LotMovementRef ref = new InventoryLotService.LotMovementRef(
                BIZ_TYPE, row.getDocNo(), operatorId);
        boolean sellable = isGainExpirySellable(row, sku);
        if (sellable) {
            inventoryLotService.addRestock(row.getDeviceId(), row.getSkuId(),
                    new InventoryLotService.RestockCommand(row.getBatchNo(), row.getProductionDate(),
                            row.getExpiryDate(), row.getDelta(), ref, gainCostCents));
        } else {
            inventoryLotService.addBlockedGainLot(row.getDeviceId(), row.getSkuId(), row.getBatchNo(),
                    row.getProductionDate(), row.getExpiryDate(), row.getDelta(), ref, gainCostCents);
        }
        boolean blocked = !sellable;
        row.setExpiryPendingVerify(blocked);
        if (row.getAdjustmentId() != null) {
            adjustmentRepository.markExpiryPendingVerify(row.getAdjustmentId(), blocked);
        }
        return blocked;
    }

    private static boolean isGainExpirySellable(InventoryAdjustment row, SkuCatalog sku) {
        if (row.getExpiryDate() == null) {
            return false;
        }
        int blockDays = sku == null ? 0 : sku.getBlockSaleDaysBeforeExpiry();
        LocalDate minExpiry = LocalDate.now(ScheduleZones.ZONE).plusDays(blockDays);
        return row.getExpiryDate().isAfter(minExpiry);
    }

    private void applyApprovedLoss(List<InventoryAdjustment> rows, String docNo, Long operatorId,
                                   String remark, Instant now) {
        for (InventoryAdjustment row : rows) {
            int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_APPROVED,
                    operatorId, remark, row.getBatchNo(), now);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "库存调整单状态已变化，请刷新后重试：" + docNo);
            }
            row.setStatus(STATUS_APPROVED);
            row.setApproverId(operatorId);
            row.setApprovalRemark(remark);
            row.setFinishedAt(now);
            if (row.getWarehouseId() != null) {
                warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                        row.getWarehouseId(),
                        new WarehouseService.LotSpec(row.getSkuId(), row.getBatchNo(), null, null),
                        row.getDelta(), row.getBinId(), row.getSubmitterId(),
                        "WRITE_OFF", docNo));
                saveWriteOffLedger(row, docNo);
            } else {
                applyLossRow(row, docNo);
            }
        }
    }

    /**
     * 盘亏落账：指定批次只扣该批次、未指定 FEFO 扣减到实盘数 + 报损台账 + 待认定异常卡。
     * 此前忽略指定批次恒走 FEFO，成本按指定批次估值而库存扣最早效期批次，成本失真。
     */
    private InventoryWriteOff applyLossRow(InventoryAdjustment row, String docNo) {
        if (row.getBatchNo() != null && !row.getBatchNo().isBlank()) {
            inventoryLotService.stocktakeAdjustBatch(row.getDeviceId(), row.getSkuId(),
                    row.getBatchNo(), Math.abs(row.getDelta()), row.getCountedQuantity(),
                    row.getSubmitterId(), docNo, row.getQuantityBefore());
        } else {
            inventoryLotService.stocktakeAdjust(row.getDeviceId(), row.getSkuId(),
                    row.getCountedQuantity(), row.getSubmitterId(), docNo, row.getQuantityBefore());
        }
        return saveWriteOffLedger(row, docNo);
    }

    private InventoryWriteOff saveWriteOffLedger(InventoryAdjustment row, String docNo) {
        // CONCURRENCY: 调用方持设备批次锁 withDeviceLotLock 或审批单 markReviewed 条件占位成功后调用；仅 INSERT 报损台账/异常卡，不推进库存状态
        int quantity = Math.abs(row.getDelta());
        // 总成本优先（精确分摊）；存量行回落单位快照×数量；皆无=null 未知不假 0。
        // P1-1（2026-12-31）：禁止嵌套三元混 null/int——数值提升会把 null 拆箱成 int 触发 NPE
        // （同 applyGainLot 2026-12-24 已修的同款病态），必须显式分支保持 null=未知语义。
        Integer costCents = null;
        if (row.getTotalCostCents() != null) {
            costCents = (int) Math.min(row.getTotalCostCents(), Integer.MAX_VALUE);
        } else if (row.getCostCents() != null) {
            costCents = (int) Math.min((long) row.getCostCents() * quantity, Integer.MAX_VALUE);
        }
        InventoryWriteOff entry = new InventoryWriteOff();
        if (row.getWarehouseId() != null) {
            entry.setWarehouseId(row.getWarehouseId());
            entry.setBinId(row.getBinId());
        } else {
            entry.setDeviceId(row.getDeviceId());
        }
        entry.setSkuId(row.getSkuId());
        entry.setBatchNo(row.getBatchNo());
        entry.setQuantity(quantity);
        entry.setReason(row.getWriteOffReason() == null ? "OTHER" : row.getWriteOffReason());
        entry.setReasonCategory(row.getReasonCategory());
        entry.setResponsibleParty(row.getResponsibleParty());
        entry.setClaimNo(row.getClaimNo());
        Long claimAmount = row.getClaimAmountCents();
        if (claimAmount == null && costCents != null && row.getResponsibleParty() != null
                && !PARTY_NONE.equals(row.getResponsibleParty())
                && !PARTY_UNDETERMINED.equals(row.getResponsibleParty())) {
            claimAmount = costCents.longValue();
        }
        entry.setClaimAmountCents(claimAmount);
        entry.setCostCents(costCents);
        entry.setOperatorId(row.getSubmitterId());
        entry.setCreatedAt(Instant.now());
        InventoryWriteOff saved = writeOffRepository == null ? entry : writeOffRepository.save(entry);
        if (PARTY_UNDETERMINED.equals(row.getResponsibleParty()) && opsExceptionService != null) {
            opsExceptionService.report("WRITE_OFF_UNDETERMINED", "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            row.getDeviceId(), null, null, row.getSubmitterId()),
                    docNo + ":" + row.getSkuId(),
                    "报损责任方待认定",
                    "docNo=" + docNo + " sku=" + row.getSkuId() + " quantity=" + quantity
                            + " costCents=" + costCents + "，责任方待认定，请核实后补登索赔");
        }
        return saved;
    }

    /** BLOCKED 盘盈批次录入实际效期后放行。 */
    @Transactional
    public List<InventoryAdjustmentDto> verifyGainExpiry(Long operatorId, String docNo,
                                                         LocalDate productionDate,
                                                         LocalDate expiryDate) {
        // CONCURRENCY: 批次放行走 inventoryLotService.verifyBlockedLotExpiry 内 runWithDeviceLotLock
        // （aicabinet:lock:device:{deviceId}）；调整单标记仅写本行效期/待核列，状态终态已由 markReviewed 条件 UPDATE 占位。
        if (docNo == null || docNo.isBlank() || expiryDate == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整单号与实际到期日期必填");
        }
        String id = docNo.trim();
        List<InventoryAdjustment> rows = adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "库存调整单不存在：" + id);
        }
        requireRowScope(operatorId, rows);
        Instant now = Instant.now();
        for (InventoryAdjustment row : rows) {
            if (!STATUS_APPROVED.equals(row.getStatus()) || row.getDelta() <= 0
                    || row.getBatchNo() == null || row.getExpiryVerifiedAt() != null
                    || row.getDeviceId() == null || row.getDeviceId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该盘盈单不在待核效期状态：" + id);
            }
            inventoryLotService.verifyBlockedLotExpiry(row.getDeviceId(), row.getSkuId(),
                    row.getBatchNo(), productionDate, expiryDate, operatorId, id);
            row.setProductionDate(productionDate);
            row.setExpiryDate(expiryDate);
            row.setExpiryVerifiedAt(now);
            row.setExpiryPendingVerify(false);
            adjustmentRepository.updateById(row);
        }
        if (auditService != null) {
            auditService.appendLog(operatorId, "INVENTORY_ADJUST_VERIFY_EXPIRY", BIZ_TYPE, id,
                    "实际效期核实放行 expiry=" + expiryDate);
        }
        return rows.stream().map(this::toDto).toList();
    }

    @Transactional
    public List<InventoryAdjustmentDto> withdraw(Long operatorId, String docNo) {
        if (docNo == null || docNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整单号必填");
        }
        String id = docNo.trim();
        List<InventoryAdjustment> rows = adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "库存调整单不存在：" + id);
        }
        if (!operatorId.equals(rows.get(0).getSubmitterId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能撤回自己提交的库存调整单");
        }
        if (rows.stream().allMatch(r -> STATUS_CANCELLED.equals(r.getStatus()))) {
            return rows.stream().map(this::toDto).toList();
        }
        if (rows.stream().anyMatch(r -> !STATUS_PENDING.equals(r.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "库存调整单已处理，不可撤回：" + id);
        }
        requireRowScope(operatorId, rows);
        boolean loss = rows.stream().anyMatch(r -> r.getDelta() < 0 || r.getWarehouseId() != null);
        String bizType = loss ? LOSS_BIZ_TYPE : BIZ_TYPE;
        Instant now = Instant.now();
        // 接缝审查（第10轮）：false=审批已 APPROVED，撤回必须拒绝，防与批准落账分叉。
        if (!approvalWorkflowService.cancelPending(operatorId, bizType, id, "提交人撤回库存调整单")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "库存调整单已审批通过，不可撤回：" + id);
        }
        for (InventoryAdjustment row : rows) {
            int updated = adjustmentRepository.markReviewed(row.getAdjustmentId(), STATUS_CANCELLED,
                    operatorId, "提交人撤回", null, now);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "库存调整单状态已变化，请刷新后重试：" + id);
            }
            row.setStatus(STATUS_CANCELLED);
            row.setApproverId(operatorId);
            row.setApprovalRemark("提交人撤回");
            row.setFinishedAt(now);
        }
        if (auditService != null) {
            auditService.appendLog(operatorId, "INVENTORY_ADJUST_WITHDRAW", bizType, id,
                    "撤回；行数=" + rows.size());
        }
        return rows.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public List<InventoryAdjustmentDto> list(Long operatorId, String deviceId, String status, int limit) {
        var allowed = merchantScopeService.pushdownDeviceIds(operatorId, deviceId);
        return adjustmentRepository.search(allowed, status, limit).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public List<InventoryAdjustmentDto> getByDocNo(Long operatorId, String docNo) {
        if (docNo == null || docNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整单号必填");
        }
        List<InventoryAdjustment> rows =
                adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(docNo.trim());
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "库存调整单不存在：" + docNo.trim());
        }
        // 仓库报损单 deviceId 为空：只查设备范围等于无范围闸，范围账号可按单号读任意仓单
        requireRowScope(operatorId, rows);
        return rows.stream().map(this::toDto).toList();
    }

    /**
     * 调整单数据范围闸：设备单查设备范围、仓库单查仓库范围，逐行去重校验；
     * 两边都空的脏行 fail-closed 403。此前各入口只在 deviceId 非空时查设备范围，
     * 仓库报损单（deviceId=NULL）审批/按单查看无任何数据范围（IDOR）。
     */
    private void requireRowScope(Long operatorId, List<InventoryAdjustment> rows) {
        Set<String> devices = new HashSet<>();
        Set<String> warehouses = new HashSet<>();
        for (InventoryAdjustment row : rows) {
            boolean hasDevice = row.getDeviceId() != null && !row.getDeviceId().isBlank();
            boolean hasWarehouse = row.getWarehouseId() != null && !row.getWarehouseId().isBlank();
            if (!hasDevice && !hasWarehouse) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "库存调整单缺少设备/仓库归属，拒绝访问：" + row.getDocNo());
            }
            if (hasDevice) {
                devices.add(row.getDeviceId().trim());
            }
            if (hasWarehouse) {
                warehouses.add(row.getWarehouseId().trim());
            }
        }
        devices.forEach(dev -> merchantScopeService.requireDeviceAccess(operatorId, dev));
        warehouses.forEach(wh -> merchantScopeService.requireWarehouseAccess(operatorId, wh));
    }

    private static boolean requiresExistingInventoryRow(InventoryAdjustment row) {
        return !SOURCE_OPS_STOCKTAKE.equals(row.getSource()) || row.getQuantityBefore() > 0;
    }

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
                row.getAdjustmentId(), row.getDocNo(), row.getDeviceId(), row.getSkuId(),
                row.getQuantityBefore(), row.getCountedQuantity(), row.getDelta(),
                row.getSource(), row.getStatus(), row.getReason(), row.getEvidenceUrl(),
                row.getCostCents(), row.getBatchNo(), row.getSubmitterId(), row.getApproverId(),
                row.getApprovalRemark(), row.getCreatedAt(), row.getFinishedAt(),
                row.getResponsibleParty(), row.getProductionDate(), row.getExpiryDate(),
                row.getExpiryVerifiedAt(), row.getWarehouseId(), row.getBinId(),
                Boolean.TRUE.equals(row.getExpiryPendingVerify()));
    }

    private long approvedGainDailyCents(Long submitterId) {
        if (submitterId == null) {
            return 0L;
        }
        Instant[] window = dayWindow(Instant.now());
        return adjustmentRepository.sumApprovedGainCostCents(submitterId, window[0], window[1]);
    }

    private static Instant[] dayWindow(Instant now) {
        LocalDate day = LocalDate.ofInstant(now, ScheduleZones.ZONE);
        return new Instant[]{day.atStartOfDay(ScheduleZones.ZONE).toInstant(),
                day.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant()};
    }

    private String dailyLockKey(String kind, Long submitterId) {
        return "inventory:" + kind + ":daily:" + submitterId + ":"
                + LocalDate.now(ScheduleZones.ZONE);
    }

    /** 日累计锁句柄：锁键 + 是否拿到 + 心跳（未拿到/无锁服务时心跳为 null）。 */
    private record DailyLock(String key, boolean locked, ScheduledFuture<?> heartbeat) {}

    private DailyLock tryDailyLock(String kind, Long submitterId) {
        String lockKey = dailyLockKey(kind, submitterId);
        boolean locked = distributedLockService != null
                && distributedLockService.tryLock(lockKey, 60, 5);
        // 心跳续租：临界区含落单/扣库存/写台账，长事务超 60s 租约时锁过期被第二笔
        // 接管，两笔双双读旧日累计拆单绕阈值（此前日累计锁无心跳）。
        ScheduledFuture<?> heartbeat = locked
                ? distributedLockService.startHeartbeat(lockKey, 60) : null;
        return new DailyLock(lockKey, locked, heartbeat);
    }

    private void unlockDaily(DailyLock dailyLock) {
        if (dailyLock.locked() && distributedLockService != null) {
            // 停心跳+解锁一起延后到 afterCompletion：心跳活到事务真正提交/回滚，
            // 下一笔拿锁后读到的日累计必是已提交真值。
            distributedLockService.unlockAfterTransaction(dailyLock.key(), dailyLock.heartbeat());
        }
    }

    private long configCents(String key, long defaultCents) {
        if (systemConfigService == null) {
            return defaultCents;
        }
        int value = systemConfigService.getInt(key, (int) Math.min(defaultCents, Integer.MAX_VALUE));
        return value > 0 ? value : defaultCents;
    }

    private static String gainBatchNo(String docNo, Long adjustmentId) {
        String batchNo = "GAIN-" + docNo + "-" + adjustmentId;
        return batchNo.length() > 64 ? batchNo.substring(0, 64) : batchNo;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String blankToNull(String value) {
        return trimToNull(value);
    }
}
