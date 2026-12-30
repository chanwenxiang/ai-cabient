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
import com.aicabinet.trade.domain.WarehouseTransferInTransit;
import com.aicabinet.trade.mapper.WarehouseTransferInTransitMapper;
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
    /** V617 C10 在途资产账；旧构造（单测）为 null 时跳过账面镜像，行字段仍是真值。 */
    private final WarehouseTransferInTransitMapper inTransitMapper;
    /** V617 C10 超时异常卡；旧构造为 null 时扫描只计数不落卡。 */
    private final OpsExceptionService opsExceptionService;
    private final WarehouseTransferService self;

    /** 商户自助收货范围闸（可选注入，避免动构造器）；缺失时商户入口 fail-closed。 */
    private MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantScopeService(MerchantScopeService merchantScopeService) {
        this.merchantScopeService = merchantScopeService;
    }

    /** 在途超时时限：发运后 72h 未结清落异常卡。 */
    static final java.time.Duration IN_TRANSIT_DUE = java.time.Duration.ofHours(72);

    @org.springframework.beans.factory.annotation.Autowired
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
                                    WarehouseTransferInTransitMapper inTransitMapper,
                                    OpsExceptionService opsExceptionService,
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
        this.inTransitMapper = inTransitMapper;
        this.opsExceptionService = opsExceptionService;
        this.self = self;
    }

    /** 兼容存量单测构造（无在途账/异常卡依赖）。 */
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
        this(orderMapper, lineMapper, warehouseMapper, warehouseService, permissionService,
                auditService, distributedLockService, movementMapper, writeOffMapper,
                skuCatalogMapper, null, null, self);
    }

    @Transactional(readOnly = true)
    public List<WarehouseTransferDto> list(Long operatorId, String status) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_WAREHOUSE_LIST, PERM_OPS_WAREHOUSE_EDIT);
        return self.listPage(operatorId, status, 0, 200).items();
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseTransferDto> listPage(
            Long operatorId, String status, int page, int size) {
        return listPage(operatorId, status, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseTransferDto> listPage(
            Long operatorId, String status, String keyword, int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_WAREHOUSE_LIST, PERM_OPS_WAREHOUSE_EDIT);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = orderMapper.searchPage(status, keyword, p, s);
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
        if (req.lines() == null || req.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调拨单无明细");
        }
        if (req.lines().size() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调拨单明细最多 200 行");
        }
        if (req.notes() != null && req.notes().length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "备注过长（上限 200 字）");
        }
        // 第10轮批次1：数量与效期在建单前校验——负数量发货会给源仓造库存；
        // 效期以源批次真值为准，客户端传值不一致即拒绝（禁止效期洗白）。
        for (CreateWarehouseTransferRequest.Line line : req.lines()) {
            if (line.skuId() == null || line.skuId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调拨行必须填写 skuId");
            }
            if (line.quantity() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "调拨数量必须大于 0：sku=" + line.skuId().trim() + " quantity=" + line.quantity());
            }
            if (line.batchNo() == null || line.batchNo().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "调拨行必须填写批次号（发货按 SKU+批次扣减库存）：sku=" + line.skuId());
            }
            if (line.expiryDate() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "调拨行必须填写有效期（收货入库要求 expiry_date 非空）：sku=" + line.skuId()
                                + " 批次=" + line.batchNo().trim());
            }
            WarehouseService.LotSpec source = warehouseService.requireWarehouseLotDates(
                    from, line.skuId().trim(), line.batchNo().trim());
            if (!source.expiryDate().equals(line.expiryDate())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "调拨效期与源批次不一致：sku=" + line.skuId().trim()
                                + " batch=" + line.batchNo().trim()
                                + " 源批次到期=" + source.expiryDate()
                                + " 录入=" + line.expiryDate());
            }
            warehouseService.requireBin(from, line.fromBinId());
        }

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
        // 发货前整单复核（存量草稿/直写脏行兜底）：任一行数量非正或效期与源批次
        // 不一致，整单拒绝且一行不扣。
        for (WarehouseTransferLine line : lines) {
            if (line.getQuantity() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "调拨数量必须大于 0：sku=" + line.getSkuId() + " quantity=" + line.getQuantity());
            }
            WarehouseService.LotSpec source = warehouseService.requireWarehouseLotDates(
                    order.getFromWarehouseId(), line.getSkuId(), line.getBatchNo());
            if (line.getExpiryDate() == null || !source.expiryDate().equals(line.getExpiryDate())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "调拨效期与源批次不一致：sku=" + line.getSkuId() + " batch=" + line.getBatchNo()
                                + " 源批次到期=" + source.expiryDate() + " 单据=" + line.getExpiryDate());
            }
        }
        for (WarehouseTransferLine line : lines) {
            warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                    order.getFromWarehouseId(),
                    new WarehouseService.LotSpec(line.getSkuId(), line.getBatchNo(), null, line.getExpiryDate()),
                    -line.getQuantity(), line.getFromBinId(), operatorId, "TRANSFER_OUT", String.valueOf(transferId)));
        }
        // C10 在途资产账：调出仓已扣减，货物占用转入在途账直至收货/损耗/退回结清
        Instant shippedAt = Instant.now();
        if (inTransitMapper != null) {
            for (WarehouseTransferLine line : lines) {
                WarehouseTransferInTransit transit = new WarehouseTransferInTransit();
                transit.setTransferId(transferId);
                transit.setLineId(line.getLineId());
                transit.setFromWarehouseId(order.getFromWarehouseId());
                transit.setToWarehouseId(order.getToWarehouseId());
                transit.setSkuId(line.getSkuId());
                transit.setBatchNo(line.getBatchNo());
                transit.setExpiryDate(line.getExpiryDate());
                transit.setShippedQty(line.getQuantity());
                transit.setStatus("IN_TRANSIT");
                transit.setShippedAt(shippedAt);
                transit.setDueAt(shippedAt.plus(IN_TRANSIT_DUE));
                transit.setCreatedAt(shippedAt);
                transit.setUpdatedAt(shippedAt);
                inTransitMapper.insert(transit);
            }
        }
        order.setStatus("SHIPPED");
        order.setShippedAt(shippedAt);
        order.setUpdatedAt(Instant.now());
        orderMapper.updateById(order);
        auditService.appendLog(operatorId, "WH_TRANSFER_SHIP", TRANSFER, order.getTransferNo(), null);
        return toDto(order);
    }

    private static final java.util.Set<String> TRANSFER_STATUSES = java.util.Set.of(
            CabinetConstants.PROMOTION_STATUS_DRAFT, "SHIPPED", "PARTIALLY_RECEIVED",
            "RECEIVED", "CANCELLED");

    /** 商户可见调拨单（兼容入口：第一页 100 条）。 */
    @Transactional(readOnly = true)
    public List<WarehouseTransferDto> myTransfers(Long userId, String status) {
        return myTransfers(userId, status, 0, 100);
    }

    /**
     * 商户可见调拨单：调入仓须为本人商户自有仓或独占仓（中危17，共享仓不列单）；
     * status 白名单校验（低危：非法 status 此前静默空表冒充无单）；page/size
     * 分页（低危：此前写死 LIMIT 100 无分页，超量单据不可见）。
     */
    @Transactional(readOnly = true)
    public List<WarehouseTransferDto> myTransfers(Long userId, String status, int page, int size) {
        if (merchantScopeService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "商户范围服务未装配");
        }
        String statusFilter = null;
        if (status != null && !status.isBlank()) {
            statusFilter = status.trim().toUpperCase();
            if (!TRANSFER_STATUSES.contains(statusFilter)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "非法 status：" + status);
            }
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        java.util.Set<String> candidateWarehouses = merchantScopeService.allowedDevices(userId).stream()
                .map(d -> d.getHomeWarehouseId())
                .filter(w -> w != null && !w.isBlank())
                .map(String::trim)
                .collect(java.util.stream.Collectors.toSet());
        // 候选仓批量点查（禁逐仓 findById N+1）；merchantId 可空，手工建 map 防 toMap 空值 NPE
        java.util.Map<String, String> merchantByWarehouse = new java.util.HashMap<>();
        if (!candidateWarehouses.isEmpty()) {
            for (com.aicabinet.trade.domain.Warehouse warehouse
                    : warehouseMapper.selectBatchIds(candidateWarehouses)) {
                merchantByWarehouse.put(warehouse.getWarehouseId(), warehouse.getMerchantId());
            }
        }
        java.util.Set<String> warehouses = candidateWarehouses.stream()
                .filter(wh -> merchantScopeService.canMerchantAccessWarehouse(userId, wh,
                        merchantByWarehouse.get(wh)))
                .collect(java.util.stream.Collectors.toSet());
        if (warehouses.isEmpty()) {
            return List.of();
        }
        var q = com.baomidou.mybatisplus.core.toolkit.Wrappers.<WarehouseTransferOrder>lambdaQuery()
                .in(WarehouseTransferOrder::getToWarehouseId, warehouses)
                .orderByDesc(WarehouseTransferOrder::getCreatedAt)
                .last("LIMIT " + s + " OFFSET " + (long) p * s);
        if (statusFilter != null) {
            q.eq(WarehouseTransferOrder::getStatus, statusFilter);
        }
        return orderMapper.selectList(q).stream().map(this::toDto).toList();
    }

    /**
     * 商户自助调拨收货：仅调入仓为本人商户自有仓/独占仓（中危17，共享仓拒绝、
     * 走运营收货），逐行登记口径与后台 receive 完全一致。
     */
    @Transactional
    public WarehouseTransferDto receiveMine(Long userId, Long transferId, ReceiveCommand command) {
        if (merchantScopeService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "商户范围服务未装配");
        }
        WarehouseTransferOrder pre = requireOrder(transferId);
        requireMerchantTransferWarehouse(userId, pre.getToWarehouseId());
        return runWithTransferLock(transferId, () -> {
            WarehouseTransferOrder current = requireOrder(transferId);
            requireMerchantTransferWarehouse(userId, current.getToWarehouseId());
            return doReceive(userId, transferId, command);
        });
    }

    private void requireMerchantTransferWarehouse(Long userId, String warehouseId) {
        String warehouseMerchantId = warehouseId == null ? null
                : warehouseMapper.findById(warehouseId.trim())
                        .map(com.aicabinet.trade.domain.Warehouse::getMerchantId)
                        .orElse(null);
        merchantScopeService.requireMerchantWarehouseAccess(userId, warehouseId,
                warehouseMerchantId);
    }

    public WarehouseTransferDto receive(Long operatorId, Long transferId) {
        return receive(operatorId, transferId, null);
    }

    /**
     * V314：收货并登记在途损耗。
     *
     * @param command 各行实收/损耗登记；<b>必须逐行确认</b>（2026-12-24 拍板：
     *                缺行/null 一律 400，前端可一键全填实收=发运量）
     */
    @Transactional
    public WarehouseTransferDto receive(Long operatorId, Long transferId, ReceiveCommand command) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        return runWithTransferLock(transferId, () -> doReceive(operatorId, transferId, command));
    }

    private WarehouseTransferDto doReceive(Long operatorId, Long transferId, ReceiveCommand command) {
        WarehouseTransferOrder order = requireOrderForUpdate(transferId);
        if (!"SHIPPED".equals(order.getStatus()) && !"PARTIALLY_RECEIVED".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已发运/部分收货可收货");
        }
        // 同一 lineId 重复登记必须拒绝：toMap 合并保留第一条会让第二条实收/损耗静默消失
        if (command != null && command.lines() != null) {
            long distinct = command.lines().stream().map(ReceiveLine::lineId).distinct().count();
            if (distinct != command.lines().size()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "收货登记包含重复行，请合并后重新提交");
            }
        }
        // 运营登记的实收/损耗：key = lineId → 值。必须逐行确认，缺行在下方拒绝。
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
        if (!reported.keySet().containsAll(knownLineIds)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "WH_TRANSFER_RECEIVE_LINES_REQUIRED: 收货必须逐行确认实收数量，缺 "
                            + (knownLineIds.size() - reported.size()) + " 行未登记");
        }
        boolean allSettled = true;
        for (WarehouseTransferLine line : lineMapper.findByTransferId(transferId)) {
            ReceiveLine r = reported.get(line.getLineId());
            // C10 部分收货：登记量是「本次」增量，剩余在途 = 发运 - 累计实收/损耗/退回。
            // 本次未收齐时差额继续留在途账，单据 PARTIALLY_RECEIVED，可再次收货/退回。
            int remaining = line.getQuantity() - line.getReceivedQty()
                    - line.getLossQty() - line.getReturnedQty();
            TransferLossValidator.PartialResult res = TransferLossValidator.validatePartial(
                    remaining,
                    r == null ? null : r.receivedQty(),
                    r == null ? null : r.lossQty(),
                    r == null ? null : r.returnedQty(),
                    r == null ? null : r.lossReason());
            int received = res.received();
            // 接缝审查：成本必须在入仓/退仓改动批次剩余成本之前按调出仓批次预解析，
            // 并随收货/退回携带入仓——此前 binStockChange 不带成本，调入仓批次
            // 成本变未知（混合后整体 null），后续报损/盘点估值被迫走严档或假未知。
            Long receivedCostCents = received > 0 ? warehouseService.resolveBatchCostCents(
                    order.getFromWarehouseId(), line.getSkuId(), line.getBatchNo(), received) : null;
            Long returnedCostCents = res.returned() > 0 ? warehouseService.resolveBatchCostCents(
                    order.getFromWarehouseId(), line.getSkuId(), line.getBatchNo(),
                    res.returned()) : null;
            Long lossCostCents = res.loss() > 0 ? warehouseService.resolveBatchCostCents(
                    order.getFromWarehouseId(), line.getSkuId(), line.getBatchNo(),
                    res.loss()) : null;
            if (received > 0) {
                Long toBinId = r == null ? null : r.toBinId();
                warehouseService.requireBin(order.getToWarehouseId(), toBinId);
                warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                        order.getToWarehouseId(),
                        new WarehouseService.LotSpec(line.getSkuId(), line.getBatchNo(), null, line.getExpiryDate()),
                        received, toBinId, operatorId, "TRANSFER_IN", String.valueOf(transferId),
                        receivedCostCents));
                line.setToBinId(toBinId);
            }
            if (res.returned() > 0) {
                // 退回：入回调出仓原货位（fromBinId），在途占用同步解除
                warehouseService.requireBin(order.getFromWarehouseId(), line.getFromBinId());
                warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                        order.getFromWarehouseId(),
                        new WarehouseService.LotSpec(line.getSkuId(), line.getBatchNo(), null, line.getExpiryDate()),
                        res.returned(), line.getFromBinId(), operatorId,
                        "TRANSFER_RETURN_IN", String.valueOf(transferId), returnedCostCents));
            }
            line.setReceivedQty(line.getReceivedQty() + received);
            line.setLossQty(line.getLossQty() + res.loss());
            line.setReturnedQty(line.getReturnedQty() + res.returned());
            if (res.lossReason() != null) {
                line.setLossReason(res.lossReason());
            }
            if (r != null && blankToNull(r.lossNote()) != null) {
                line.setLossNote(blankToNull(r.lossNote()));
            }
            lineMapper.updateById(line);
            syncInTransitLedger(order, line, res.remainingAfter());
            if (res.loss() > 0) {
                recordTransferLoss(order, line,
                        new TransferLossValidator.Result(received, res.loss(), res.lossReason()),
                        operatorId, lossCostCents);
            }
            if (res.remainingAfter() > 0) {
                allSettled = false;
            }
        }
        order.setStatus(allSettled ? "RECEIVED" : "PARTIALLY_RECEIVED");
        if (allSettled) {
            order.setReceivedAt(Instant.now());
        }
        order.setUpdatedAt(Instant.now());
        orderMapper.updateById(order);
        auditService.appendLog(operatorId,
                allSettled ? "WH_TRANSFER_RECEIVE" : "WH_TRANSFER_PARTIAL_RECEIVE",
                TRANSFER, order.getTransferNo(), null);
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
                                    TransferLossValidator.Result res, Long operatorId,
                                    Long lossCostCents) {
        // CONCURRENCY: 由调拨单确认事务持有 FOR UPDATE 行锁串行推进，本方法只写本次已校验损耗的报损台账与对冲流水。
        String wh = order.getToWarehouseId();
        String refId = String.valueOf(order.getTransferId());
        // 符号口径（与 WarehouseTransferLossLedgerTest 对齐）：ARRIVAL=「发运应收」正数对冲，
        // LOSS=「损耗核销」负数——两条净和为 0（发运时调出仓已扣，调入仓账面本就不含这批），
        // 损耗在报表上读作「损失 10 件」而不是正数。
        saveLossMovement(wh, line, -res.loss(), "TRANSFER_LOSS", refId, operatorId);
        saveLossMovement(wh, line, res.loss(), "TRANSFER_LOSS_ARRIVAL", refId, operatorId);

        int loss = res.loss();
        // 成本由收货入口在入仓/退仓前预解析传入（批次实际成本优先，皆无=null 未知）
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
        entry.setCostCents(lossCostCents == null ? null
                : (int) Math.min(lossCostCents, Integer.MAX_VALUE));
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

    /** V314 单行收货登记；C10 起数量为本次增量，returnedQty=本次退回调出仓量。 */
    public record ReceiveLine(Long lineId, Integer receivedQty, Integer lossQty,
                              String lossReason, String lossNote, Long toBinId,
                              Integer returnedQty) {
        public ReceiveLine(Long lineId, Integer receivedQty, Integer lossQty,
                           String lossReason, String lossNote, Long toBinId) {
            this(lineId, receivedQty, lossQty, lossReason, lossNote, toBinId, null);
        }
    }

    /** 在途账镜像同步（行字段为真值，账表供资产占用查询/超时扫描）。 */
    private void syncInTransitLedger(WarehouseTransferOrder order, WarehouseTransferLine line,
                                     int remainingAfter) {
        if (inTransitMapper == null) {
            return;
        }
        Instant now = Instant.now();
        WarehouseTransferInTransit transit = inTransitMapper.findByLineId(line.getLineId())
                .orElseGet(() -> {
                    // 存量 SHIPPED 单在 V617 前发运、无账行：收货时补建（迁移亦回填，双保险）
                    WarehouseTransferInTransit created = new WarehouseTransferInTransit();
                    created.setTransferId(order.getTransferId());
                    created.setLineId(line.getLineId());
                    created.setFromWarehouseId(order.getFromWarehouseId());
                    created.setToWarehouseId(order.getToWarehouseId());
                    created.setSkuId(line.getSkuId());
                    created.setBatchNo(line.getBatchNo());
                    created.setExpiryDate(line.getExpiryDate());
                    created.setShippedQty(line.getQuantity());
                    created.setShippedAt(order.getShippedAt() == null ? now : order.getShippedAt());
                    created.setDueAt(created.getShippedAt().plus(IN_TRANSIT_DUE));
                    created.setCreatedAt(now);
                    return created;
                });
        transit.setReceivedQty(line.getReceivedQty());
        transit.setLossQty(line.getLossQty());
        transit.setReturnedQty(line.getReturnedQty());
        transit.setStatus(remainingAfter > 0 ? "PARTIALLY_RECEIVED"
                : (line.getReceivedQty() > 0 ? "RECEIVED" : "CLOSED"));
        transit.setLastReceivedAt(now);
        transit.setUpdatedAt(now);
        if (transit.getTransitId() == null) {
            inTransitMapper.insert(transit);
        } else {
            inTransitMapper.updateById(transit);
        }
    }

    /**
     * C10 在途超时扫描：发运超 72h 仍有在途量的调拨单落异常卡（按单去重），
     * 返回本次命中的在途行数。由 WarehouseTransferInTransitScheduler 周期调用。
     */
    @Transactional
    public int scanOverdueInTransit() {
        if (inTransitMapper == null) {
            return 0;
        }
        Instant now = Instant.now();
        List<WarehouseTransferInTransit> overdue = inTransitMapper.findOverdue(now, 200);
        java.util.Map<Long, List<WarehouseTransferInTransit>> byTransfer = overdue.stream()
                .filter(t -> t.inTransitQty() > 0)
                .collect(java.util.stream.Collectors.groupingBy(
                        WarehouseTransferInTransit::getTransferId));
        int hit = 0;
        for (var entry : byTransfer.entrySet()) {
            // 先定向 CAS 标记（只写 overdue_alerted_at/updated_at + 状态/在途量条件），
            // 扫描期间已被收货结清的行 CAS 返回 0：不计命中、不落异常卡，
            // 更不全字段 updateById 覆盖收货刚写的 received/loss/returned/status。
            java.util.List<WarehouseTransferInTransit> marked = new java.util.ArrayList<>();
            for (WarehouseTransferInTransit t : entry.getValue()) {
                if (inTransitMapper.markOverdueAlertedIfStillInTransit(t.getTransitId(), now) == 1) {
                    t.setOverdueAlertedAt(now);
                    t.setUpdatedAt(now);
                    marked.add(t);
                }
            }
            if (marked.isEmpty()) {
                continue;
            }
            hit += marked.size();
            if (opsExceptionService != null) {
                int qty = marked.stream()
                        .mapToInt(WarehouseTransferInTransit::inTransitQty).sum();
                opsExceptionService.report("TRANSFER_IN_TRANSIT_OVERDUE", "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                        "transfer:" + entry.getKey(),
                        "调拨在途超时未收货（超72h）",
                        "transferId=" + entry.getKey() + " 在途量=" + qty
                                + " 明细行=" + marked.size()
                                + "，请核实收货/退回/损耗登记");
            }
        }
        return hit;
    }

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
                        l.getReceivedQty(), l.getLossQty(), l.getLossReason(), l.getLossNote(),
                        l.getReturnedQty(),
                        Math.max(0, l.getQuantity() - l.getReceivedQty() - l.getLossQty()
                                - l.getReturnedQty())))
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
