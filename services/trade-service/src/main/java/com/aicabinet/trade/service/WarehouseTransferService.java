package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.CreateWarehouseTransferRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.WarehouseTransferDto;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.WarehouseMovement;
import com.aicabinet.trade.domain.WarehouseTransferLine;
import com.aicabinet.trade.domain.WarehouseTransferOrder;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseMovementMapper;
import com.aicabinet.trade.mapper.WarehouseTransferLineMapper;
import com.aicabinet.trade.mapper.WarehouseTransferOrderMapper;
import com.aicabinet.trade.util.BizIds;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

@Service
public class WarehouseTransferService {
    private static final String PERM_OPS_WAREHOUSE_EDIT = "ops:warehouse:edit";
    private static final String PERM_OPS_WAREHOUSE_LIST = "ops:warehouse:list";
    private static final String TRANSFER = "TRANSFER";


    private final WarehouseTransferOrderMapper orderMapper;
    private final WarehouseTransferLineMapper lineMapper;
    private final WarehouseMapper warehouseMapper;
    private final WarehouseService warehouseService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    /** 审计 2026-12 §11 P2 #2：在途损耗补写库存流水。 */
    private final WarehouseMovementMapper movementMapper;
    /** 审计 2026-12 §11 P2 #2：在途损耗进报损台账（inventory_write_off），可挂索赔。 */
    private final InventoryWriteOffMapper writeOffMapper;
    /** 货值口径与报损链路一致：SKU 当前进价（purchase_cost_cents）× 损耗量。 */
    private final SkuCatalogMapper skuCatalogMapper;
    private final WarehouseTransferService self;

