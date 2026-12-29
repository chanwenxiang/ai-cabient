package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.support.PagingSupport;
import com.aicabinet.common.dto.BinInboundRequest;
import com.aicabinet.common.dto.BinMoveRequest;
import com.aicabinet.common.dto.UpsertWarehouseBinRequest;
import com.aicabinet.common.dto.WarehouseBinDto;
import com.aicabinet.common.dto.WarehouseBinStockDto;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseBinStock;
import com.aicabinet.trade.domain.WarehouseMovement;
import com.aicabinet.trade.mapper.WarehouseOutboundLineMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseBinMapper;
import com.aicabinet.trade.mapper.WarehouseBinStockMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseMovementMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 仓库货位管理：货位档案、货位库存查询、入库到货位、货位间移库。
 *
 * 货位账与总仓账的关系：
 * - 「入库到货位」同步总仓批次账并记 BIN_INBOUND；货位间移库只动货位账，
 *   但自审计 2026-12 §11 P2 #1 起会补写净和为 0 的 BIN_MOVE_OUT / BIN_MOVE_IN 流水留痕
 *   （只复原货位历史，不改总账）。
 * - 规划出库时优先把已有货位库存分配到出库行；发运扣货位，取消未签收回仓恢复。
 * - 未分配货位的总仓库存不写货位账，因此货位合计仍可能小于批次库存，不能替代总仓真值。
 */
@Service
public class WarehouseBinService {
    private static final String PERM_OPS_WAREHOUSE_EDIT = "ops:warehouse:edit";
    private static final String PERM_OPS_WAREHOUSE_LIST = "ops:warehouse:list";


    private final PermissionService permissionService;
    private final WarehouseBinMapper binRepository;
    private final WarehouseBinStockMapper binStockRepository;
    private final WarehouseMapper warehouseRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final WarehouseService warehouseService;
    private final WarehouseOutboundLineMapper outboundLineMapper;
    private final DistributedLockService distributedLockService;
    /** 审计 2026-12 §11 P2 #1：移库补写库存流水（净和为 0，只留痕不动账）。 */
    private final WarehouseMovementMapper movementRepository;

    public WarehouseBinService(PermissionService permissionService,
                               WarehouseBinMapper binRepository,
                               WarehouseBinStockMapper binStockRepository,
                               WarehouseMapper warehouseRepository,
                               SkuCatalogMapper skuCatalogRepository,
                               WarehouseService warehouseService,
                               WarehouseOutboundLineMapper outboundLineMapper,
                               DistributedLockService distributedLockService,
                               WarehouseMovementMapper movementRepository) {
        this.permissionService = permissionService;
        this.binRepository = binRepository;
        this.binStockRepository = binStockRepository;
        this.warehouseRepository = warehouseRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.warehouseService = warehouseService;
        this.outboundLineMapper = outboundLineMapper;
        this.distributedLockService = distributedLockService;
        this.movementRepository = movementRepository;
    }

