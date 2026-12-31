package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.constants.StocktakeDiffReason;
import com.aicabinet.common.dto.*;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.BatchCostAllocator;
import com.aicabinet.trade.support.SkuOnShelf;
import com.aicabinet.trade.support.SkuStockLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class WarehouseService {
    private static final Logger log = LoggerFactory.getLogger(WarehouseService.class);
    /** 出库单备注里最多列举的半满足条目数，超出只报计数——避免长清单淹没备注。 */
    private static final int SHORTFALL_NOTE_ITEMS = 10;
    private static final String QUANTITY_MUST_BE_POSITIVE = "quantity must be positive";
    private static final String IN_TRANSIT = "IN_TRANSIT";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String WAREHOUSE = "warehouse";
    private static final String RECEIVED = "RECEIVED";
    private static final String SHIPPED = "SHIPPED";
    private static final String PARTIAL = "PARTIAL";
    private static final String PICKED = "PICKED";
    private static final String READY = "READY";
    /**
     * 负责人变更审计（CB-070 第 4 点，2026-10-27）。targetType 用大写 {@code WAREHOUSE} 而非表名小写，
     * 是为了与通用数据管理通道对齐——那条通道写 {@code table.toUpperCase()}（AdminDataManageService#updateRow），
     * **同一条列**两条通道必须能在审计页里被同一个对象筛子捞出来。
     */
    private static final String AUDIT_ACTION_MANAGER = "WAREHOUSE_MANAGER";
    private static final String AUDIT_TARGET_WAREHOUSE = "WAREHOUSE";


    private final WarehouseMapper warehouseRepository;
    private final WarehouseInventoryMapper inventoryRepository;
    private final WarehouseInboundMapper inboundRepository;
    private final WarehouseInboundLineMapper inboundLineRepository;
    private final WarehouseOutboundMapper outboundRepository;
    private final WarehouseOutboundLineMapper outboundLineRepository;
    private final WarehouseMovementMapper movementRepository;
    private final DeviceSkuInventoryMapper deviceInventoryRepository;
    private final ReplenishmentTaskMapper taskRepository;
    private final ReplenishmentRouteMapper routeRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final DeviceSlotService deviceSlotService;
    private final SalesVelocityService salesVelocityService;
    private final InTransitService inTransitService;
    private final InventoryLotService inventoryLotService;
    private final DistributedLockService distributedLockService;
    private final DisplaySnapshotHelper displaySnapshotHelper;
    private final DeviceInfoMapper deviceInfoRepository;
    private final WarehouseSupplierIdService warehouseSupplierIdService;
    private final UserInfoMapper userInfoRepository;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final AdminAuditService auditService;
    private final WarehouseManagerMapper warehouseManagerRepository;
    private final WarehouseBinMapper binRepository;
    private final WarehouseBinStockMapper binStockRepository;
    private final WarehouseService self;

    /** 任务A统一展示回填（可选注入，不改构造器签名）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    /** V658 非自营仓归属商户存在性校验（可选注入，不改构造器签名；生产环境必注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MerchantMapper merchantRepository;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public WarehouseService(WarehouseMapper warehouseRepository,
                            WarehouseInventoryMapper inventoryRepository,
                            WarehouseInboundMapper inboundRepository,
                            WarehouseInboundLineMapper inboundLineMapper,
                            WarehouseOutboundMapper outboundRepository,
                            WarehouseOutboundLineMapper outboundLineRepository,
                            WarehouseMovementMapper movementRepository,
                            DeviceSkuInventoryMapper deviceInventoryRepository,
                            ReplenishmentTaskMapper taskRepository,
                            ReplenishmentRouteMapper routeRepository,
                            SkuCatalogMapper skuCatalogRepository,
                            DeviceSlotService deviceSlotService,
                            SalesVelocityService salesVelocityService,
                            InTransitService inTransitService,
                            InventoryLotService inventoryLotService,
                            DistributedLockService distributedLockService,
                            DisplaySnapshotHelper displaySnapshotHelper,
                            DeviceInfoMapper deviceInfoRepository,
                            WarehouseSupplierIdService warehouseSupplierIdService,
                            UserInfoMapper userInfoRepository,
                            PermissionService permissionService,
                            MerchantScopeService merchantScopeService,
                            AdminAuditService auditService,
                            WarehouseManagerMapper warehouseManagerRepository,
                            WarehouseBinMapper binRepository,
                            WarehouseBinStockMapper binStockRepository,
                            @Lazy WarehouseService self) {
        this.warehouseRepository = warehouseRepository;
        this.inventoryRepository = inventoryRepository;
        this.inboundRepository = inboundRepository;
        this.inboundLineRepository = inboundLineMapper;
        this.outboundRepository = outboundRepository;
        this.outboundLineRepository = outboundLineRepository;
        this.movementRepository = movementRepository;
        this.deviceInventoryRepository = deviceInventoryRepository;
        this.taskRepository = taskRepository;
        this.routeRepository = routeRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.deviceSlotService = deviceSlotService;
        this.salesVelocityService = salesVelocityService;
        this.inTransitService = inTransitService;
        this.inventoryLotService = inventoryLotService;
        this.distributedLockService = distributedLockService;
        this.displaySnapshotHelper = displaySnapshotHelper;
        this.deviceInfoRepository = deviceInfoRepository;
        this.warehouseSupplierIdService = warehouseSupplierIdService;
        this.userInfoRepository = userInfoRepository;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.warehouseManagerRepository = warehouseManagerRepository;
        this.binRepository = binRepository;
        this.binStockRepository = binStockRepository;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public List<WarehouseDto> listWarehouses() {
        return self.listWarehousesPage(null, 0, 500).items();
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseDto> listWarehousesPage(String keyword, int page, int size) {
        return listWarehousesPage(keyword, page, size, null);
    }

    /** §11#83：仓库范围下推分页——warehouseIds null=不限 / 空集=零范围（空页）/ 非空=IN 下推。 */
    public PageResult<WarehouseDto> listWarehousesPage(
            String keyword, int page, int size, java.util.Collection<String> warehouseIds) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 500);
        var result = warehouseRepository.searchPage(keyword, p, s, warehouseIds);
        List<WarehouseDto> items = result.getRecords().stream().map(this::toWarehouseDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public List<WarehouseInventoryDto> listInventory(String warehouseId) {
        String wh = resolveWarehouseId(warehouseId);
        return inventoryRepository.findByWarehouseIdOrderByExpiryDateAsc(wh).stream()
                .filter(i -> i.getQuantity() > 0)
                .map(this::toInventoryDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseInventoryDto> listInventoryPage(
            String warehouseId, String keyword, int page, int size) {
        String wh = resolveWarehouseId(warehouseId);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = inventoryRepository.searchPage(wh, keyword, p, s);
        List<WarehouseInventoryDto> items = result.getRecords().stream()
                .map(this::toInventoryDto)
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /**
     * V320 仓库侧近效期预警（缺口 #6）。
     *
     * <p>🔴 <b>为什么不物化「预警任务表」</b>：设备侧的 `PullOffTask` 需要物化，
     * 是因为它要**驱动「下架」这个动作**；仓库侧只是「提醒哪些批次快到期」，
     * **没有动作要驱动**。物化反而会引入「过期了但任务还开着」的清理问题。
     *
     * <p>✅ 数据与索引都现成：`warehouse_inventory.expiry_date` 有值，
     * 且有索引 {@code idx_wh_inv_expiry (warehouse_id, expiry_date)}。
     *
     * @param daysAhead 提前多少天算近效期；默认 30
     */
    /**
     * 仓库数据范围下推集合（与 OpsWarehouseAdminService.pushdownWarehouseIds 同口径）：
     * null = 全局不限；空集 = 零范围；非空 = 账号可见设备 home_warehouse_id 集合。
     * 盘点/货位服务经此复用同一判据，避免再写一套范围逻辑。
     */
    public java.util.Collection<String> pushdownWarehouseIds(Long operatorId) {
        if (operatorId == null || merchantScopeService.isGlobalScope(operatorId)) {
            return null;
        }
        return merchantScopeService.allowedDevices(operatorId).stream()
                .map(DeviceInfo::getHomeWarehouseId)
                .filter(w -> w != null && !w.isBlank())
                .map(String::trim)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseExpiryAlertDto> listExpiryAlertsPage(
            String warehouseId, Integer daysAhead, int page, int size) {
        return listExpiryAlertsPage(warehouseId, null, daysAhead, page, size);
    }

    /** warehouseIds 非 null 时为范围下推（空白 warehouseId = 范围内全部仓，不再 403/默认仓）。 */
    @Transactional(readOnly = true)
    public PageResult<WarehouseExpiryAlertDto> listExpiryAlertsPage(
            String warehouseId, java.util.Collection<String> warehouseIds,
            Integer daysAhead, int page, int size) {
        return listExpiryAlertsPage(warehouseId, warehouseIds, null, daysAhead, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseExpiryAlertDto> listExpiryAlertsPage(
            String warehouseId, java.util.Collection<String> warehouseIds, String keyword,
            Integer daysAhead, int page, int size) {
        int days = WarehouseExpiryAlert.clampDaysAhead(daysAhead);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = inventoryRepository.findExpiringPage(warehouseId, warehouseIds, keyword, days, p, s);
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        List<WarehouseExpiryAlertDto> items = result.getRecords().stream()
                .map(i -> toExpiryAlertDto(i, today))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /**
     * 剩余天数与紧急度交给 {@link WarehouseExpiryAlert}——
     * 🔴 刻意不写在这里：写成私有方法的话，测试只能「抄一份」，
     * 而抄一份的测试改实现不会变红（假测试）。
     */
    private WarehouseExpiryAlertDto toExpiryAlertDto(WarehouseInventory i, java.time.LocalDate today) {
        java.time.LocalDate expiry = i.getExpiryDate();
        int days = WarehouseExpiryAlert.daysRemaining(today, expiry);
        return new WarehouseExpiryAlertDto(
                i.getInventoryId(), i.getWarehouseId(), i.getSkuId(), i.getBatchNo(),
                expiry, i.getQuantity(), days,
                WarehouseExpiryAlert.isExpired(days),
                WarehouseExpiryAlert.urgency(days));
    }

    @Transactional(readOnly = true)
    public List<WarehouseMovementDto> listMovements(String warehouseId) {
        String wh = resolveWarehouseId(warehouseId);
        return movementRepository.findTop100ByWarehouseIdOrderByCreatedAtDesc(wh).stream()
                .map(this::toMovementDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseMovementDto> listMovementsPage(
            String warehouseId, String keyword, int page, int size) {
        String wh = resolveWarehouseId(warehouseId);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = movementRepository.searchPage(wh, keyword, p, s);
        List<WarehouseMovementDto> items = result.getRecords().stream()
                .map(this::toMovementDto)
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /** 手工入库提交前校验（只校验不落库存）：委托解析写入仓 + 校验仓库存在且为有主仓。 */
    public String validateManualInboundWarehouse(Long operatorId, String warehouseId) {
        String wh = resolveWriteWarehouseId(warehouseId, operatorId);
        warehouseRepository.findById(wh).orElseThrow(() -> notFound(WAREHOUSE));
        requireManagedOutboundWarehouse(wh);
        return wh;
    }

    /** 手工入库明细校验（提交时与审批落账时共用，只校验不落库存）。 */
    public void validateManualInboundLines(List<WarehouseInboundLineDto> lines) {
        if (lines == null || lines.isEmpty()) {
            throw badRequest("lines required");
        }
        for (WarehouseInboundLineDto dto : lines) {
            if (dto == null) {
                throw badRequest("inbound line required");
            }
            validateInboundLine(dto);
        }
    }

    /**
     * 手工入库落账原语：HTTP 入口不再直调（先经 {@link WarehouseInboundApprovalService} 审批），
     * 仅在审批通过后由该服务按快照调用（保留提交人作为经办人记录）。
     */
    @Transactional
    public WarehouseInboundRequest inbound(Long operatorId, WarehouseInboundRequest request) {
        return doInbound(operatorId, request, false);
    }

    /**
     * 审批通过后的落账入口（2026-12-24 审查 M-7）：权限与仓库范围已由审批闸
     * （ops:warehouse:edit 或 ops:approval:list + 仓库范围）校验，这里不再按操作人重查
     * 「仓库负责人」写权限——否则提交人被调离负责人后审批通过会 403 卡单，仅持审批权限的
     * 审批人也无法独立完成落账。数据/仓库状态/无主仓校验照旧。
     */
    @Transactional
    public WarehouseInboundRequest inboundOnApproved(Long operatorId, WarehouseInboundRequest request) {
        return doInbound(operatorId, request, true);
    }

    private WarehouseInboundRequest doInbound(Long operatorId, WarehouseInboundRequest request,
                                             boolean approvedSettlement) {
        if (request.requestId() == null || request.requestId().isBlank() || request.requestId().length() > 128) {
            throw badRequest("requestId required and must be at most 128 characters");
        }
        // P1-31：写路径必须落到「本人负责的仓」，空白仓不再回退任意 ACTIVE 仓；
        // 审批通过路径已由审批闸校验过权限与仓库范围，只校验请求仓号非空。
        String wh = approvedSettlement
                ? requireApprovedWarehouseId(request.warehouseId())
                : resolveWriteWarehouseId(request.warehouseId(), operatorId);
        warehouseRepository.findByIdForUpdate(wh).orElseThrow(() -> notFound(WAREHOUSE));
        WarehouseInboundRequest canonical = new WarehouseInboundRequest(wh, request.refNo(), request.notes(),
                request.lines(), request.requestId(), null);
        Optional<WarehouseInbound> replay = inboundRepository.findByWarehouseIdAndRequestId(
                wh, operatorId, request.requestId());
        if (replay.isPresent()) {
            WarehouseInbound existing = replay.get();
            if (!canonical.toString().equals(existing.getRequestPayload())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "requestId 已用于其它入库内容");
            }
            return new WarehouseInboundRequest(wh, request.refNo(), request.notes(), request.lines(),
                    request.requestId(), existing.getInboundId());
        }
        // 审计 P2-8（复核修正）：与出库侧/P2-5 同宽严——无论显式指定还是默认兜底，
        // 手工入库一律禁止落无主仓（货进无主仓后 resolveOutboundWarehouseId 拒绝出库，
        // 库存搁浅）。首版只拦「空白兜底」，显式传无主仓仍可入库。
        requireManagedOutboundWarehouse(wh);
        if (request.lines() == null || request.lines().isEmpty()) {
            throw badRequest("lines required");
        }
        WarehouseInbound inbound = new WarehouseInbound();
        inbound.setWarehouseId(wh);
        inbound.setRefNo(request.refNo());
        inbound.setNotes(request.notes());
        inbound.setOperatorId(operatorId);
        inbound.setRequestId(request.requestId());
        inbound.setRequestPayload(canonical.toString());
        inbound = inboundRepository.save(inbound);

        for (WarehouseInboundLineDto dto : request.lines()) {
            validateInboundLine(dto);
            WarehouseInboundLine line = new WarehouseInboundLine();
            line.setInboundId(inbound.getInboundId());
            line.setSkuId(dto.skuId());
            line.setBatchNo(dto.batchNo());
            line.setProductionDate(dto.productionDate());
            line.setExpiryDate(dto.expiryDate());
            line.setQuantity(dto.quantity());
            inboundLineRepository.save(line);
            addWarehouseStock(wh, dto.skuId(), dto.batchNo(), dto.productionDate(), dto.expiryDate(), dto.quantity());
            recordWarehouseMovement(wh, dto.skuId(), dto.batchNo(),
                    new MovementSpec("MANUAL_INBOUND", dto.quantity(), "WAREHOUSE_INBOUND",
                            String.valueOf(inbound.getInboundId()), operatorId));
        }
        return new WarehouseInboundRequest(wh, request.refNo(), request.notes(), request.lines(),
                request.requestId(), inbound.getInboundId());
    }

    @Transactional
    public void receivePurchaseStock(PurchaseReceiveCommand command) {
        // CONCURRENCY: 入库单/明细同事务 INSERT；库存累加走 addWarehouseStock 的 runWithStockLock(Redis 锁)+批次行 FOR UPDATE 串行，流水同事务
        if (command.qty() <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        String wh = resolveWriteWarehouseId(command.warehouseId(), command.operatorId());
        warehouseRepository.findById(wh).orElseThrow(() -> notFound(WAREHOUSE));
        // 审计批次4：治理收口到库存原语层（上游 ProcurementService 已挡，此处纵深）——
        // 采购入库不允许落无主仓（与 inbound/P2-8 同宽严）。
        requireManagedOutboundWarehouse(wh);
        LotSpec lot = command.lot();
        String refType = command.refType();
        String refId = command.refId();
        WarehouseInbound inbound = new WarehouseInbound();
        inbound.setWarehouseId(wh);
        inbound.setRefNo(refType + "-" + refId);
        inbound.setNotes("purchase receive");
        inbound.setOperatorId(command.operatorId());
        if ("PURCHASE_ORDER".equals(refType)) {
            inbound.setPurchaseOrderId(parseLongOrNull(refId));
        }
        inbound = inboundRepository.save(inbound);

        WarehouseInboundLine line = new WarehouseInboundLine();
        line.setInboundId(inbound.getInboundId());
        line.setSkuId(lot.skuId());
        line.setBatchNo(lot.batchNo());
        line.setProductionDate(lot.productionDate());
        line.setExpiryDate(lot.expiryDate());
        line.setQuantity(command.qty());
        line.setUnitCostCents(command.unitCostCents());
        line.setTotalCostCents(command.totalCostCents());
        inboundLineRepository.save(line);

        addWarehouseStock(wh, lot.skuId(), lot.batchNo(), lot.productionDate(), lot.expiryDate(),
                command.qty(), command.totalCostCents());
        recordWarehouseMovement(wh, lot.skuId(), lot.batchNo(),
                new MovementSpec("PURCHASE_RECEIVE", command.qty(), refType, refId, command.operatorId()));
    }

    public record PurchaseReceiveCommand(String warehouseId, LotSpec lot, int qty, int unitCostCents,
                                           Long operatorId, String refType, String refId,
                                           /** V644 本次收货总成本（整数分）；null=未知。 */
                                           Long totalCostCents) {
        public PurchaseReceiveCommand(String warehouseId, LotSpec lot, int qty, int unitCostCents,
                                      Long operatorId, String refType, String refId) {
            this(warehouseId, lot, qty, unitCostCents, operatorId, refType, refId, null);
        }
    }

    @Transactional
    public void returnPurchaseStock(String warehouseId, String skuId, String batchNo, int qty,
                                    Long binId, Long operatorId, String refType, String refId) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        // P1-31：与 inbound / 盘点调整同一道写路径闸门
        String wh = resolveWriteWarehouseId(warehouseId, operatorId);
        warehouseRepository.findById(wh).orElseThrow(() -> notFound(WAREHOUSE));
        requireManagedOutboundWarehouse(wh);
        requireBin(wh, binId);
        deductAvailableWarehouseStock(wh, skuId, batchNo, qty);
        deductBinStock(binId, skuId, batchNo, qty);
        recordWarehouseMovement(wh, skuId, batchNo,
                new MovementSpec("PURCHASE_RETURN", -qty, refType, refId, operatorId, binId));
    }

    /**
     * 批次2 采购退货作废的仓库加回：与 {@link #returnPurchaseStock} 严格镜像
     * （总仓 + 货位同增、流水 PURCHASE_RETURN_VOID 正量），日期传 null 保留批次行原效期。
     */
    @Transactional
    public void restorePurchaseReturnStock(String warehouseId, String skuId, String batchNo, int qty,
                                           Long binId, Long operatorId, String refType, String refId) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        String wh = resolveWriteWarehouseId(warehouseId, operatorId);
        warehouseRepository.findById(wh).orElseThrow(() -> notFound(WAREHOUSE));
        requireManagedOutboundWarehouse(wh);
        requireBin(wh, binId);
        addWarehouseStock(wh, skuId, batchNo, null, null, qty,
                resolveBatchCostCents(wh, skuId, batchNo, qty));
        addBinStock(binId, skuId, batchNo, null, null, qty);
        recordWarehouseMovement(wh, skuId, batchNo,
                new MovementSpec("PURCHASE_RETURN_VOID", qty, refType, refId, operatorId, binId));
    }

    /**
     * 第10轮批次3 下架退仓入账：柜机下架货退回目标仓总账并携带批次成本
     * （costCents=null 表示成本未知，混合后该批次成本显式未知不假 0），流水
     * PULL_OFF_RETURN 留痕。货位由仓库后续上架作业分配（同手工入库只入总账口径）。
     */
    @Transactional
    public void returnPullOffStock(String warehouseId, String skuId, String batchNo,
                                   java.time.LocalDate productionDate, java.time.LocalDate expiryDate,
                                   int qty, Long costCents, Long operatorId, String refId) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        String wh = resolveWriteWarehouseId(warehouseId, operatorId);
        warehouseRepository.findById(wh).orElseThrow(() -> notFound(WAREHOUSE));
        requireManagedOutboundWarehouse(wh);
        addWarehouseStock(wh, skuId, batchNo, productionDate, expiryDate, qty, costCents);
        recordWarehouseMovement(wh, skuId, batchNo,
                new MovementSpec("PULL_OFF_RETURN", qty, "REPLENISH", refId, operatorId));
    }

    /**
     * 盘点差异调整：把账面库存直接对齐到实盘数量，并记录库存流水。
     *
     * <p>差量基准取<strong>过账时刻的当前账面</strong>（行锁内读取），不用建单时的快照
     * {@code bookQty}：建单→过账窗口内的收货/发运若按快照差量二次应用会静默错账，
     * 且 STOCKTAKE 流水恒自洽、「期初+Σ流水=余额」巡检无法发现（审计 P1-3）。</p>
     */
    @Transactional
    public void adjustStocktake(StocktakeAdjustCommand command) {
        // CONCURRENCY: 批次 Redis 锁 + 总仓/货位行 FOR UPDATE，盘点差量与两账更新同临界区。
        String wh = resolveWriteWarehouseId(command.warehouseId(), command.operatorId());
        warehouseRepository.findById(wh).orElseThrow(() -> notFound(WAREHOUSE));
        LotSpec lot = command.lot();
        requireBin(wh, command.binId());
        runWithStockLock(wh, lot.skuId(), lot.batchNo(), () -> {
            WarehouseInventory inv = inventoryRepository
                    .findByWarehouseIdAndSkuIdAndBatchNoForUpdate(wh, lot.skuId(), lot.batchNo())
                    .orElseGet(() -> {
                        WarehouseInventory n = new WarehouseInventory();
                        n.setWarehouseId(wh);
                        n.setSkuId(lot.skuId());
                        n.setBatchNo(lot.batchNo());
                        n.setProductionDate(lot.productionDate());
                        n.setExpiryDate(lot.expiryDate());
                        return n;
                    });
            int current = Math.max(0, inv.getQuantity());
            int binCurrent = binStockRepository
                    .findByBinIdAndSkuIdAndBatchNoForUpdate(command.binId(), lot.skuId(), lot.batchNo())
                    .map(row -> Math.max(0, row.getQuantity()))
                    .orElse(0);
            // 第10轮批次1盘点审批绕过：审批/复核看的是建单快照 diff，过账 delta 却按
            // 当前量重算——过账前入库+1000 可把实际差异放大免审。当前量与快照不一致
            // 整笔 409，须重新盘点/复核后过账（不冻结全仓）。
            if (command.expectedBookQty() != null && binCurrent != command.expectedBookQty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "盘点账面已变化：sku=" + lot.skuId() + " batch=" + lot.batchNo()
                                + " 建单快照=" + command.expectedBookQty() + " 当前=" + binCurrent
                                + "，请重新盘点复核后再过账");
            }
            int delta = command.countedQty() - binCurrent;
            if (delta == 0) {
                return null;
            }
            // 🔴 V312：分类必须与差异方向一致。
            //   把盘盈分类（MISENTRY_GAIN等）填到盘亏行上，统计会把「货多了」
            //   算成「货少了」—— 方向直接反掉，且这种错误在报表上很难看出来。
            //   校验放在改库存**之前**：错了就不该产生任何库存变动。
            if (!StocktakeDiffReason.matchesDirection(delta, command.diffReason())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "盘点差异原因与差异方向不匹配（delta=" + delta
                                + " 表示" + (delta < 0 ? "盘亏" : "盘盈")
                                + "，但分类是 " + command.diffReason() + "）");
            }
            int newTotal = addExactQuantity(current, delta);
            if (newTotal < 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "盘点后总仓库存超出有效范围");
            }
            // 🔴 §11#81（2026-12-06）：过账只比总量、不比预留 —— 总账可以被压到低于
            // DRAFT/PICKED 出库单的预留占用，出库单发运时 available(=总量−预留) 恒 ≤0，
            // 永久卡死（清理只收空草稿，带预留的在途单不回收）。过账前必须保证
            // newTotal ≥ 该仓该批次出库预留占用；不够就拒绝并给出可执行的处置。
            int reserved = outboundLineRepository.sumAllocatedQty(wh, lot.skuId(), lot.batchNo());
            if (newTotal < reserved) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "盘点后总账 " + newTotal + " 低于该批次出库预留占用 " + reserved
                                + "，会把在途出库单永久卡死；请先完成/取消相关出库单，或修正实盘数");
            }
            // V644 成本余额随盘点差异走：盘亏按剩余成本精确分摊扣减；盘盈成本未知，
            // 与已有已知成本混合后整体未知（null），不假装已知。
            if (delta < 0) {
                allocateCostOnDeduct(inv, Math.min(-delta, Math.max(0, inv.getQuantity())));
            } else if (inv.getQuantity() > 0) {
                inv.setCostRemainingCents(null);
            }
            inv.setQuantity(newTotal);
            if (inv.getProductionDate() == null) inv.setProductionDate(lot.productionDate());
            if (inv.getExpiryDate() == null) inv.setExpiryDate(lot.expiryDate());
            inventoryRepository.save(inv);
            clearCostRemainingIfNull(inv);
            if (delta > 0) {
                addBinStock(command.binId(), lot.skuId(), lot.batchNo(),
                        lot.productionDate(), lot.expiryDate(), delta);
            } else {
                deductBinStock(command.binId(), lot.skuId(), lot.batchNo(), -delta);
            }
            recordWarehouseMovement(wh, lot.skuId(), lot.batchNo(),
                    new MovementSpec("STOCKTAKE", delta, "STOCKTAKE", String.valueOf(command.stocktakeId()),
                            command.operatorId(), command.binId()));
            return null;
        });
    }

    public record LotSpec(String skuId, String batchNo, LocalDate productionDate, LocalDate expiryDate) {}

    public record StocktakeAdjustCommand(String warehouseId, LotSpec lot, int countedQty,
                                         Long binId, Long operatorId, Long stocktakeId,
                                         /** V312盘点差异原因分类；null = 未分类（不强制填）。 */
                                         String diffReason,
                                         /** 建单快照账面量（货位口径）；过账时当前量须与之一致。 */
                                         Integer expectedBookQty) {
        public StocktakeAdjustCommand(String warehouseId, LotSpec lot, int countedQty,
                                      Long binId, Long operatorId, Long stocktakeId,
                                      String diffReason) {
            this(warehouseId, lot, countedQty, binId, operatorId, stocktakeId, diffReason, null);
        }
    }

    /** 货位操作同步仓库总库存：入库/出库调整仓库账面并记录流水；移库 delta=0 仅留痕。 */
    @Transactional
    public void binStockChange(BinStockChangeCommand command) {
        if (command.deltaQty() == 0) {
            return;
        }
        String wh = resolveWriteWarehouseId(command.warehouseId(), command.operatorId());
        warehouseRepository.findById(wh).orElseThrow(() -> notFound(WAREHOUSE));
        LotSpec lot = command.lot();
        requireBin(wh, command.binId());
        if (command.deltaQty() > 0) {
            // MA-109：入库方向与 inbound 三处同闸——P2-8 治理原只罩三个入口，
            // 货位入库/调拨收货复用本原语时显式传无主仓照样进（库存搁浅）
            requireManagedOutboundWarehouse(wh);
            addWarehouseStock(wh, lot.skuId(), lot.batchNo(), lot.productionDate(), lot.expiryDate(),
                    command.deltaQty(), command.costCents());
            addBinStock(command.binId(), lot.skuId(), lot.batchNo(),
                    lot.productionDate(), lot.expiryDate(), command.deltaQty());
        } else {
            deductAvailableWarehouseStock(wh, lot.skuId(), lot.batchNo(), -command.deltaQty());
            deductBinStock(command.binId(), lot.skuId(), lot.batchNo(), -command.deltaQty());
        }
        recordWarehouseMovement(wh, lot.skuId(), lot.batchNo(),
                new MovementSpec("BIN_STOCK", command.deltaQty(), command.refType(), command.refId(),
                        command.operatorId(), command.binId()));
    }

    public record BinStockChangeCommand(String warehouseId, LotSpec lot, int deltaQty,
                                        Long binId, Long operatorId, String refType, String refId,
                                        /** V644 入库方向携带的批次成本（整数分）；null=未知。 */
                                        Long costCents) {
        public BinStockChangeCommand(String warehouseId, LotSpec lot, int deltaQty,
                                     Long binId, Long operatorId, String refType, String refId) {
            this(warehouseId, lot, deltaQty, binId, operatorId, refType, refId, null);
        }
    }

    /**
     * 批次成本估值（第10轮批次3）：批次实际成本优先——①仓库批次剩余成本精确分摊；
     * ②同仓同批次入库总成本精确分摊；③目录每件采购价按件装精确分摊（估算）；
     * ④皆无返回 null=未知，禁止回退售价或记 0。调用方对 null 走严档/审批。
     *
     * <p>部分覆盖口径：批次成本行数量小于请求数量（数据不一致）时，已覆盖部分按
     * 批次成本计、未覆盖余量才回落目录价估算——此前整量回落目录价（或 allocate
     * 封顶只回全部剩余成本），会高估/低估审批阈值判定金额。余量无目录价可估时
     * 返回 null=未知（严档），不拿已覆盖部分冒充整量成本。</p>
     */
    @Transactional(readOnly = true)
    public Long resolveBatchCostCents(String warehouseId, String skuId, String batchNo, int qty) {
        if (qty <= 0 || skuId == null) {
            return null;
        }
        if (warehouseId != null && batchNo != null && !batchNo.isBlank()) {
            WarehouseInventory inv = inventoryRepository
                    .findByWarehouseIdAndSkuIdAndBatchNo(warehouseId, skuId, batchNo)
                    .orElse(null);
            if (inv != null && inv.getCostRemainingCents() != null && inv.getQuantity() > 0) {
                return costWithCatalogRemainder(skuId, qty,
                        inv.getCostRemainingCents(), inv.getQuantity());
            }
            WarehouseInboundLine costLine = inboundLineRepository.latestTotalCostLine(
                    warehouseId, skuId, batchNo);
            if (costLine != null && costLine.getTotalCostCents() != null
                    && costLine.getQuantity() > 0) {
                return costWithCatalogRemainder(skuId, qty,
                        costLine.getTotalCostCents(), costLine.getQuantity());
            }
            Integer unitCost = inboundLineRepository.latestUnitCostCents(warehouseId, skuId, batchNo);
            if (unitCost != null && unitCost > 0) {
                return (long) unitCost * qty;
            }
        }
        return catalogCostCents(skuId, qty);
    }

    /** 批次成本覆盖 coveredQty 件、余量回落目录价；余量无目录价返回 null=未知。 */
    private Long costWithCatalogRemainder(String skuId, int qty,
                                          long coveredTotalCents, int coveredQty) {
        int covered = Math.min(qty, coveredQty);
        long coveredCost = BatchCostAllocator.allocate(coveredTotalCents, coveredQty, covered);
        if (covered >= qty) {
            return coveredCost;
        }
        Long remainderCost = catalogCostCents(skuId, qty - covered);
        return remainderCost == null ? null : coveredCost + remainderCost;
    }

    /** 目录每件采购价按件装分摊 pieces 件成本；无目录价返回 null=未知。 */
    private Long catalogCostCents(String skuId, int pieces) {
        SkuCatalog sku = skuCatalogRepository.findById(skuId).orElse(null);
        if (sku != null && sku.getPurchaseCostCents() != null && sku.getPurchaseCostCents() > 0) {
            return BatchCostAllocator.caseCostForPieces(
                    sku.getPurchaseCostCents(), sku.getPackQty(), pieces);
        }
        return null;
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentSuggestDto> suggestForDevice(String deviceId) {
        return self.suggestForDevice(deviceId, false);
    }

    /**
     * @param fillToPar true=规划出库：按货道补到 PAR；false=运营建议：仅 minLevel/ROP 触发
     */
    @Transactional(readOnly = true)
    public List<ReplenishmentSuggestDto> suggestForDevice(String deviceId, boolean fillToPar) {
        return onlyOnShelf(doSuggestForDevice(deviceId, fillToPar));
    }

    /** 补货建议展示回填版：设备名/归属仓名/商品名/图 + 建议金额服务端汇总。 */
    @Transactional(readOnly = true)
    public List<com.aicabinet.trade.api.dto.DisplayEnrichedDtos.ReplenishmentSuggestEnriched>
            suggestForDeviceEnriched(String deviceId) {
        return display().enrichSuggests(self.suggestForDevice(deviceId));
    }

    /**
     * 补货建议只收在架商品（2026-10-30 用户拍板）：三条建议腿（货道 PAR / 低库存 / ROP）
     * 原先都不过 sku_catalog.status，下架品照样被建议补货。判据与 lowStockPredicate、
     * 开门柜指标同一条 —— 下架只是档案状态，柜里的实货另走效期/盘点处理。
     */
    private List<ReplenishmentSuggestDto> onlyOnShelf(List<ReplenishmentSuggestDto> rows) {
        if (rows.isEmpty()) {
            return rows;
        }
        Set<String> skuIds = rows.stream().map(ReplenishmentSuggestDto::skuId)
                .filter(s -> s != null && !s.isBlank())
                .collect(Collectors.toSet());
        if (skuIds.isEmpty()) {
            return rows;
        }
        Set<String> onShelf = new java.util.HashSet<>();
        Map<String, String> unitBySku = new HashMap<>();
        for (SkuCatalog sku : skuCatalogRepository.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<SkuCatalog>lambdaQuery()
                        .in(SkuCatalog::getSkuId, skuIds))) {
            if (sku == null || sku.getSkuId() == null || !SkuOnShelf.isOnShelf(sku)) {
                continue;
            }
            onShelf.add(sku.getSkuId());
            if (sku.getUnit() != null && !sku.getUnit().isBlank()) {
                unitBySku.put(sku.getSkuId(), sku.getUnit().trim());
            }
        }
        // V677：商户端已下架（柜×商品行 off_shelf_at 非空）不再进补货建议/备货全集——
        // 判据是柜×SKU 粒度（同一商品在别柜在售仍可补），与 sku_catalog 档案态正交。
        Set<String> deviceIds = rows.stream().map(ReplenishmentSuggestDto::deviceId)
                .filter(d -> d != null && !d.isBlank())
                .collect(Collectors.toSet());
        Set<String> offShelfKeys = new java.util.HashSet<>();
        if (!deviceIds.isEmpty()) {
            for (DeviceSkuInventory off : deviceInventoryRepository.findOffShelfRowsByDeviceIds(deviceIds)) {
                if (off != null && off.getDeviceId() != null && off.getSkuId() != null) {
                    offShelfKeys.add(off.getDeviceId() + "::" + off.getSkuId());
                }
            }
        }
        return rows.stream()
                .filter(r -> onShelf.contains(r.skuId()))
                .filter(r -> !offShelfKeys.contains(r.deviceId() + "::" + r.skuId()))
                .map(r -> r.withUnit(unitBySku.get(r.skuId())))
                .toList();
    }

    /**
     * 「生成备货单」全量视图（2026-10-30 用户拍板）：列出柜内<b>在架商品全集</b>，
     * 建议量为 0 的行也返回——备货员要看整柜现状，不是只挑缺货行。
     *
     * <p>建议量口径仍是「补满」：上限（台账容量 / 货道 PAR）− 账面 − 已领未上柜。
     * 货道柜的商品全集=货道图（同 SKU 多货道聚合），开门柜的商品全集=台账行
     * （`device_slot` 对开门柜是死数据，不参与）。</p>
     */
    @Transactional(readOnly = true)
    public List<ReplenishmentSuggestDto> prepRowsForDevice(String deviceId) {
        String dev = deviceId.trim();
        Map<String, Integer> inTransitBySku = inTransitService.qtyBySkuForDevice(dev);
        Map<String, ReplenishmentSuggestDto> triggered = self.suggestForDevice(deviceId, true).stream()
                .collect(Collectors.toMap(ReplenishmentSuggestDto::skuId, s -> s, (a, b) -> a, java.util.HashMap::new));
        Set<String> lotSkus = inventoryLotService.lotLedgerSkuIds(dev);
        // skuId -> [账面, 上限, 建议(未扣在途)]
        Map<String, int[]> agg = new LinkedHashMap<>();
        if (deviceSlotService.isDoorCabinet(dev)) {
            for (DeviceSkuInventory inv : deviceInventoryRepository.findByIdDeviceId(dev)) {
                String skuId = inv.getId().getSkuId();
                if (skuId == null || skuId.isBlank()) {
                    continue;
                }
                int book = bookQtyForSuggest(dev, skuId, inv.getQuantity(), lotSkus);
                int capacity = inv.getCapacity();
                // 容量未设（0）时不上限，交给触发型建议兜底（不要读成「不用补」）
                int rawSuggest = capacity > 0 ? Math.max(0, capacity - book) : 0;
                agg.put(skuId, new int[] {book, capacity, rawSuggest});
            }
        } else {
            for (SlotReplenishmentSuggestDto slot : deviceSlotService.suggestSlotsForOutboundFillAll(dev)) {
                int cap = Math.max(0, Math.min(slot.parLevel(),
                        slot.maxLevel() > 0 ? slot.maxLevel() : slot.parLevel()));
                int[] a = agg.computeIfAbsent(slot.skuId(), k -> new int[3]);
                a[0] += slot.bookQty();
                a[1] += cap;
                a[2] += slot.suggestQty();
            }
        }
        // 触发型建议里有、全集里没有的 SKU（无台账/无货道的 ROP 腿）：补进来，别漏
        triggered.values().forEach(s -> agg.computeIfAbsent(
                s.skuId(), k -> new int[] {s.currentQty(), s.capacity(), Math.max(0, s.suggestQty())}));
        // 第六轮路C：建议量结合动销——有日均销量时按目标覆盖天数算目标库存并被容量缺口钳制
        // （慢销不再一律补满、快销不顶穿容量）；无动销回落原容量缺口。紧急度同源回填并排序。
        Map<String, SalesVelocityService.SkuVelocity> velocityBySku =
                salesVelocityService.velocityBySku(dev);
        List<ReplenishmentSuggestDto> out = new ArrayList<>();
        agg.forEach((skuId, a) -> {
            ReplenishmentSuggestDto hit = triggered.get(skuId);
            int inTransit = inTransitBySku.getOrDefault(skuId, 0);
            int capacitySuggest = Math.max(0, a[2] - inTransit);
            if (a[1] <= 0 && hit != null) {
                capacitySuggest = Math.max(capacitySuggest, hit.suggestQty());
            }
            SalesVelocityService.SkuVelocity velocity = velocityBySku.get(skuId);
            double avgDaily = velocity == null ? 0 : velocity.avgDailySales();
            int suggest = com.aicabinet.trade.service.support.ReplenishmentUrgency
                    .suggestQtyByCoverage(a[0], inTransit, avgDaily,
                            com.aicabinet.trade.service.support.ReplenishmentUrgency.TARGET_COVER_DAYS,
                            capacitySuggest);
            int lowThreshold = hit == null ? 0 : hit.lowThreshold();
            var urgency = com.aicabinet.trade.service.support.ReplenishmentUrgency
                    .assessLine(a[0], lowThreshold, avgDaily, null, null, null, null);
            out.add(new ReplenishmentSuggestDto(
                    dev, skuId, a[0], a[1], lowThreshold, suggest, inTransit,
                    hit == null ? (velocity == null ? 0 : velocity.soldQty7d()) : hit.soldQty7d(),
                    hit == null ? (velocity == null ? 0 : velocity.soldQty14d()) : hit.soldQty14d(),
                    hit == null ? (velocity == null ? 0 : velocity.ropPoint()) : hit.ropPoint(),
                    hit == null ? "PAR" : hit.suggestReason(),
                    null, urgency.coverageDays(), urgency.rank(), urgency.label()));
        });
        // 与补货建议同一条「只收在架商品」判据（2026-10-30 拍板）：下架品不进货；
        // 拣货顺序=紧急度档 → 覆盖天数低 → 建议量大。
        List<ReplenishmentSuggestDto> onShelf = new ArrayList<>(onlyOnShelf(out));
        onShelf.sort(java.util.Comparator
                .comparingInt((ReplenishmentSuggestDto s) -> s.urgencyRank() == null ? 4 : s.urgencyRank())
                .thenComparing(s -> s.coverageDays() == null ? Double.MAX_VALUE : s.coverageDays())
                .thenComparing(java.util.Comparator.comparingInt(ReplenishmentSuggestDto::suggestQty).reversed())
                .thenComparing(ReplenishmentSuggestDto::skuId));
        return onShelf;
    }

    /**
     * 柜机所属分仓对指定 SKU 的 FEFO 可领量（第六轮路C 分配不足提示）：
     * 未过期批次量 − DRAFT/PICKED 未取消出库预留，与出库分配/商户分仓预检同一口径。
     * 未归仓/柜机不存在返回空表（调用方把可用量记为未知，不冒充 0 短缺）。
     */
    @Transactional(readOnly = true)
    public Map<String, Integer> availableQtyBySkuForDevice(String deviceId, java.util.Collection<String> skuIds) {
        if (deviceId == null || skuIds == null || skuIds.isEmpty()) {
            return new HashMap<>();
        }
        DeviceInfo device = deviceInfoRepository.findById(deviceId.trim()).orElse(null);
        if (device == null || device.getHomeWarehouseId() == null
                || device.getHomeWarehouseId().isBlank()) {
            return new HashMap<>();
        }
        String warehouseId = device.getHomeWarehouseId().trim();
        Map<String, Integer> allocatedBySkuBatch = new HashMap<>();
        for (Object[] row : outboundLineRepository.allocatedBySkuBatch(warehouseId)) {
            String skuId = row[0] == null ? null : String.valueOf(row[0]);
            String batchNo = row[1] == null ? null : String.valueOf(row[1]);
            int qty = row[2] instanceof Number n ? n.intValue() : 0;
            if (skuId != null) {
                allocatedBySkuBatch.merge(skuId + '\u0000' + batchNo, qty, Integer::sum);
            }
        }
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        Map<String, Integer> available = new HashMap<>();
        for (String skuId : skuIds) {
            available.put(skuId, 0);
        }
        List<WarehouseInventory> lots = inventoryRepository.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<WarehouseInventory>lambdaQuery()
                        .eq(WarehouseInventory::getWarehouseId, warehouseId)
                        .in(WarehouseInventory::getSkuId, skuIds)
                        .gt(WarehouseInventory::getQuantity, 0));
        for (WarehouseInventory lot : lots) {
            if (lot.getExpiryDate() != null && lot.getExpiryDate().isBefore(today)) {
                continue;
            }
            int allocated = allocatedBySkuBatch.getOrDefault(
                    lot.getSkuId() + '\u0000' + lot.getBatchNo(), 0);
            available.merge(lot.getSkuId(), Math.max(0, lot.getQuantity() - allocated), Integer::sum);
        }
        return available;
    }

    private List<ReplenishmentSuggestDto> doSuggestForDevice(String deviceId, boolean fillToPar) {
        String dev = deviceId.trim();
        Map<String, Integer> inTransitBySku = inTransitService.qtyBySkuForDevice(dev);
        Map<String, SalesVelocityService.SkuVelocity> velocityBySku = salesVelocityService.velocityBySku(deviceId);
        List<ReplenishmentSuggestDto> fromSlots = buildSuggestionsFromSlots(dev, deviceId, fillToPar, inTransitBySku, velocityBySku);
        if (!fromSlots.isEmpty()) {
            return fromSlots;
        }
        if (fillToPar) {
            // 货道已满 PAR / 在途抵消后，再回退常规低库存/ROP 建议
            return self.suggestForDevice(deviceId, false);
        }
        List<ReplenishmentSuggestDto> lowStock = suggestFromLowStock(dev, inTransitBySku, velocityBySku,
                inventoryLotService.lotLedgerSkuIds(dev));
        if (!lowStock.isEmpty()) {
            return lowStock;
        }
        return suggestFromRop(dev, inTransitBySku, velocityBySku, inventoryLotService.lotLedgerSkuIds(dev));
    }

    private List<ReplenishmentSuggestDto> buildSuggestionsFromSlots(
            String dev, String deviceId, boolean fillToPar,
            Map<String, Integer> inTransitBySku,
            Map<String, SalesVelocityService.SkuVelocity> velocityBySku) {
        Map<String, Integer> qtyBySku = new LinkedHashMap<>();
        Map<String, Integer> bookBySku = new LinkedHashMap<>();
        Map<String, Integer> parBySku = new LinkedHashMap<>();
        Map<String, String> reasonBySku = new LinkedHashMap<>();
        List<SlotReplenishmentSuggestDto> slots = fillToPar
                ? deviceSlotService.suggestSlotsForOutboundFill(deviceId)
                : deviceSlotService.suggestSlotsForDevice(deviceId);
        for (SlotReplenishmentSuggestDto slot : slots) {
            if (slot.suggestQty() <= 0) {
                continue;
            }
            qtyBySku.merge(slot.skuId(), slot.suggestQty(), Integer::sum);
            bookBySku.merge(slot.skuId(), slot.bookQty(), Integer::sum);
            parBySku.merge(slot.skuId(), slot.parLevel(), Integer::sum);
            reasonBySku.putIfAbsent(slot.skuId(), slot.suggestReason());
        }
        if (qtyBySku.isEmpty()) {
            return List.of();
        }
        // 台账对齐 + 容量钳制（2026-10-27 用户实测「目标库存 8 顶穿容量 4」）：
        // currentQty 用与设备详情同一条口径（已建账看账本、未建账回台账——货道账面常为 0，
        // 因为补货落账不绑货道）；建议量一律 ≤ 台账容量 − 台账账面，货道 PAR 填得再大也不越界。
        Map<String, DeviceSkuInventory> invBySku = deviceInventoryRepository.findByIdDeviceId(dev).stream()
                .collect(Collectors.toMap(i -> i.getId().getSkuId(), i -> i, (a, b) -> a, java.util.HashMap::new));
        java.util.Set<String> lotSkus = inventoryLotService.lotLedgerSkuIds(dev);
        return qtyBySku.entrySet().stream()
                .map(e -> {
                    String skuId = e.getKey();
                    SalesVelocityService.SkuVelocity velocity = velocityBySku.getOrDefault(
                            skuId, new SalesVelocityService.SkuVelocity(0, 0, 0, 0));
                    DeviceSkuInventory inv = invBySku.get(skuId);
                    int book = inv == null
                            ? bookBySku.getOrDefault(skuId, 0)
                            : bookQtyForSuggest(dev, skuId, inv.getQuantity(), lotSkus);
                    int par = parBySku.getOrDefault(skuId, 0);
                    int capacity = inv == null ? 0 : inv.getCapacity();
                    int inTransit = inTransitBySku.getOrDefault(skuId, 0);
                    int rawSuggest = capSuggestByInventoryCapacity(
                            Math.max(0, e.getValue() - inTransit), book, capacity);
                    return new ReplenishmentSuggestDto(
                            dev, skuId, book, capacity > 0 ? capacity : par, 0,
                            rawSuggest, inTransit,
                            velocity.soldQty7d(), velocity.soldQty14d(), velocity.ropPoint(),
                            reasonBySku.getOrDefault(skuId, "PAR"));
                })
                .filter(s -> s.suggestQty() > 0)
                .toList();
    }

    private List<ReplenishmentSuggestDto> suggestFromLowStock(
            String dev, Map<String, Integer> inTransitBySku,
            Map<String, SalesVelocityService.SkuVelocity> velocityBySku,
            java.util.Set<String> lotLedgerSkus) {
        return deviceInventoryRepository.findByIdDeviceId(dev).stream()
                .map(i -> {
                    String skuId = i.getId().getSkuId();
                    int book = bookQtyForSuggest(dev, skuId, i.getQuantity(), lotLedgerSkus);
                    return Map.entry(i, book);
                })
                .filter(e -> SkuStockLevel.of(e.getValue(), e.getKey().getLowThreshold()).warning())
                .map(e -> {
                    DeviceSkuInventory i = e.getKey();
                    int book = e.getValue();
                    String skuId = i.getId().getSkuId();
                    SalesVelocityService.SkuVelocity velocity = velocityBySku.getOrDefault(
                            skuId, new SalesVelocityService.SkuVelocity(0, 0, 0, 0));
                    int inTransit = inTransitBySku.getOrDefault(skuId, 0);
                    int rawSuggest = Math.max(0, i.getCapacity() - book);
                    // 有货道陈列时按可补容量截断，避免出库远超货道
                    rawSuggest = capSuggestBySlotHeadroom(dev, skuId, rawSuggest);
                    return new ReplenishmentSuggestDto(
                            i.getId().getDeviceId(),
                            skuId,
                            book,
                            i.getCapacity(),
                            i.getLowThreshold(),
                            Math.max(0, rawSuggest - inTransit), inTransit,
                            velocity.soldQty7d(), velocity.soldQty14d(), velocity.ropPoint(),
                            "LOW_STOCK");
                })
                .filter(s -> s.suggestQty() > 0)
                .toList();
    }

    private List<ReplenishmentSuggestDto> suggestFromRop(
            String dev, Map<String, Integer> inTransitBySku,
            Map<String, SalesVelocityService.SkuVelocity> velocityBySku,
            java.util.Set<String> lotLedgerSkus) {
        return velocityBySku.entrySet().stream()
                .filter(e -> e.getValue().ropPoint() > 0)
                .map(e -> {
                    String skuId = e.getKey();
                    SalesVelocityService.SkuVelocity velocity = e.getValue();
                    DeviceSkuInventory inv = deviceInventoryRepository.findByIdDeviceId(dev).stream()
                            .filter(i -> skuId.equals(i.getId().getSkuId()))
                            .findFirst().orElse(null);
                    int book = inv == null ? 0
                            : bookQtyForSuggest(dev, skuId, inv.getQuantity(), lotLedgerSkus);
                    if (book > velocity.ropPoint()) {
                        return null;
                    }
                    int target = Math.max(velocity.ropPoint() * 2, book + 1);
                    int inTransit = inTransitBySku.getOrDefault(skuId, 0);
                    int rawSuggest = Math.max(0, target - book);
                    rawSuggest = capSuggestBySlotHeadroom(dev, skuId, rawSuggest);
                    rawSuggest = capSuggestByInventoryCapacity(
                            rawSuggest, book, inv == null ? 0 : inv.getCapacity());
                    if (rawSuggest <= 0) {
                        return null;
                    }
                    return new ReplenishmentSuggestDto(
                            dev, skuId, book, target, velocity.ropPoint(),
                            Math.max(0, rawSuggest - inTransit), inTransit,
                            velocity.soldQty7d(), velocity.soldQty14d(), velocity.ropPoint(),
                            "ROP");
                })
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    /**
     * 建议侧账面口径，与 {@code DeviceSlotService.toInventoryDto} 显示口径同一条规则：
     * 已建批次账的 SKU 以账本可售为准（含卖光/过期=0），未建账的回落 device_sku_inventory 账面。
     * 🔴 不能按设备级 {@code deviceUsesLotLedger} 一刀切——会把「从未进过账本」的 SKU
     * 全读成 0（2026-10-27 实测：雪碧账面 2 被读成 0 ⇒ 建议 4−0=4 顶穿容量 4）。
     */
    private int bookQtyForSuggest(String deviceId, String skuId, int inventoryQty,
                                  java.util.Set<String> lotLedgerSkus) {
        if (lotLedgerSkus != null && lotLedgerSkus.contains(skuId)) {
            return inventoryLotService.sellableQuantity(deviceId, skuId);
        }
        return inventoryQty;
    }

    /**
     * 已绑定货道时，建议量不超过货道可补总容量。
     * 铁律 78：开门柜（判据=将邑绑定）的库存真值只在台账，`device_slot` 对它是死数据——
     * 柜上可能残留历史/演示货道行，此时 hasSkuSlots 仍为真，若不按柜型分流就会拿死数据封顶建议量。
     */
    private int capSuggestBySlotHeadroom(String deviceId, String skuId, int rawSuggest) {
        if (rawSuggest <= 0 || deviceSlotService.isDoorCabinet(deviceId)
                || !deviceSlotService.hasSkuSlots(deviceId, skuId)) {
            return rawSuggest;
        }
        return Math.min(rawSuggest, deviceSlotService.totalHeadroomForSku(deviceId, skuId));
    }

    /**
     * 无货道机型（开门柜）的容量钳制：建议量不得超过 台账容量 − 账面（2026-10-27 用户实测
     * 「已有 2 个、最多放 4 个，建议不该是 4」——销量外推不得顶穿物理容量）。
     * capacity≤0（未设容量）不钳制，维持原值。
     */
    private int capSuggestByInventoryCapacity(int rawSuggest, int book, int capacity) {
        if (capacity <= 0) {
            return rawSuggest;
        }
        return Math.min(rawSuggest, Math.max(0, capacity - book));
    }

    @Transactional
    public WarehouseOutboundDto createOutboundFromLines(Long routeId, String deviceId, Long assigneeUserId,
                                                        java.util.Map<String, Integer> skuQty, String warehouseId) {
        Long outboundId = self.tryCreateOutboundFromLines(routeId, deviceId, assigneeUserId, skuQty, warehouseId);
        if (outboundId == null) {
            throw badRequest("outbound lines required");
        }
        return self.getOutbound(outboundId);
    }

    /**
     * 按 SKU 要货量尝试生成出库单；仓库无可用库存时返回 null（不抛错、不污染外层事务）。
     * 部分库存时尽力分配并保留出库单（requireFull=false），避免 409 导致外层接单事务 rollback-only。
     */
    @Transactional
    public Long tryCreateOutboundFromLines(Long routeId, String deviceId, Long assigneeUserId,
                                           java.util.Map<String, Integer> skuQty, String warehouseId) {
        return tryCreateOutboundFromLines(routeId, deviceId, assigneeUserId, skuQty, warehouseId,
                "merchant replenishment request");
    }

    /** 同上，可指定出库单备注（补货员自主发起补货用，与要货接单区分来源）。 */
    @Transactional
    public Long tryCreateOutboundFromLines(Long routeId, String deviceId, Long assigneeUserId,
                                           java.util.Map<String, Integer> skuQty, String warehouseId,
                                           String notes) {
        if (skuQty == null || skuQty.isEmpty()) {
            return null;
        }
        String wh = resolveOutboundWarehouseId(warehouseId, deviceId, List.of());
        WarehouseOutbound outbound = new WarehouseOutbound();
        outbound.setWarehouseId(wh);
        outbound.setRouteId(routeId);
        outbound.setAssigneeUserId(assigneeUserId);
        outbound.setStatus(CabinetConstants.PROMOTION_STATUS_DRAFT);
        outbound.setNotes(notes != null && !notes.isBlank() ? notes : "merchant replenishment request");
        outbound = outboundRepository.save(outbound);
        int allocatedLines = 0;
        for (var entry : skuQty.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) {
                continue;
            }
            allocatedLines += allocateFefoToOutbound(
                    outbound.getOutboundId(), wh, deviceId, entry.getKey(), entry.getValue(), false).lines();
        }
        if (allocatedLines <= 0) {
            outboundRepository.deleteById(outbound.getOutboundId());
            return null;
        }
        return outbound.getOutboundId();
    }

    @Transactional
    public WarehouseOutboundDto createOutboundForRoute(Long routeId, String warehouseId, Long assigneeUserId) {
        // 中危：路线级锁防并发双建出库单（旧实现无锁 check-then-create，两笔都查不到
        // 既有单、双双建单双预留）。锁延后到事务完成再释放，避免提交前被第二笔接管
        // 且看不到未提交的出库单。与 ReplenishmentService 路线锁同 key。
        String routeLockKey = "replenishment:route:" + routeId;
        if (!distributedLockService.tryLock(routeLockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "补货路线处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                distributedLockService.startHeartbeat(routeLockKey, 60);
        try {
            return doCreateOutboundForRoute(routeId, warehouseId, assigneeUserId);
        } finally {
            distributedLockService.unlockAfterTransaction(routeLockKey, heartbeat);
        }
    }

    private WarehouseOutboundDto doCreateOutboundForRoute(Long routeId, String warehouseId, Long assigneeUserId) {
        clearEmptyDraftOutboundForRoute(routeId);
        // 中危：终态任务不参与分配——已完成/已取消任务此前也被分货并回写 outbound_id，
        // 预留被终态任务占住且 generateLines 跳过终态，货悬空。
        List<ReplenishmentTask> tasks = taskRepository.findByRouteId(routeId).stream()
                .filter(t -> !"COMPLETED".equals(t.getStatus())
                        && !STATUS_CANCELLED.equals(t.getStatus()))
                .toList();
        if (tasks.isEmpty()) {
            throw badRequest("route has no tasks");
        }
        String wh = resolveOutboundWarehouseId(warehouseId, null, tasks);

        WarehouseOutbound outbound = new WarehouseOutbound();
        outbound.setWarehouseId(wh);
        outbound.setRouteId(routeId);
        outbound.setAssigneeUserId(assigneeUserId);
        outbound.setStatus(CabinetConstants.PROMOTION_STATUS_DRAFT);
        outbound.setNotes("auto from route " + routeId);
        outbound = outboundRepository.save(outbound);

        RouteOutboundAllocation allocation = allocateRouteOutboundLines(outbound, wh, tasks);
        if (allocation.allocatedLines() <= 0) {
            unlinkTasksFromOutbound(tasks, outbound.getOutboundId());
            outboundRepository.deleteById(outbound.getOutboundId());
            throw badRequest(allocation.hadSuggestQty()
                    ? ApiMessages.REPLENISHMENT_WAREHOUSE_STOCK_INSUFFICIENT
                    : ApiMessages.REPLENISHMENT_NO_GAP);
        }
        annotateHalfFulfilledOutbound(outbound, allocation);
        return self.getOutbound(outbound.getOutboundId());
    }

    private void clearEmptyDraftOutboundForRoute(Long routeId) {
        Optional<WarehouseOutbound> existing = outboundRepository.findByRouteId(routeId);
        if (existing.isEmpty()) {
            return;
        }
        WarehouseOutbound o = existing.get();
        boolean emptyDraft = CabinetConstants.PROMOTION_STATUS_DRAFT.equals(o.getStatus())
                && outboundLineRepository.findByOutboundIdOrderByLineIdAsc(o.getOutboundId()).isEmpty();
        if (!emptyDraft) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "outbound already exists for route");
        }
        for (ReplenishmentTask task : taskRepository.findByRouteId(routeId)) {
            if (o.getOutboundId().equals(task.getOutboundId())) {
                task.setOutboundId(null);
                taskRepository.save(task);
                // M01：updateById 忽略 null 列，outbound_id 清列须 wrapper 显式 set(null)
                taskRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<ReplenishmentTask>lambdaUpdate()
                        .eq(ReplenishmentTask::getTaskId, task.getTaskId())
                        .set(ReplenishmentTask::getOutboundId, null));
            }
        }
        outboundRepository.deleteById(o.getOutboundId());
    }

    private record RouteOutboundAllocation(int allocatedLines, boolean hadSuggestQty, List<String> shortfall) {}

    private RouteOutboundAllocation allocateRouteOutboundLines(WarehouseOutbound outbound, String warehouseId,
                                                               List<ReplenishmentTask> tasks) {
        int allocatedLines = 0;
        boolean hadSuggestQty = false;
        // 同 SKU 可分布在路线多台柜上，按 SKU 累计「建议量 / 实际分配量」再判定半满足
        Map<String, int[]> accBySku = new LinkedHashMap<>();
        for (ReplenishmentTask task : tasks) {
            List<ReplenishmentSuggestDto> suggestions = self.suggestForDevice(task.getDeviceId(), true);
            for (ReplenishmentSuggestDto s : suggestions) {
                if (s.suggestQty() <= 0) {
                    continue;
                }
                hadSuggestQty = true;
                FefoAllocResult alloc = allocateFefoToOutbound(
                        outbound.getOutboundId(), warehouseId, task.getDeviceId(), s.skuId(), s.suggestQty(), false);
                allocatedLines += alloc.lines();
                int[] acc = accBySku.computeIfAbsent(s.skuId(), k -> new int[2]);
                acc[0] += s.suggestQty();
                acc[1] += alloc.qty();
            }
            task.setOutboundId(outbound.getOutboundId());
            taskRepository.save(task);
        }
        List<String> shortfall = accBySku.entrySet().stream()
                .filter(e -> e.getValue()[1] < e.getValue()[0])
                .map(e -> e.getKey() + " 需" + e.getValue()[0] + "/实" + e.getValue()[1])
                .toList();
        return new RouteOutboundAllocation(allocatedLines, hadSuggestQty, shortfall);
    }

    /**
     * FS-G7-3：库存只够覆盖部分建议量时，旧行为是「有行即成功」，缺口对运营完全静默。
     * 这里只把缺口显性化（出库单备注 + 日志），不改 FEFO 分配、不阻断建单。
     */
    private void annotateHalfFulfilledOutbound(WarehouseOutbound outbound, RouteOutboundAllocation allocation) {
        if (allocation.shortfall().isEmpty()) {
            return;
        }
        log.warn("[replenishment] route={} outbound={} 补货建议半满足 {} 项：{}",
                outbound.getRouteId(), outbound.getOutboundId(), allocation.shortfall().size(),
                String.join("；", allocation.shortfall()));
        outbound.setNotes(outbound.getNotes() + "；" + formatShortfall(allocation.shortfall()));
        outboundRepository.save(outbound);
    }

    static String formatShortfall(List<String> shortfall) {
        String listed = shortfall.stream().limit(SHORTFALL_NOTE_ITEMS).collect(Collectors.joining("；"));
        int omitted = shortfall.size() - SHORTFALL_NOTE_ITEMS;
        return "半满足 " + shortfall.size() + " 项：" + listed
                + (omitted > 0 ? "（余 " + omitted + " 项见服务日志）" : "");
    }

    private void unlinkTasksFromOutbound(List<ReplenishmentTask> tasks, Long outboundId) {
        for (ReplenishmentTask task : tasks) {
            if (outboundId.equals(task.getOutboundId())) {
                task.setOutboundId(null);
                taskRepository.save(task);
                // M01：updateById 忽略 null 列，outbound_id 清列须 wrapper 显式 set(null)
                taskRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<ReplenishmentTask>lambdaUpdate()
                        .eq(ReplenishmentTask::getTaskId, task.getTaskId())
                        .set(ReplenishmentTask::getOutboundId, null));
            }
        }
    }

    @Transactional(readOnly = true)
    public List<WarehouseOutboundDto> listOutbounds() {
        return listOutbounds(null, null);
    }

    /** D28-B3：服务端 CSV 导出按仓/状态过滤（null＝不过滤）；行组装沿用 getOutbound（含明细）。 */
    @Transactional(readOnly = true)
    public List<WarehouseOutboundDto> listOutbounds(String warehouseId, String status) {
        return outboundRepository.findAllFiltered(warehouseId, status).stream()
                .map(o -> self.getOutbound(o.getOutboundId()))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseOutboundDto> listOutboundsPage(String keyword, String warehouseId, int page, int size) {
        return listOutboundsPage(keyword, warehouseId, null, page, size);
    }

    /** D28-B5：status 可选（运营台出库页签状态筛选走服务端）。 */
    @Transactional(readOnly = true)
    public PageResult<WarehouseOutboundDto> listOutboundsPage(
            String keyword, String warehouseId, String status, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = outboundRepository.searchPage(keyword, warehouseId, status, p, s);
        List<WarehouseOutboundDto> items = result.getRecords().stream()
                .map(o -> self.getOutbound(o.getOutboundId()))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public List<WarehouseOutboundLine> outboundLinesForDevice(Long outboundId, String deviceId) {
        return outboundLineRepository.findByOutboundIdAndDeviceIdOrderByLineIdAsc(outboundId, deviceId);
    }

    /**
     * 2026-12-24 审查 M-5：核对「每 SKU 实分数量」是否满足本次请求量。
     * {@link #tryCreateOutboundFromLines} 只要有任意一行分到就返回 outboundId——多 SKU 时部分
     * SKU 分不到或只分到一部分不会抛错，会被静默少建任务行；调用方必须在建任务前核对，
     * 有缺口即 409 整单回滚（失败前已完成的其他写入随事务回滚），而不是悄悄少补。
     */
    public void assertOutboundCoversRequest(Long outboundId, String deviceId, Map<String, Integer> requested) {
        if (outboundId == null || requested == null || requested.isEmpty()) {
            return;
        }
        Map<String, Integer> allocated = new HashMap<>();
        for (WarehouseOutboundLine line : outboundLineRepository
                .findByOutboundIdAndDeviceIdOrderByLineIdAsc(outboundId, deviceId)) {
            if (line == null || line.getSkuId() == null || line.getSkuId().isBlank()) {
                continue;
            }
            int qty = line.getQuantity();
            if (qty > 0) {
                allocated.merge(line.getSkuId().trim(), qty, Integer::sum);
            }
        }
        List<String> shortages = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : requested.entrySet()) {
            String sku = entry.getKey() == null ? "" : entry.getKey().trim();
            int need = entry.getValue() == null ? 0 : entry.getValue();
            if (sku.isEmpty() || need <= 0) {
                continue;
            }
            int got = allocated.getOrDefault(sku, 0);
            if (got < need) {
                shortages.add(sku + " 需 " + need + " 件、分仓仅可分 " + got + " 件");
            }
        }
        if (!shortages.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "分仓可用库存不足：" + String.join("；", shortages)
                            + "，请先完成采购/调拨入库后再发起补货");
        }
    }

    @Transactional(readOnly = true)
    public WarehouseOutboundDto getOutbound(Long outboundId) {
        WarehouseOutbound outbound = outboundRepository.findById(outboundId)
                .orElseThrow(() -> notFound("outbound"));
        List<WarehouseOutboundLineDto> lines = outboundLineRepository.findByOutboundIdOrderByLineIdAsc(outboundId)
                .stream().map(this::toOutboundLineDto).toList();
        return new WarehouseOutboundDto(
                outbound.getOutboundId(), outbound.getWarehouseId(), outbound.getRouteId(),
                outbound.getStatus(), outbound.getAssigneeUserId(), outbound.getNotes(),
                outbound.getCreatedAt(), outbound.getShippedAt(), lines
        );
    }

    @Transactional
    public WarehouseOutboundDto markPicked(Long outboundId) {
        return runWithOutboundLock(outboundId, () -> doMarkPicked(outboundId));
    }

    private WarehouseOutboundDto doMarkPicked(Long outboundId) {
        WarehouseOutbound outbound = requireOutboundForUpdate(outboundId);
        // 中危：整单状态白名单——只挡 SHIPPED/CANCELLED 时未知/终态状态也能被拣成 PICKED。
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(outbound.getStatus())
                && !PICKED.equals(outbound.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "出库单状态不可拣货：" + outbound.getStatus());
        }
        List<WarehouseOutboundLine> lines = outboundLineRepository.findByOutboundIdOrderByLineIdAsc(outboundId);
        if (lines.isEmpty()) {
            throw badRequest("出库单无明细，无法拣货（可能库存不足未生成行项）");
        }
        // 第10轮批次2 终态守卫：行级已作废（部分取消）/已签收的行不得被拣货复活为
        // READY（此前整单未取消时逐行 setHandoverStatus(READY) 把 CANCELLED 行复活，
        // 随后发运扣库；clamp 还可能把作废行删掉）。只拣非终态行，全终态明确冲突。
        lines = lines.stream()
                .filter(line -> !STATUS_CANCELLED.equals(line.getHandoverStatus())
                        && !RECEIVED.equals(line.getHandoverStatus())
                        && !PARTIAL.equals(line.getHandoverStatus()))
                .toList();
        if (lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "出库单行项已全部作废或签收，无法拣货");
        }
        // OBS-017：拣货时即按货道余量截断；全部无余量则拒绝，避免落入 PICKED 后发运 400
        lines = clampLinesToSlotHeadroom(lines);
        if (lines.isEmpty()) {
            throw badRequest("货道已满，无可拣货数量；请先腾出货道或作废出库单");
        }
        lines.forEach(line -> {
                    line.setPicked(true);
                    line.setHandoverStatus(READY);
                    outboundLineRepository.save(line);
                });
        outbound.setStatus(PICKED);
        outbound.setHandoverStatus(READY);
        outboundRepository.save(outbound);
        return self.getOutbound(outboundId);
    }

    @Transactional
    public WarehouseOutboundDto shipOutbound(Long operatorId, Long outboundId) {
        return runWithOutboundLock(outboundId, () -> doShipOutbound(operatorId, outboundId));
    }

    private WarehouseOutboundDto doShipOutbound(Long operatorId, Long outboundId) {
        // CONCURRENCY: 出库单 FOR UPDATE + 总仓/货位批次行 FOR UPDATE，按 sku/batch/bin 同序扣减。
        WarehouseOutbound outbound = requireOutboundForUpdate(outboundId);
        if (SHIPPED.equals(outbound.getStatus())) {
            return self.getOutbound(outboundId);
        }
        // 中危：发运只接受 PICKED（拣货链 markPicked 落此态）；DRAFT/未知/终态一律拒绝，
        // 不靠行 picked 标记兜底——行标记可被历史脏数据/部分取消路径污染。
        if (!PICKED.equals(outbound.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "出库单状态不可领货出库：" + outbound.getStatus());
        }
        List<WarehouseOutboundLine> lines = outboundLineRepository.findByOutboundIdOrderByLineIdAsc(outboundId);
        if (lines.isEmpty()) {
            throw badRequest("出库单无明细，无法领货出库（可能库存不足未生成行项）");
        }
        if (lines.stream().allMatch(line -> STATUS_CANCELLED.equals(line.getHandoverStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "出库单行项已全部作废，无法领货出库");
        }
        // 已作废行不参与发运扣库
        lines = lines.stream()
                .filter(line -> !STATUS_CANCELLED.equals(line.getHandoverStatus()))
                .toList();
        // 第10轮批次2 终态守卫：已签收（RECEIVED/PARTIAL）行说明货已交接，
        // 再发运会二次扣仓并把行状态打回 IN_TRANSIT；整单状态未 SHIPPED 时
        // 出现签收行属时序错乱，fail-closed 拒绝而非静默重发。
        if (lines.stream().anyMatch(line -> RECEIVED.equals(line.getHandoverStatus())
                || PARTIAL.equals(line.getHandoverStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "出库单已有签收行，无法重复领货出库");
        }
        if (lines.stream().anyMatch(line -> !line.isPicked())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "outbound must be picked before ship");
        }
        // 发运前再按当前货道余量截断，避免规划后柜机库存变化导致超发
        lines = clampLinesToSlotHeadroom(lines);
        if (lines.isEmpty()) {
            throw badRequest("货道已满，无可领货数量");
        }
        // 审计 P2-7：扣库前按 (skuId,batchNo) 全局排序——两个发运单行序相反且共用批次时，
        // 行级锁按同一顺序获取，消除 PG 死锁窗口（被 PG 中止的一方 500）
        lines = lines.stream()
                .sorted(java.util.Comparator.comparing(WarehouseOutboundLine::getSkuId)
                        .thenComparing(WarehouseOutboundLine::getBatchNo,
                                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .toList();
        for (WarehouseOutboundLine line : lines) {
            if (line.getBinId() == null && !binStockRepository
                    .findByWarehouseIdAndSkuIdAndBatchNo(outbound.getWarehouseId(), line.getSkuId(), line.getBatchNo())
                    .isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该批次已有货位库存，出库前必须分配货位");
            }
            deductWarehouseStock(outbound.getWarehouseId(), line.getSkuId(), line.getBatchNo(), line.getQuantity());
            recordWarehouseMovement(outbound.getWarehouseId(), line.getSkuId(), line.getBatchNo(),
                    new MovementSpec("OUTBOUND_SHIP", -line.getQuantity(), "WAREHOUSE_OUTBOUND",
                            String.valueOf(outboundId), operatorId, line.getBinId(), line.getLineId()));
            deductBinStock(line);
            line.setHandoverStatus(IN_TRANSIT);
            outboundLineRepository.save(line);
        }
        outbound.setStatus(SHIPPED);
        outbound.setShippedAt(Instant.now());
        outbound.setHandoverStatus(IN_TRANSIT);
        outbound.setHandoverOperatorId(operatorId);
        outbound.setHandedOverAt(Instant.now());
        outboundRepository.save(outbound);
        inTransitService.recordFromOutbound(outboundId, lines);
        return self.getOutbound(outboundId);
    }

    private void deductBinStock(WarehouseOutboundLine line) {
        if (line.getBinId() != null) {
            deductBinStock(line.getBinId(), line.getSkuId(), line.getBatchNo(), line.getQuantity());
        }
    }

    private void deductBinStock(Long binId, String skuId, String batchNo, int qty) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        WarehouseBinStock row = binStockRepository
                .findByBinIdAndSkuIdAndBatchNoForUpdate(binId, skuId, batchNo)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "货位库存已变化，请刷新后重试"));
        if (row.getQuantity() < qty) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "货位库存不足，请刷新后重试");
        }
        row.setQuantity(row.getQuantity() - qty);
        row.setUpdatedAt(Instant.now());
        binStockRepository.save(row);
    }

    private void addBinStock(Long binId, String skuId, String batchNo,
                             LocalDate productionDate, LocalDate expiryDate, int qty) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        // CONCURRENCY: 调用方持批次/货位锁，本行 FOR UPDATE 后累加，Math.addExact 防溢出。
        WarehouseBinStock row = binStockRepository
                .findByBinIdAndSkuIdAndBatchNoForUpdate(binId, skuId, batchNo)
                .orElseGet(() -> {
                    WarehouseBinStock created = new WarehouseBinStock();
                    created.setBinId(binId);
                    created.setSkuId(skuId);
                    created.setBatchNo(batchNo);
                    created.setProductionDate(productionDate);
                    created.setExpiryDate(expiryDate);
                    created.setQuantity(0);
                    return created;
                });
        // 第10轮批次1效期洗白统一：同批次已有日期不得被后到入库覆盖（与柜机同口径）
        requireSameWarehouseLotDates(row.getProductionDate(), productionDate, batchNo, "生产日期");
        requireSameWarehouseLotDates(row.getExpiryDate(), expiryDate, batchNo, "到期日期");
        row.setQuantity(addExactQuantity(row.getQuantity(), qty));
        if (row.getProductionDate() == null) row.setProductionDate(productionDate);
        if (row.getExpiryDate() == null) row.setExpiryDate(expiryDate);
        row.setUpdatedAt(Instant.now());
        binStockRepository.save(row);
    }

    WarehouseBin requireBin(String warehouseId, Long binId) {
        if (binId == null) {
            throw badRequest("必须选择货位");
        }
        WarehouseBin bin = binRepository.findById(binId)
                .orElseThrow(() -> badRequest("货位不存在"));
        if (!warehouseId.equals(bin.getWarehouseId()) || !"ACTIVE".equalsIgnoreCase(bin.getStatus())) {
            throw badRequest("货位不属于当前仓库或已停用");
        }
        return bin;
    }

    private void restoreBinStock(WarehouseOutboundLine line, int returnQty) {
        // CONCURRENCY: 调用方持出库单锁，货位库存行 FOR UPDATE 后恢复，Math.addExact 防溢出。
        // returnQty 为实际回仓量（PARTIAL 签收仅实收量），与总仓/流水同量，防货位幻影库存。
        if (line.getBinId() == null || returnQty <= 0) {
            return;
        }
        WarehouseBinStock row = binStockRepository
                .findByBinIdAndSkuIdAndBatchNoForUpdate(
                        line.getBinId(), line.getSkuId(), line.getBatchNo())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "货位库存行缺失，无法回仓恢复"));
        row.setQuantity(addExactQuantity(row.getQuantity(), returnQty));
        row.setUpdatedAt(Instant.now());
        binStockRepository.save(row);
    }

    @Transactional(readOnly = true)
    public boolean hasOutboundLinesForDevice(Long outboundId, String deviceId) {
        if (outboundId == null || deviceId == null || deviceId.isBlank()) {
            return false;
        }
        return !outboundLineRepository
                .findByOutboundIdAndDeviceIdOrderByLineIdAsc(outboundId, deviceId.trim())
                .isEmpty();
    }

    /**
     * 整单作废未签收出库：DRAFT/PICKED 直接作废；SHIPPED 未交接则回仓并取消在途。
     * 任一设备行已 RECEIVED/PARTIAL 则拒绝（避免半签收脏账）。
     */
    @Transactional
    public WarehouseOutboundDto cancelUnreceivedOutbound(Long outboundId, Long operatorId) {
        return runWithOutboundLock(outboundId, () -> doCancelUnreceivedOutbound(outboundId, operatorId));
    }

    private WarehouseOutboundDto doCancelUnreceivedOutbound(Long outboundId, Long operatorId) {
        WarehouseOutbound outbound = requireOutboundForUpdate(outboundId);
        if (STATUS_CANCELLED.equals(outbound.getStatus())) {
            return self.getOutbound(outboundId);
        }
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(outbound.getStatus())
                && !PICKED.equals(outbound.getStatus())
                && !SHIPPED.equals(outbound.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "出库单状态不可取消：" + outbound.getStatus());
        }
        List<WarehouseOutboundLine> allLines =
                outboundLineRepository.findByOutboundIdOrderByLineIdAsc(outboundId);
        if (hasHandedOverOutboundLines(allLines)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.WAREHOUSE_OUTBOUND_CANCEL_BLOCKED);
        }
        java.util.LinkedHashSet<String> devices = distinctOutboundDevices(allLines);
        if (devices.isEmpty()) {
            outbound.setStatus(STATUS_CANCELLED);
            outbound.setHandoverStatus(STATUS_CANCELLED);
            outboundRepository.save(outbound);
            return self.getOutbound(outboundId);
        }
        for (String device : devices) {
            doCancelUnreceivedOutboundForDevice(outboundId, device, operatorId);
        }
        return self.getOutbound(outboundId);
    }

    /**
     * 取消未签收出库占用：DRAFT/PICKED 直接作废；SHIPPED 未交接则回仓并取消在途。
     * 已 RECEIVED/PARTIAL 交接的设备行拒绝取消。
     */
    @Transactional
    public void cancelUnreceivedOutboundForDevice(Long outboundId, String deviceId, Long operatorId) {
        if (outboundId == null || deviceId == null || deviceId.isBlank()) {
            return;
        }
        runWithOutboundLock(outboundId, () -> {
            doCancelUnreceivedOutboundForDevice(outboundId, deviceId, operatorId, false);
            return null;
        });
    }

    /**
     * 补货任务取消专用回滚（调用方已在任务锁内判定无已应用/上架明细）：
     * 出库行即使已交接签收（RECEIVED/PARTIAL）但尚未上架，货仍在补货员手上、
     * 柜机库存未入账，取消须把实收量回仓（PARTIAL 差额未到手不回仓，总仓+货位+OUTBOUND_CANCEL 流水）
     * 并取消在途。此前该形态被 {@link #cancelUnreceivedOutboundForDevice} 一律拒绝，
     * 商户端有明细的任务取消不了、货悬空在单据上。已上架判定不在本方法内——
     * 调用方必须先过 applied 闸，本方法不作为整单作废的通用入口。
     */
    @Transactional
    public void cancelOutboundForDeviceForUnappliedTask(Long outboundId, String deviceId,
                                                        Long operatorId) {
        if (outboundId == null || deviceId == null || deviceId.isBlank()) {
            return;
        }
        runWithOutboundLock(outboundId, () -> {
            doCancelUnreceivedOutboundForDevice(outboundId, deviceId, operatorId, true);
            return null;
        });
    }

    private void doCancelUnreceivedOutboundForDevice(Long outboundId, String deviceId, Long operatorId) {
        doCancelUnreceivedOutboundForDevice(outboundId, deviceId, operatorId, false);
    }

    private void doCancelUnreceivedOutboundForDevice(Long outboundId, String deviceId, Long operatorId,
                                                     boolean allowHandedOver) {
        WarehouseOutbound outbound = requireOutboundForUpdate(outboundId);
        if (STATUS_CANCELLED.equals(outbound.getStatus())) {
            return;
        }
        // 中危：取消只接受 DRAFT/PICKED/SHIPPED；未知状态此前落 else 分支按未发运
        // 直接作废行，若实际已扣仓则库存永不回仓。fail-closed 拒绝并暴露脏状态。
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(outbound.getStatus())
                && !PICKED.equals(outbound.getStatus())
                && !SHIPPED.equals(outbound.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "出库单状态不可取消：" + outbound.getStatus());
        }
        String device = deviceId.trim();
        List<WarehouseOutboundLine> deviceLines =
                outboundLineRepository.findByOutboundIdAndDeviceIdOrderByLineIdAsc(outboundId, device);
        List<WarehouseOutboundLine> activeDeviceLines = deviceLines.stream()
                .filter(line -> !STATUS_CANCELLED.equals(line.getHandoverStatus()))
                .toList();
        if (!allowHandedOver) {
            assertDeviceLinesNotHandedOver(activeDeviceLines);
        }
        if (activeDeviceLines.isEmpty()) {
            maybeFinalizeOutboundCancellation(outbound, outboundId, deviceLines);
            return;
        }
        if (SHIPPED.equals(outbound.getStatus())) {
            cancelShippedDeviceLines(outbound, activeDeviceLines, device, outboundId, operatorId);
        } else {
            markDeviceLinesCancelled(activeDeviceLines);
        }
        maybeFinalizeOutboundCancellation(outbound, outboundId, deviceLines);
    }

    private static void assertDeviceLinesNotHandedOver(List<WarehouseOutboundLine> deviceLines) {
        boolean handedOver = deviceLines.stream().anyMatch(line -> {
            String hs = line.getHandoverStatus();
            return RECEIVED.equals(hs) || PARTIAL.equals(hs);
        });
        if (handedOver) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_CANCEL_NOT_EMPTY);
        }
    }

    private void cancelShippedDeviceLines(WarehouseOutbound outbound, List<WarehouseOutboundLine> deviceLines,
                                          String device, Long outboundId, Long operatorId) {
        // CONCURRENCY: 出库单 FOR UPDATE + 总仓/货位批次行 FOR UPDATE，回仓与发运同序。
        // 审计批次4：与发运侧（doShipOutbound）同构——回仓加库存前按 (skuId,batchNo) 全局
        // 排序，两个取消单行序相反且共用批次时按同序取锁，消除 PG 死锁窗口。
        List<WarehouseOutboundLine> orderedLines = deviceLines.stream()
                .sorted(java.util.Comparator.comparing(WarehouseOutboundLine::getSkuId)
                        .thenComparing(WarehouseOutboundLine::getBatchNo,
                                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .toList();
        for (WarehouseOutboundLine line : orderedLines) {
            // 高危6：已签收行（RECEIVED/PARTIAL）只能按实收量回仓——remainderQty
            // = 发运量-实收量，差额货从未到补货员手上（少发/在途损耗待追责），
            // 按发运全量回仓会造幻影库存（发10实收6回仓10）。未签收在途行全量回仓。
            boolean handedOver = RECEIVED.equals(line.getHandoverStatus())
                    || PARTIAL.equals(line.getHandoverStatus());
            int returnQty = handedOver
                    ? Math.max(0, Math.min(line.getQuantity(),
                            line.getQuantity() - Math.max(line.getRemainderQty(), 0)))
                    : line.getQuantity();
            if (returnQty > 0) {
                Long returnCostCents = resolveBatchCostCents(outbound.getWarehouseId(),
                        line.getSkuId(), line.getBatchNo(), returnQty);
                addWarehouseStock(outbound.getWarehouseId(), line.getSkuId(), line.getBatchNo(),
                        null, line.getExpiryDate(), returnQty, returnCostCents);
                recordWarehouseMovement(outbound.getWarehouseId(), line.getSkuId(), line.getBatchNo(),
                        new MovementSpec("OUTBOUND_CANCEL", returnQty, "WAREHOUSE_OUTBOUND",
                                String.valueOf(outboundId), operatorId, line.getBinId(), line.getLineId()));
                restoreBinStock(line, returnQty);
            }
            // PARTIAL 差额未结清（货未到手待追责/补发判定），保留 remainder 台账不清零；
            // 其余形态回仓后差额已结清，清零防 remainder 台账继续计差。
            if (!PARTIAL.equals(line.getHandoverStatus())) {
                line.setRemainderQty(0);
            }
            line.setPicked(false);
            line.setHandoverStatus(STATUS_CANCELLED);
            outboundLineRepository.save(line);
        }
        inTransitService.cancelOpenForDevice(outboundId, device); 
    }

    private void markDeviceLinesCancelled(List<WarehouseOutboundLine> deviceLines) {
        for (WarehouseOutboundLine line : deviceLines) {
            line.setHandoverStatus(STATUS_CANCELLED);
            line.setRemainderQty(0);
            // 作废行同时清除拣货标记，避免 ship 前置校验被已作废行的 picked 状态放行
            line.setPicked(false); 
            outboundLineRepository.save(line);
        }
    }

    private void maybeFinalizeOutboundCancellation(WarehouseOutbound outbound, Long outboundId,
                                                   List<WarehouseOutboundLine> deviceLines) {
        List<WarehouseOutboundLine> allLines = outboundLineRepository.findByOutboundIdOrderByLineIdAsc(outboundId);
        List<WarehouseOutboundLine> deviceLinesAll = allLines.stream()
                .filter(line -> line.getDeviceId() != null && !line.getDeviceId().isBlank())
                .toList();
        boolean allDeviceCancelled = !deviceLinesAll.isEmpty() && deviceLinesAll.stream()
                .allMatch(line -> STATUS_CANCELLED.equals(line.getHandoverStatus()));
        boolean anyReceived = deviceLinesAll.stream().anyMatch(line ->
                RECEIVED.equals(line.getHandoverStatus()) || PARTIAL.equals(line.getHandoverStatus()));
        if (allDeviceCancelled) {
            outbound.setStatus(STATUS_CANCELLED);
            outbound.setHandoverStatus(STATUS_CANCELLED);
            outboundRepository.save(outbound);
            return;
        }
        if (anyReceived) {
            boolean allReceived = deviceLinesAll.stream().allMatch(line ->
                    RECEIVED.equals(line.getHandoverStatus())
                            || STATUS_CANCELLED.equals(line.getHandoverStatus()));
            outbound.setStatus(SHIPPED);
            outbound.setHandoverStatus(allReceived ? RECEIVED : PARTIAL);
            outboundRepository.save(outbound);
            return;
        }
        if (allLines.isEmpty()) {
            outbound.setStatus(STATUS_CANCELLED);
            outbound.setHandoverStatus(STATUS_CANCELLED);
            outboundRepository.save(outbound);
        }
    }

    /**
     * 批量安全收口历史脏出库（不硬删）：
     * <ul>
     *   <li>空 DRAFT/PICKED（无明细）</li>
     *   <li>终态路线上的未发运草稿/已拣货（含有明细）</li>
     *   <li>终态路线上的 SHIPPED 且未签收，且无 COMPLETED 关联任务（回仓 + 取消在途）</li>
     *   <li>PLANNED 路线上无任何任务挂靠的未发运草稿/已拣货（2026-10-29 补「PLANNED+无任务」判据）</li>
     * </ul>
     * COMPLETED 路线仍 SHIPPED 时：仅当关联任务全非 COMPLETED（多为已取消未签收）才收口，
     * 避免「任务已完成但交接态未回写」场景误回仓造成假满货。
     *
     * <p>本方法刻意<strong>不开外层事务</strong>：单条取消经 {@code self} 代理以 REQUIRED 自建事务，
     * skip（拿不到锁/竞态撞 Cancel-BLOCKED）只影响当条；若套外层事务，内层抛 RSE 会把共享事务
     * 标记 rollback-only，一条 skip 即令整批已成功的清理全部回滚并 500（审计 P1-4）。</p>
     */
    public WarehouseStaleCleanupResultDto cleanupStaleOutbounds(Long operatorId) {
        Map<Long, String> routeStatusById = routeRepository.findAllByOrderByRouteIdAsc().stream()
                .filter(r -> r.getRouteId() != null)
                .collect(Collectors.toMap(ReplenishmentRoute::getRouteId, ReplenishmentRoute::getStatus, (a, b) -> a, java.util.HashMap::new));
        int cancelledEmptyDrafts = 0;
        int cancelledTerminalDrafts = 0;
        int cancelledOrphanShipped = 0;
        int cancelledPlannedNoTask = 0;
        int skipped = 0;
        List<Long> cancelledIds = new ArrayList<>();
        for (WarehouseOutbound outbound : outboundRepository.findAllByOrderByCreatedAtDesc()) {
            if (!STATUS_CANCELLED.equals(outbound.getStatus())) {
                String bucket = classifyStaleOutbound(outbound, routeStatusById);
                if (bucket != null) {
                    try {
                        self.cancelUnreceivedOutbound(outbound.getOutboundId(), operatorId);
                        cancelledIds.add(outbound.getOutboundId());
                        switch (bucket) {
                            case "empty" -> cancelledEmptyDrafts++;
                            case "terminal-draft" -> cancelledTerminalDrafts++;
                            case "orphan-shipped" -> cancelledOrphanShipped++;
                            case "planned-no-task" -> cancelledPlannedNoTask++;
                            default -> {
                                // classifyStaleOutbound only returns empty/terminal-draft/orphan-shipped/planned-no-task.
                            }
                        }
                    } catch (ResponseStatusException ex) {
                        skipped++;
                    }
                } else {
                    skipped++;
                }
            }
        }
        return new WarehouseStaleCleanupResultDto(
                cancelledEmptyDrafts, cancelledTerminalDrafts, cancelledOrphanShipped,
                cancelledPlannedNoTask, skipped, cancelledIds);
    }

    private String classifyStaleOutbound(WarehouseOutbound outbound, Map<Long, String> routeStatusById) {
        Long outboundId = outbound.getOutboundId();
        List<WarehouseOutboundLine> lines =
                outboundLineRepository.findByOutboundIdOrderByLineIdAsc(outboundId);
        boolean handedOver = lines.stream().anyMatch(line -> {
            String hs = line.getHandoverStatus();
            return RECEIVED.equals(hs) || PARTIAL.equals(hs);
        });
        if (handedOver) {
            return null;
        }
        String status = outbound.getStatus();
        boolean empty = lines.isEmpty();
        String routeStatus = outbound.getRouteId() == null ? null : routeStatusById.get(outbound.getRouteId());
        boolean terminalRoute = STATUS_CANCELLED.equals(routeStatus) || "COMPLETED".equals(routeStatus);
        if ((CabinetConstants.PROMOTION_STATUS_DRAFT.equals(status) || PICKED.equals(status)) && empty) {
            return "empty";
        }
        if ((CabinetConstants.PROMOTION_STATUS_DRAFT.equals(status) || PICKED.equals(status)) && terminalRoute) {
            return "terminal-draft";
        }
        if (SHIPPED.equals(status) && terminalRoute && !hasCompletedTaskLinked(outboundId)) {
            return "orphan-shipped";
        }
        // 「PLANNED+无任务」孤儿（2026-10-29 历史待定收口）：路线仍 PLANNED（未发运未终态，
        // 现有 terminal-draft/orphan-shipped 均只覆盖终态路线）但无任何任务挂靠。活跃链路
        // createOutboundForRoute 同事务校验 route has no tasks 并回写 task.outbound_id，
        // 此形态只能来自历史取消链路未级联的遗留；未发运未交接（前置 handedOver 已挡），
        // 可安全收口。routeStatus=PLANNED ⇒ routeId 非 null（map 只收非 null 路线），findByRouteId 安全。
        if ((CabinetConstants.PROMOTION_STATUS_DRAFT.equals(status) || PICKED.equals(status))
                && "PLANNED".equals(routeStatus)
                && taskRepository.findByOutboundId(outboundId).isEmpty()
                && taskRepository.findByRouteId(outbound.getRouteId()).isEmpty()) {
            return "planned-no-task";
        }
        return null;
    }

    /** 出库是否仍有已完成补货任务（已上架场景禁止自动回仓）。 */
    private boolean hasCompletedTaskLinked(Long outboundId) {
        if (outboundId == null) {
            return false;
        }
        return taskRepository.findByOutboundId(outboundId).stream()
                .anyMatch(task -> "COMPLETED".equals(task.getStatus()));
    }

    /**
     * 整单全量签收：现场没有逐项明细时的收口（如「建单即完成」直接按出库行入柜）。
     * 与旧实现的区别只在命名——不再用 {@code Integer.MAX_VALUE} 这种「假装无穷」的写法，
     * 因为一旦调用方手里其实有实收明细，走错这个方法就会把差额洗成 0（CB-074）。
     */
    @Transactional
    public void markDeviceHandoverReceivedFull(Long outboundId, String deviceId) {
        if (outboundId == null || deviceId == null || deviceId.isBlank()) {
            return;
        }
        runWithOutboundLock(outboundId, () -> {
            applyLineReceipt(outboundId, deviceId.trim(), null);
            return null;
        });
    }

    /**
     * 按 SKU 逐项签收（CB-074，2026-10-29）：实收量来自现场确认的补货行，不再拿领货量冒充。
     *
     * <p>每行实收 = {@code min(出库量, 该 SKU 尚未分配完的实收)}；差额写入
     * {@code warehouse_outbound_line.remainder_qty}（领而未上），行状态
     * 满量 {@code RECEIVED}、未满 {@code PARTIAL}。
     *
     * <p>🔴 差额**只记单据事实，不动任何库存**：出库流水已按领货量扣过仓（铁律 79），
     * 写回分仓等于凭空造库存，补进柜机违反铁律 78；退回分仓是第二张单据，须人拍板。
     *
     * @param receivedQtyBySku 本设备本次各 SKU 实收件数；出库行上没有的 SKU 不参与分摊
     */
    @Transactional
    public void markDeviceHandoverReceived(Long outboundId, String deviceId, Map<String, Integer> receivedQtyBySku) {
        if (outboundId == null || deviceId == null || deviceId.isBlank() || receivedQtyBySku == null) {
            return;
        }
        runWithOutboundLock(outboundId, () -> {
            applyLineReceipt(outboundId, deviceId.trim(), receivedQtyBySku);
            return null;
        });
    }

    /**
     * @param receivedQtyBySku null=全量签收；非 null=按 SKU 分摊实收，未覆盖的部分即差额
     */
    private void applyLineReceipt(Long outboundId, String deviceId, Map<String, Integer> receivedQtyBySku) {
        // 第10轮批次2 终态守卫：先锁整单再写行——整单已作废时迟到签收不得把行/
        // 整单交接态复活为 RECEIVED/PARTIAL（此前先写行、后读整单且不判状态）。
        WarehouseOutbound outbound = outboundRepository.findByIdForUpdate(outboundId).orElse(null);
        if (outbound == null) {
            return;
        }
        if (STATUS_CANCELLED.equals(outbound.getStatus())
                || STATUS_CANCELLED.equals(outbound.getHandoverStatus())) {
            log.warn("handover receipt ignored for cancelled outbound={} device={}", outboundId, deviceId);
            return;
        }
        // 高危11：签收必须以已发运为前提。旧实现只挡作废，DRAFT/PICKED 未扣仓、
        // 未产生在途时也能被签成 RECEIVED，随后 shipOutbound 又因签收行拒绝发运，
        // 仓库存永不扣减且单据假闭环。自提自送链在签收前已 markPicked+ship，
        // 故此处 fail-closed 忽略并告警，不误伤正规链路；重复签收时整单仍为
        // SHIPPED（交接态 RECEIVED），幂等重放不受影响。
        if (!SHIPPED.equals(outbound.getStatus())) {
            log.warn("handover receipt ignored for unshipped outbound={} status={} device={}",
                    outboundId, outbound.getStatus(), deviceId);
            return;
        }
        List<WarehouseOutboundLine> deviceLines =
                outboundLineRepository.findByOutboundIdAndDeviceIdOrderByLineIdAsc(outboundId, deviceId);
        if (deviceLines.isEmpty()) {
            return;
        }
        boolean full = receivedQtyBySku == null;
        Map<String, Integer> unallocated = new HashMap<>();
        if (!full) {
            for (Map.Entry<String, Integer> entry : receivedQtyBySku.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                    continue;
                }
                unallocated.merge(entry.getKey().trim(), entry.getValue(), Integer::sum);
            }
        }
        for (WarehouseOutboundLine line : deviceLines) {
            // 行级终态吸收：已作废行不复活；已满量签收行不被迟到小量签收打回 PARTIAL。
            if (STATUS_CANCELLED.equals(line.getHandoverStatus())
                    || RECEIVED.equals(line.getHandoverStatus())) {
                continue;
            }
            int shipped = Math.max(line.getQuantity(), 0);
            int received = shipped;
            if (!full) {
                int left = unallocated.getOrDefault(skuKey(line.getSkuId()), 0);
                received = Math.min(left, shipped);
                unallocated.put(skuKey(line.getSkuId()), left - received);
            }
            // PARTIAL 行实收单调不减：迟到/重放的小量签收不得把已确认实收改小
            // （remainder 只减不增），补签到满量才升 RECEIVED。
            if (PARTIAL.equals(line.getHandoverStatus())) {
                int alreadyReceived = shipped - Math.max(line.getRemainderQty(), 0);
                received = Math.max(received, Math.min(alreadyReceived, shipped));
            }
            line.setRemainderQty(shipped - received);
            line.setHandoverStatus(received >= shipped ? RECEIVED : PARTIAL);
            outboundLineRepository.save(line);
        }
        List<WarehouseOutboundLine> allLines = outboundLineRepository.findByOutboundIdOrderByLineIdAsc(outboundId);
        // 整单交接态按非作废行判定：作废行不拖住 RECEIVED 收口
        // （与 maybeFinalizeOutboundCancellation 同口径）。
        List<WarehouseOutboundLine> activeLines = allLines.stream()
                .filter(line -> !STATUS_CANCELLED.equals(line.getHandoverStatus()))
                .toList();
        if (activeLines.isEmpty()) {
            return;
        }
        boolean allReceived = activeLines.stream().allMatch(line -> RECEIVED.equals(line.getHandoverStatus()));
        if (allReceived) {
            outbound.setHandoverStatus(RECEIVED);
        } else {
            outbound.setHandoverStatus(PARTIAL);
        }
        outboundRepository.save(outbound);
    }

    private static String skuKey(String skuId) {
        return skuId == null ? "" : skuId.trim();
    }

    /**
     * @param requireFull true 时库存不足抛冲突；false 时尽力分配
     * @return 本次写入的出库行数与实际分配件数（qty 小于 needQty 即为半满足，由调用方决定是否显性化）
     */
    private FefoAllocResult allocateFefoToOutbound(Long outboundId, String warehouseId, String deviceId,
                                                   String skuId, int needQty, boolean requireFull) {
        int cappedNeed = needQty;
        // 铁律 78：开门柜不按 device_slot 封顶、也不逐货道拆行（残留货道是死数据），
        // 走 SKU 级单行分配（slotCode=null），与补货行恒无货道的口径一致。
        boolean boundSlots = deviceId != null && !deviceId.isBlank()
                && !deviceSlotService.isDoorCabinet(deviceId)
                && deviceSlotService.hasSkuSlots(deviceId, skuId);
        if (boundSlots) {
            int headroom = deviceSlotService.totalHeadroomForSku(deviceId, skuId);
            if (headroom <= 0) {
                return NO_ALLOC;
            }
            cappedNeed = Math.min(needQty, headroom);
        }
        if (cappedNeed <= 0) {
            return NO_ALLOC;
        }

        List<DeviceSlotService.SlotRestockAllocation> slotAllocs = boundSlots
                ? deviceSlotService.allocateRestockQuantity(deviceId, skuId, cappedNeed)
                : List.of();
        if (boundSlots && slotAllocs.isEmpty()) {
            return NO_ALLOC;
        }
        if (slotAllocs.isEmpty()) {
            return allocateFefoLots(outboundId, warehouseId, deviceId, skuId, cappedNeed, null, requireFull);
        }

        int lines = 0;
        int fulfilled = 0;
        for (DeviceSlotService.SlotRestockAllocation alloc : slotAllocs) {
            FefoAllocResult result = allocateFefoLots(
                    outboundId, warehouseId, deviceId, skuId, alloc.quantity(), alloc.slotCode(), false);
            lines += result.lines();
            fulfilled += result.qty();
            if (result.qty() < alloc.quantity()) {
                break;
            }
        }
        if (requireFull && fulfilled < cappedNeed) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "warehouse stock insufficient for outbound sku=" + skuId
                            + " need=" + needQty + " remaining=" + (needQty - fulfilled));
        }
        return new FefoAllocResult(lines, fulfilled);
    }

    private record FefoAllocResult(int lines, int qty) {}

    private static final FefoAllocResult NO_ALLOC = new FefoAllocResult(0, 0);

    /**
     * FEFO 写入出库行（可选货道）。
     */
    private FefoAllocResult allocateFefoLots(Long outboundId, String warehouseId, String deviceId,
                                             String skuId, int needQty, String slotId, boolean requireFull) {
        String lockKey = "warehouse:alloc:" + warehouseId + ":" + skuId;
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仓库分配繁忙，请稍后重试");
        }
        try {
            return doAllocateFefoLots(outboundId, warehouseId, deviceId, skuId, needQty, slotId, requireFull);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private FefoAllocResult doAllocateFefoLots(Long outboundId, String warehouseId, String deviceId,
                                               String skuId, int needQty, String slotId, boolean requireFull) {
        int remaining = needQty;
        int lines = 0;
        List<WarehouseInventory> lots = inventoryRepository
                .findByWarehouseIdAndSkuIdOrderByExpiryDateAsc(warehouseId, skuId);
        for (WarehouseInventory lot : lots) {
            if (remaining <= 0) {
                break;
            }
            FefoLotTake take = tryTakeFromWarehouseLot(
                    outboundId, warehouseId, deviceId, skuId, slotId, lot, remaining);
            if (take != null) {
                remaining -= take.qty();
                lines += take.lines();
            }
        }
        if (remaining > 0 && requireFull) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "warehouse stock insufficient for outbound sku=" + skuId + " need=" + needQty + " remaining=" + remaining);
        }
        return new FefoAllocResult(lines, needQty - remaining);
    }

    private record FefoLotTake(int qty, int lines) {}

    private FefoLotTake tryTakeFromWarehouseLot(Long outboundId, String warehouseId, String deviceId,
                                                String skuId, String slotId, WarehouseInventory lot,
                                                int remaining) {
        // 高危9：效期可空（历史/无保质期批次），空效期按未过期处理且 FEFO 排序靠后，
        // 不得 NPE 打挂整单分配（与本类 872 行同口径：仅非空且已过期才跳过）。
        if (lot.getQuantity() <= 0
                || (lot.getExpiryDate() != null && lot.getExpiryDate().isBefore(LocalDate.now()))) {
            return null;
        }
        WarehouseInventory lockedLot = inventoryRepository
                .findByWarehouseIdAndSkuIdAndBatchNoForUpdate(warehouseId, skuId, lot.getBatchNo())
                .orElse(lot);
        int allocated = outboundLineRepository.sumAllocatedQty(warehouseId, skuId, lockedLot.getBatchNo());
        int available = Math.max(0, lockedLot.getQuantity() - allocated);
        if (available <= 0) {
            return null;
        }
        int take = Math.min(available, remaining);
        List<WarehouseBinStock> binRows = binStockRepository
                .findByWarehouseIdAndSkuIdAndBatchNoForUpdate(warehouseId, skuId, lockedLot.getBatchNo());
        // 中危：该批次已有货位库存时，分配量封顶到货位可用量。旧实现货位全被预留时
        // 仍落 binId=null 行并计入已分配，发运时又被「必须分配货位」拦死，单据卡死
        // 且缺口不显性。封顶后不足部分走下一批次/半满足显性化。无货位行才落无货位行。
        java.util.Map<Long, Integer> binAvailableById = new LinkedHashMap<>();
        if (!binRows.isEmpty()) {
            int binAvailableTotal = 0;
            for (WarehouseBinStock binRow : binRows) {
                int reserved = outboundLineRepository.sumAllocatedQtyByBin(
                        binRow.getBinId(), skuId, lockedLot.getBatchNo());
                int binAvailable = Math.max(0, binRow.getQuantity() - reserved);
                binAvailableById.put(binRow.getBinId(), binAvailable);
                binAvailableTotal += binAvailable;
            }
            take = Math.min(take, binAvailableTotal);
            if (take <= 0) {
                return null;
            }
        }
        int remainingToAllocate = take;
        int lines = 0;
        for (WarehouseBinStock binRow : binRows) {
            if (remainingToAllocate <= 0) {
                break;
            }
            int binAvailable = binAvailableById.getOrDefault(binRow.getBinId(), 0);
            if (binAvailable <= 0) {
                continue;
            }
            int binTake = Math.min(binAvailable, remainingToAllocate);
            saveOutboundLine(outboundId, deviceId, skuId, lockedLot, slotId, binTake, binRow.getBinId());
            remainingToAllocate -= binTake;
            lines += 1;
        }
        if (remainingToAllocate > 0) {
            saveOutboundLine(outboundId, deviceId, skuId, lockedLot, slotId, remainingToAllocate, null);
            lines += 1;
        }
        return new FefoLotTake(take, lines);
    }

    private void saveOutboundLine(Long outboundId, String deviceId, String skuId,
                                  WarehouseInventory lot, String slotId, int quantity, Long binId) {
        WarehouseOutboundLine line = new WarehouseOutboundLine();
        line.setOutboundId(outboundId);
        line.setDeviceId(deviceId);
        line.setSkuId(skuId);
        line.setBatchNo(lot.getBatchNo());
        line.setExpiryDate(lot.getExpiryDate());
        line.setQuantity(quantity);
        line.setPicked(false);
        line.setBinId(binId);
        if (slotId != null && !slotId.isBlank()) {
            line.setSlotId(slotId.trim().toUpperCase());
        }
        outboundLineRepository.save(line);
    }

    /** 发运前按货道余量截断出库行；数量归零的行删除。 */
    private List<WarehouseOutboundLine> clampLinesToSlotHeadroom(List<WarehouseOutboundLine> lines) {
        Map<String, Integer> takenBySlot = new LinkedHashMap<>();
        Map<String, Integer> takenBySku = new LinkedHashMap<>();
        List<WarehouseOutboundLine> kept = new java.util.ArrayList<>();
        for (WarehouseOutboundLine line : lines) {
            if (!shouldClampLineToHeadroom(line)) {
                kept.add(line);
                continue;
            }
            int allow = computeLineAllowance(line, takenBySlot, takenBySku);
            WarehouseOutboundLine keptLine = applyAllowanceToLine(line, allow, takenBySlot, takenBySku);
            if (keptLine != null) {
                kept.add(keptLine);
            }
        }
        return kept;
    }

    private boolean shouldClampLineToHeadroom(WarehouseOutboundLine line) {
        String deviceId = line.getDeviceId();
        String skuId = line.getSkuId();
        // 铁律 78：开门柜出库行不得被残留货道截断（截断会静默减量甚至删行，台账与仓账就此错位）
        return deviceId != null && !deviceId.isBlank() && skuId != null
                && !deviceSlotService.isDoorCabinet(deviceId)
                && deviceSlotService.hasSkuSlots(deviceId, skuId);
    }

    private int computeLineAllowance(WarehouseOutboundLine line,
                                     Map<String, Integer> takenBySlot,
                                     Map<String, Integer> takenBySku) {
        int qty = line.getQuantity();
        if (qty <= 0) {
            return 0;
        }
        String slotId = line.getSlotId();
        if (slotId != null && !slotId.isBlank()) {
            String key = line.getDeviceId() + "|" + slotId.trim().toUpperCase();
            int headroom = deviceSlotService.headroomForSlot(line.getDeviceId(), slotId);
            int already = takenBySlot.getOrDefault(key, 0);
            return Math.max(0, headroom - already);
        }
        String key = line.getDeviceId() + "|" + line.getSkuId();
        int headroom = deviceSlotService.totalHeadroomForSku(line.getDeviceId(), line.getSkuId());
        int already = takenBySku.getOrDefault(key, 0);
        return Math.max(0, headroom - already);
    }

    private WarehouseOutboundLine applyAllowanceToLine(WarehouseOutboundLine line, int allow,
                                                       Map<String, Integer> takenBySlot,
                                                       Map<String, Integer> takenBySku) {
        if (line.getQuantity() <= 0) {
            outboundLineRepository.deleteById(line.getLineId());
            return null;
        }
        if (allow <= 0) {
            outboundLineRepository.deleteById(line.getLineId());
            return null;
        }
        reserveHeadroom(line, allow, takenBySlot, takenBySku);
        if (allow < line.getQuantity()) {
            line.setQuantity(allow);
            outboundLineRepository.save(line);
        }
        return line;
    }

    private void reserveHeadroom(WarehouseOutboundLine line, int allow,
                                 Map<String, Integer> takenBySlot, Map<String, Integer> takenBySku) {
        int qty = Math.min(line.getQuantity(), allow);
        String slotId = line.getSlotId();
        if (slotId != null && !slotId.isBlank()) {
            String key = line.getDeviceId() + "|" + slotId.trim().toUpperCase();
            takenBySlot.put(key, takenBySlot.getOrDefault(key, 0) + qty);
            return;
        }
        String key = line.getDeviceId() + "|" + line.getSkuId();
        takenBySku.put(key, takenBySku.getOrDefault(key, 0) + qty);
    }

    private void addWarehouseStock(String warehouseId, String skuId, String batchNo,
                                   LocalDate productionDate, LocalDate expiryDate, int qty) {
        addWarehouseStock(warehouseId, skuId, batchNo, productionDate, expiryDate, qty, null);
    }

    private void addWarehouseStock(String warehouseId, String skuId, String batchNo,
                                   LocalDate productionDate, LocalDate expiryDate, int qty,
                                   Long addedCostCents) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        // CONCURRENCY: 批次 Redis 锁 + 总仓行 FOR UPDATE，累加与流水同事务，Math.addExact 防溢出。
        runWithStockLock(warehouseId, skuId, batchNo, () -> {
            WarehouseInventory inv = inventoryRepository.findByWarehouseIdAndSkuIdAndBatchNoForUpdate(warehouseId, skuId, batchNo)
                    .orElseGet(() -> {
                        WarehouseInventory n = new WarehouseInventory();
                        n.setWarehouseId(warehouseId);
                        n.setSkuId(skuId);
                        n.setBatchNo(batchNo);
                        n.setProductionDate(productionDate);
                        n.setExpiryDate(expiryDate);
                        return n;
                    });
            requireSameWarehouseLotDates(inv.getProductionDate(), productionDate, batchNo, "生产日期");
            requireSameWarehouseLotDates(inv.getExpiryDate(), expiryDate, batchNo, "到期日期");
            // V644 成本余额：空批次以本次成本为始；已有库存与本次任一未知 ⇒ 混合成本未知（null），
            // 显式未知不假装已知。两者已知才累加。
            if (inv.getQuantity() <= 0) {
                inv.setCostRemainingCents(addedCostCents);
            } else if (inv.getCostRemainingCents() != null && addedCostCents != null) {
                inv.setCostRemainingCents(inv.getCostRemainingCents() + addedCostCents);
            } else {
                inv.setCostRemainingCents(null);
            }
            inv.setQuantity(addExactQuantity(inv.getQuantity(), qty));
            if (inv.getProductionDate() == null) inv.setProductionDate(productionDate);
            if (inv.getExpiryDate() == null) inv.setExpiryDate(expiryDate);
            inventoryRepository.save(inv);
            clearCostRemainingIfNull(inv);
            return null;
        });
    }

    /** updateById 跳过 null 列：成本余额置空（未知）须显式 wrapper 落库。 */
    private void clearCostRemainingIfNull(WarehouseInventory inv) {
        if (inv.getInventoryId() != null && inv.getCostRemainingCents() == null) {
            inventoryRepository.update(null,
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<WarehouseInventory>lambdaUpdate()
                            .eq(WarehouseInventory::getInventoryId, inv.getInventoryId())
                            .set(WarehouseInventory::getCostRemainingCents, null));
        }
    }

    /** 扣减时按剩余成本精确分摊并扣减成本余额，返回本次分摊成本（null=未知）。 */
    private static Long allocateCostOnDeduct(WarehouseInventory inv, int qty) {
        if (inv.getCostRemainingCents() == null || inv.getQuantity() <= 0) {
            return null;
        }
        long allocated = BatchCostAllocator.allocate(
                inv.getCostRemainingCents(), inv.getQuantity(), qty);
        inv.setCostRemainingCents(inv.getCostRemainingCents() - allocated);
        return allocated;
    }

    private void deductAvailableWarehouseStock(String warehouseId, String skuId, String batchNo, int qty) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        runWithStockLock(warehouseId, skuId, batchNo, () -> {
            WarehouseInventory inv = inventoryRepository
                    .findByWarehouseIdAndSkuIdAndBatchNoForUpdate(warehouseId, skuId, batchNo)
                    .orElseThrow(() -> badRequest("warehouse stock insufficient: " + skuId + "/" + batchNo));
            int allocated = outboundLineRepository.sumAllocatedQty(warehouseId, skuId, batchNo);
            int available = inv.getQuantity() - allocated;
            if (available < qty) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仓库可用库存不足（含出库预留）：" + skuId + "/" + batchNo
                                + " 现存=" + inv.getQuantity() + " 预留=" + allocated + " 本次扣减=" + qty);
            }
            allocateCostOnDeduct(inv, qty);
            inv.setQuantity(inv.getQuantity() - qty);
            inventoryRepository.save(inv);
            clearCostRemainingIfNull(inv);
            return null;
        });
    }

    private void deductWarehouseStock(String warehouseId, String skuId, String batchNo, int qty) {
        if (qty <= 0) {
            throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        }
        runWithStockLock(warehouseId, skuId, batchNo, () -> {
            WarehouseInventory inv = inventoryRepository.findByWarehouseIdAndSkuIdAndBatchNoForUpdate(warehouseId, skuId, batchNo)
                    .orElseThrow(() -> badRequest("warehouse stock insufficient: " + skuId + "/" + batchNo));
            if (inv.getQuantity() < qty) {
                throw badRequest("warehouse stock insufficient: " + skuId + "/" + batchNo);
            }
            allocateCostOnDeduct(inv, qty);
            inv.setQuantity(inv.getQuantity() - qty);
            inventoryRepository.save(inv);
            clearCostRemainingIfNull(inv);
            return null;
        });
    }

    private void recordWarehouseMovement(String warehouseId, String skuId, String batchNo, MovementSpec movement) {
        WarehouseMovement entity = new WarehouseMovement();
        entity.setWarehouseId(warehouseId);
        entity.setSkuId(skuId);
        entity.setBatchNo(batchNo);
        entity.setBinId(movement.binId());
        entity.setMovementType(movement.movementType());
        entity.setDeltaQty(movement.deltaQty());
        entity.setRefType(movement.refType());
        entity.setRefId(movement.refId());
        entity.setOutboundLineId(movement.outboundLineId());
        entity.setOperatorId(movement.operatorId());
        movementRepository.save(entity);
    }

    private record MovementSpec(String movementType, int deltaQty, String refType, String refId,
                                Long operatorId, Long binId, Long outboundLineId) {
        private MovementSpec(String movementType, int deltaQty, String refType, String refId,
                             Long operatorId, Long binId) {
            this(movementType, deltaQty, refType, refId, operatorId, binId, null);
        }

        private MovementSpec(String movementType, int deltaQty, String refType, String refId, Long operatorId) {
            this(movementType, deltaQty, refType, refId, operatorId, null, null);
        }
    }

    private static void requireSameWarehouseLotDates(LocalDate existing, LocalDate incoming,
                                                     String batchNo, String label) {
        if (existing != null && incoming != null && !existing.equals(incoming)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "批次 " + batchNo + " 已有" + label + " " + existing
                            + "，与本次录入 " + incoming + " 不一致，禁止覆盖批次效期");
        }
    }

    /** 调拨/跨仓引用源批次真值：源仓无此批次或效期缺失即 fail-closed。 */
    @Transactional(readOnly = true)
    public LotSpec requireWarehouseLotDates(String warehouseId, String skuId, String batchNo) {
        WarehouseInventory inv = inventoryRepository
                .findByWarehouseIdAndSkuIdAndBatchNo(warehouseId, skuId, batchNo)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "调出仓无此批次库存：sku=" + skuId + " batch=" + batchNo));
        if (inv.getExpiryDate() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "源批次效期未知，禁止调拨：sku=" + skuId + " batch=" + batchNo);
        }
        return new LotSpec(skuId, batchNo, inv.getProductionDate(), inv.getExpiryDate());
    }

    private void validateInboundLine(WarehouseInboundLineDto dto) {
        if (dto.skuId() == null || dto.skuId().isBlank()) throw badRequest("skuId required");
        if (dto.batchNo() == null || dto.batchNo().isBlank()) throw badRequest("batchNo required");
        if (dto.expiryDate() == null) throw badRequest("expiryDate required");
        if (dto.quantity() <= 0) throw badRequest(QUANTITY_MUST_BE_POSITIVE);
        // 第10轮批次1：手工入库效期须为真实未来日期（与柜机入库同口径），过期/临期禁售线内拒绝
        LocalDate today = LocalDate.now(com.aicabinet.trade.support.ScheduleZones.ZONE);
        if (dto.productionDate() != null && dto.productionDate().isAfter(today)) {
            throw badRequest("productionDate must not be in the future");
        }
        if (dto.productionDate() != null && !dto.expiryDate().isAfter(dto.productionDate())) {
            throw badRequest("expiryDate must be after productionDate");
        }
        if (!dto.expiryDate().isAfter(today)) {
            throw badRequest("expiryDate must be in the future");
        }
        if (!skuCatalogRepository.existsById(dto.skuId())) {
            throw badRequest("sku not found: " + dto.skuId());
        }
    }

    /**
     * 日常出库必须从柜机所属仓扣库存：指定仓须已绑负责人；未指定则取柜机 home_warehouse_id。
     * 禁止再落到无主默认仓。
     */
    String resolveOutboundWarehouseId(String requested, String deviceId, List<ReplenishmentTask> tasks) {
        if (requested != null && !requested.isBlank()) {
            return requireManagedOutboundWarehouse(requested.trim());
        }
        Set<String> homes = new LinkedHashSet<>();
        List<String> deviceIds = new ArrayList<>();
        if (deviceId != null && !deviceId.isBlank()) {
            deviceIds.add(deviceId.trim());
        }
        if (tasks != null) {
            for (ReplenishmentTask task : tasks) {
                if (task.getDeviceId() != null && !task.getDeviceId().isBlank()) {
                    deviceIds.add(task.getDeviceId().trim());
                }
            }
        }
        if (deviceInfoRepository == null) {
            throw badRequest(ApiMessages.REPLENISHMENT_HOME_WAREHOUSE_REQUIRED);
        }
        // 一次批量取柜机档案（原循环内 findById = N+1，多柜路线任务时每台一查）
        List<String> uniqueIds = new ArrayList<>(new LinkedHashSet<>(deviceIds));
        Map<String, DeviceInfo> deviceById = new HashMap<>();
        for (DeviceInfo d : deviceInfoRepository.findByDeviceIdIn(uniqueIds)) {
            if (d != null && d.getDeviceId() != null) {
                deviceById.putIfAbsent(d.getDeviceId(), d);
            }
        }
        for (String id : uniqueIds) {
            DeviceInfo device = deviceById.get(id);
            if (device == null) {
                throw badRequest(ApiMessages.DEVICE_NOT_FOUND);
            }
            if (device.getHomeWarehouseId() == null || device.getHomeWarehouseId().isBlank()) {
                throw badRequest(ApiMessages.REPLENISHMENT_HOME_WAREHOUSE_REQUIRED);
            }
            homes.add(device.getHomeWarehouseId().trim());
        }
        if (homes.isEmpty()) {
            throw badRequest(ApiMessages.REPLENISHMENT_HOME_WAREHOUSE_REQUIRED);
        }
        if (homes.size() > 1) {
            throw badRequest(ApiMessages.REPLENISHMENT_HOME_WAREHOUSE_MIXED);
        }
        return requireManagedOutboundWarehouse(homes.iterator().next());
    }

    private String requireManagedOutboundWarehouse(String warehouseId) {
        Warehouse warehouse = warehouseRepository.findById(warehouseId)
                .orElseThrow(() -> badRequest("仓库不存在"));
        // V412：负责人是集合（warehouse_manager），不再看单值派生列
        if (warehouseManagerRepository.listByWarehouseId(warehouse.getWarehouseId()).isEmpty()) {
            throw badRequest(ApiMessages.REPLENISHMENT_WAREHOUSE_UNMANAGED);
        }
        return warehouse.getWarehouseId();
    }

    /** 分仓存在性闸门：仓号写错/被删时给出可定位的成因，而不是让下游 NPE。 */
    public Warehouse requireWarehouseExists(String warehouseId) {
        return warehouseRepository.findById(warehouseId)
                .orElseThrow(() -> badRequest("仓库不存在：" + warehouseId));
    }

    /**
     * 校验仓库存在且由指定用户负责（多人中的任意一位即通过）。
     * 🔴 CB-068 A 档（2026-10-27）后**自主发起补货不再走这里**（判据=柜机归该仓 + 柜机在本人数据范围内）；
     * 本闸门留给分仓盘点——盘点直接改写账面数量，仍按「负责人集合」收紧（V412 起集合可多人）。
     * 拒绝必须自带成因（CB-070）：报出仓号与当前负责人，别让商户猜「是不是权限没配」。
     */
    public Warehouse requireWarehouseManagedBy(String warehouseId, Long userId) {
        Warehouse warehouse = requireWarehouseExists(warehouseId);
        // 系统/内部调用（operatorId=null）没有账号维度：退化为「该仓有人负责」，
        // 与改造前的 requireManagedOutboundWarehouse 同宽严，避免把自动链路一并挡死。
        if (userId == null) {
            requireManagedOutboundWarehouse(warehouse.getWarehouseId());
            return warehouse;
        }
        if (warehouseManagerRepository.isManager(warehouse.getWarehouseId(), userId)) {
            return warehouse;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "你不是分仓 " + warehouse.getWarehouseId() + " 的负责人（当前负责人："
                        + describeManagerUsers(warehouse.getWarehouseId())
                        + "），请联系运营在「仓库概览」调整");
    }

    /** 该仓负责人集合的可读串（姓名 + 掩码手机号，顿号分隔）；无负责人回「未指定」。 */
    public String describeManagerUsers(String warehouseId) {
        List<WarehouseManagerDto> managers = managerDtosOf(warehouseId);
        if (managers.isEmpty()) {
            return "未指定";
        }
        return managers.stream()
                .map(m -> m.phoneNumber() == null || m.phoneNumber().isBlank()
                        ? m.name()
                        : m.name() + " " + m.phoneNumber())
                .collect(Collectors.joining("、"));
    }

    /** 该仓名下柜机所属商户（仓表无 merchant_id，只能经 device_info.home_warehouse_id 反推）。 */
    private Set<String> warehouseMerchantIdsOf(String warehouseId) {
        return deviceInfoRepository.findAllOrderByDeviceIdAsc().stream()
                .filter(d -> warehouseId.equals(
                        d.getHomeWarehouseId() == null ? null : d.getHomeWarehouseId().trim()))
                .map(DeviceInfo::getMerchantId)
                .filter(m -> m != null && !m.isBlank())
                .collect(Collectors.toSet());
    }

    /**
     * 负责人写入校验（CB-070，只在 `managerUserId` **变化**时调用；清空不校验）。
     * 三条判据各报各的，避免「保存失败」三无提示：
     *   1) 账号存在且未停用；
     *   2) 🔴 自加门（不抄竞品）：候选人与该仓至少一台柜机同商户——仓表无 merchant_id，
     *      只能经 device_info.home_warehouse_id 反推；该仓暂无柜机时放行并提示，不阻断建档。
     *   3) 拥有补货发起权限（角色里有 merchant:replenishment:request）。
     */
    void validateWarehouseManagerCandidate(String warehouseId, Long managerUserId) {
        UserInfo candidate = userInfoRepository.selectById(managerUserId);
        if (candidate == null) {
            throw badRequest("分仓负责人用户编号 " + managerUserId + " 不存在，请到「运营账号管理」核对后重填");
        }
        if (candidate.getStatus() != null && !"ACTIVE".equalsIgnoreCase(candidate.getStatus())) {
            throw badRequest("分仓负责人「" + describeManagerUser(managerUserId)
                    + "」账号已停用，请先启用或改指他人");
        }
        Set<String> warehouseMerchantIds = warehouseMerchantIdsOf(warehouseId);
        if (!warehouseMerchantIds.isEmpty()) {
            Set<String> candidateMerchants = merchantScopeService.allowedMerchantIds(managerUserId);
            if (warehouseMerchantIds.stream().noneMatch(candidateMerchants::contains)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "分仓负责人「" + describeManagerUser(managerUserId) + "」不属于分仓 " + warehouseId
                                + " 内柜机的商户，请先为该账号绑定商户或改用同商户账号");
            }
        }
        if (!permissionService.hasPermission(managerUserId, "merchant:replenishment:request")) {
            throw badRequest("分仓负责人「" + describeManagerUser(managerUserId)
                    + "」缺少「发起补货」权限，请先在「角色管理」为其分配补货员/店长类角色");
        }
    }

    /** 负责人可读标识：姓名 + 掩码手机号；查不到账号时退化为编号，绝不回空（提示要能用）。 */
    private String describeManagerUser(Long managerUserId) {
        if (managerUserId == null) {
            return "未指定";
        }
        UserInfo user = userInfoRepository.selectById(managerUserId);
        if (user == null) {
            return "账号 " + managerUserId + "（已不存在）";
        }
        String name = user.getName() == null || user.getName().isBlank() ? "未命名" : user.getName().trim();
        String phone = user.getPhoneNumber() == null || user.getPhoneNumber().isBlank()
                ? ""
                : " " + PhoneMask.mask(user.getPhoneNumber());
        return name + phone;
    }

    private String resolveWarehouseId(String warehouseId) {
        if (warehouseId != null && !warehouseId.isBlank()) {
            return warehouseId.trim();
        }
        return resolveDefaultWarehouseId();
    }

    /**
     * 写路径专用仓解析（CODE_REVIEW_2026-12 §11.1 P1-31，2026-12-05）。
     *
     * <p>原实现所有写入口都走 {@link #resolveWarehouseId}：仓号空白时回退到
     * {@link #resolveDefaultWarehouseId()}——「库内任意一个 ACTIVE 仓」。多商户部署下，
     * 调用方不传仓就能把货入到**别人**的仓；闸门 {@code requireManagedOutboundWarehouse}
     * 又只校验「这个仓有负责人」（任一人），等于给了跨商户写入的缝。
     *
     * <p>现在两条硬规则：
     * <ul>
     *   <li>指定了仓 ⇒ 必须**是该仓负责人**（V412 集合，多人任一即通过）；</li>
     *   <li>没指定仓 ⇒ 只在「本人正好负责 1 个仓」时自动取它，否则 400 要求显式选择。
     *       绝不再回退到「任意 ACTIVE 仓」。</li>
     * </ul>
     * 系统任务（{@code operatorId == null}，如自动巡检/结算链路）没有「本人负责的仓」概念，
     * 只能走指定仓分支，且负责人校验退化为「该仓有人负责」（与改造前一致）。
     */
    /** 审批通过落账：仓号必填（不以人员身份再推导写仓）。 */
    private static String requireApprovedWarehouseId(String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            throw badRequest("入库仓库不能为空");
        }
        return warehouseId.trim();
    }

    private String resolveWriteWarehouseId(String warehouseId, Long operatorId) {
        if (warehouseId != null && !warehouseId.isBlank()) {
            String wh = warehouseId.trim();
            requireWarehouseManagedBy(wh, operatorId);
            return wh;
        }
        if (operatorId == null) {
            throw badRequest("写入仓库时必须指定仓库（系统任务不接受空白仓号）");
        }
        List<String> managed = warehouseManagerRepository.listWarehouseIdsByUserId(operatorId);
        if (managed.size() == 1) {
            return managed.get(0);
        }
        if (managed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "你不是任何分仓的负责人，无法写入库存；请联系运营在「仓库概览」配置");
        }
        throw badRequest("请选择仓库：你负责 " + managed.size() + " 个分仓，不能自动推断");
    }

    /** 空白仓 ID：取库内 ACTIVE 仓（标准 12 位优先），禁止回退写死 WH-DEMO-001。 */
    public String resolveDefaultWarehouseId() {
        return warehouseRepository.findAll().stream()
                .filter(w -> w.getWarehouseId() != null && !w.getWarehouseId().isBlank())
                .filter(w -> w.getStatus() == null || "ACTIVE".equalsIgnoreCase(w.getStatus()))
                .map(Warehouse::getWarehouseId)
                .min((a, b) -> {
                    int std = Boolean.compare(
                            WarehouseSupplierIdService.isStandardId(b),
                            WarehouseSupplierIdService.isStandardId(a));
                    return std != 0 ? std : a.compareTo(b);
                })
                .orElseThrow(() -> badRequest("未配置仓库，请先新建仓库"));
    }

    static String outboundLockKey(Long outboundId) {
        return "warehouse:outbound:" + outboundId;
    }

    static String stockLockKey(String warehouseId, String skuId, String batchNo) {
        return "warehouse:stock:" + warehouseId + ":" + skuId + ":" + batchNo;
    }

    private <T> T runWithStockLock(String warehouseId, String skuId, String batchNo,
                                   java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(stockLockKey(warehouseId, skuId, batchNo), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仓库库存处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(stockLockKey(warehouseId, skuId, batchNo));
        }
    }

    private WarehouseOutbound requireOutboundForUpdate(Long outboundId) {
        return outboundRepository.findByIdForUpdate(outboundId).orElseThrow(() -> notFound("outbound"));
    }

    private static boolean hasHandedOverOutboundLines(List<WarehouseOutboundLine> lines) {
        return lines.stream().anyMatch(line -> {
            String hs = line.getHandoverStatus();
            return RECEIVED.equals(hs) || PARTIAL.equals(hs);
        });
    }

    private static java.util.LinkedHashSet<String> distinctOutboundDevices(List<WarehouseOutboundLine> lines) {
        java.util.LinkedHashSet<String> devices = new java.util.LinkedHashSet<>();
        for (WarehouseOutboundLine line : lines) {
            if (line.getDeviceId() != null && !line.getDeviceId().isBlank()) {
                devices.add(line.getDeviceId().trim());
            }
        }
        return devices;
    }

    private <T> T runWithOutboundLock(Long outboundId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(outboundLockKey(outboundId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "出库单处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(outboundLockKey(outboundId));
        }
    }

    private WarehouseDto toWarehouseDto(Warehouse w) {
        return new WarehouseDto(
                w.getWarehouseId(),
                w.getWarehouseName(),
                w.getAddress(),
                w.getStatus(),
                w.getCreatedAt(),
                w.getManagerUserId(),
                managerDtosOf(w.getWarehouseId()),
                w.getOperationMode(),
                w.getMerchantId(),
                w.getLineLeaderUserId());
    }

    /**
     * 某人是否该仓负责人（多人集合中的任意一位）。
     *
     * <p>🔴 唯一的「我是不是这个仓的负责人」判据入口：各处不要再读
     * {@code warehouse.manager_user_id}（那是主责人派生列，一仓两人时第二位会被漏掉）。</p>
     */
    public boolean isManagedBy(Long userId, String warehouseId) {
        if (userId == null || warehouseId == null || warehouseId.isBlank()) {
            return false;
        }
        return warehouseManagerRepository.isManager(warehouseId, userId);
    }

    /**
     * 该仓是否已有负责人（任意一位即可）。
     *
     * <p>只判存在性、不拼 DTO：采购入库等热路径拿它当闸门，走 {@link #managerDtosOf}
     * 会白白带上逐人 {@code user_info} 查询。判据同样是 {@code warehouse_manager} 集合。</p>
     */
    public boolean hasAnyManager(String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            return false;
        }
        return !warehouseManagerRepository.listByWarehouseId(warehouseId).isEmpty();
    }

    /**
     * 该仓负责人全集（按绑定先后，第一位即主责人）。
     *
     * <p>姓名空回落「未命名」、手机号**掩码**——这两个值会原样进后台列表，
     * 回 null 会让运营看到空白并误判「没人负责」。</p>
     *
     * <p>姓名/手机号经 user_info 批量 IN 回填（任务A统一展示层口径），恒定 SQL。</p>
     */
    public List<WarehouseManagerDto> managerDtosOf(String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            return List.of();
        }
        List<WarehouseManager> managers = warehouseManagerRepository.listByWarehouseId(warehouseId);
        // 任务A：负责人姓名/手机号批量 IN 回填，禁止逐人 selectById（恒定 1 条 SQL）。
        Map<Long, UserInfo> userById = managers.isEmpty() ? Map.of()
                : userInfoRepository.findByUserIdIn(
                        managers.stream().map(WarehouseManager::getUserId).toList()).stream()
                        .collect(Collectors.toMap(UserInfo::getUserId, u -> u, (a, b) -> a));
        return managers.stream()
                .map(m -> {
                    UserInfo u = userById.get(m.getUserId());
                    if (u == null) {
                        // 账号被硬删后 FK 会级联清行，走不到这里；留着只为「历史脏数据不炸列表」
                        return new WarehouseManagerDto(m.getUserId(), "账号 " + m.getUserId() + "（已不存在）", "");
                    }
                    String name = u.getName() == null || u.getName().isBlank() ? "未命名" : u.getName().trim();
                    String phone = u.getPhoneNumber() == null || u.getPhoneNumber().isBlank()
                            ? ""
                            : PhoneMask.mask(u.getPhoneNumber());
                    return new WarehouseManagerDto(m.getUserId(), name, phone);
                })
                .toList();
    }

    private WarehouseInventoryDto toInventoryDto(WarehouseInventory i) {
        return new WarehouseInventoryDto(
                i.getInventoryId(), i.getWarehouseId(), i.getSkuId(), i.getBatchNo(),
                i.getProductionDate(), i.getExpiryDate(), i.getQuantity()
        );
    }

    private WarehouseOutboundLineDto toOutboundLineDto(WarehouseOutboundLine line) {
        return new WarehouseOutboundLineDto(
                line.getLineId(), line.getDeviceId(), line.getSkuId(), line.getBatchNo(),
                line.getExpiryDate(), line.getQuantity(), line.getRemainderQty(), line.isPicked(),
                line.getHandoverStatus() == null ? "PENDING" : line.getHandoverStatus(),
                line.getSlotId(),
                displaySnapshotHelper.resolveDeviceName(line.getDeviceId())
        );
    }

    /**
     * @param operatorId     操作人编号，仅用于负责人变更审计（CB-070 第 4 点）；不影响任何业务判据
     * @param managerUserIds 🔴 V412 起负责人是**集合**：
     *                       {@code null} = 不改负责人（CSV 导入 / 只改名称地址的旧客户端可省略）；
     *                       空列表 = 清空；顺序有意义——**第一位即主责人**，
     *                       同步写入派生列 {@code warehouse.manager_user_id}（月结/外部导入仍读它）。
     */
    /** 兼容旧调用方（CSV 导入等）：不改 V658 经营模式/归属配置。 */
    @Transactional
    public WarehouseDto upsertWarehouse(
            Long operatorId,
            String warehouseId,
            String warehouseName,
            String address,
            String status,
            List<Long> managerUserIds) {
        return upsertWarehouse(operatorId, warehouseId, warehouseName, address, status,
                managerUserIds, null, null, null);
    }

    /**
     * @param operationMode    V658 经营模式 DIRECT/NON_DIRECT；null=不改，空串=清空为未配置
     * @param merchantId       非自营归属商户；null=不改，空串=清空
     * @param lineLeaderUserId 直营线长；null=不改，{@code <=0}=清空
     */
    @Transactional
    public WarehouseDto upsertWarehouse(
            Long operatorId,
            String warehouseId,
            String warehouseName,
            String address,
            String status,
            List<Long> managerUserIds,
            String operationMode,
            String merchantId,
            Long lineLeaderUserId) {
        if (warehouseName == null || warehouseName.isBlank()) {
            throw badRequest("warehouseName required");
        }
        String raw = warehouseId != null ? warehouseId.trim() : "";
        boolean createToken = raw.isEmpty() || "new".equalsIgnoreCase(raw) || "_".equals(raw);
        boolean exists = !createToken && warehouseRepository.findById(raw).isPresent();
        final String id;
        if (exists) {
            id = raw;
        } else {
            id = warehouseSupplierIdService.resolveWarehouseIdForCreate(createToken ? null : raw);
        }
        Warehouse warehouse = exists
                ? warehouseRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(WAREHOUSE))
                : new Warehouse();
        boolean creating = warehouse.getWarehouseId() == null || warehouse.getWarehouseId().isBlank();
        List<Long> previousManagers = warehouseManagerRepository.listByWarehouseId(id).stream()
                .map(WarehouseManager::getUserId)
                .toList();
        warehouse.setWarehouseId(id);
        warehouse.setWarehouseName(warehouseName.trim());
        // 地址由运营填写（AddressPicker）；禁止种子写死城市
        warehouse.setAddress(address == null || address.isBlank() ? null : address.trim());
        String st = status == null || status.isBlank() ? "ACTIVE" : status.trim().toUpperCase();
        if (!"ACTIVE".equals(st) && !"INACTIVE".equals(st)) {
            throw badRequest("status must be ACTIVE or INACTIVE");
        }
        warehouse.setStatus(st);
        List<Long> nextManagers = managerUserIds == null ? null : normalizeManagerIds(managerUserIds);
        if (nextManagers != null) {
            // CB-070：只校验**本次新增**的人。重复保存同一人（改名称/地址）不该被
            // 「账号后来被停用」误伤；移除负责人是撤权、不是授权，同样不校验。
            boolean sawCandidate = false;
            for (Long next : nextManagers) {
                if (!previousManagers.contains(next)) {
                    validateWarehouseManagerCandidate(id, next);
                    sawCandidate = true;
                }
            }
            if (sawCandidate && warehouseMerchantIdsOf(id).isEmpty()) {
                log.info("分仓 {} 尚无柜机，负责人「同商户」判据本次跳过（建档期放行）", id);
            }
            // 主责人派生列：列表第一位。权限判据一律读 warehouse_manager，不读这一列。
            warehouse.setManagerUserId(nextManagers.isEmpty() ? null : nextManagers.get(0));
        }
        String previousOwnership = ownershipAuditValue(warehouse);
        applyOwnershipConfig(warehouse, operationMode, merchantId, lineLeaderUserId);
        if (creating || warehouse.getCreatedAt() == null) {
            warehouse.setCreatedAt(Instant.now());
        }
        warehouseRepository.save(warehouse);
        if (!creating) {
            // updateById 跳 null：地址/主责人/V658 归属三列清空必须显式清列，
            // 否则界面显示已清空、库里旧归属仍在，盘亏责任方继续按旧值判定。
            var clear = com.baomidou.mybatisplus.core.toolkit.Wrappers.<Warehouse>lambdaUpdate()
                    .eq(Warehouse::getWarehouseId, id);
            boolean needClear = false;
            if (warehouse.getAddress() == null) { clear.set(Warehouse::getAddress, null); needClear = true; }
            if (nextManagers != null && nextManagers.isEmpty()) {
                clear.set(Warehouse::getManagerUserId, null); needClear = true;
            }
            if (warehouse.getOperationMode() == null) {
                clear.set(Warehouse::getOperationMode, null); needClear = true;
            }
            if (warehouse.getMerchantId() == null) {
                clear.set(Warehouse::getMerchantId, null); needClear = true;
            }
            if (warehouse.getLineLeaderUserId() == null) {
                clear.set(Warehouse::getLineLeaderUserId, null); needClear = true;
            }
            if (needClear) {
                warehouseRepository.update(null, clear);
            }
        }
        String nextOwnership = ownershipAuditValue(warehouse);
        if (!nextOwnership.equals(previousOwnership)) {
            // 经营模式决定盘亏谁承担，变更必须留痕（同负责人变更口径）
            auditService.appendLog(
                    operatorId,
                    "WAREHOUSE_OWNERSHIP",
                    AUDIT_TARGET_WAREHOUSE,
                    id,
                    "ownership=" + previousOwnership + "->" + nextOwnership);
        }
        // 负责人集合落库必须在 warehouse 保存之后（warehouse_manager.warehouse_id 有外键）
        if (nextManagers != null && !nextManagers.equals(previousManagers)) {
            syncManagers(id, nextManagers);
            // 前后值只在**真的变人**时记（含清空）：形态沿用 CB-021 的 `col=old->new`，
            // 值里带编号是为了可还原，括号里的人名是给人看的——🔴 必须是掩码手机号，
            // 因为审计页把 detail 原样吐给 ops:audit:list 持有者，读侧只掩码操作人手机、不再洗 detail。
            auditService.appendLog(
                    operatorId,
                    AUDIT_ACTION_MANAGER,
                    AUDIT_TARGET_WAREHOUSE,
                    id,
                    "manager_user_id=" + managerAuditValue(previousManagers)
                            + "->" + managerAuditValue(nextManagers));
        }
        return toWarehouseDto(warehouse);
    }

    /** 去空、去零、去重并保序（顺序决定主责人，故用 LinkedHashSet 不用 Set）。 */
    private static List<Long> normalizeManagerIds(List<Long> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<Long> uniq = new LinkedHashSet<>();
        for (Long v : raw) {
            if (v != null && v > 0L) {
                uniq.add(v);
            }
        }
        return List.copyOf(uniq);
    }

    /**
     * V658 经营模式/归属配置应用与校验（盘亏责任方自动判定判据，写错=损失转嫁错方）：
     * 三入参各自 null=不改；最终组合必须自洽——DIRECT 须有线长且无商户，
     * NON_DIRECT 须有商户且无线长，未配置三列皆空。只校验本次新绑定的线长/商户
     * 存在性（重复保存已绑值不被账号后停用误伤，同负责人 CB-070 口径）。
     */
    private void applyOwnershipConfig(Warehouse warehouse, String operationMode,
                                      String merchantId, Long lineLeaderUserId) {
        String mode = operationMode == null ? warehouse.getOperationMode()
                : operationMode.isBlank() ? null : operationMode.trim().toUpperCase(java.util.Locale.ROOT);
        if (mode != null && !"DIRECT".equals(mode) && !"NON_DIRECT".equals(mode)) {
            throw badRequest("经营模式只支持 DIRECT（直营）/ NON_DIRECT（非自营）: " + operationMode);
        }
        String merchant = merchantId == null ? warehouse.getMerchantId()
                : merchantId.isBlank() ? null : merchantId.trim();
        Long leader = lineLeaderUserId == null ? warehouse.getLineLeaderUserId()
                : lineLeaderUserId <= 0L ? null : lineLeaderUserId;
        if ("DIRECT".equals(mode)) {
            if (leader == null) {
                throw badRequest("直营仓必须绑定线长（盘亏由线长承担），请在仓库编辑里选择线长");
            }
            if (merchant != null) {
                throw badRequest("直营仓不应绑定归属商户，请清空商户后再保存");
            }
            if (!leader.equals(warehouse.getLineLeaderUserId())) {
                UserInfo candidate = userInfoRepository.selectById(leader);
                if (candidate == null) {
                    throw badRequest("线长用户编号 " + leader + " 不存在，请到「运营账号管理」核对后重选");
                }
                if (candidate.getStatus() != null && !"ACTIVE".equalsIgnoreCase(candidate.getStatus())) {
                    throw badRequest("线长「" + describeManagerUser(leader) + "」账号已停用，请先启用或改指他人");
                }
            }
        } else if ("NON_DIRECT".equals(mode)) {
            if (merchant == null) {
                throw badRequest("非自营仓必须绑定归属商户（盘亏由商户承担），请填写商户编号");
            }
            if (leader != null) {
                throw badRequest("非自营仓不应绑定线长，请清空线长后再保存");
            }
            if (!merchant.equals(warehouse.getMerchantId()) && merchantRepository != null
                    && merchantRepository.findById(merchant).isEmpty()) {
                throw badRequest("归属商户编号 " + merchant + " 不存在，请到「商户管理」核对后重填");
            }
        } else if (merchant != null || leader != null) {
            throw badRequest("未配置经营模式时不能单独绑定商户/线长，请先选择直营或非自营");
        }
        warehouse.setOperationMode(mode);
        warehouse.setMerchantId(merchant);
        warehouse.setLineLeaderUserId(leader);
    }

    /** 经营模式审计值形态：{@code DIRECT/leader=42} / {@code NON_DIRECT/merchant=M1} / {@code UNCONFIGURED}。 */
    private static String ownershipAuditValue(Warehouse warehouse) {
        if (warehouse.getOperationMode() == null) {
            return "UNCONFIGURED";
        }
        return warehouse.getOperationMode()
                + "/merchant=" + warehouse.getMerchantId()
                + "/leader=" + warehouse.getLineLeaderUserId();
    }

    /**
     * 整表重写该仓负责人。
     *
     * <p>为什么整表重写而不是差量增删：顺序即主责人，差量无法表达「把第二位提为主责人」。
     * 同一事务内批量重写行数极小（1~3 行），代价可忽略。</p>
     */
    private void syncManagers(String warehouseId, List<Long> managerUserIds) {
        warehouseManagerRepository.deleteByWarehouseId(warehouseId);
        Instant boundAt = Instant.now();
        for (Long userId : managerUserIds) {
            WarehouseManager row = new WarehouseManager();
            row.setWarehouseId(warehouseId);
            row.setUserId(userId);
            row.setCreatedAt(boundAt);
            warehouseManagerRepository.insert(row);
        }
    }

    /** 审计值形态：{@code []}（无人）或 {@code [42(张三 138****6077),43(...)]}。 */
    private String managerAuditValue(List<Long> managerUserIds) {
        if (managerUserIds == null || managerUserIds.isEmpty()) {
            return "[]";
        }
        return "[" + managerUserIds.stream()
                .map(uid -> uid + "(" + describeManagerUser(uid) + ")")
                .collect(Collectors.joining(",")) + "]";
    }

    private WarehouseMovementDto toMovementDto(WarehouseMovement movement) {
        return new WarehouseMovementDto(
                movement.getMovementId(),
                movement.getWarehouseId(),
                movement.getSkuId(),
                movement.getBatchNo(),
                movement.getBinId(),
                movement.getMovementType(),
                movement.getDeltaQty(),
                movement.getRefType(),
                movement.getRefId(),
                movement.getOperatorId(),
                movement.getCreatedAt()
        );
    }

    private static ResponseStatusException notFound(String what) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, what + " not found");
    }

    private static int addExactQuantity(int current, int delta) {
        try {
            return Math.addExact(current, delta);
        } catch (ArithmeticException e) {
            throw badRequest("库存数量超出有效范围");
        }
    }

    private static ResponseStatusException badRequest(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    private static Long parseLongOrNull(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