    public WarehouseTransferService(WarehouseTransferOrderMapper orderMapper,
                                    WarehouseTransferLineMapper lineMapper,
                                    WarehouseMapper warehouseMapper,
                                    WarehouseService warehouseService,
                                    PermissionService permissionService,
                                    AdminAuditService auditService,
                                    DistributedLockService distributedLockService,
                                    WarehouseMovementMapper movementMapper,
                                    InventoryWriteOffMapper writeOffMapper,
                                    SkuCatalogMapper skuCatalogMapper,
                                    @Lazy WarehouseTransferService self) {
        this.orderMapper = orderMapper;
        this.lineMapper = lineMapper;
        this.warehouseMapper = warehouseMapper;
        this.warehouseService = warehouseService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.movementMapper = movementMapper;
        this.writeOffMapper = writeOffMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public List<WarehouseTransferDto> list(Long operatorId, String status) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_WAREHOUSE_LIST, PERM_OPS_WAREHOUSE_EDIT);
        return self.listPage(operatorId, status, 0, 200).items();
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseTransferDto> listPage(
            Long operatorId, String status, int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_WAREHOUSE_LIST, PERM_OPS_WAREHOUSE_EDIT);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = orderMapper.searchPage(status, p, s);
        List<WarehouseTransferDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public WarehouseTransferDto get(Long operatorId, Long transferId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_WAREHOUSE_LIST, PERM_OPS_WAREHOUSE_EDIT);
        return toDto(requireOrder(transferId));
    }

    @Transactional
    public WarehouseTransferDto create(Long operatorId, CreateWarehouseTransferRequest req) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        String from = req.fromWarehouseId().trim();
        String to = req.toWarehouseId().trim();
        if (from.equalsIgnoreCase(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调出仓与调入仓不能相同");
        }
        warehouseMapper.findById(from).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "调出仓不存在"));
        warehouseMapper.findById(to).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "调入仓不存在"));

        WarehouseTransferOrder order = new WarehouseTransferOrder();
        order.setTransferNo(BizIds.nextNumeric());
        order.setFromWarehouseId(from);
        order.setToWarehouseId(to);
        order.setStatus(CabinetConstants.PROMOTION_STATUS_DRAFT);
        order.setOperatorId(operatorId);
        order.setNotes(blankToNull(req.notes()));
        order.setCreatedAt(Instant.now());
        order.setUpdatedAt(Instant.now());
        orderMapper.insert(order);

        // MA-038：创建期就把「收货入库必需的数据」校验住，别让它在 receive 阶段变成 500。
        // warehouse_inventory.expiry_date 是 NOT NULL，且发货/收货都按 (sku, batch_no) 找库存，
        // 两者缺一都会在后续环节撞库约束；这里直接 400 并指明是哪一行。
        for (CreateWarehouseTransferRequest.Line line : req.lines()) {
            if (line.batchNo() == null || line.batchNo().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "调拨行必须填写批次号（发货按 SKU+批次扣减库存）：sku=" + line.skuId());
            }
            if (line.expiryDate() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "调拨行必须填写有效期（收货入库要求 expiry_date 非空）：sku=" + line.skuId()
                                + " 批次=" + line.batchNo().trim());
            }
            warehouseService.requireBin(from, line.fromBinId());
        }
        for (CreateWarehouseTransferRequest.Line line : req.lines()) {
            WarehouseTransferLine row = new WarehouseTransferLine();
            row.setTransferId(order.getTransferId());
            row.setSkuId(line.skuId().trim());
            row.setBatchNo(line.batchNo() == null ? "" : line.batchNo().trim());
            row.setExpiryDate(line.expiryDate());
            row.setQuantity(line.quantity());
            row.setFromBinId(line.fromBinId());
            lineMapper.insert(row);
        }
        auditService.appendLog(operatorId, "WH_TRANSFER_CREATE", TRANSFER, order.getTransferNo(), from + "->" + to);
        return toDto(order);
    }

    @Transactional
    public WarehouseTransferDto ship(Long operatorId, Long transferId) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        return runWithTransferLock(transferId, () -> doShip(operatorId, transferId));
    }

    private WarehouseTransferDto doShip(Long operatorId, Long transferId) {
        WarehouseTransferOrder order = requireOrderForUpdate(transferId);
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅草稿可发运");
        }
        List<WarehouseTransferLine> lines = lineMapper.findByTransferId(transferId);
        if (lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调拨单无明细");
        }
        for (WarehouseTransferLine line : lines) {
            warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                    order.getFromWarehouseId(),
                    new WarehouseService.LotSpec(line.getSkuId(), line.getBatchNo(), null, line.getExpiryDate()),
                    -line.getQuantity(), line.getFromBinId(), operatorId, "TRANSFER_OUT", String.valueOf(transferId)));
        }
        order.setStatus("SHIPPED");
        order.setShippedAt(Instant.now());
        order.setUpdatedAt(Instant.now());
        orderMapper.updateById(order);
        auditService.appendLog(operatorId, "WH_TRANSFER_SHIP", TRANSFER, order.getTransferNo(), null);
        return toDto(order);
    }

    @Transactional
    public WarehouseTransferDto receive(Long operatorId, Long transferId) {
        return receive(operatorId, transferId, null);
    }

    /**
     * V314：收货并登记在途损耗。
     *
     * @param command 各行实收/损耗登记；<b>null 或行缺项 = 该行视为全部到齐</b>
     *                （向后兼容旧的「只点收货」流程，不强制登记）
     */
    @Transactional
    public WarehouseTransferDto receive(Long operatorId, Long transferId, ReceiveCommand command) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        return runWithTransferLock(transferId, () -> doReceive(operatorId, transferId, command));
    }

    private WarehouseTransferDto doReceive(Long operatorId, Long transferId, ReceiveCommand command) {
        WarehouseTransferOrder order = requireOrderForUpdate(transferId);
        if (!"SHIPPED".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已发运可收货");
        }
        // 运营登记的实收/ 损耗：key = lineId → 值。缺省的行按「全部到齐」处理。
        var reported = command == null || command.lines() == null
                ? java.util.Map.<Long, ReceiveLine>of()
                : command.lines().stream().collect(java.util.stream.Collectors.toMap(ReceiveLine::lineId, l -> l, (a, b) -> a, java.util.HashMap::new));

        // MA-106：登记里未知/不属于本单的 lineId 此前被静默忽略，其损耗数字凭空消失
        // （在途损耗黑洞正是 V314 要堵的场景）——fail-closed
        java.util.Set<Long> knownLineIds = lineMapper.findByTransferId(transferId).stream()
                .map(WarehouseTransferLine::getLineId)
                .collect(java.util.stream.Collectors.toSet());
        for (Long reportedLineId : reported.keySet()) {
            if (!knownLineIds.contains(reportedLineId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "收货登记包含不属于本调拨单的行：lineId=" + reportedLineId);
            }
        }
        for (WarehouseTransferLine line : lineMapper.findByTransferId(transferId)) {
            ReceiveLine r = reported.get(line.getLineId());
            // 校验 + 归一化（算术护栏在 TransferLossValidator，可单测）
            TransferLossValidator.Result res = TransferLossValidator.validate(
                    line.getQuantity(),
                    r == null ? null : r.receivedQty(),
                    r == null ? null : r.lossQty(),
                    r == null ? null : r.lossReason());
            int received = res.received();

            if (received > 0) {
                Long toBinId = r == null ? null : r.toBinId();
                warehouseService.requireBin(order.getToWarehouseId(), toBinId);
                warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                        order.getToWarehouseId(),
                        new WarehouseService.LotSpec(line.getSkuId(), line.getBatchNo(), null, line.getExpiryDate()),
                        received, toBinId, operatorId, "TRANSFER_IN", String.valueOf(transferId)));
                line.setToBinId(toBinId);
            }
            line.setReceivedQty(received);
            line.setLossQty(res.loss());
            line.setLossReason(res.lossReason());
            line.setLossNote(r == null ? null : blankToNull(r.lossNote()));
            lineMapper.updateById(line);
            if (res.loss() > 0) {
                recordTransferLoss(order, line, res, operatorId);
            }
        }
        order.setStatus("RECEIVED");
        order.setReceivedAt(Instant.now());
        order.setUpdatedAt(Instant.now());
        orderMapper.updateById(order);
        auditService.appendLog(operatorId, "WH_TRANSFER_RECEIVE", TRANSFER, order.getTransferNo(), null);
        return toDto(order);
    }

    /** V314 收货登记：每行可填实收/ 损耗/ 原因；未登记的行按「全部到齐」。 */
    public record ReceiveCommand(java.util.List<ReceiveLine> lines) {}

    /**
     * 审计 2026-12 §11 P2 #2（成因）：此前在途损耗只落在调拨行（loss_qty/loss_reason），
     * 既无库存流水也无报损台账，货值无处可挂 → 责任方索赔没有任何账面依据。
     * 现在收货时对每个有损耗的行做两件事：
     * <ol>
     *   <li>写两条 {@code warehouse_movement} 流水（调入仓账面）：
     *   {@code TRANSFER_LOSS_ARRIVAL +loss}（按发运口径「到货」的对冲行）与
     *   {@code TRANSFER_LOSS -loss}（损耗核销）。两条净和为 0——损耗量在发运时已随
     *   TRANSFER_OUT 从调出仓扣掉，调入仓余额本就不含这批货，
     *   流水净和 0 与余额变动 0 一致，因此「期初+Σ流水=余额」巡检
     *   （DataConsistencyService.checkWarehouseLedgerConsistency）不会因此翻红；
     *   同时 TRANSFER_IN 累计口径等于发运量，流水可完整复原「发了多少、到了多少、损了多少」。</li>
     *   <li>落 {@code inventory_write_off} 报损台账（warehouseId=调入仓、binId=null——
     *   货未落到任何货位；reason 按损耗原因受控归一到 EXPIRED/DAMAGED/THEFT/OTHER；
     *   costCents 与报损链路同口径 = SKU 当前进价 × 损耗量）。台账有了 cost 与
     *   claim 字段，责任方（承运方/供应商）索赔才有挂账入口；claimNo/claimAmountCents
     *   留空由人工在追责认定时补登（与 V311 语义一致：null=尚未认定）。</li>
     * </ol>
     */
    private void recordTransferLoss(WarehouseTransferOrder order, WarehouseTransferLine line,
                                    TransferLossValidator.Result res, Long operatorId) {
        // CONCURRENCY: 由调拨单确认事务持有 FOR UPDATE 行锁串行推进，本方法只写本次已校验损耗的报损台账与对冲流水。
        String wh = order.getToWarehouseId();
        String refId = String.valueOf(order.getTransferId());
        // 符号口径（与 WarehouseTransferLossLedgerTest 对齐）：ARRIVAL=「发运应收」正数对冲，
        // LOSS=「损耗核销」负数——两条净和为 0（发运时调出仓已扣，调入仓账面本就不含这批），
        // 损耗在报表上读作「损失 10 件」而不是正数。
        saveLossMovement(wh, line, -res.loss(), "TRANSFER_LOSS", refId, operatorId);
        saveLossMovement(wh, line, res.loss(), "TRANSFER_LOSS_ARRIVAL", refId, operatorId);

        int loss = res.loss();
        // M-1：调拨损耗量按支计，目录采购成本为每件价 ⇒ 折每支后再乘
        Integer unitCost = skuCatalogMapper.findById(line.getSkuId())
                .map(SkuCatalog::unitCostPerPieceCents)
                .orElse(null);
        String reason = writeOffReasonFor(res.lossReason());
        InventoryWriteOff entry = new InventoryWriteOff();
        // 在途损耗不属于任何设备/货位：device_id 与 bin_id 均为 null，
        // warehouse_id 指向调入仓 —— ck_write_off_location 只要求 device/warehouse 恰好一边非空。
        entry.setWarehouseId(wh);
        entry.setSkuId(line.getSkuId());
        entry.setBatchNo(line.getBatchNo());
        entry.setQuantity(loss);
        entry.setReason(reason);
        entry.setReasonCategory(com.aicabinet.common.constants.WriteOffReasonCategory.infer(reason));
        // responsibleParty / claimNo / claimAmountCents 保持 null = 尚未认定，人工追责时补登。
        entry.setCostCents(unitCost != null ? unitCost * loss : 0);
        entry.setOperatorId(operatorId);
        writeOffMapper.insert(entry);
    }

    private void saveLossMovement(String warehouseId, WarehouseTransferLine line, int deltaQty,
                                  String movementType, String refId, Long operatorId) {
        WarehouseMovement entity = new WarehouseMovement();
        entity.setWarehouseId(warehouseId);
        entity.setSkuId(line.getSkuId());
        entity.setBatchNo(line.getBatchNo());
        entity.setMovementType(movementType);
        entity.setDeltaQty(deltaQty);
        entity.setRefType("TRANSFER");
        entity.setRefId(refId);
        entity.setOperatorId(operatorId);
        movementMapper.insert(entity);
    }

    /**
     * 损耗原因（运营自由文本）→ 报损台账受控原因（EXPIRED/DAMAGED/THEFT/OTHER）。
     * 精确命中白名单才透传，其余一律 OTHER —— 不猜，免得「丢了」被算成「破损」。
     */
    static String writeOffReasonFor(String lossReason) {
        String normalized = lossReason == null ? "" : lossReason.trim().toUpperCase();
        for (String allowed : java.util.List.of("EXPIRED", "DAMAGED", "THEFT", "OTHER")) {
            if (allowed.equals(normalized)) {
                return allowed;
            }
        }
        return "OTHER";
    }

    /** V314 单行收货登记。 */
    public record ReceiveLine(Long lineId, Integer receivedQty, Integer lossQty,
                              String lossReason, String lossNote, Long toBinId) {}

    @Transactional
    public WarehouseTransferDto cancel(Long operatorId, Long transferId) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        return runWithTransferLock(transferId, () -> doCancel(operatorId, transferId));
    }

    /** MA-102：取消此前是 WH_TRANSFER 四个动作里唯一不留痕的（CREATE/SHIP/RECEIVE 都有）。 */
    private WarehouseTransferDto doCancel(Long operatorId, Long transferId) {
        WarehouseTransferOrder order = requireOrderForUpdate(transferId);
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅草稿可取消");
        }
        order.setStatus("CANCELLED");
        order.setUpdatedAt(Instant.now());
        orderMapper.updateById(order);
        auditService.appendLog(operatorId, "WH_TRANSFER_CANCEL", TRANSFER, order.getTransferNo(), null);
        return toDto(order);
    }

    private WarehouseTransferOrder requireOrder(Long transferId) {
        WarehouseTransferOrder order = orderMapper.selectById(transferId);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "调拨单不存在");
        }
        return order;
    }

    private WarehouseTransferOrder requireOrderForUpdate(Long transferId) {
        return orderMapper.findByIdForUpdate(transferId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "调拨单不存在"));
    }

    static String transferLockKey(Long transferId) {
        return "warehouse:transfer:" + transferId;
    }

    private <T> T runWithTransferLock(Long transferId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(transferLockKey(transferId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "调拨单处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(transferLockKey(transferId));
        }
    }

    private WarehouseTransferDto toDto(WarehouseTransferOrder order) {
        List<WarehouseTransferDto.WarehouseTransferLineDto> lines = lineMapper.findByTransferId(order.getTransferId())
                .stream()
                .map(l -> new WarehouseTransferDto.WarehouseTransferLineDto(
                        l.getLineId(), l.getSkuId(), l.getBatchNo(), l.getExpiryDate(), l.getQuantity(),
                        l.getFromBinId(), l.getToBinId(),
                        l.getReceivedQty(), l.getLossQty(), l.getLossReason(), l.getLossNote()))
                .toList();
        return new WarehouseTransferDto(
                order.getTransferId(), order.getTransferNo(),
                order.getFromWarehouseId(), order.getToWarehouseId(), order.getStatus(),
                order.getNotes(), order.getOperatorId(), order.getShippedAt(), order.getReceivedAt(),
                order.getCreatedAt(), lines);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
