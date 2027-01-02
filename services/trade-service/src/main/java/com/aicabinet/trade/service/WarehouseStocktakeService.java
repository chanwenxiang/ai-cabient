package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.constants.StocktakeDiffReason;
import com.aicabinet.common.constants.WriteOffReasonCategory;
import com.aicabinet.common.dto.AdjustStocktakeRequest;
import com.aicabinet.common.dto.CreateStocktakeRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.StocktakeDto;
import com.aicabinet.common.dto.StocktakeLineDto;
import com.aicabinet.common.dto.UpdateStocktakeLineRequest;
import com.aicabinet.common.dto.WarehouseBinDto;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseInventory;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseBinStock;
import com.aicabinet.trade.domain.WarehouseStocktake;
import com.aicabinet.trade.domain.WarehouseStocktakeLine;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseBinMapper;
import com.aicabinet.trade.mapper.WarehouseBinStockMapper;
import com.aicabinet.trade.mapper.WarehouseInventoryMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeLineMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeMapper;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 整仓盘点流程：新建盘点单（明盘/盲盘）→ 录入实盘 → 完成 → 复盘调整 → 差异落库。
 */
@Service
public class WarehouseStocktakeService {
    private static final String PERM_OPS_WAREHOUSE_EDIT = "ops:warehouse:edit";
    private static final String PERM_OPS_WAREHOUSE_LIST = "ops:warehouse:list";
    /** L-07：审批收件箱/默认审批节点权限码（ApprovalController 与入库审批同口径）。 */
    private static final String PERM_OPS_APPROVAL_LIST = "ops:approval:list";
    /** V636 仓库盘点差异审批类型：差异金额 ≤¥500 带金额发起小额自过，>¥500 经理审核。 */
    public static final String BIZ_STOCKTAKE_DIFF = "WAREHOUSE_STOCKTAKE_DIFF";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String ADJUSTED = "ADJUSTED";
    /** 外部82条 3-2 盘亏责任方（用户口径）：直营线长承担 / 非自营商户承担。 */
    static final String PARTY_LINE_LEADER = "LINE_LEADER";
    static final String PARTY_MERCHANT = "MERCHANT";
    static final String PARTY_UNDETERMINED = "UNDETERMINED";
    private static final String MATCHED = "MATCHED";
    /** 单号日期口径 = 北京时间自然日（铁律 72：日期语义用 LocalDate.now(zone)，不用 Instant.now(zone)）。 */
    private static final java.time.ZoneId BIZ_ZONE = java.time.ZoneId.of("Asia/Shanghai");
    private static final java.time.format.DateTimeFormatter BIZ_DAY =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");

    private final PermissionService permissionService;
    private final WarehouseStocktakeMapper stocktakeRepository;
    private final WarehouseStocktakeLineMapper lineRepository;
    private final WarehouseMapper warehouseRepository;
    private final WarehouseInventoryMapper inventoryRepository;
    private final WarehouseBinMapper binRepository;
    private final WarehouseBinStockMapper binStockRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final WarehouseService warehouseService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final DistributedLockService distributedLockService;
    private final InventoryWriteOffMapper writeOffRepository;
    private final WarehouseStocktakeService self;

    public WarehouseStocktakeService(PermissionService permissionService,
                                     WarehouseStocktakeMapper stocktakeRepository,
                                     WarehouseStocktakeLineMapper lineRepository,
                                     WarehouseMapper warehouseRepository,
                                     WarehouseInventoryMapper inventoryRepository,
                                     WarehouseBinMapper binRepository,
                                     WarehouseBinStockMapper binStockRepository,
                                     SkuCatalogMapper skuCatalogRepository,
                                     WarehouseService warehouseService,
                                     ApprovalWorkflowService approvalWorkflowService,
                                     DistributedLockService distributedLockService,
                                     InventoryWriteOffMapper writeOffRepository,
                                     @Lazy WarehouseStocktakeService self) {
        this.permissionService = permissionService;
        this.stocktakeRepository = stocktakeRepository;
        this.lineRepository = lineRepository;
        this.warehouseRepository = warehouseRepository;
        this.inventoryRepository = inventoryRepository;
        this.binRepository = binRepository;
        this.binStockRepository = binStockRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.warehouseService = warehouseService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.distributedLockService = distributedLockService;
        this.writeOffRepository = writeOffRepository;
        this.self = self;
    }

