package com.aicabinet.trade.service;

import com.aicabinet.common.dto.StocktakeAdjustRequest;
import com.aicabinet.common.dto.WriteOffDto;
import com.aicabinet.common.constants.WriteOffReasonCategory;
import com.aicabinet.common.dto.WriteOffRequest;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.InventoryMovementMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.OptimisticLocking;
import com.aicabinet.trade.util.BizIds;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

@Service
public class InventoryOpsService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(InventoryOpsService.class);

    private static final Set<String> WRITE_OFF_REASONS = Set.of(
            "EXPIRED", "DAMAGED", "THEFT", "OTHER");
    /** 与人工报损流水同一 ref_type（inventory_movement.ref_id 写幂等键，见 N-001 自动报废）。 */
    private static final String WRITE_OFF_REF_TYPE = "WRITE_OFF";

    private final InventoryLotService lotService;
    private final DeviceValidationService deviceValidationService;
    private final SkuCatalogMapper skuCatalogRepository;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final InventoryWriteOffMapper writeOffRepository;
    private final MerchantOpsPolicyService opsPolicyService;
    private final DistributedLockService distributedLockService;
    /** V313：仓库侧报损复用它扣减库存+ 留流水（内含防负库存校验，不重复实现）。 */
    private final WarehouseService warehouseService;
    /** N-06（2026-11-17）：报损/盘调都是**写**，deviceId 在 body ⇒ 拦截器看不见，须在服务入口过范围闸。 */
    private final MerchantScopeService merchantScopeService;
    private final com.aicabinet.trade.mapper.WarehouseInboundLineMapper inboundLineRepository;
    /** N-001：系统自动报废需按 lot_id 复核批次（过期 / BLOCKED / quantity > 0）。 */
    private final DeviceSkuLotMapper lotRepository;
    /** N-001：以 inventory_movement.ref_id 幂等键判断该批次是否已被自动报废。 */
    private final InventoryMovementMapper movementRepository;
    /** 2026-12-23 混合模式：盘点盘盈走调整单 + 审批，不即时加可售库存。 */
    private final InventoryAdjustmentService inventoryAdjustmentService;
    /** V637 仓库报损超阈值待审批单落表（可选注入；未接线时超阈值 fail-closed 拒绝即时扣减）。 */
    private volatile com.aicabinet.trade.mapper.InventoryAdjustmentMapper adjustmentRepository;
    private volatile ApprovalWorkflowService approvalWorkflowService;
    private volatile AdminAuditService auditService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdjustmentRepository(
            com.aicabinet.trade.mapper.InventoryAdjustmentMapper adjustmentRepository) {
        this.adjustmentRepository = adjustmentRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setApprovalWorkflowService(ApprovalWorkflowService approvalWorkflowService) {
        this.approvalWorkflowService = approvalWorkflowService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuditService(AdminAuditService auditService) {
        this.auditService = auditService;
    }

    public InventoryOpsService(InventoryLotService lotService,
                               DeviceValidationService deviceValidationService,
                               SkuCatalogMapper skuCatalogRepository,
                               DeviceSkuInventoryMapper inventoryRepository,
                               InventoryWriteOffMapper writeOffRepository,
                               MerchantOpsPolicyService opsPolicyService,
                               DistributedLockService distributedLockService,
                               WarehouseService warehouseService,
                               MerchantScopeService merchantScopeService,
                               com.aicabinet.trade.mapper.WarehouseInboundLineMapper inboundLineRepository,
                               DeviceSkuLotMapper lotRepository,
                               InventoryMovementMapper movementRepository,
                               InventoryAdjustmentService inventoryAdjustmentService) {
        this.lotService = lotService;
        this.deviceValidationService = deviceValidationService;
        this.skuCatalogRepository = skuCatalogRepository;
        this.inventoryRepository = inventoryRepository;
        this.writeOffRepository = writeOffRepository;
        this.opsPolicyService = opsPolicyService;
        this.distributedLockService = distributedLockService;
        this.warehouseService = warehouseService;
        this.merchantScopeService = merchantScopeService;
        this.inboundLineRepository = inboundLineRepository;
        this.lotRepository = lotRepository;
        this.movementRepository = movementRepository;
        this.inventoryAdjustmentService = inventoryAdjustmentService;
    }

    /**
     * 报损入口（**位置无关**，V313）。
     *
     * <p>🔴 V313 前这里只有设备侧（`requireDevice(request.deviceId())`），
     * 仓库里的破损/过期/丢失**没有核销入口** —— 仓库侧盘点差异只能改账、
     * 无法记录「为什么损」。
     *
     * <p>**位置由 {@code request} 自带，二者必须恰好一个非空**：
     * <ul>
     *   <li>{@code deviceId != null} → 设备侧，走设备库存锁 + 批次核销（原行为）；</li>
     *   <li>{@code warehouseId != null} → 仓库侧，走仓库库存扣减 + 流水（新能力）。</li>
     * </ul>
     * 两边都空 = 不知道报损发生在哪（数据质量问题）；两边都有 = 同一笔损耗
     * 同时挂设备与仓库（重复记账）⇒ 两者都拒。
     * DB侧另有 {@code ck_write_off_location} 兜底（防绕过本服务直接写库）。
     */
    @Transactional
    public WriteOffDto writeOff(Long operatorId, WriteOffRequest request) {
        // V600：负向调整责任方必填（可填 UNDETERMINED 待认定），缺失/非法直接拒绝，不再落 null 责任方
        InventoryAdjustmentService.requireResponsibleParty(request.responsibleParty());
        boolean deviceSide = isNotBlank(request.deviceId());
        boolean warehouseSide = isNotBlank(request.warehouseId());
        if (deviceSide == warehouseSide) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "deviceId 与 warehouseId 恰好填一个（当前 deviceId="
                            + request.deviceId() + ", warehouseId=" + request.warehouseId() + "）");
        }
        if (deviceSide) {
            // N-06：设备侧报损会真扣库存并留流水，必须先确认这台柜机在该运营的数据范围内。
            // 仓库侧（warehouseId）走另一套仓储范围，不在此闸内。
            merchantScopeService.requireDeviceAccess(operatorId, request.deviceId());
            return runWithDeviceInventoryLock(request.deviceId(), () -> doWriteOff(operatorId, request));
        }
        // 仓库侧同理：warehouseId 在 body，须过仓库数据范围闸（2026-12-25 审查补齐，
        // 此前仅靠控制器权限码，范围账号可报损全平台任意仓）。
        merchantScopeService.requireWarehouseAccess(operatorId, request.warehouseId());
        return runWithWarehouseWriteOffLock(request.warehouseId(), request.skuId(),
                () -> doWarehouseWriteOff(operatorId, request));
    }

    /**
     * 仓库×SKU 报损临界区：靠本锁把「查待审批单 → 落单/即时扣减」串行化，
     * 锁带心跳且延后到事务完成才释放，下一笔查到的必是已提交的待审批单，
     * 并发提交拿到友好的冲突提示。V648 表达式唯一索引
     * uk_inventory_adjustment_pending_location_sku 另作 DB 兜底
     * （此前 (device_id, sku_id) 索引对 device_id=NULL 的仓库单不去重）。
     */
    private WriteOffDto runWithWarehouseWriteOffLock(String warehouseId, String skuId,
                                                     Supplier<WriteOffDto> action) {
        String lockKey = "inventory:warehouse-loss:" + warehouseId.trim() + ":"
                + (skuId == null ? "" : skuId.trim());
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仓库报损处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                distributedLockService.startHeartbeat(lockKey, 60);
        try {
            return action.get();
        } finally {
            distributedLockService.unlockAfterTransaction(lockKey, heartbeat);
        }
    }

    /**
     * 仓库侧报损（V313）。
     *
     * <p>复用 {@code WarehouseService.binStockChange} 的扣减与流水 ——
     * 它已有 {@code deductWarehouseStock} 内部的<b>防负库存</b>校验，
     * 自己再写一套只会引入第二份「扣减但不校验」的逻辑。
     */
    private WriteOffDto doWarehouseWriteOff(Long operatorId, WriteOffRequest request) {
        // 与设备盘亏同一把日累计锁（带心跳）：此前仓库侧只读累计不持锁，
        // 并发拆单双双读旧累计绕单日阈值。
        return inventoryAdjustmentService.withDailyLossLock(operatorId,
                () -> doWarehouseWriteOffLocked(operatorId, request));
    }

    private WriteOffDto doWarehouseWriteOffLocked(Long operatorId, WriteOffRequest request) {
        String warehouseId = request.warehouseId().trim();
        String skuId = request.skuId().trim();
        skuCatalogRepository.findById(skuId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "sku not found"));
        String reason = request.reason().trim().toUpperCase();
        if (!WRITE_OFF_REASONS.contains(reason)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid write-off reason");
        }
        if (request.quantity() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报损数量必须大于 0");
        }
        if (request.claimAmountCents() != null && request.claimAmountCents() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "claimAmountCents must be >= 0");
        }
        // 待审批去重（与设备侧同口径）：同仓同 SKU 已有待审批报损单时，
        // 即时扣减与再落待审批单都拒绝——仓库×SKU 锁内显式查给友好提示
        // （runWithWarehouseWriteOffLock），V648 表达式唯一索引作 DB 兜底。
        if (adjustmentRepository != null) {
            adjustmentRepository.findPendingByWarehouseIdAndSkuId(warehouseId, skuId)
                    .ifPresent(existing -> {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "仓库 " + warehouseId + " 商品 " + skuId
                                        + " 已有待审批的报损单（单号 " + existing.getDocNo()
                                        + "），请先完成审批");
                    });
        }
        // 第10轮批次3：批次实际成本优先（仓库批次剩余/入库总成本精确分摊，目录
        // 采购价估算兜底）；皆无=null 未知走严档必审批，禁止回退售价/记 0。
        SkuCatalog sku = skuCatalogRepository.findById(skuId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "sku not found"));
        Integer unitCost = sku.unitCostPerPieceCents();
        Long resolvedTotalCost = warehouseService.resolveBatchCostCents(
                warehouseId, skuId, blankToNull(request.batchNo()), request.quantity());
        boolean costKnown = resolvedTotalCost != null;
        long totalCostCents = costKnown ? resolvedTotalCost : 0L;
        Integer costCents = costKnown
                ? (int) Math.min(totalCostCents, Integer.MAX_VALUE) : null;
        String category = isNotBlank(request.reasonCategory())
                ? request.reasonCategory() : WriteOffReasonCategory.infer(reason);
        // V637 对齐设备侧分级审批：超单笔/单日阈值先落待审批单（库存不动），批准后才扣减。
        long dailyBeforeCents = inventoryAdjustmentService.dailyLossCostCents(
                operatorId, java.time.Instant.now());
        if (inventoryAdjustmentService.warehouseLossNeedsApproval(
                totalCostCents, dailyBeforeCents, reason, category, request.batchNo(), costKnown)) {
            return submitWarehouseWriteOffApproval(operatorId, request, warehouseId, skuId,
                    reason, category, unitCost, costKnown ? totalCostCents : null, dailyBeforeCents);
        }

        String refId = BizIds.nextNumeric();
        // 扣减仓库库存（内部已防负库存），并留流水 refType=WRITE_OFF 便于追溯
        warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                warehouseId,
                new WarehouseService.LotSpec(skuId, request.batchNo(), null, null),
                -Math.abs(request.quantity()),
                request.binId(),
                operatorId,
                "WRITE_OFF", refId));

        InventoryWriteOff entry = new InventoryWriteOff();
        // 🔴 V313：仓库侧**不设** deviceId（保持 null），不显式 setDeviceId(null) ——
        //   那是冗余的（新建对象字段本就为null），且会撞门禁
        //   check:mybatis-null-clear（set(null)+save 是「清列误用」的典型形态）。
        //   DB 侧由 ck_write_off_location 保证「恰好一边非空」。
        entry.setWarehouseId(warehouseId);
        entry.setBinId(request.binId());
        entry.setSkuId(skuId);
        entry.setBatchNo(request.batchNo());
        entry.setQuantity(request.quantity());
        entry.setReason(reason);
        entry.setCostCents(costCents);
        entry.setOperatorId(operatorId);
        applyV311LiabilityFields(entry, request, reason);
        entry = writeOffRepository.save(entry);
        return toDto(entry);
    }

    /** 仓库报损超阈值：落 inventory_adjustment 待审批单 + 发起同设备侧审批流，库存不动。 */
    private WriteOffDto submitWarehouseWriteOffApproval(Long operatorId, WriteOffRequest request,
                                                        String warehouseId, String skuId,
                                                        String reason, String category,
                                                        Integer unitCostCents,
                                                        Long totalCostCents, long dailyBeforeCents) {
        // CONCURRENCY: 仅 INSERT 待审批调整单 + 发起审批流（库存不动）；审批通过后由 InventoryAdjustmentService.review 条件占位+行锁扣减落账
        if (adjustmentRepository == null || approvalWorkflowService == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "仓库报损成本 " + (totalCostCents == null ? "未知" : totalCostCents + " 分")
                            + "超分级阈值，须审批后落账（审批通道未接线）");
        }
        String docNo = "IL" + BizIds.nextNumeric();
        com.aicabinet.trade.domain.InventoryAdjustment row =
                new com.aicabinet.trade.domain.InventoryAdjustment();
        row.setDocNo(docNo);
        row.setWarehouseId(warehouseId);
        row.setBinId(request.binId());
        row.setSkuId(skuId);
        row.setQuantityBefore(request.quantity());
        row.setCountedQuantity(0);
        row.setDelta(-request.quantity());
        row.setSource(InventoryAdjustmentService.SOURCE_WAREHOUSE_WRITE_OFF);
        row.setStatus(InventoryAdjustmentService.STATUS_PENDING);
        row.setReason("仓库报损 " + reason + " ×" + request.quantity()
                + "（仓库 " + warehouseId + "）");
        row.setCostCents(unitCostCents);
        row.setTotalCostCents(totalCostCents);
        row.setBatchNo(blankToNull(request.batchNo()));
        row.setResponsibleParty(InventoryAdjustmentService.requireResponsibleParty(
                request.responsibleParty()));
        row.setReasonCategory(category);
        row.setWriteOffReason(reason);
        row.setClaimNo(blankToNull(request.claimNo()));
        row.setClaimAmountCents(request.claimAmountCents());
        row.setSubmitterId(operatorId);
        row.setCreatedAt(java.time.Instant.now());
        adjustmentRepository.insert(row);
        String title = "仓库报损审批 " + docNo + "（仓库 " + warehouseId + "，SKU " + skuId
                + " ×" + request.quantity() + "，成本 "
                + (totalCostCents == null ? "未知（严档审批）" : totalCostCents + " 分") + "，责任方 "
                + row.getResponsibleParty() + "）";
        approvalWorkflowService.startRequired(
                InventoryAdjustmentService.LOSS_BIZ_TYPE, docNo, operatorId, title,
                totalCostCents);
        if (auditService != null) {
            auditService.appendLog(operatorId, "INVENTORY_LOSS_REQUEST",
                    InventoryAdjustmentService.LOSS_BIZ_TYPE, docNo,
                    "warehouse=" + warehouseId + "；sku=" + skuId + "；数量=" + request.quantity()
                            + "；成本分=" + totalCostCents + "；单日累计前分=" + dailyBeforeCents
                            + "；责任方=" + row.getResponsibleParty() + "；超阈值待审批");
        }
        return new WriteOffDto(null, null, warehouseId, request.binId(), skuId,
                request.batchNo(), request.quantity(), reason, category,
                row.getResponsibleParty(), blankToNull(request.claimNo()),
                request.claimAmountCents(),
                totalCostCents == null ? null
                        : (int) Math.min(totalCostCents, Integer.MAX_VALUE), operatorId,
                java.time.Instant.now(), docNo);
    }

    private static boolean isNotBlank(String s) {
        return s != null && !s.isBlank();
    }

    private WriteOffDto doWriteOff(Long operatorId, WriteOffRequest request) {
        deviceValidationService.requireDevice(request.deviceId());
        skuCatalogRepository.findById(request.skuId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "sku not found"));
        String reason = request.reason().trim().toUpperCase();
        if (!WRITE_OFF_REASONS.contains(reason)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid write-off reason");
        }
        if (request.claimAmountCents() != null && request.claimAmountCents() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "claimAmountCents must be >= 0");
        }
        // 分级审批（V637 原因分级）：放宽档单笔>¥500/单日>¥2000、严档单笔>¥200/单日>¥500
        // 先落盘亏单待审批（库存不动，pendingApprovalDocNo 回传）；阈值内即时核销并写报损台账。
        String category = isNotBlank(request.reasonCategory())
                ? request.reasonCategory() : WriteOffReasonCategory.infer(reason);
        var loss = inventoryAdjustmentService.requestLossQuantity(
                request.deviceId(), request.skuId(), request.quantity(), request.batchNo(),
                operatorId, reason, request.responsibleParty(), category,
                blankToNull(request.claimNo()), request.claimAmountCents(), BizIds.nextNumeric());
        if (loss.pendingApproval()) {
            return new WriteOffDto(null, request.deviceId(), null, null, request.skuId(),
                    request.batchNo(), request.quantity(), reason, category,
                    InventoryAdjustmentService.requireResponsibleParty(request.responsibleParty()),
                    blankToNull(request.claimNo()), request.claimAmountCents(),
                    (int) Math.min(loss.totalCostCents(), Integer.MAX_VALUE), operatorId,
                    java.time.Instant.now(), loss.docNo());
        }
        return toDto(loss.appliedWriteOffs().get(0));
    }

    /**
     * N-001（测试计划 §21）：过期批次自动报废过账（系统任务，无 operatorId、不走运营范围闸）。
     *
     * <p>与人工 {@link #writeOff(Long, WriteOffRequest)} 设备侧共用同一套原语：
     * 设备锁 → {@link InventoryLotService#writeOffLots}（按批次原子扣减 + WRITE_OFF 流水 +
     * 汇总同步）→ 写 {@code inventory_write_off}（reason=EXPIRED，责任字段走同一
     * {@link #applyV311LiabilityFields}）。不另起扣减/流水路径。</p>
     *
     * <p>幂等：调用方把 {@code EXPIRY_WRITEOFF:<lotId>} 作为 {@code inventory_movement.ref_id}
     * 传入；设备锁内复查，已存在即直接返回 false（重复 job / 重试不双报废）。
     * 读到的不再是「过期 + BLOCKED + quantity > 0」也返回 false（可能已被人工处理）。</p>
     *
     * @return true=本次真正完成报废；false=幂等命中 / 条件已不满足 / 设备锁忙跳过
     */
    @Transactional
    public boolean autoWriteOffExpiredLot(String lotId, LocalDate today, String idempotencyKey) {
        if (lotId == null || lotId.isBlank() || today == null
                || idempotencyKey == null || idempotencyKey.isBlank()) {
            return false;
        }
        String normalizedLotId = lotId.trim();
        DeviceSkuLot snapshot = lotRepository.findById(normalizedLotId).orElse(null);
        if (snapshot == null || !isNotBlank(snapshot.getDeviceId())) {
            return false;
        }
        String lockKey = InventoryService.deviceLockKey(snapshot.getDeviceId());
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            log.info("expiry auto write-off skipped: device lock busy device={} lot={}",
                    snapshot.getDeviceId(), normalizedLotId);
            return false;
        }
        try {
            DeviceSkuLot lot = lotRepository.findById(normalizedLotId).orElse(null);
            if (!eligibleForExpiryAutoWriteOff(lot, today)) {
                return false;
            }
            if (movementRepository.existsByRefTypeAndRefId(WRITE_OFF_REF_TYPE, idempotencyKey)) {
                return false;
            }
            int quantity = lot.getQuantity();
            // 扣减前解析批次实际成本（扣减后成本余额归零）；未知=null 不假 0。
            Long resolvedCost = lotService.resolveDeviceBatchCostCents(
                    lot.getDeviceId(), lot.getSkuId(), lot.getBatchNo(), quantity);
            Integer costCents = resolvedCost == null ? null
                    : (int) Math.min(resolvedCost, Integer.MAX_VALUE);
            lotService.writeOffLots(lot.getDeviceId(), lot.getSkuId(), lot.getBatchNo(),
                    quantity, null, idempotencyKey);

            InventoryWriteOff entry = new InventoryWriteOff();
            entry.setDeviceId(lot.getDeviceId());
            entry.setSkuId(lot.getSkuId());
            entry.setBatchNo(lot.getBatchNo());
            entry.setQuantity(quantity);
            entry.setReason("EXPIRED");
            entry.setCostCents(costCents);
            // operatorId 留 null（系统任务无操作人；列可空且有 FK，见 V220）。
            // ⚠️ 禁止显式 setOperatorId(null)：save 前 set(null) 会撞 check:mybatis-null-clear。
            applyV311LiabilityFields(entry, new WriteOffRequest(
                    lot.getDeviceId(), null, null, lot.getSkuId(), lot.getBatchNo(),
                    quantity, "EXPIRED", null, null, null, null), "EXPIRED");
            writeOffRepository.save(entry);
            log.info("expiry auto write-off lot={} device={} sku={} batch={} qty={} key={}",
                    lot.getLotId(), lot.getDeviceId(), lot.getSkuId(), lot.getBatchNo(),
                    quantity, idempotencyKey);
            return true;
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private static boolean eligibleForExpiryAutoWriteOff(DeviceSkuLot lot, LocalDate today) {
        return lot != null
                && "BLOCKED".equalsIgnoreCase(lot.getStatus())
                && lot.getQuantity() > 0
                && lot.getExpiryDate() != null
                && lot.getExpiryDate().isBefore(today);
    }

    /**
     * V311 责任归属字段落库（设备侧与仓库侧**共用**）。
     *
     * <p>🔴 抽成共用方法是刻意的：报损的两条链路（设备/仓库）**必须落一样的归因字段**。
     * 若各自写一份，将来改「分类推断规则」只改了一边，
     * 就会出现「设备侧有分类、仓库侧没有」的数据分裂 ——
     * 正是本项目反复出现过的「同一能力只补一半」。
     */
    private void applyV311LiabilityFields(InventoryWriteOff entry, WriteOffRequest request, String reason) {
        // 分类**优先用调用方显式传入的**，没传才从 reason 推断。
        // 为什么不直接用 reason 当分类：现有白名单只有 4 个值
        // （EXPIRED/DAMAGED/THEFT/OTHER），其中 OTHER 是「兜底桶」——
        // 大量损耗都会落进它，**无法区分过期/破损/丢失**，责任判定就废了。
        // reasonCategory 补的是更细的分类维度（详见 WriteOffReasonCategory）。
        String category = isNotBlank(request.reasonCategory())
                ? request.reasonCategory()
                : WriteOffReasonCategory.infer(reason);
        entry.setReasonCategory(category);
        entry.setResponsibleParty(blankToNull(request.responsibleParty()) == null
                ? null
                : InventoryAdjustmentService.requireResponsibleParty(request.responsibleParty()));
        entry.setClaimNo(blankToNull(request.claimNo()));
        // 🔴 索赔额**不得为负**：负数索赔会让供应商对账凭空减少应付。
        if (request.claimAmountCents() != null && request.claimAmountCents() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "claimAmountCents must be >= 0");
        }
        entry.setClaimAmountCents(request.claimAmountCents());
    }

    private WriteOffDto toDto(InventoryWriteOff entry) {
        return new WriteOffDto(
                entry.getWriteOffId(),
                entry.getDeviceId(),
                entry.getWarehouseId(),
                entry.getBinId(),
                entry.getSkuId(),
                entry.getBatchNo(),
                entry.getQuantity(),
                entry.getReason(),
                entry.getReasonCategory(),
                entry.getResponsibleParty(),
                entry.getClaimNo(),
                entry.getClaimAmountCents(),
                entry.getCostCents(),
                entry.getOperatorId(),
                entry.getCreatedAt()
        );
    }

    /** 空白串归一为 {@code null} —— 空串不是「值」，是「没填」。 */
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /**
     * 运营盘点结果：盘盈不即时入账，pendingApprovalDocNo 非空表示已提交盘盈调整单待审批
     * （inventory 仍为当前未变库存），调用方必须把待审批状态回传前端，避免误判「保存了没生效」。
     */
    public record StocktakeOutcome(DeviceSkuInventory inventory, String pendingApprovalDocNo) {
        public boolean pendingApproval() {
            return pendingApprovalDocNo != null;
        }
    }

    @Transactional
    public StocktakeOutcome stocktakeAdjust(Long operatorId, StocktakeAdjustRequest request) {
        // N-06：盘调直接改库存真值（绕过货道），跨范围写等于改写别人商户的账。
        merchantScopeService.requireDeviceAccess(operatorId, request.deviceId());
        return runWithDeviceInventoryLock(request.deviceId(),
                () -> doStocktakeAdjust(operatorId, request));
    }

    private StocktakeOutcome doStocktakeAdjust(Long operatorId, StocktakeAdjustRequest request) {
        deviceValidationService.requireDevice(request.deviceId());
        // 批次账本柜机同样按 SKU 实盘：以 lot 可售量为基准，差值走 InventoryLotService，
        // 由批次真源同步汇总；不能再整机直写汇总表或引导到已退场的货道盘点。
        opsPolicyService.requirePhotoEvidence(request.deviceId(), true, request.photoEvidenceUrl());
        skuCatalogRepository.findById(request.skuId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "sku not found"));

        DeviceSkuInventoryId id = new DeviceSkuInventoryId(request.deviceId(), request.skuId());
        Optional<DeviceSkuInventory> existing = inventoryRepository.findById(id);
        DeviceSkuInventory inv = existing.orElseGet(() -> {
            DeviceSkuInventory created = new DeviceSkuInventory();
            created.setId(id);
            created.setCapacity(20);
            created.setLowThreshold(2);
            created.setQuantity(0);
            return created;
        });
        if (existing.isPresent()) {
            OptimisticLocking.requireMatchingExpectedVersion(request.expectedVersion(), inv.getVersion());
        }

        // 有批次账本时以可售为基准；即使 delta=0 也 sync，避免汇总表虚库存残留
        int current = lotService.hasLotForSku(request.deviceId(), request.skuId())
                ? lotService.sellableQuantity(request.deviceId(), request.skuId())
                : inv.getQuantity();
        int delta = request.countedQuantity() - current;
        if (delta == 0) {
            if (lotService.hasLotForSku(request.deviceId(), request.skuId())) {
                lotService.syncAggregateInventory(request.deviceId(), request.skuId());
                return new StocktakeOutcome(inventoryRepository.findById(id).orElse(inv), null);
            }
            return new StocktakeOutcome(inv, null);
        }

        String refId = BizIds.nextNumeric();
        if (delta > 0) {
            // 2026-12-23 混合模式：盘盈不直接加可售库存，落盘盈调整单待审批
            String reason = blankToNull(request.note());
            var gain = inventoryAdjustmentService.requestGains(request.deviceId(),
                    InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, operatorId,
                    reason == null ? "运营盘点盘盈" : reason, request.photoEvidenceUrl(), refId,
                    java.util.List.of(new InventoryAdjustmentService.GainLine(
                            request.skuId(), request.countedQuantity(), current,
                            request.productionDate(), request.expiryDate()))); 
            // 小额盘盈免审已即时入账：不回传待审批单号，前端按已生效处理
            String docNo = gain == null || gain.autoApproved() ? null : gain.docNo();
            return new StocktakeOutcome(inventoryRepository.findById(id).orElse(inv), docNo);
        }
        // V600：盘点盘亏责任方必填 + 分级审批（超阈值待审批库存不动，docNo 回传前端）
        var loss = inventoryAdjustmentService.requestLoss(request.deviceId(),
                InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, operatorId,
                blankToNull(request.note()) == null ? "运营盘点盘亏" : blankToNull(request.note()),
                request.photoEvidenceUrl(), refId, request.responsibleParty(),
                WriteOffReasonCategory.SHRINKAGE, null, null, "OTHER",
                java.util.List.of(new InventoryAdjustmentService.LossLine(
                        request.skuId(), request.countedQuantity(), current, null)));
        if (loss.pendingApproval()) {
            return new StocktakeOutcome(inventoryRepository.findById(id).orElse(inv), loss.docNo());
        }
        return new StocktakeOutcome(inventoryRepository.findById(id).orElseThrow(), null);
    }

    private <T> T runWithDeviceInventoryLock(String deviceId, Supplier<T> action) {
        String lockKey = InventoryService.deviceLockKey(deviceId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "库存处理中，请稍后重试");
        }
        // 盘点/报损临界区含审批落单与批次核销，长事务可能超 60s 租约：心跳续租防锁过期双跑
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                distributedLockService.startHeartbeat(lockKey, 60);
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.stopHeartbeat(heartbeat);
            distributedLockService.unlock(lockKey);
        }
    }
}