    @Transactional(readOnly = true)
    public List<WarehouseBinDto> listBins(Long operatorId, String warehouseId) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_LIST);
        String wh = warehouseId == null || warehouseId.isBlank() ? null : warehouseId.trim();
        java.util.Collection<String> scope = warehouseService.pushdownWarehouseIds(operatorId);
        if (wh != null) {
            requireWarehouseInScope(scope, wh);
        }
        return binRepository.findAll().stream()
                .filter(b -> scope == null || scope.contains(b.getWarehouseId()))
                .filter(b -> wh == null || wh.equals(b.getWarehouseId()))
                .sorted(Comparator.comparing(WarehouseBin::getWarehouseId)
                        .thenComparing(WarehouseBin::getBinCode))
                .map(this::toDto)
                .toList();
    }

    @Transactional
    public WarehouseBinDto upsertBin(Long operatorId, UpsertWarehouseBinRequest request) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        String wh = required(request.warehouseId(), "warehouseId").trim();
        String binCode = required(request.binCode(), "binCode").trim();
        requireWarehouseInScope(warehouseService.pushdownWarehouseIds(operatorId), wh);
        var warehouse = warehouseRepository.findById(wh).orElseThrow(() -> notFound("warehouse"));
        String status = request.status() != null && !request.status().isBlank()
                ? request.status().trim().toUpperCase() : "ACTIVE";
        if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
            throw badRequest("bin status must be ACTIVE or INACTIVE");
        }
        if ("ACTIVE".equals(status) && !"ACTIVE".equalsIgnoreCase(warehouse.getStatus())) {
            throw conflict("warehouse is not active, cannot activate bin: " + wh);
        }
        WarehouseBin bin = binRepository.findByWarehouseIdAndBinCode(wh, binCode)
                .orElseGet(() -> {
                    WarehouseBin n = new WarehouseBin();
                    n.setWarehouseId(wh);
                    n.setBinCode(binCode);
                    n.setCreatedAt(Instant.now());
                    return n;
                });
        bin.setBinName(trimToNull(request.binName()));
        bin.setStatus(status);
        return toDto(binRepository.save(bin));
    }

    @Transactional(readOnly = true)
    public List<WarehouseBinStockDto> listBinStock(Long operatorId, String warehouseId, Long binId) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_LIST);
        return buildBinStockList(operatorId, warehouseId, binId);
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseBinStockDto> listBinStockPage(
            Long operatorId, String warehouseId, Long binId, int page, int size) {
        return listBinStockPage(operatorId, warehouseId, binId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<WarehouseBinStockDto> listBinStockPage(
            Long operatorId, String warehouseId, Long binId, String keyword, int page, int size) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_LIST);
        List<WarehouseBinStockDto> all = buildBinStockList(operatorId, warehouseId, binId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().toLowerCase(java.util.Locale.ROOT);
            all = all.stream().filter(r -> containsKw(r.binCode(), kw) || containsKw(r.skuId(), kw)
                    || containsKw(r.skuName(), kw) || containsKw(r.batchNo(), kw)
                    || containsKw(r.warehouseId(), kw)
                    || (r.binId() != null && String.valueOf(r.binId()).contains(kw))).toList();
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        int from = PagingSupport.offset(p, s, all.size());
        if (from >= all.size()) {
            return new PageResult<>(List.of(), p, s, all.size());
        }
        int to = Math.min(from + s, all.size());
        return new PageResult<>(all.subList(from, to), p, s, all.size());
    }

    private List<WarehouseBinStockDto> buildBinStockList(Long operatorId, String warehouseId, Long binId) {
        java.util.Collection<String> scope = warehouseService.pushdownWarehouseIds(operatorId);
        if (warehouseId != null && !warehouseId.isBlank()) {
            requireWarehouseInScope(scope, warehouseId.trim());
        }
        List<WarehouseBin> bins = binRepository.findAll().stream()
                .filter(b -> scope == null || scope.contains(b.getWarehouseId()))
                .filter(b -> binId == null || binId.equals(b.getBinId()))
                .filter(b -> warehouseId == null || warehouseId.isBlank()
                        || warehouseId.trim().equals(b.getWarehouseId()))
                .toList();
        List<WarehouseBinStockDto> out = new ArrayList<>();
        for (WarehouseBin bin : bins) {
            for (WarehouseBinStock row : binStockRepository.findByBinIdOrderByExpiryDateAsc(bin.getBinId())) {
                out.add(toStockDto(bin, row));
            }
        }
        out.sort(Comparator.comparing(WarehouseBinStockDto::expiryDate,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(WarehouseBinStockDto::binCode)
                .thenComparing(WarehouseBinStockDto::skuId));
        return out;
    }

    /** 货位入库提交前校验（只校验不落库存）；权限与仓库范围由调用方闸门负责。 */
    public void validateBinInbound(BinInboundRequest request) {
        validateBinInboundFields(request);
    }

    private WarehouseBin validateBinInboundFields(BinInboundRequest request) {
        String wh = required(request.warehouseId(), "warehouseId").trim();
        String binCode = required(request.binCode(), "binCode").trim();
        int qty = request.quantity();
        if (qty <= 0) {
            throw badRequest("quantity must be positive");
        }
        if (request.expiryDate() == null) {
            throw badRequest("expiryDate required");
        }
        if (request.productionDate() != null && request.productionDate().isAfter(request.expiryDate())) {
            throw badRequest("productionDate cannot be after expiryDate");
        }
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        if (request.expiryDate().isBefore(today)) {
            throw badRequest("expiryDate is in the past: 已过期批次不能入库到货位");
        }
        if (request.productionDate() != null && request.productionDate().isAfter(today)) {
            throw badRequest("productionDate cannot be in the future");
        }
        String skuId = required(request.skuId(), "skuId").trim();
        if (!skuCatalogRepository.existsById(skuId)) {
            throw badRequest("sku not found: " + skuId);
        }
        required(request.batchNo(), "batchNo");
        return requireActiveBin(wh, binCode);
    }

    /**
     * 货位入库落账原语：HTTP 入口不再直调（先经 {@link WarehouseInboundApprovalService} 审批），
     * 仅在审批通过后由该服务按快照调用。
     */
    @Transactional
    public void inboundToBin(Long operatorId, BinInboundRequest request) {
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        doInboundToBin(operatorId, request);
    }

    /**
     * 审批通过后的货位入库落账入口（2026-12-24 审查 M-7）：提交权限已在提交时校验、
     * 审批权限与仓库范围已在审批闸校验，此处不再按提交人重查写权限（避免提交人调岗后
     * 审批通过 403 卡单）；货位/商品/效期等数据校验照旧。
     */
    @Transactional
    public void inboundToBinOnApproved(Long submitterId, BinInboundRequest request) {
        doInboundToBin(submitterId, request);
    }

    private void doInboundToBin(Long operatorId, BinInboundRequest request) {
        WarehouseBin bin = validateBinInboundFields(request);
        String wh = request.warehouseId().trim();
        String skuId = request.skuId().trim();
        String batchNo = request.batchNo().trim();
        int qty = request.quantity();
        runWithBinStockLock(bin.getBinId(), skuId, batchNo, () -> {
            warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                    wh, new WarehouseService.LotSpec(skuId, batchNo, request.productionDate(), request.expiryDate()),
                    qty, bin.getBinId(), operatorId, "BIN_INBOUND", String.valueOf(bin.getBinId())));
            return null;
        });
    }

    @Transactional
    public void moveBetweenBins(Long operatorId, BinMoveRequest request) {
        // CONCURRENCY: 源/目标货位库存按稳定顺序加锁并 FOR UPDATE，占用校验与移库同临界区。
        permissionService.requirePermission(operatorId, PERM_OPS_WAREHOUSE_EDIT);
        if (request.fromBinId().equals(request.toBinId())) {
            throw badRequest("from and to bin must differ");
        }
        int qty = request.quantity();
        if (qty <= 0) {
            throw badRequest("quantity must be positive");
        }
        WarehouseBin from = binRepository.findById(request.fromBinId())
                .orElseThrow(() -> notFound("source bin"));
        WarehouseBin to = binRepository.findById(request.toBinId())
                .orElseThrow(() -> notFound("target bin"));
        if (!from.getWarehouseId().equals(to.getWarehouseId())) {
            throw badRequest("bins must belong to the same warehouse");
        }
        requireWarehouseInScope(warehouseService.pushdownWarehouseIds(operatorId), from.getWarehouseId());
        if (!"ACTIVE".equalsIgnoreCase(to.getStatus())) {
            throw conflict("target bin is not active: " + to.getBinCode());
        }
        String skuId = required(request.skuId(), "skuId").trim();
        String batchNo = required(request.batchNo(), "batchNo").trim();
        runWithBinStockLocks(request.fromBinId(), request.toBinId(), skuId, batchNo, () -> {
            WarehouseBinStock fromRow = binStockRepository
                    .findByBinIdAndSkuIdAndBatchNoForUpdate(from.getBinId(), skuId, batchNo)
                    .orElseThrow(() -> badRequest("source bin has no stock: " + skuId + "/" + batchNo));
            int allocated = outboundLineMapper.sumAllocatedQtyByBin(from.getBinId(), skuId, batchNo);
            int available = Math.max(0, fromRow.getQuantity() - allocated);
            if (available < qty) {
                throw badRequest("source bin 可用库存不足（含出库预留）");
            }
            fromRow.setQuantity(fromRow.getQuantity() - qty);
            fromRow.setUpdatedAt(Instant.now());
            binStockRepository.save(fromRow);
            doAddBinStock(to.getBinId(), skuId, batchNo,
                    fromRow.getProductionDate(), fromRow.getExpiryDate(), qty);
            // 审计 2026-12 §11 P2 #1（成因）：此前移库只改两行货位账、不写任何库存流水，
            // 货位级历史无法复原（谁在何时把多少货从哪个货位挪到哪个货位）。
            // 这里补写 BIN_MOVE_OUT / BIN_MOVE_IN 两条流水（binId 归属各自货位，
            // refId 互指对方货位，operatorId 留操作人）。注意语义边界：移库**不动**
            // warehouse_inventory 总账（同仓内挪位，总账本就不应变），
            // 两条流水按 (warehouse_id, sku_id, batch_no) 求和恒为 0，
            // 与余额变动（0）一致 —— 因此「期初+Σ流水=余额」巡检
            // （DataConsistencyService.checkWarehouseLedgerConsistency）不会因此翻红。
            saveBinMovement(from, to.getBinId(), skuId, batchNo, -qty,
                    "BIN_MOVE_OUT", operatorId);
            saveBinMovement(to, from.getBinId(), skuId, batchNo, qty,
                    "BIN_MOVE_IN", operatorId);
            return null;
        });
    }

    private void saveBinMovement(WarehouseBin bin, Long peerBinId, String skuId, String batchNo,
                                 int deltaQty, String movementType, Long operatorId) {
        WarehouseMovement entity = new WarehouseMovement();
        entity.setWarehouseId(bin.getWarehouseId());
        entity.setSkuId(skuId);
        entity.setBatchNo(batchNo);
        entity.setBinId(bin.getBinId());
        entity.setMovementType(movementType);
        entity.setDeltaQty(deltaQty);
        entity.setRefType("BIN_MOVE");
        entity.setRefId(String.valueOf(peerBinId));
        entity.setOperatorId(operatorId);
        movementRepository.insert(entity);
    }

    private void doAddBinStock(Long binId, String skuId, String batchNo,
                               LocalDate productionDate, LocalDate expiryDate, int qty) {
        WarehouseBinStock row = binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(binId, skuId, batchNo)
                .orElseGet(() -> {
                    WarehouseBinStock n = new WarehouseBinStock();
                    n.setBinId(binId);
                    n.setSkuId(skuId);
                    n.setBatchNo(batchNo);
                    n.setProductionDate(productionDate);
                    n.setExpiryDate(expiryDate);
                    n.setQuantity(0);
                    return n;
                });
        row.setQuantity(row.getQuantity() + qty);
        if (productionDate != null) {
            row.setProductionDate(productionDate);
        }
        if (expiryDate != null) {
            row.setExpiryDate(expiryDate);
        }
        row.setUpdatedAt(Instant.now());
        binStockRepository.save(row);
    }

    private WarehouseBin requireActiveBin(String warehouseId, String binCode) {
        return binRepository.findByWarehouseIdAndBinCode(warehouseId, binCode)
                .filter(b -> "ACTIVE".equalsIgnoreCase(b.getStatus()))
                .orElseThrow(() -> badRequest("bin not found or inactive: " + binCode));
    }

    private WarehouseBinDto toDto(WarehouseBin bin) {
        String warehouseName = warehouseRepository.findById(bin.getWarehouseId())
                .map(w -> w.getWarehouseName())
                .orElse(bin.getWarehouseId());
        return new WarehouseBinDto(
                bin.getBinId(),
                bin.getWarehouseId(),
                warehouseName,
                bin.getBinCode(),
                bin.getBinName(),
                bin.getStatus(),
                bin.getCreatedAt());
    }

    private WarehouseBinStockDto toStockDto(WarehouseBin bin, WarehouseBinStock row) {
        String skuName = skuCatalogRepository.findById(row.getSkuId())
                .map(s -> s.getSkuName())
                .orElse(row.getSkuId());
        return new WarehouseBinStockDto(
                row.getId(),
                bin.getBinId(),
                bin.getWarehouseId(),
                bin.getBinCode(),
                row.getSkuId(),
                skuName,
                row.getBatchNo(),
                row.getProductionDate(),
                row.getExpiryDate(),
                row.getQuantity());
    }

    private static boolean containsKw(String value, String kwLower) {
        return value != null && value.toLowerCase(java.util.Locale.ROOT).contains(kwLower);
    }

    /** 范围下推判据：scope null=全局不限；非空时指名仓必须在集合内。 */
    private static void requireWarehouseInScope(java.util.Collection<String> scope, String warehouseId) {
        if (scope != null && !scope.contains(warehouseId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "warehouse out of scope: " + warehouseId);
        }
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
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

    static String binStockLockKey(Long binId, String skuId, String batchNo) {
        return "warehouse:bin-stock:" + binId + ":" + skuId + ":" + batchNo;
    }

    private <T> T runWithBinStockLock(Long binId, String skuId, String batchNo,
                                      java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(binStockLockKey(binId, skuId, batchNo), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "货位库存处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(binStockLockKey(binId, skuId, batchNo));
        }
    }

    private <T> T runWithBinStockLocks(Long binId1, Long binId2, String skuId, String batchNo,
                                       java.util.function.Supplier<T> action) {
        long first = Math.min(binId1, binId2);
        long second = Math.max(binId1, binId2);
        if (first == second) {
            return runWithBinStockLock(binId1, skuId, batchNo, action);
        }
        if (!distributedLockService.tryLock(binStockLockKey(first, skuId, batchNo), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "货位库存处理中，请稍后重试");
        }
        try {
            if (!distributedLockService.tryLock(binStockLockKey(second, skuId, batchNo), 60, 5)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "货位库存处理中，请稍后重试");
            }
            try {
                return action.get();
            } finally {
                distributedLockService.unlock(binStockLockKey(second, skuId, batchNo));
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(binStockLockKey(first, skuId, batchNo));
        }
    }
}