    /**
     * 建单入口。单号为 {@code PDyyyyMMdd-NNN}（按自然日重置），必须**串行分配**才唯一；
     * 锁要罩住**整个事务**（提交后另一个建单才读得到已落库的号），所以本方法不标
     * {@code @Transactional}，真正落库走 {@link #createLocked}（经 {@code self} 代理，事务边界在锁内）。
     */
    public StocktakeDto create(Long operatorId, CreateStocktakeRequest request) {
        LocalDate day = LocalDate.now(BIZ_ZONE);
        String lockKey = stocktakeNoLockKey(day);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw conflict("盘点单号分配繁忙，请稍后重试");
        }
        try {
            return self.createLocked(operatorId, request, day);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    static String stocktakeNoLockKey(LocalDate day) {
        return "warehouse:stocktake:no:" + day.format(BIZ_DAY);
    }

    @Transactional
    public StocktakeDto createLocked(Long operatorId, CreateStocktakeRequest request, LocalDate day) {
        String wh = required(request.warehouseId(), "warehouseId").trim();
        authorize(operatorId, PERM_OPS_WAREHOUSE_EDIT, wh);
        var warehouse = warehouseRepository.findById(wh).orElseThrow(() -> notFound("warehouse"));
        if (!"ACTIVE".equalsIgnoreCase(warehouse.getStatus())) {
            throw conflict("warehouse is not active, cannot start stocktake: " + wh);
        }
        if (stocktakeRepository.existsActiveByWarehouseId(wh)) {
            throw conflict("该仓库已有未完盘点单，请先完成或取消后再新建");
        }
        String mode = request.mode() == null || request.mode().isBlank()
                ? "OPEN" : request.mode().trim().toUpperCase();
        if (!"OPEN".equals(mode) && !"BLIND".equals(mode)) {
            throw badRequest("mode must be OPEN or BLIND");
        }
        boolean blind = "BLIND".equals(mode);
        List<WarehouseInventory> inventories =
                inventoryRepository.findByWarehouseIdOrderByExpiryDateAsc(wh);
        // 低危：零库存仓允许建单——账面为 0 但现场有货（盘盈）此前被禁建单堵死，
        // 无任何入口把账外实物盘入。空单经 addSurplusLine 补盘盈行；无明细时
        // complete 仍拒绝提交，不会落半成品空单过账。
        WarehouseStocktake st = new WarehouseStocktake();
        st.setStocktakeNo(nextStocktakeNo(day));
        st.setWarehouseId(wh);
        st.setMode(blind ? "BLIND" : "OPEN");
        st.setStatus(CabinetConstants.PROMOTION_STATUS_DRAFT);
        st.setOperatorId(operatorId);
        st.setNotes(trimToNull(request.notes()));
        st.setCreatedAt(Instant.now());
        st = stocktakeRepository.save(st);

        int bookTotal = 0;
        int countedTotal = 0;
        for (WarehouseInventory inv : inventories) {
            if (inv.getQuantity() <= 0) {
                continue;
            }
            List<WarehouseBinStock> binRows = binStockRepository
                    .findByWarehouseIdAndSkuIdAndBatchNo(wh, inv.getSkuId(), inv.getBatchNo());
            int binTotal = 0;
            for (WarehouseBinStock binRow : binRows) {
                WarehouseStocktakeLine line = newStocktakeLine(st, inv, binRow.getBinId(), binRow.getQuantity());
                lineRepository.save(line);
                bookTotal += line.getBookQty();
                if (line.getCountedQty() != null) countedTotal += line.getCountedQty();
                binTotal += binRow.getQuantity();
            }
            int unallocated = inv.getQuantity() - binTotal;
            if (unallocated < 0) {
                throw conflict("货位库存合计超过总仓库存，请先核对货位账");
            }
            if (unallocated > 0 || binRows.isEmpty()) {
                WarehouseStocktakeLine line = newStocktakeLine(st, inv, null, unallocated);
                lineRepository.save(line);
                bookTotal += line.getBookQty();
                if (line.getCountedQty() != null) countedTotal += line.getCountedQty();
            }
        }
        st.setBookQty(bookTotal);
        st.setCountedQty(countedTotal);
        stocktakeRepository.save(st);
        return toDto(st);
    }

    private WarehouseStocktakeLine newStocktakeLine(WarehouseStocktake st, WarehouseInventory inv,
                                                    Long binId, int qty) {
        WarehouseStocktakeLine line = new WarehouseStocktakeLine();
        line.setStocktakeId(st.getStocktakeId());
        line.setBinId(binId);
        line.setSkuId(inv.getSkuId());
        line.setBatchNo(inv.getBatchNo());
        line.setProductionDate(inv.getProductionDate());
        line.setExpiryDate(inv.getExpiryDate());
        line.setBookQty(qty);
        line.setCountedQty("BLIND".equals(st.getMode()) ? null : qty);
        line.setDiffQty(0);
        line.setStatus("PENDING");
        return line;
    }

    @Transactional(readOnly = true)
    public List<StocktakeDto> list(Long operatorId, String status) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_LIST);
        return self.listPage(operatorId, status, null, 0, 500).items();
    }

    @Transactional(readOnly = true)
    public PageResult<StocktakeDto> listPage(
            Long operatorId, String status, String warehouseId, int page, int size) {
        return listPage(operatorId, status, warehouseId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<StocktakeDto> listPage(
            Long operatorId, String status, String warehouseId, String keyword, int page, int size) {
        authorize(operatorId, PERM_OPS_WAREHOUSE_LIST,
                warehouseId == null || warehouseId.isBlank() ? null : warehouseId.trim());
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        // 空白仓 = 范围内全部仓下推；指名仓已在 authorize 过范围。
        java.util.Collection<String> scope = warehouseId == null || warehouseId.isBlank()
                ? warehouseService.pushdownWarehouseIds(operatorId) : null;
        var result = stocktakeRepository.searchPage(status, warehouseId, scope, keyword, p, s);
        List<StocktakeDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public StocktakeDto get(Long operatorId, Long stocktakeId) {
        WarehouseStocktake st = requireStocktake(stocktakeId);
        authorize(operatorId, PERM_OPS_WAREHOUSE_LIST, st.getWarehouseId());
        return toDto(st);
    }

    /** 商户侧归属校验：非本人负责分仓的盘点单一律 404/403（V349 商户小程序入口）。 */
    @Transactional(readOnly = true)
    public String requireManagedWarehouseId(Long operatorId, Long stocktakeId) {
        WarehouseStocktake st = requireStocktake(stocktakeId);
        warehouseService.requireWarehouseManagedBy(st.getWarehouseId(), operatorId);
        return st.getWarehouseId();
    }

    /**
     * 商户盘盈加行可选货位：只列本人负责分仓的启用货位（盘点单归属校验同
     * {@link #requireManagedWarehouseId}，fail-closed）。空仓建单后盘盈行必须选货位。
     */
    @Transactional(readOnly = true)
    public List<WarehouseBinDto> listActiveBins(Long operatorId, Long stocktakeId) {
        String wh = requireManagedWarehouseId(operatorId, stocktakeId);
        Warehouse warehouse = warehouseRepository.findById(wh).orElse(null);
        String warehouseName = warehouse == null ? wh : warehouse.getWarehouseName();
        return binRepository.findByWarehouseIdOrderByBinCodeAsc(wh).stream()
                .filter(b -> b.getStatus() == null || "ACTIVE".equalsIgnoreCase(b.getStatus()))
                .map(b -> new WarehouseBinDto(b.getBinId(), b.getWarehouseId(), warehouseName,
                        b.getBinCode(), b.getBinName(), b.getStatus(), b.getCreatedAt()))
                .toList();
    }

    @Transactional
    public StocktakeLineDto updateLine(Long operatorId, Long stocktakeId, Long lineId,
                                       UpdateStocktakeLineRequest request) {
        return runWithStocktakeLock(stocktakeId,
                () -> doUpdateLine(operatorId, stocktakeId, lineId, request));
    }

    private StocktakeLineDto doUpdateLine(Long operatorId, Long stocktakeId, Long lineId, UpdateStocktakeLineRequest request) {
        WarehouseStocktake st = requireStocktakeForUpdate(stocktakeId);
        authorize(operatorId, PERM_OPS_WAREHOUSE_EDIT, st.getWarehouseId());
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus()) && !STATUS_IN_PROGRESS.equals(st.getStatus())) {
            throw conflict("stocktake not editable");
        }
        WarehouseStocktakeLine line = lineRepository.findById(lineId)
                .orElseThrow(() -> notFound("stocktake line"));
        if (!line.getStocktakeId().equals(stocktakeId)) {
            throw badRequest("line does not belong to stocktake");
        }
        // countedQty=null = 显式清空已保存实盘（回到未录入）：diff 归 0、状态回 PENDING、
        // 原因清空；备注仍按本次传入保存（只改备注也要落库）。未录完 complete 拒绝。
        Integer counted = request.countedQty();
        if (counted != null && counted < 0) {
            throw badRequest("countedQty must be >= 0");
        }
        line.setCountedQty(counted);
        line.setDiffQty(counted == null ? 0 : counted - line.getBookQty());
        line.setStatus(counted == null ? "PENDING" : line.getDiffQty() == 0 ? MATCHED : "DIFF");
        line.setNotes(trimToNull(request.notes()));
        // 🔴 V312：录入时即落分类，并**在此处**校验方向一致性 ——
        //   这是最早的拦截点（录入时就能发现填反），比等到过账时再拦友好得多。
        //   方向填反时统计会把「货多了」算成「货少了」，报表上很难发现。
        // 盲盘未完成时不收差异原因：方向校验的成败本身就是账面 oracle
        // （试填盘亏类/盘盈类看是否报错即可反推账面在实盘哪一侧）。
        // 完成揭示后再过账，盘亏原因走 lossDiffReason 补录。
        String diffReason = counted == null || blindHidden(st) ? null : trimToNull(request.diffReason());
        if (counted != null && !blindHidden(st)
                && !StocktakeDiffReason.matchesDirection(line.getDiffQty(), diffReason)) {
            // MA-517：diff=0 时不得在文案里回显「盘盈/盘亏」与具体差值——盲盘下会泄露账面=实盘，
            // 且 0 被说成「盘盈」本身就是错的。
            String hint = line.getDiffQty() == 0
                    ? "无差异的行不应填写差异原因"
                    : "diffQty=" + line.getDiffQty() + " 表示"
                            + (line.getDiffQty() < 0 ? "盘亏" : "盘盈") + "，但分类是 " + diffReason;
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "盘点差异原因与差异方向不匹配（" + hint + "）");
        }
        line.setDiffReason(diffReason);
        // 显式全字段落库（含 null）：updateById 忽略 null，清空实盘/备注/原因会残留旧值。
        lineRepository.updateLineFields(line.getLineId(), line.getCountedQty(), line.getDiffQty(),
                line.getStatus(), line.getNotes(), line.getDiffReason());

        if (CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus())) {
            st.setStatus(STATUS_IN_PROGRESS);
            st.setStartedAt(Instant.now());
        }
        refreshTotals(st);
        stocktakeRepository.save(st);
        return toLineDto(line, blindHidden(st));
    }

    /** 盘盈加行请求：账外实物（账面无此 SKU/批次/货位行）录入。 */
    public record SurplusLineRequest(String skuId, String batchNo, Long binId,
                                     Integer countedQty, LocalDate productionDate,
                                     LocalDate expiryDate, String diffReason, String notes) {}

    /**
     * 低危盘盈加行：此前盘点行只由建单时账面批次生成，账面 0/无此批次的现场
     * 实物无处录入，零库存仓更被禁建单。现允许在 DRAFT/IN_PROGRESS 单上补
     * 盘盈行（bookQty=该货位批次现账面，通常 0；counted 须大于账面），过账走
     * 既有 adjust 审批/入仓链。批次号与到期日必填（食品安全追溯，不伪造效期）。
     */
    @Transactional
    public StocktakeLineDto addSurplusLine(Long operatorId, Long stocktakeId,
                                           SurplusLineRequest request) {
        return runWithStocktakeLock(stocktakeId,
                () -> doAddSurplusLine(operatorId, stocktakeId, request));
    }

    private StocktakeLineDto doAddSurplusLine(Long operatorId, Long stocktakeId,
                                              SurplusLineRequest request) {
        WarehouseStocktake st = requireStocktakeForUpdate(stocktakeId);
        authorize(operatorId, PERM_OPS_WAREHOUSE_EDIT, st.getWarehouseId());
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus())
                && !STATUS_IN_PROGRESS.equals(st.getStatus())) {
            throw conflict("stocktake not editable");
        }
        if (request == null || request.skuId() == null || request.skuId().isBlank()
                || request.batchNo() == null || request.batchNo().isBlank()
                || request.binId() == null || request.countedQty() == null
                || request.expiryDate() == null) {
            throw badRequest("盘盈行须填写商品、批次号、货位、实盘数量与到期日期");
        }
        if (request.expiryDate().isBefore(LocalDate.now(BIZ_ZONE))
                || (request.productionDate() != null
                && request.productionDate().isAfter(request.expiryDate()))) {
            throw badRequest("盘盈行到期日期不得早于今日，生产日期不得晚于到期日期");
        }
        String skuId = request.skuId().trim();
        String batchNo = request.batchNo().trim();
        if (skuCatalogRepository.findById(skuId).isEmpty()) {
            throw badRequest("商品不存在：" + skuId);
        }
        WarehouseBin bin = binRepository.findById(request.binId())
                .orElseThrow(() -> badRequest("货位不存在"));
        if (!st.getWarehouseId().equals(bin.getWarehouseId())
                || !"ACTIVE".equalsIgnoreCase(bin.getStatus())) {
            throw badRequest("货位不属于当前仓库或已停用");
        }
        boolean duplicate = lineRepository.findByStocktakeIdOrderByLineIdAsc(stocktakeId).stream()
                .anyMatch(line -> skuId.equals(line.getSkuId())
                        && batchNo.equals(line.getBatchNo())
                        && request.binId().equals(line.getBinId()));
        if (duplicate) {
            throw conflict("该商品批次货位已有盘点行，请直接录入该行实盘数");
        }
        int bookQty = binStockRepository
                .findByWarehouseIdAndSkuIdAndBatchNo(st.getWarehouseId(), skuId, batchNo)
                .stream()
                .filter(row -> request.binId().equals(row.getBinId()))
                .mapToInt(WarehouseBinStock::getQuantity)
                .sum();
        int counted = request.countedQty();
        if (counted <= bookQty) {
            throw badRequest("盘盈行实盘数量须大于账面数量（账面 " + bookQty + "）");
        }
        String diffReason = blindHidden(st) ? null : trimToNull(request.diffReason());
        if (!blindHidden(st)
                && !StocktakeDiffReason.matchesDirection(counted - bookQty, diffReason)) {
            throw badRequest("盘盈行须填写盘盈类差异原因");
        }
        WarehouseStocktakeLine line = new WarehouseStocktakeLine();
        line.setStocktakeId(stocktakeId);
        line.setBinId(request.binId());
        line.setSkuId(skuId);
        line.setBatchNo(batchNo);
        line.setProductionDate(request.productionDate());
        line.setExpiryDate(request.expiryDate());
        line.setBookQty(bookQty);
        line.setCountedQty(counted);
        line.setDiffQty(counted - bookQty);
        line.setStatus("DIFF");
        line.setDiffReason(diffReason);
        line.setNotes(trimToNull(request.notes()));
        lineRepository.save(line);
        if (CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus())) {
            st.setStatus(STATUS_IN_PROGRESS);
            st.setStartedAt(Instant.now());
        }
        refreshTotals(st);
        stocktakeRepository.save(st);
        return toLineDto(line, blindHidden(st));
    }

    @Transactional
    public StocktakeDto complete(Long operatorId, Long stocktakeId) {
        return runWithStocktakeLock(stocktakeId, () -> doComplete(operatorId, stocktakeId));
    }

    private StocktakeDto doComplete(Long operatorId, Long stocktakeId) {
        WarehouseStocktake st = requireStocktakeForUpdate(stocktakeId);
        authorize(operatorId, PERM_OPS_WAREHOUSE_EDIT, st.getWarehouseId());
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus()) && !STATUS_IN_PROGRESS.equals(st.getStatus())) {
            throw conflict("当前盘点单状态不能提交待复核，请刷新后确认单据状态");
        }
        List<WarehouseStocktakeLine> lines =
                lineRepository.findByStocktakeIdOrderByLineIdAsc(stocktakeId);
        if (lines.isEmpty()) {
            throw badRequest("该盘点单没有盘点明细，不能提交；"
                    + "现场有账外实物请先添加盘盈行，无实物请取消本单");
        }
        for (WarehouseStocktakeLine line : lines) {
            if (line.getCountedQty() == null) {
                throw badRequest("还有明细未录入实盘数，不能提交待复核："
                        + line.getSkuId() + " / 批次 " + line.getBatchNo());
            }
            line.setDiffQty(line.getCountedQty() - line.getBookQty());
            line.setStatus(line.getDiffQty() == 0 ? MATCHED : "DIFF");
            lineRepository.save(line);
        }
        st.setStatus("COMPLETED");
        st.setCompletedAt(Instant.now());
        // P1-29（V549）：记下录入完成人，供过账时校验「不能自己审自己」。
        st.setCompletedBy(operatorId);
        refreshTotals(st);
        stocktakeRepository.save(st);
        return toDto(st);
    }

    /**
     * P1-29（2026-12-05）：合并动作已**下线**——「完成」与「过账」由同一账号在一次请求里走完，
     * 等于自审自批，且失败时整事务回滚会让用户以为「完成也没生效」，成因不透明。
     *
     * <p>现在只保留签名给旧客户端一个可解释的 410 Gone（M-22：动作已永久下线，
     * 不是权限不足，403 会误导客户端去查授权；附正确操作路径）：
     * 先「完成盘点」→ 再「复盘调整」过账（V636：差异 ≤¥500 小额自过，
     * >¥500 先走经理审批、批准后再过账，见 {@link #doAdjust}）。
     */
    @Transactional
    public StocktakeDto completeAndAdjust(Long operatorId, Long stocktakeId) {
        throw new ResponseStatusException(HttpStatus.GONE,
                "「完成并过账」已下线：盘点差异直接改库存且不可逆——"
                        + "请先「完成盘点」，再执行「复盘调整」过账（大额差异须先经经理审批）");
    }

    @Transactional
    public StocktakeDto adjust(Long operatorId, Long stocktakeId, AdjustStocktakeRequest request) {
        return runWithStocktakeLock(stocktakeId, () -> doAdjust(operatorId, stocktakeId, request));
    }

    private StocktakeDto doAdjust(Long operatorId, Long stocktakeId, AdjustStocktakeRequest request) {
        WarehouseStocktake st = requireStocktakeForUpdate(stocktakeId);
        authorize(operatorId, PERM_OPS_WAREHOUSE_EDIT, st.getWarehouseId());
        if (!"COMPLETED".equals(st.getStatus())) {
            throw conflict("stocktake must be completed before adjusting");
        }
        Set<Long> selected = request != null && request.lineIds() != null && !request.lineIds().isEmpty()
                ? new HashSet<>(request.lineIds())
                : null;
        List<WarehouseStocktakeLine> lines = lineRepository.findByStocktakeIdOrderByLineIdAsc(stocktakeId);
        List<WarehouseStocktakeLine> toAdjust = lines.stream()
                .filter(line -> line.getCountedQty() != null && line.getDiffQty() != 0
                        && !ADJUSTED.equals(line.getStatus())
                        && (selected == null || selected.contains(line.getLineId())))
                .toList();
        // 🔴 V636（太严放宽，替代 P1-29 无条件第二人过账）：差异按整单未过账差异
        //   总成本以 WAREHOUSE_STOCKTAKE_DIFF 带金额发起审批——≤¥500 引擎小额自过
        //   （录入人本人亦可过账，审计留痕），>¥500 经理审核（禁自审，申请人为录入
        //   完成人），未批准前本次过账整单拒绝且库存不动，批准后再次调用本方法过账。
        //   金额按整单未过账差异计而非本次勾选行，防分批勾选拆单绕大额审批；审批
        //   实例以 stocktakeId 为 bizId，批准后分批过账共用同一次批准。
        //   先预校验本次行可过账（方向/货位），再发起审批，避免为不可过账单建待办。
        // 外部82条 3-2 + V658：盘亏过账强制原因+责任方口径（审批发起前 fail-closed，
        // 不为不可过账单建待办）。仓库已配置经营模式时自动判定（直营→线长 /
        // 非自营→商户），运营申报与自动判定冲突即 400（防转嫁）；未配置仓认
        // 显式申报（LINE_LEADER/MERCHANT），未申报记 UNDETERMINED 待判定——
        // 不按仓库名/负责人等弱信号猜测谁承担损失。
        Warehouse lossWarehouse = warehouseRepository.findById(st.getWarehouseId()).orElse(null);
        String lossResponsibleParty = resolveLossResponsibleParty(lossWarehouse,
                request == null ? null : request.lossResponsibleParty());
        String declaredLossReason = request == null ? null : trimToNull(request.lossDiffReason());
        if (declaredLossReason != null
                && !StocktakeDiffReason.matchesDirection(-1, declaredLossReason)) {
            throw badRequest("盘亏差异原因分类不合法: " + declaredLossReason);
        }
        for (WarehouseStocktakeLine line : toAdjust) {
            if (line.getDiffQty() < 0
                    && (line.getDiffReason() == null || line.getDiffReason().isBlank())) {
                if (declaredLossReason == null) {
                    throw badRequest("盘亏行 " + line.getLineId()
                            + " 未填写差异原因，补录原因后才能过账");
                }
                // 存量已完成单行不可再编辑：过账请求补录原因落到行上再过账。
                line.setDiffReason(declaredLossReason);
            }
            if (!StocktakeDiffReason.matchesDirection(line.getDiffQty(), line.getDiffReason())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "盘点差异原因与差异方向不匹配（行" + line.getLineId()
                                + " diffQty=" + line.getDiffQty()
                                + " 表示" + (line.getDiffQty() < 0 ? "盘亏" : "盘盈")
                                + "，但分类是 " + line.getDiffReason() + "）");
            }
            if (line.getBinId() == null) {
                throw badRequest("无货位历史库存不能直接过账，请先入库到货位后重新盘点");
            }
        }
        if (!toAdjust.isEmpty()) {
            Long diffAmountCents = stocktakeDiffAmountCents(st.getWarehouseId(), lines);
            Long submitterId = st.getCompletedBy() != null ? st.getCompletedBy() : operatorId;
            String title = "仓库盘点差异审批 " + st.getStocktakeNo() + "（仓库 "
                    + st.getWarehouseId() + "，差异 "
                    + lines.stream().filter(l -> l.getCountedQty() != null && l.getDiffQty() != 0
                            && !ADJUSTED.equals(l.getStatus())).count()
                    + " 行，差异成本 " + (diffAmountCents == null ? "未知" : diffAmountCents + " 分") + "）";
            // fail-closed：审批定义缺失/停用/无节点整单拒绝，不静默无审批过账。
            // 必须独立事务发起：未批准即抛 409 回滚本事务，同事务发起会把刚建的
            // 审批实例/待办一并回滚，成「报已发起却无单可批」的死单（2026-12-25 审查）。
            boolean approved = approvalWorkflowService.startRequiredNewTx(BIZ_STOCKTAKE_DIFF,
                    String.valueOf(stocktakeId), submitterId, title, diffAmountCents);
            if (!approved) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "盘点差异已发起经理审批（差异成本 "
                                + (diffAmountCents == null ? "未知" : diffAmountCents + " 分")
                                + "），批准后请再次执行「复盘调整」过账；审批前库存未变化");
            }
        }
        // 方向/货位已在发起审批前预校验（V312：校验失败不得先改库存），此处直接过账。
        // 第10轮批次1：审批金额按建单快照 diffQty 计，过账必须校验货位当前量仍等于
        // 快照 bookQty（expectedBookQty），不等整笔 409 重走盘点/审批——否则审批后
        // 入库放大实际差异可绕过已批准金额。校验在 adjustStocktake 内与扣加同临界区。
        for (WarehouseStocktakeLine line : toAdjust) {
            // 盘亏成本须在扣减前取（扣后批次剩余成本已分摊变化）
            Long lossCostCents = line.getDiffQty() < 0
                    ? warehouseService.resolveBatchCostCents(st.getWarehouseId(), line.getSkuId(),
                            line.getBatchNo(), -line.getDiffQty())
                    : null;
            warehouseService.adjustStocktake(new WarehouseService.StocktakeAdjustCommand(
                    st.getWarehouseId(),
                    new WarehouseService.LotSpec(line.getSkuId(), line.getBatchNo(),
                            line.getProductionDate(), line.getExpiryDate()),
                    line.getCountedQty(), line.getBinId(), operatorId, st.getStocktakeId(),
                    line.getDiffReason(), line.getBookQty()));
            if (line.getDiffQty() < 0) {
                recordStocktakeLossWriteOff(operatorId, st, line, lossCostCents,
                        lossResponsibleParty, lossWarehouse);
            }
            line.setStatus(ADJUSTED);
            line.setAdjustedAt(Instant.now());
            lineRepository.save(line);
        }
        refreshTotals(st);
        boolean anyDiffLeft = lines.stream().anyMatch(l -> l.getCountedQty() != null
                && l.getDiffQty() != 0 && !ADJUSTED.equals(l.getStatus()));
        if (!anyDiffLeft) {
            st.setStatus(ADJUSTED);
            // P1-29（V549）：这是「第二人痕迹」——谁在什么时刻过的账。
            // 只在本次真把全单过完时写；重复调用（已 ADJUSTED）不覆盖首次真值。
            if (st.getApprovedBy() == null) {
                st.setApprovedBy(operatorId);
                st.setApprovedAt(Instant.now());
            }
        }
        stocktakeRepository.save(st);
        return toDto(st);
    }

    /** 责任方归一：只认 LINE_LEADER/MERCHANT，未申报 UNDETERMINED，其余 400 不静默落库。 */
    static String normalizeLossResponsibleParty(String raw) {
        if (raw == null || raw.isBlank()) {
            return PARTY_UNDETERMINED;
        }
        String party = raw.trim().toUpperCase(Locale.ROOT);
        if (!PARTY_LINE_LEADER.equals(party) && !PARTY_MERCHANT.equals(party)) {
            throw badRequest("盘亏责任方只支持 LINE_LEADER（直营线长）/ MERCHANT（非自营商户）: " + raw);
        }
        return party;
    }

    /** V658 按仓库经营模式自动判定的盘亏责任方；未配置/仓库缺失返回 null（不猜测）。 */
    static String autoLossResponsibleParty(Warehouse warehouse) {
        if (warehouse == null || warehouse.getOperationMode() == null) {
            return null;
        }
        return switch (warehouse.getOperationMode().trim().toUpperCase(Locale.ROOT)) {
            case "DIRECT" -> PARTY_LINE_LEADER;
            case "NON_DIRECT" -> PARTY_MERCHANT;
            default -> null;
        };
    }

    /**
     * 盘亏责任方最终判定：已配置仓以自动判定为准，申报冲突 400（防把损失转嫁另一方，
     * 须先改仓库经营模式配置并留审计）；未配置仓认显式申报，未申报 UNDETERMINED。
     */
    static String resolveLossResponsibleParty(Warehouse warehouse, String declaredRaw) {
        String auto = autoLossResponsibleParty(warehouse);
        if (auto == null) {
            return normalizeLossResponsibleParty(declaredRaw);
        }
        if (declaredRaw != null && !declaredRaw.isBlank()) {
            String declared = normalizeLossResponsibleParty(declaredRaw);
            if (!auto.equals(declared)) {
                throw badRequest("盘亏责任方与仓库经营模式自动判定冲突：该仓为"
                        + (PARTY_LINE_LEADER.equals(auto) ? "直营（线长承担）" : "非自营（商户承担）")
                        + "，申报为 " + declared + "；如经营模式配置有误，请先在仓库编辑里更正");
            }
        }
        return auto;
    }

    /**
     * 仓库盘亏落 write_off 台账（外部82条 3-2）：责任方按用户口径
     * LINE_LEADER（直营线长）/MERCHANT（非自营商户）显式申报，未申报记
     * UNDETERMINED 待判定不进待索赔清单；reasonCategory=SHRINKAGE，
     * diffReason 记入 reason 文本可追溯。同事务落账，行 ADJUSTED 防重复记。
     */
    private void recordStocktakeLossWriteOff(Long operatorId, WarehouseStocktake st,
                                             WarehouseStocktakeLine line, Long lossCostCents,
                                             String responsibleParty, Warehouse warehouse) {
        InventoryWriteOff wo = new InventoryWriteOff();
        wo.setWarehouseId(st.getWarehouseId());
        wo.setBinId(line.getBinId());
        wo.setSkuId(line.getSkuId());
        wo.setBatchNo(line.getBatchNo());
        wo.setQuantity(-line.getDiffQty());
        wo.setReason("仓库盘点盘亏 stocktakeId=" + st.getStocktakeId()
                + " stocktakeNo=" + st.getStocktakeNo()
                + " diffReason=" + line.getDiffReason()
                + " operationMode=" + (warehouse == null ? null : warehouse.getOperationMode())
                + " merchantId=" + (warehouse == null ? null : warehouse.getMerchantId())
                + " lineLeaderUserId=" + (warehouse == null ? null : warehouse.getLineLeaderUserId()));
        wo.setReasonCategory(WriteOffReasonCategory.SHRINKAGE);
        wo.setResponsibleParty(responsibleParty);
        wo.setCostCents(lossCostCents == null ? null
                : (int) Math.min(lossCostCents, Integer.MAX_VALUE));
        // 待索赔台账口径对齐：已申报责任方且索赔额>0 进清单；UNDETERMINED 不进，
        // 但索赔额先按盘亏成本（整数分）落账，认定后无需补金额。成本未知留空不臆造。
        wo.setClaimAmountCents(lossCostCents);
        wo.setOperatorId(operatorId);
        wo.setCreatedAt(Instant.now());
        writeOffRepository.insert(wo);
    }

    /**
     * 整单未过账差异总成本（分）：逐行批次实际成本优先（仓库批次剩余/入库总成本
     * 精确分摊，目录采购价估算兜底），禁止回退售价。任一行成本未知 ⇒ 返回 null
     * （金额未知，引擎按最严走经理审批，绝不小额自过）。
     */
    private Long stocktakeDiffAmountCents(String warehouseId, List<WarehouseStocktakeLine> lines) {
        long total = 0L;
        for (WarehouseStocktakeLine line : lines) {
            if (line.getCountedQty() == null || line.getDiffQty() == 0
                    || ADJUSTED.equals(line.getStatus())) {
                continue;
            }
            Long lineCost = warehouseService.resolveBatchCostCents(
                    warehouseId, line.getSkuId(), line.getBatchNo(), Math.abs(line.getDiffQty()));
            if (lineCost == null) {
                return null;
            }
            total += lineCost;
        }
        return total;
    }

    /**
     * 经理审批盘点差异（审批收件箱/批量审批分发）：只推进审批实例，库存不在此落账；
     * 批准后由过账人再次执行 adjust 过账，驳回则差异不得过账（再次 adjust 会重新发起）。
     */
    @Transactional
    public void reviewDiffApproval(Long operatorId, Long stocktakeId, boolean approve,
                                   String remark, boolean selfReviewConfirmed) {
        WarehouseStocktake st = requireStocktake(stocktakeId);
        authorizeDiffReview(operatorId, st.getWarehouseId());
        if (approve) {
            approvalWorkflowService.completeApproved(operatorId, BIZ_STOCKTAKE_DIFF,
                    String.valueOf(stocktakeId), remark, selfReviewConfirmed);
        } else {
            approvalWorkflowService.completeRejected(operatorId, BIZ_STOCKTAKE_DIFF,
                    String.valueOf(stocktakeId), remark, selfReviewConfirmed);
        }
    }

    @Transactional
    public StocktakeDto cancel(Long operatorId, Long stocktakeId) {
        return runWithStocktakeLock(stocktakeId, () -> doCancel(operatorId, stocktakeId));
    }

    private StocktakeDto doCancel(Long operatorId, Long stocktakeId) {
        WarehouseStocktake st = requireStocktakeForUpdate(stocktakeId);
        authorize(operatorId, PERM_OPS_WAREHOUSE_EDIT, st.getWarehouseId());
        // 未过账前不改库存：录入一行变 IN_PROGRESS 后误建单也应能取消，否则卡死且挡新建。
        if (!CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus())
                && !STATUS_IN_PROGRESS.equals(st.getStatus())) {
            throw conflict("only draft/in-progress stocktake can be cancelled");
        }
        st.setStatus("CANCELLED");
        stocktakeRepository.save(st);
        return toDto(st);
    }

    private void markStocktakeInProgressIfDraft(WarehouseStocktake st) {
        if (CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus())) {
            st.setStatus(STATUS_IN_PROGRESS);
            st.setStartedAt(Instant.now());
        }
    }

    /**
     * 授权：持有 ops 权限放行；否则若为该分仓负责人同样放行——
     * 商户小程序盘点（V349）复用整仓盘点流程的入口。两条路都不通 ⇒ 走标准 403。
     * <p>🔴 仓负责人只对该仓放行：warehouseId 为 null（跨仓列表）时仅 ops 权限可过。
     */
    private void authorize(Long operatorId, String permission, String warehouseId) {
        if (operatorId != null && warehouseId != null && isManagedBy(operatorId, warehouseId)) {
            return;
        }
        permissionService.requirePermission(operatorId, permission);
        // 范围账号持 ops 码也不能跨仓：指名仓须在 pushdown 范围内（null=全局不限）。
        // 此前只判权限码，域受限账号可跨仓读/录/过账任意仓盘点。
        if (warehouseId != null && !warehouseId.isBlank()) {
            java.util.Collection<String> scope = warehouseService.pushdownWarehouseIds(operatorId);
            if (scope != null && !scope.contains(warehouseId.trim())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "warehouse out of scope: " + warehouseId.trim());
            }
        }
    }

    /**
     * L-07：差异审批授权对齐审批收件箱/入库审批口径。此前用只读码
     * {@code ops:warehouse:list} 把关审批动作：指派审批人（默认节点挂
     * {@code ops:approval:list}，收件箱/批量审批入口同码）若无仓库只读码被 403
     * 挡在门外；反之仅有只读码者反而能进审批动作。改为与
     * OpsWarehouseAdminService 入库审批一致的
     * {@code ops:warehouse:edit} 或 {@code ops:approval:list} 任一，
     * 该仓负责人仍可审（商户侧入口），节点指派/禁自审仍由审批引擎复核。
     */
    private void authorizeDiffReview(Long operatorId, String warehouseId) {
        if (operatorId != null && warehouseId != null && isManagedBy(operatorId, warehouseId)) {
            return;
        }
        permissionService.requireAnyPermission(operatorId,
                PERM_OPS_WAREHOUSE_EDIT, PERM_OPS_APPROVAL_LIST);
    }

    /**
     * 🔴 V412：负责人是**集合**，判据走 {@code warehouse_manager}。
     * 原实现读 {@code warehouse.manager_user_id} 单值列 ⇒ 一仓两人时第二位负责人
     * 明明被授权却被挡在盘点门外（与铁律 81 同一类缺陷）。
     */
    private boolean isManagedBy(Long operatorId, String warehouseId) {
        return warehouseService.isManagedBy(operatorId, warehouseId);
    }

    private void refreshTotals(WarehouseStocktake st) {
        List<WarehouseStocktakeLine> lines = lineRepository.findByStocktakeIdOrderByLineIdAsc(st.getStocktakeId());
        int book = 0;
        int counted = 0;
        int diff = 0;
        int diffLines = 0;
        for (WarehouseStocktakeLine line : lines) {
            book += line.getBookQty();
            if (line.getCountedQty() != null) {
                counted += line.getCountedQty();
            }
            if (ADJUSTED.equals(line.getStatus())) {
                continue;
            }
            diff += line.getDiffQty();
            if (line.getDiffQty() != 0) {
                diffLines++;
            }
        }
        st.setBookQty(book);
        st.setCountedQty(counted);
        st.setDiffQty(diff);
        st.setDiffLineCount(diffLines);
    }

    private WarehouseStocktake requireStocktake(Long stocktakeId) {
        return stocktakeRepository.findById(stocktakeId)
                .orElseThrow(() -> notFound("stocktake"));
    }

    private WarehouseStocktake requireStocktakeForUpdate(Long stocktakeId) {
        return stocktakeRepository.findByIdForUpdate(stocktakeId)
                .orElseThrow(() -> notFound("stocktake"));
    }

    static String stocktakeLockKey(Long stocktakeId) {
        return "warehouse:stocktake:" + stocktakeId;
    }

    private <T> T runWithStocktakeLock(Long stocktakeId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(stocktakeLockKey(stocktakeId), 60, 5)) {
            throw conflict("盘点单处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(stocktakeLockKey(stocktakeId));
        }
    }

    /** 盲盘且未完成（DRAFT/IN_PROGRESS）时账面与差异不得下发，录入完成才揭示。 */
    private static boolean blindHidden(WarehouseStocktake st) {
        return "BLIND".equals(st.getMode())
                && (CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus())
                || STATUS_IN_PROGRESS.equals(st.getStatus()));
    }

    private StocktakeDto toDto(WarehouseStocktake st) {
        boolean hidden = blindHidden(st);
        List<StocktakeLineDto> lines = lineRepository.findByStocktakeIdOrderByLineIdAsc(st.getStocktakeId())
                .stream().map(line -> toLineDto(line, hidden)).toList(); 
        Warehouse warehouse = warehouseRepository.findById(st.getWarehouseId()).orElse(null);
        String warehouseName = warehouse == null ? st.getWarehouseId() : warehouse.getWarehouseName();
        String autoParty = autoLossResponsibleParty(warehouse);
        return new StocktakeDto(
                st.getStocktakeId(),
                st.getStocktakeNo(),
                st.getWarehouseId(),
                warehouseName,
                st.getMode(),
                st.getStatus(),
                hidden ? null : st.getBookQty(),
                st.getCountedQty(),
                hidden ? null : st.getDiffQty(),
                hidden ? null : st.getDiffLineCount(), 
                st.getOperatorId(),
                st.getNotes(),
                st.getCreatedAt(),
                st.getStartedAt(),
                st.getCompletedAt(),
                lines,
                warehouse == null ? null : warehouse.getOperationMode(),
                autoParty,
                PARTY_MERCHANT.equals(autoParty) ? warehouse.getMerchantId() : null,
                PARTY_LINE_LEADER.equals(autoParty) ? warehouse.getLineLeaderUserId() : null);
    }

    private StocktakeLineDto toLineDto(WarehouseStocktakeLine line, boolean hidden) {
        String skuName = skuCatalogRepository.findById(line.getSkuId())
                .map(s -> s.getSkuName())
                .orElse(line.getSkuId());
        String binCode = line.getBinId() == null ? null : binRepository.findById(line.getBinId())
                .map(WarehouseBin::getBinCode).orElse(null);
        return new StocktakeLineDto(
                line.getLineId(),
                line.getStocktakeId(),
                line.getBinId(),
                binCode,
                line.getSkuId(),
                skuName,
                line.getBatchNo(),
                line.getProductionDate(),
                line.getExpiryDate(),
                hidden ? null : line.getBookQty(),
                line.getCountedQty(),
                hidden ? null : line.getDiffQty(),
                hidden && line.getCountedQty() != null ? "COUNTED" : line.getStatus(),
                line.getNotes(),
                line.getDiffReason(),
                line.getAdjustedAt());
    }

    /**
     * 当日下一个单号：{@code PD20261028-001}，三位流水按自然日重置。
     * 历史/脏号不合前缀时从 001 起，并逐号自查存在性（唯一索引 {@code warehouse_stocktake_stocktake_no_key} 仍兜底）。
     */
    private String nextStocktakeNo(LocalDate day) {
        String prefix = "PD" + day.format(BIZ_DAY) + "-";
        int seq = 1;
        String latest = stocktakeRepository.findMaxNoByPrefix(prefix);
        if (latest != null && latest.length() > prefix.length()) {
            try {
                seq = Integer.parseInt(latest.substring(prefix.length()).trim()) + 1;
            } catch (NumberFormatException ignored) {
                seq = 1;
            }
        }
        for (int i = seq; i < seq + 1000; i++) {
            String candidate = prefix + String.format(Locale.ROOT, "%03d", i);
            if (!stocktakeRepository.existsByNo(candidate)) {
                return candidate;
            }
        }
        throw conflict("当日盘点单号已用尽（超过 999 张），请联系运维");
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, name + " required");
        }
        return value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException notFound(String name) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, name + " not found");
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
