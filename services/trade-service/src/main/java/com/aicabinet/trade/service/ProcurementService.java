package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.api.dto.SatelliteSkuOptionDto;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.SkuOnShelf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Service
public class ProcurementService {
    private static final Logger log = LoggerFactory.getLogger(ProcurementService.class);

    private static final String PURCHASE_ORDER_NOT_FOUND = "purchase order not found";
    private static final String PURCHASE_LINE_NOT_FOUND = "purchase line not found";
    private static final String PENDING_APPROVAL = "PENDING_APPROVAL";
    private static final String PARTIAL_RECEIVED = "PARTIAL_RECEIVED";
    private static final String CREATED = "CREATED";
    private static final String CANCELLED = "CANCELLED";


    private final PermissionService permissionService;
    private final SupplierMapper supplierRepository;
    private final PurchaseOrderMapper purchaseOrderRepository;
    private final PurchaseOrderLineMapper purchaseOrderLineRepository;
    private final PurchaseReturnMapper purchaseReturnRepository;
    private final PurchaseReturnLineMapper purchaseReturnLineRepository;
    private final WarehouseMapper warehouseRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final WarehouseService warehouseService;
    private final PurchaseReceiveAllocationMapper purchaseReceiveAllocationMapper;
    private final SupplierPayableService supplierPayableService;
    private final DistributedLockService distributedLockService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final AdminAuditService auditService;
    private final WarehouseSupplierIdService warehouseSupplierIdService;
    private final ProcurementService self;

    private static final String BIZ_PURCHASE_ORDER = "PURCHASE_ORDER";

    /** V612 供应商证照闸（setter 可选注入，手工构造零改动）。 */
    private SupplierCredentialService supplierCredentialService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSupplierCredentialService(SupplierCredentialService supplierCredentialService) {
        this.supplierCredentialService = supplierCredentialService;
    }

    /** 中危21 仓数据范围（setter 可选注入，手工构造零改动；未注入时写入口 fail-closed）。 */
    private MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMerchantScopeService(MerchantScopeService merchantScopeService) {
        this.merchantScopeService = merchantScopeService;
    }

    /**
     * 中危21：采购退货/作废/取消/收货此前只有 ops:procurement:edit 权限闸，
     * 无仓数据范围——范围受限运营可操作任意仓单据。统一过
     * MerchantScopeService.requireWarehouseAccess（全局不限，非全局按可见
     * 柜机 home_warehouse 推导，范围外 403）。
     */
    private void requireWarehouseInScope(Long operatorId, String warehouseId) {
        if (merchantScopeService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "商户范围服务未装配");
        }
        merchantScopeService.requireWarehouseAccess(operatorId, warehouseId);
    }

    public ProcurementService(PermissionService permissionService,
                              SupplierMapper supplierRepository,
                              PurchaseOrderMapper purchaseOrderRepository,
                              PurchaseOrderLineMapper purchaseOrderLineRepository,
                              PurchaseReturnMapper purchaseReturnRepository,
                              PurchaseReturnLineMapper purchaseReturnLineRepository,
                              WarehouseMapper warehouseRepository,
                              SkuCatalogMapper skuCatalogRepository,
                              WarehouseService warehouseService,
                              PurchaseReceiveAllocationMapper purchaseReceiveAllocationMapper,
                              SupplierPayableService supplierPayableService,
                              DistributedLockService distributedLockService,
                              ApprovalWorkflowService approvalWorkflowService,
                              AdminAuditService auditService,
                              WarehouseSupplierIdService warehouseSupplierIdService,
                              @Lazy ProcurementService self) {
        this.permissionService = permissionService;
        this.supplierRepository = supplierRepository;
        this.purchaseOrderRepository = purchaseOrderRepository;
        this.purchaseOrderLineRepository = purchaseOrderLineRepository;
        this.purchaseReturnRepository = purchaseReturnRepository;
        this.purchaseReturnLineRepository = purchaseReturnLineRepository;
        this.warehouseRepository = warehouseRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.warehouseService = warehouseService;
        this.purchaseReceiveAllocationMapper = purchaseReceiveAllocationMapper;
        this.supplierPayableService = supplierPayableService;
        this.distributedLockService = distributedLockService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.auditService = auditService;
        this.warehouseSupplierIdService = warehouseSupplierIdService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public List<SupplierDto> listSuppliers(Long operatorId) {
        requireWarehouseRead(operatorId);
        // 分页接口单页上限 100：传 size=500 会被静默截成 100，下拉/导出少供应商。聚合全页。
        List<SupplierDto> all = new java.util.ArrayList<>();
        for (int page = 0; ; page++) {
            var result = self.listSuppliersPage(operatorId, null, page, 100);
            all.addAll(result.items());
            if (all.size() >= result.total() || result.items().isEmpty()) return all;
        }
    }

    @Transactional(readOnly = true)
    public PageResult<SupplierDto> listSuppliersPage(
            Long operatorId, String keyword, int page, int size) {
        requireWarehouseRead(operatorId);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = supplierRepository.searchPage(keyword, p, s);
        List<SupplierDto> items = result.getRecords().stream().map(this::toSupplierDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional
    public SupplierDto upsertSupplier(Long operatorId, SupplierDto request) {
        requireWarehouseWrite(operatorId);
        String raw = request.supplierId() != null ? request.supplierId().trim() : "";
        boolean createToken = raw.isEmpty() || "new".equalsIgnoreCase(raw) || "_".equals(raw);
        boolean exists = !createToken && supplierRepository.findById(raw).isPresent();
        final String supplierId;
        if (exists) {
            supplierId = raw;
        } else {
            supplierId = warehouseSupplierIdService.resolveSupplierIdForCreate(createToken ? null : raw);
        }
        Supplier supplier = supplierRepository.findById(supplierId).orElseGet(Supplier::new);
        supplier.setSupplierId(supplierId);
        supplier.setSupplierName(required(request.supplierName(), "supplierName"));
        // 脱敏车道：列表 DTO 已后端脱敏，编辑表单回传掩码时保原值（同 SystemConfig
        // 掩码占位口径），运营改号须填完整新值；空串仍表示清空。
        supplier.setContactName(keepIfMasked(request.contactName(), supplier.getContactName()));
        supplier.setContactPhone(keepIfMasked(request.contactPhone(), supplier.getContactPhone()));
        // 状态白名单：非法值此前原样落库，采购按 ACTIVE 判可用即被静默停用。
        // 未提供（null/空）保留存量，新建实体默认 ACTIVE。
        if (request.status() != null && !request.status().isBlank()) {
            String status = request.status().trim().toUpperCase();
            if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "供应商状态仅支持 ACTIVE/INACTIVE");
            }
            supplier.setStatus(status);
        }
        // 未提供保留存量：CSV 导入不带账期/额度列，此前 null 把账期重置 30 天、额度清 null。
        if (request.paymentTermsDays() != null) {
            // 0=货到付款合法；负数会让应付到期日落在收货前、生成即逾期。
            if (request.paymentTermsDays() < 0 || request.paymentTermsDays() > 365) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "账期须为 0-365 天");
            }
            supplier.setPaymentTermsDays(request.paymentTermsDays());
        } // 未提供：存量保留原账期，新建实体默认 30 天（Supplier 字段默认）
        if (request.creditLimitCents() != null) {
            if (request.creditLimitCents() < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "授信额度不能为负数");
            }
            supplier.setCreditLimitCents(request.creditLimitCents());
        }
        // V612 证照字段；credentialGraceUntil 只读（迁移回填），入参忽略防自助续宽限。
        // 四字段全 null=旧调用方未提供（CSV/旧前端）→ 保留存量证照不误清；
        // 任一非 null（含空串）=表单整单提交，按提交值覆盖（空串/空日期=清空）。
        boolean credentialProvided = request.businessLicenseNo() != null
                || request.foodBusinessLicenseNo() != null
                || request.licenseValidUntil() != null
                || request.licenseImageUrl() != null;
        if (credentialProvided) {
            supplier.setBusinessLicenseNo(
                    keepIfMasked(request.businessLicenseNo(), supplier.getBusinessLicenseNo()));
            supplier.setFoodBusinessLicenseNo(
                    keepIfMasked(request.foodBusinessLicenseNo(), supplier.getFoodBusinessLicenseNo()));
            supplier.setLicenseValidUntil(request.licenseValidUntil());
            supplier.setLicenseImageUrl(
                    keepIfMasked(request.licenseImageUrl(), supplier.getLicenseImageUrl()));
        }
        Supplier saved = supplierRepository.save(supplier);
        // updateById 跳过 null：明确清空证照须显式 UPDATE 落库，否则旧证照号永不清。
        supplierRepository.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<Supplier>lambdaUpdate()
                        .eq(Supplier::getSupplierId, saved.getSupplierId())
                        .set(Supplier::getBusinessLicenseNo, saved.getBusinessLicenseNo())
                        .set(Supplier::getFoodBusinessLicenseNo, saved.getFoodBusinessLicenseNo())
                        .set(Supplier::getLicenseValidUntil, saved.getLicenseValidUntil())
                        .set(Supplier::getLicenseImageUrl, saved.getLicenseImageUrl()));
        if (supplierCredentialService != null) {
            supplierCredentialService.warnIfNeeded(saved);
        }
        return toSupplierDto(saved);
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrderDto> listPurchaseOrders(Long operatorId) {
        requireWarehouseRead(operatorId);
        return purchaseOrderRepository.findAllByOrderByCreatedAtDesc().stream().map(this::toPurchaseDto).toList();
    }

    @Transactional(readOnly = true)
    public PageResult<PurchaseOrderDto> listPurchaseOrdersPage(
            Long operatorId, String keyword, String warehouseId, boolean returnableOnly,
            boolean excludeTestRef, int page, int size) {
        requireWarehouseRead(operatorId);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = purchaseOrderRepository.searchPage(keyword, warehouseId, returnableOnly, excludeTestRef, p, s);
        List<PurchaseOrder> records = result.getRecords();
        List<String> pendingBizIds = records.stream()
                .filter(o -> PENDING_APPROVAL.equals(o.getStatus()))
                .map(o -> String.valueOf(o.getPurchaseOrderId()))
                .toList();
        java.util.Map<String, ApprovalWorkflowService.ApprovalPendingView> pendingViews =
                approvalWorkflowService.pendingViewsForBiz(BIZ_PURCHASE_ORDER, pendingBizIds, operatorId);
        List<PurchaseOrderDto> items = records.stream()
                .map(o -> toPurchaseDto(o, pendingViews.get(String.valueOf(o.getPurchaseOrderId()))))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public PurchaseOrderDto getPurchaseOrder(Long operatorId, Long purchaseOrderId) {
        // 批次B 盲批闭合：内联审批人（edit/approval:list）也要能拉明细，与控制器注解同口径
        permissionService.requireAnyPermission(operatorId,
                "ops:procurement:list", "ops:procurement:edit", "ops:approval:list");
        PurchaseOrder order = purchaseOrderRepository.findById(purchaseOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
        ApprovalWorkflowService.ApprovalPendingView view = null;
        if (PENDING_APPROVAL.equals(order.getStatus())) {
            view = approvalWorkflowService.pendingViewsForBiz(
                    BIZ_PURCHASE_ORDER, List.of(String.valueOf(purchaseOrderId)), operatorId)
                    .get(String.valueOf(purchaseOrderId));
        }
        return toPurchaseDto(order, view);
    }

    @Transactional
    public PurchaseOrderDto createPurchaseOrder(Long operatorId, CreatePurchaseOrderRequest request) {
        requireWarehouseWrite(operatorId);
        String warehouseId = resolveManagedWarehouseId(operatorId, request.warehouseId());
        // 第10轮批次3：运营采购与商户卫星路径同口径——unitCostCents/packQty 一律
        // 服务端 SKU 快照覆盖，客户端传值不采信。packQty 填大曾可凭空造幻影库存
        // （收货件→支换算），单价填低/填高扭曲供应商应付与批次成本。
        List<PurchaseOrderLineDto> filled = fillSatelliteLineCosts(request.lines());
        CreatePurchaseOrderRequest body = new CreatePurchaseOrderRequest(
                request.supplierId(), warehouseId, request.refNo(), request.notes(), filled);
        return persistNewPurchaseOrder(operatorId, body, warehouseId);
    }

    /**
     * 补货员采购入库：不要求 ops:procurement:edit，强制入本人负责的 ACTIVE 分仓。
     */
    @Transactional
    public PurchaseOrderDto createSatellitePurchaseOrder(Long operatorId, CreatePurchaseOrderRequest request) {
        // M7：写操作对齐补货写权限（此前仅仓管归属 + 控制器 view，只读角色可下单）。
        permissionService.requirePermission(operatorId, "merchant:replenishment:request");
        List<Warehouse> managed = requireOperatorManagedWarehouses(operatorId);
        Warehouse mine = managed.get(0);
        if (request.warehouseId() != null && !request.warehouseId().isBlank()) {
            String requested = request.warehouseId().trim();
            mine = managed.stream()
                    .filter(w -> requested.equals(w.getWarehouseId()))
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, ApiMessages.SATELLITE_WAREHOUSE_MISMATCH));
        }
        // R2-B14：商户端把 refNo 当**客户端幂等键**（`MP-<时间戳>-<随机>`，见 purchase.vue）。
        // 小程序 20s 超时但单其实已建时，重试必须回放同一张单，而不是再生成一张 CREATED
        // （收货要人工逐单，重复单会变成两笔在途采购）。
        // 只在本方法（商户自提路径）做回放：运营端「新建采购单」的 refNo 是人工参考号，
        // 语义不同，不能一起吃这个去重。
        String clientKey = trimToNull(request.refNo());
        if (clientKey != null) {
            // R6-G1：回放指纹比较会对 skuId.trim() 解引用 —— 空值行（fillSatelliteLineCosts 的
            // 行级校验在回放分支之后）此前走 NPE 500；提前 400 与后续校验同语义。
            if (request.lines().stream().anyMatch(l -> l.skuId() == null || l.skuId().isBlank())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "采购行 skuId 不能为空");
            }
            var replay = purchaseOrderRepository.findLatestByWarehouseIdAndRefNo(mine.getWarehouseId(), clientKey);
            if (replay.isPresent()) {
                PurchaseOrder original = replay.get();
                // R4-D2：回放必须校验状态与内容（铁律 82 ③层，对照提现回放的归属+金额闸同构）——
                // ①终态单（已驳回/已作废）回放会被前端当「已提交」假成功；②同 refNo 但内容不同的新提交
                // 被旧单静默吞掉（改量/换供应商意图丢失）。
                if ("REJECTED".equals(original.getStatus()) || CANCELLED.equals(original.getStatus())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "该 refNo 对应的采购单已" + (CANCELLED.equals(original.getStatus()) ? "作废" : "驳回")
                                    + "（单 " + original.getPurchaseOrderId()
                                    + "），请更换 refNo 重新提交");
                }
                // 指纹只比客户端意图字段（sku/件数/批次/日期）：unitCostCents 与 packQty
                // 均为服务端权威值（fillSatelliteLineCosts 以目录采购价与 SKU 件装数快照
                // 覆盖，客户端传值不采信）。若纳入指纹，客户端带「上次价」或旧件装数
                // 重试时与落库的目录价/快照不一致，会误报 409 吞掉合法回放；目录价在
                // 首次提交后变动同理不应让原样重试变冲突。
                List<String> requestedLines = request.lines().stream()
                        .map(l -> java.util.stream.Stream.of(l.skuId().trim(), String.valueOf(l.orderedQty()),
                                        trimToNull(l.batchNo()), l.productionDate(), l.expiryDate())
                                .map(String::valueOf).collect(java.util.stream.Collectors.joining("\u0001")))
                        .sorted().toList();
                List<String> existingLines = purchaseOrderLineRepository
                        .findByPurchaseOrderIdOrderByLineIdAsc(original.getPurchaseOrderId()).stream()
                        .map(l -> java.util.stream.Stream.of(l.getSkuId(), String.valueOf(l.getOrderedQty()),
                                        l.getBatchNo(), l.getProductionDate(), l.getExpiryDate())
                                .map(String::valueOf).collect(java.util.stream.Collectors.joining("\u0001")))
                        .sorted().toList();
                if (!java.util.Objects.equals(
                                request.supplierId() == null ? null : request.supplierId().trim(),
                                original.getSupplierId())
                        || !requestedLines.equals(existingLines)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "采购单内容与首次提交不一致（单 " + original.getPurchaseOrderId()
                                    + " 已按原内容建单），请更换 refNo 重新提交");
                }
                return toPurchaseDto(original);
            }
        }
        List<PurchaseOrderLineDto> filled = fillSatelliteLineCosts(request.lines());
        CreatePurchaseOrderRequest body = new CreatePurchaseOrderRequest(
                request.supplierId(), mine.getWarehouseId(), request.refNo(), request.notes(), filled);
        return persistNewPurchaseOrder(operatorId, body, mine.getWarehouseId());
    }

    /**
     * 补货员货到分仓收货：不要求运营采购权，只能收入本人负责的仓。
     */
    @Transactional
    public PurchaseOrderDto receiveSatellitePurchaseOrder(
            Long operatorId, Long purchaseOrderId, ReceivePurchaseOrderRequest request) {
        permissionService.requirePermission(operatorId, "merchant:replenishment:request");
        requireOperatorManagedWarehouses(operatorId);
        return runWithPurchaseOrderLock(purchaseOrderId, () -> {
            PurchaseOrder order = purchaseOrderRepository.findByIdForUpdate(purchaseOrderId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
            if (!isOperatorManagedWarehouse(operatorId, order.getWarehouseId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "只能收货本人负责分仓的采购单，该单收货仓不在您的负责范围内");
            }
            ReceivePurchaseOrderRequest forced = new ReceivePurchaseOrderRequest(
                    request.lines(), request.notes(), order.getWarehouseId());
            return doReceivePurchaseOrder(operatorId, purchaseOrderId, forced);
        });
    }

    @Transactional(readOnly = true)
    public WarehouseDto getSatelliteWarehouse(Long operatorId) {
        Warehouse w = requireOperatorManagedWarehouse(operatorId);
        return new WarehouseDto(
                w.getWarehouseId(),
                w.getWarehouseName(),
                w.getAddress(),
                w.getStatus(),
                w.getCreatedAt(),
                w.getManagerUserId(),
                warehouseService.managerDtosOf(w.getWarehouseId()));
    }

    @Transactional(readOnly = true)
    public List<SupplierDto> listSatelliteSuppliers(Long operatorId) {
        requireOperatorManagedWarehouse(operatorId);
        return supplierRepository.searchPage(null, 0, 100).getRecords().stream()
                .filter(s -> s.getStatus() != null && "ACTIVE".equalsIgnoreCase(s.getStatus()))
                .map(this::toSupplierDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrderDto> listSatellitePurchaseOrders(Long operatorId) {
        List<Warehouse> managed = requireOperatorManagedWarehouses(operatorId);
        // 本人负责的全部仓合并（每仓取最近 50，合并后按创建时间倒序截 50，
        // 与前端「仅显示最近 50 单」口径一致）；单仓账号行为不变。
        List<PurchaseOrder> records = managed.stream()
                .flatMap(w -> purchaseOrderRepository
                        .searchPage(null, w.getWarehouseId(), false, false, 0, 50)
                        .getRecords().stream())
                .sorted(java.util.Comparator.comparing(
                        PurchaseOrder::getCreatedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())))
                .limit(50)
                .toList();
        // 2026-12-27 采购单 sweep：与运营分页列表同口径回填审批待办视图——
        // 此前 map(this::toPurchaseDto) 传 view=null，节点/待处理人永远为空，
        // 小程序待审核单只剩「待审核」三个字，提交人不知道卡在谁手里。
        List<String> pendingBizIds = records.stream()
                .filter(o -> PENDING_APPROVAL.equals(o.getStatus()))
                .map(o -> String.valueOf(o.getPurchaseOrderId()))
                .toList();
        java.util.Map<String, ApprovalWorkflowService.ApprovalPendingView> pendingViews =
                approvalWorkflowService.pendingViewsForBiz(BIZ_PURCHASE_ORDER, pendingBizIds, operatorId);
        return records.stream()
                .map(o -> toPurchaseDto(o, pendingViews.get(String.valueOf(o.getPurchaseOrderId()))))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<SatelliteSkuOptionDto> listSatelliteSkus(Long operatorId) {
        requireOperatorManagedWarehouse(operatorId);
        return skuCatalogRepository.findAllByOrderBySkuIdAsc().stream()
                .filter(SkuOnShelf::isOnShelf)
                // 2026-10-14 修复：此前直接对每个 SKU 调 catalogUnitCost，目录里只要有一条
                // 未维护采购价的商品（种子/同步路径漏维护），整个「可采购商品」列表就 400，
                // 小程序采购页 Promise.all 全挂整页「加载失败」。列表语义是「可采购」——
                // 缺采购价的 SKU 本就无法下单（下单路径 catalogUnitCost 仍阻断并提示补录），
                // 这里过滤而非报错，也不做售价兜底（沿用审计批次4 P2 结论）。
                .filter(s -> s.getPurchaseCostCents() != null && s.getPurchaseCostCents() > 0)
                .limit(80)
                .map(s -> new SatelliteSkuOptionDto(s.getSkuId(), s.getSkuName(),
                        s.getPurchaseCostCents(), s.getPriceCents(), s.getImageUrl(),
                        s.getUnit(), Math.max(1, s.getPackQty())))
                .toList();
    }

    @Transactional
    public PurchaseOrderDto reviewPurchaseOrder(Long operatorId, Long purchaseOrderId,
                                                boolean approve, String remark) {
        return reviewPurchaseOrder(operatorId, purchaseOrderId, approve, remark, false);
    }

    /** selfReviewConfirmed 透传审批流自审确认通道（超管提交人二次确认后自审，记审计）。 */
    @Transactional
    public PurchaseOrderDto reviewPurchaseOrder(Long operatorId, Long purchaseOrderId,
                                                boolean approve, String remark,
                                                boolean selfReviewConfirmed) {
        requireWarehouseWrite(operatorId);
        return runWithPurchaseOrderLock(purchaseOrderId,
                () -> doReviewPurchaseOrder(operatorId, purchaseOrderId, approve, remark,
                        selfReviewConfirmed));
    }

    /** Demo / 内部编排：按当前节点待办人依次通过，直至可收货。 */
    @Transactional
    public void ensurePurchaseOrderApproved(Long operatorId, Long purchaseOrderId) {
        runWithPurchaseOrderLock(purchaseOrderId, () -> {
            // 状态以每轮 doReviewPurchaseOrder 返回 DTO 为准，不在循环内逐轮重查同一单（N+1 形态）。
            PurchaseOrder order = purchaseOrderRepository.findById(purchaseOrderId).orElse(null);
            String status = order == null ? null : order.getStatus();
            for (int i = 0; i < 4 && PENDING_APPROVAL.equals(status); i++) {
                Long actorId = approvalWorkflowService.findAnyPendingAssignee(
                        BIZ_PURCHASE_ORDER, String.valueOf(purchaseOrderId));
                if (actorId == null) {
                    actorId = operatorId;
                }
                status = doReviewPurchaseOrder(actorId, purchaseOrderId, true, "auto flow", false)
                        .status();
            }
            return null;
        });
    }

    private PurchaseOrderDto doReviewPurchaseOrder(Long operatorId, Long purchaseOrderId,
                                                   boolean approve, String remark,
                                                   boolean selfReviewConfirmed) {
        PurchaseOrder order = purchaseOrderRepository.findByIdForUpdate(purchaseOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
        if (!PENDING_APPROVAL.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待审批采购单可审核");
        }
        String bizId = String.valueOf(purchaseOrderId);
        if (!approve) {
            // 批次2：审批人驳回必须填原因，提交人（商户/补货员）据此改单重提
            if (trimToNull(remark) == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "驳回原因不能为空");
            }
            approvalWorkflowService.completeRejected(operatorId, BIZ_PURCHASE_ORDER, bizId,
                    trimToNull(remark), selfReviewConfirmed);
            order.setStatus("REJECTED");
            purchaseOrderRepository.save(order);
            auditService.appendLog(operatorId, "PURCHASE_ORDER_REJECT", BIZ_PURCHASE_ORDER, bizId, trimToNull(remark));
            return toPurchaseDto(order);
        }
        // P2-4：无启用审批定义时单步直过——否则 isInstanceApproved 恒 false，
        // 采购单会永远卡在 PENDING_APPROVAL（审了但状态不动）。配置了定义则走多节点链不变。
        boolean hasFlow = approvalWorkflowService.isDefinitionEnabled(BIZ_PURCHASE_ORDER);
        approvalWorkflowService.completeApproved(operatorId, BIZ_PURCHASE_ORDER, bizId,
                trimToNull(remark), selfReviewConfirmed);
        if (!hasFlow || approvalWorkflowService.isInstanceApproved(BIZ_PURCHASE_ORDER, bizId)) {
            order.setStatus("CREATED");
            auditService.appendLog(operatorId, "PURCHASE_ORDER_APPROVE", BIZ_PURCHASE_ORDER, bizId,
                    hasFlow ? "审批通过" : "审批通过（无审批流配置，单步直过）");
        } else {
            auditService.appendLog(operatorId, "PURCHASE_ORDER_APPROVE", BIZ_PURCHASE_ORDER, bizId, "审批节点通过");
        }
        order = purchaseOrderRepository.save(order);
        ApprovalWorkflowService.ApprovalPendingView view = null;
        if (PENDING_APPROVAL.equals(order.getStatus())) {
            view = approvalWorkflowService.pendingViewsForBiz(BIZ_PURCHASE_ORDER, List.of(bizId), operatorId)
                    .get(bizId);
        }
        return toPurchaseDto(order, view);
    }

    /**
     * 作废采购单：仅待审批 / 已创建且全行未收未退可作废。
     *
     * <p>待审批单同事务取消其 PENDING 审批实例（待办 SKIPPED、实例 CANCELLED）；
     * 已创建单的 APPROVED 审批实例是历史留痕，不触碰。已作废重复调用幂等返回，
     * 不重复审计。部分收货 / 已收货须走采购退货，已驳回为终态，均 409。
     * 作废理由只进审计（PURCHASE_ORDER_CANCEL），不塞 notes 污染单据备注。
     */
    @Transactional
    public PurchaseOrderDto cancelPurchaseOrder(Long operatorId, Long purchaseOrderId, String reason) {
        requireWarehouseWrite(operatorId);
        String cancelReason = trimToNull(reason);
        if (cancelReason == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "作废理由不能为空");
        }
        return runWithPurchaseOrderLock(purchaseOrderId, () -> {
            PurchaseOrder order = purchaseOrderRepository.findByIdForUpdate(purchaseOrderId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
            requireWarehouseInScope(operatorId, order.getWarehouseId());
            String fromStatus = order.getStatus();
            if (CANCELLED.equals(fromStatus)) {
                return toPurchaseDto(order);
            }
            if ("REJECTED".equals(fromStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "采购单已驳回（终态），无需作废");
            }
            if (PARTIAL_RECEIVED.equals(fromStatus) || "RECEIVED".equals(fromStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "采购单已收货，不能作废；如需退回供应商请走采购退货");
            }
            if (!PENDING_APPROVAL.equals(fromStatus) && !CREATED.equals(fromStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "当前状态（" + fromStatus + "）的采购单不能作废");
            }
            List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                    .findByPurchaseOrderIdOrderByLineIdAsc(purchaseOrderId);
            boolean touched = lines.stream().anyMatch(line ->
                    line.getReceivedQty() != 0 || line.getReturnedQty() != 0);
            if (touched) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "采购单已有收货/退货记录，不能作废；如需退回供应商请走采购退货");
            }
            if (PENDING_APPROVAL.equals(fromStatus)
                    && !approvalWorkflowService.cancelPending(operatorId, BIZ_PURCHASE_ORDER,
                            String.valueOf(purchaseOrderId), cancelReason)) {
                // 接缝审查（第10轮）：false=审批已 APPROVED，不得作废与批准分叉；
                // 先走审核落 CREATED 后再作废。
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "采购单已审批通过，请先审核落单后再作废");
            }
            int updated = purchaseOrderRepository.cancelIfStatus(purchaseOrderId, fromStatus);
            if (updated != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "采购单状态已变化，请刷新后重试");
            }
            order.setStatus(CANCELLED);
            auditService.appendLog(operatorId, "PURCHASE_ORDER_CANCEL", BIZ_PURCHASE_ORDER,
                    String.valueOf(purchaseOrderId),
                    "from=" + fromStatus + ",reason=" + cancelReason);
            return toPurchaseDto(order);
        });
    }

    /**
     * 批次2 商户采购撤回：卫星仓补货员撤回自己提交、尚未收货的采购单。
     * 归属三重校验：本人负责分仓 + 单据属该仓 + 提交人是本人；
     * 状态守卫与运营作废同口径（仅 PENDING_APPROVAL/CREATED 且全行未收未退），
     * 待审批同事务取消审批实例。已收货走采购退货。
     */
    @Transactional
    public PurchaseOrderDto withdrawSatellitePurchaseOrder(Long operatorId, Long purchaseOrderId) {
        permissionService.requirePermission(operatorId, "merchant:replenishment:request");
        requireOperatorManagedWarehouses(operatorId);
        return runWithPurchaseOrderLock(purchaseOrderId, () -> {
            PurchaseOrder order = purchaseOrderRepository.findByIdForUpdate(purchaseOrderId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
            if (!isOperatorManagedWarehouse(operatorId, order.getWarehouseId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "只能撤回本人负责分仓的采购单，该单收货仓不在您的负责范围内");
            }
            if (!operatorId.equals(order.getOperatorId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能撤回自己提交的采购单");
            }
            String fromStatus = order.getStatus();
            if (CANCELLED.equals(fromStatus)) {
                return toPurchaseDto(order);
            }
            if (!PENDING_APPROVAL.equals(fromStatus) && !CREATED.equals(fromStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "当前状态（" + fromStatus + "）的采购单不能撤回"
                                + ("REJECTED".equals(fromStatus) ? "（已驳回为终态）" : "，已收货请走采购退货"));
            }
            List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                    .findByPurchaseOrderIdOrderByLineIdAsc(purchaseOrderId);
            if (lines.stream().anyMatch(line ->
                    line.getReceivedQty() != 0 || line.getReturnedQty() != 0)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "采购单已有收货/退货记录，不能撤回；如需退回供应商请走采购退货");
            }
            if (PENDING_APPROVAL.equals(fromStatus)
                    && !approvalWorkflowService.cancelPending(operatorId, BIZ_PURCHASE_ORDER,
                            String.valueOf(purchaseOrderId), "商户撤回采购单")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "采购单已审批通过，不可撤回");
            }
            int updated = purchaseOrderRepository.cancelIfStatus(purchaseOrderId, fromStatus);
            if (updated != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "采购单状态已变化，请刷新后重试");
            }
            order.setStatus(CANCELLED);
            auditService.appendLog(operatorId, "PURCHASE_ORDER_WITHDRAW", BIZ_PURCHASE_ORDER,
                    String.valueOf(purchaseOrderId), "from=" + fromStatus + ",reason=商户撤回");
            return toPurchaseDto(order);
        });
    }

    @Transactional(readOnly = true)
    public List<PurchaseReturnDto> listPurchaseReturns(Long operatorId) {
        requireWarehouseRead(operatorId);
        List<PurchaseReturnDto> all = new java.util.ArrayList<>();
        for (int page = 0; ; page++) {
            var result = self.listPurchaseReturnsPage(operatorId, null, null, page, 100);
            all.addAll(result.items());
            if (all.size() >= result.total() || result.items().isEmpty()) return all;
        }
    }

    @Transactional(readOnly = true)
    public PageResult<PurchaseReturnDto> listPurchaseReturnsPage(
            Long operatorId, String keyword, String warehouseId, int page, int size) {
        requireWarehouseRead(operatorId);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = purchaseReturnRepository.searchPage(keyword, warehouseId, p, s);
        List<PurchaseReturnDto> items = result.getRecords().stream()
                .map(this::toPurchaseReturnDto)
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /**
     * 采购退货（退回供应商）：仓库存出库留痕（PURCHASE_RETURN 流水）+
     * 供应商应付同步冲减（RETURN 流水）+ 审计，同事务原子完成。
     * V668 幂等：带 idempotencyKey 时同键同载荷回放原单（不二次扣仓/冲减），
     * 同键异载荷或原单已作废 409；无键兼容旧客户端走旧行为。
     */
    @Transactional
    public PurchaseReturnDto createPurchaseReturn(Long operatorId, CreatePurchaseReturnRequest request) {
        requireWarehouseWrite(operatorId);
        if (request.lines() == null || request.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "return lines required");
        }
        String idempotencyKey = trimToNull(request.idempotencyKey());
        if (idempotencyKey != null && idempotencyKey.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "idempotencyKey 不能超过 64 个字符");
        }
        return runWithPurchaseOrderLock(request.purchaseOrderId(),
                () -> doCreatePurchaseReturn(operatorId, request, idempotencyKey));
    }

    private PurchaseReturnDto doCreatePurchaseReturn(Long operatorId, CreatePurchaseReturnRequest request,
                                                     String idempotencyKey) {
        // V668 回放判定在状态/已付款闸之前：原单已完成时即使采购单此后已付清/退完，
        // 原样重试也应回放原单而不是 409（重试方无法区分「已成功」与「被拒绝」）。
        String payloadFingerprint = idempotencyKey == null ? null
                : purchaseReturnFingerprint(request);
        String legacyFingerprint = idempotencyKey == null ? null
                : legacyPurchaseReturnFingerprint(operatorId, request);
        if (idempotencyKey != null) {
            var replay = purchaseReturnRepository.findByIdempotencyKey(idempotencyKey);
            if (replay.isPresent()) {
                // 中危21：回放前先过仓范围，范围外运营不得凭幂等键回放他人退货单。
                requireWarehouseInScope(operatorId, replay.get().getWarehouseId());
                return replayPurchaseReturn(replay.get(), payloadFingerprint, legacyFingerprint);
            }
        }
        PurchaseOrder order = purchaseOrderRepository.findByIdForUpdate(request.purchaseOrderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
        requireWarehouseInScope(operatorId, order.getWarehouseId());
        if (!"RECEIVED".equals(order.getStatus()) && !PARTIAL_RECEIVED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "purchase order has no receivable stock to return");
        }
        supplierPayableService.assertPurchaseOrderNotPaid(order.getPurchaseOrderId());
        // 同一来源分配重复行：第二行会基于已更新台账再扣一次，数量/货位校验口径混乱，明确拒绝合并填写。
        java.util.Set<Long> seenAllocations = new java.util.HashSet<>();
        for (CreatePurchaseReturnRequest.PurchaseReturnLineRequest lineReq : request.lines()) {
            if (lineReq.sourceAllocationId() != null && !seenAllocations.add(lineReq.sourceAllocationId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "退货明细重复来源分配 allocationId=" + lineReq.sourceAllocationId());
            }
        }
        List<PurchaseOrderLine> existing = purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderByLineIdAsc(order.getPurchaseOrderId());

        PurchaseReturn ret = new PurchaseReturn();
        ret.setPurchaseOrderId(order.getPurchaseOrderId());
        ret.setWarehouseId(order.getWarehouseId());
        ret.setSupplierId(order.getSupplierId());
        ret.setStatus("COMPLETED");
        ret.setNotes(trimToNull(request.notes()));
        // ---- V318：退货原因分类 / 责任方 / 残次品标记 ----
        // 🔴 不做校验也不给默认值：留 null = 「未分类/未认定」是**可治理的状态**，
        //   填错成 OTHER 则是**假数据**（会让「退得最多的是谁」这个问题失去意义）。
        ret.setReasonCategory(validateEnumOrNull(request.reasonCategory(),
                java.util.Set.of("EXPIRED", "DAMAGED", "LOST", "SHORT_SUPPLIED", "DAMAGED_IN_TRANSIT", "OTHER"),
                "退货原因分类"));
        ret.setResponsibleParty(validateEnumOrNull(request.responsibleParty(),
                java.util.Set.of("SUPPLIER", "LOGISTICS", "MERCHANT", "NONE", "UNDETERMINED"),
                "退货责任方"));
        ret.setDefectiveFlag(request.defective());
        ret.setIdempotencyKey(idempotencyKey);
        ret.setPayloadFingerprint(payloadFingerprint);
        ret.setOperatorId(operatorId);
        ret.setCreatedAt(Instant.now());
        if (idempotencyKey != null) {
            // 凭证先行：退货单行即幂等凭证，扣仓/冲减失败整事务回滚不留假凭证。
            // 跨采购单同键并发（采购单锁互不覆盖）由部分唯一索引兜底：
            // ON CONFLICT DO NOTHING 返回 0 后回查核对指纹，禁 DuplicateKey 同事务回查。
            if (purchaseReturnRepository.insertIfAbsent(ret) == 0) {
                PurchaseReturn concurrentExisting = purchaseReturnRepository
                        .findByIdempotencyKey(idempotencyKey)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "采购退货幂等键并发冲突，请重试"));
                requireWarehouseInScope(operatorId, concurrentExisting.getWarehouseId());
                return replayPurchaseReturn(concurrentExisting, payloadFingerprint, legacyFingerprint);
            }
        } else {
            ret = purchaseReturnRepository.save(ret);
        }
        long returnedValueCents = 0L;

        for (CreatePurchaseReturnRequest.PurchaseReturnLineRequest lineReq : request.lines()) {
            if (lineReq.quantity() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "return quantity must be positive");
            }
            PurchaseOrderLine poLine = existing.stream()
                    .filter(l -> lineReq.purchaseLineId().equals(l.getLineId()))
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, PURCHASE_LINE_NOT_FOUND));

            // CB-061：退货数量以「件」为单位，扣仓需换算为「支」。
            int packQty = poLine.getPackQty() > 0 ? poLine.getPackQty() : 1;
            int returnCases = lineReq.quantity();
            int returnPieces = multiplyExactQty(returnCases, packQty);

            int returnable = poLine.getReceivedQty() - poLine.getReturnedQty();
            if (returnCases > returnable) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "return qty exceeds returnable for sku=" + poLine.getSkuId()
                                + " returnable=" + returnable);
            }
            PurchaseReceiveAllocation allocation = returnPurchaseStockByAllocation(
                    order, poLine, returnPieces, lineReq.sourceAllocationId(),
                    lineReq.sourceBinId(), operatorId, String.valueOf(ret.getReturnId()));
            // 应付冲减额=退货件数×采购行单价（整数分），与收货累加同口径；溢出 fail-closed。
            try {
                returnedValueCents = Math.addExact(returnedValueCents,
                        Math.multiplyExact((long) returnCases, (long) poLine.getUnitCostCents()));
            } catch (ArithmeticException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退货金额超出可处理范围");
            }
            poLine.setReturnedQty(poLine.getReturnedQty() + returnCases);
            purchaseOrderLineRepository.save(poLine);

            PurchaseReturnLine retLine = new PurchaseReturnLine();
            retLine.setReturnId(ret.getReturnId());
            retLine.setPurchaseLineId(poLine.getLineId());
            retLine.setSkuId(poLine.getSkuId());
            // 批次以实际扣仓的来源分配为准（采购行批次与分配批次可不一致，
            // 此前记采购行批次会让退货留痕与仓库流水对不上批）。
            retLine.setBatchNo(allocation.getBatchNo());
            retLine.setQuantity(lineReq.quantity());
            retLine.setSourceAllocationId(lineReq.sourceAllocationId());
            retLine.setSourceBinId(lineReq.sourceBinId());
            purchaseReturnLineRepository.save(retLine);
        }
        supplierPayableService.recordReturn(operatorId, order, returnedValueCents);
        // S9 P2：退货成功留痕（扣仓/应付回退已发生）
        auditService.appendLog(operatorId, "PURCHASE_RETURN_CREATE", "PURCHASE_RETURN",
                String.valueOf(ret.getReturnId()),
                "po=" + order.getPurchaseOrderId() + " valueCents=" + returnedValueCents);
        return toPurchaseReturnDto(ret);
    }

    /**
     * 批次2 采购退货作废：逆转退货三件事——仓库加回（总仓+货位）、
     * 采购行/分配台账已退量回退、供应商应付加回；理由必填。
     * 仅 COMPLETED 可作废；已付款采购单拒绝（应付侧同闸）。
     * 与建退货共用采购单锁，行锁内重查状态防并发双作废。
     */
    @Transactional
    public PurchaseReturnDto voidPurchaseReturn(Long operatorId, Long returnId, String reason) {
        requireWarehouseWrite(operatorId);
        if (trimToNull(reason) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "作废理由不能为空");
        }
        PurchaseReturn snapshot = purchaseReturnRepository.findById(returnId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "采购退货单不存在"));
        return runWithPurchaseOrderLock(snapshot.getPurchaseOrderId(), () -> {
            PurchaseOrder order = purchaseOrderRepository.findByIdForUpdate(snapshot.getPurchaseOrderId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
            PurchaseReturn ret = purchaseReturnRepository.findById(returnId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "采购退货单不存在"));
            requireWarehouseInScope(operatorId, ret.getWarehouseId());
            requireWarehouseInScope(operatorId, order.getWarehouseId());
            if ("VOIDED".equals(ret.getStatus())) {
                return toPurchaseReturnDto(ret);
            }
            if (!"COMPLETED".equals(ret.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仅已完成采购退货可作废（当前 " + ret.getStatus() + "）");
            }
            supplierPayableService.assertPurchaseOrderNotPaid(order.getPurchaseOrderId());
            List<PurchaseOrderLine> poLines = purchaseOrderLineRepository
                    .findByPurchaseOrderIdOrderByLineIdAsc(order.getPurchaseOrderId());
            long restoredValueCents = 0L;
            for (PurchaseReturnLine retLine : purchaseReturnLineRepository
                    .findByReturnIdOrderByLineIdAsc(ret.getReturnId())) {
                PurchaseOrderLine poLine = poLines.stream()
                        .filter(l -> retLine.getPurchaseLineId().equals(l.getLineId()))
                        .findFirst()
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "采购退货行对应的采购行不存在，禁止作废"));
                int packQty = poLine.getPackQty() > 0 ? poLine.getPackQty() : 1;
                int returnCases = retLine.getQuantity();
                int returnPieces = multiplyExactQty(returnCases, packQty);
                if (poLine.getReturnedQty() < returnCases) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "采购行已退量小于本退货单数量，台账不一致，禁止作废");
                }
                List<PurchaseReceiveAllocation> allocations =
                        purchaseReceiveAllocationMapper.findByPurchaseLineIdForUpdate(poLine.getLineId());
                PurchaseReceiveAllocation allocation = allocations.stream()
                        .filter(a -> a.getAllocationId().equals(retLine.getSourceAllocationId()))
                        .findFirst()
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "采购退货来源分配不存在，禁止作废"));
                if (allocation.getReturnedQty() < returnPieces) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "分配台账已退量小于本退货单数量，台账不一致，禁止作废");
                }
                requireWarehouseInScope(operatorId, allocation.getWarehouseId());
                warehouseService.restorePurchaseReturnStock(allocation.getWarehouseId(),
                        allocation.getSkuId(), allocation.getBatchNo(), returnPieces,
                        retLine.getSourceBinId(), operatorId, "PURCHASE_RETURN_VOID",
                        String.valueOf(ret.getReturnId()));
                allocation.setReturnedQty(allocation.getReturnedQty() - returnPieces);
                purchaseReceiveAllocationMapper.save(allocation);
                poLine.setReturnedQty(poLine.getReturnedQty() - returnCases);
                purchaseOrderLineRepository.save(poLine);
                restoredValueCents += (long) returnCases * poLine.getUnitCostCents();
            }
            supplierPayableService.recordReturnVoid(operatorId, order, restoredValueCents);
            ret.setStatus("VOIDED");
            purchaseReturnRepository.save(ret);
            auditService.appendLog(operatorId, "PURCHASE_RETURN_VOID", "PURCHASE_RETURN",
                    String.valueOf(ret.getReturnId()),
                    "po=" + order.getPurchaseOrderId() + " valueCents=" + restoredValueCents
                            + " reason=" + reason.trim());
            return toPurchaseReturnDto(ret);
        });
    }

    private PurchaseReceiveAllocation returnPurchaseStockByAllocation(
            PurchaseOrder order, PurchaseOrderLine poLine,
                                                 int returnPieces, Long sourceAllocationId, Long sourceBinId,
                                                 Long operatorId, String returnId) {
        List<PurchaseReceiveAllocation> allocations =
                purchaseReceiveAllocationMapper.findByPurchaseLineIdForUpdate(poLine.getLineId());
        if (allocations.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "采购收货分配缺失或存在歧义，禁止按最后仓/批退货，请先核对历史收货流水");
        }
        validateAllocationTotals(poLine, allocations, true);
        PurchaseReceiveAllocation allocation = allocations.stream()
                .filter(a -> a.getAllocationId().equals(sourceAllocationId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "退货来源分配不属于该采购行"));
        if (!allocation.getPurchaseOrderId().equals(order.getPurchaseOrderId())
                || !allocation.getSkuId().equals(poLine.getSkuId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退货来源分配与采购行不一致");
        }
        int available = allocation.getReceivedQty() - allocation.getReturnedQty();
        if (available < returnPieces) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "return qty exceeds unreturned received stock for sku=" + poLine.getSkuId());
        }
        requireWarehouseInScope(operatorId, allocation.getWarehouseId());
        warehouseService.returnPurchaseStock(allocation.getWarehouseId(), allocation.getSkuId(),
                allocation.getBatchNo(), returnPieces, sourceBinId, operatorId, "PURCHASE_RETURN", returnId);
        allocation.setReturnedQty(allocation.getReturnedQty() + returnPieces);
        purchaseReceiveAllocationMapper.save(allocation);
        return allocation;
    }

    /** V668 回放核对：同键异载荷 409；原单已作废 409（防把作废单当成功回放）；同载荷回放原单。 */
    private PurchaseReturnDto replayPurchaseReturn(PurchaseReturn existing, String payloadFingerprint,
                                                   String legacyFingerprint) {
        if (payloadFingerprint == null
                || (!payloadFingerprint.equals(existing.getPayloadFingerprint())
                && !java.util.Objects.equals(legacyFingerprint, existing.getPayloadFingerprint()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "采购退货幂等键已用于不同退货内容（退货单 " + existing.getReturnId()
                            + "），请更换 idempotencyKey 重新提交");
        }
        if ("VOIDED".equals(existing.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该 idempotencyKey 对应的采购退货单已作废（退货单 " + existing.getReturnId()
                            + "），请更换 idempotencyKey 重新提交");
        }
        return toPurchaseReturnDto(existing);
    }

    /**
     * V668 载荷指纹：操作人+采购单+备注/归因+逐行意图字段（排序后），SHA-256 hex。
     * 金额不入指纹——冲减额由采购行单价服务端快照决定，不是客户端意图。
     */
    private static String purchaseReturnFingerprint(CreatePurchaseReturnRequest request) {
        return purchaseReturnFingerprint(request, null);
    }

    /** 旧指纹（含 operatorId）仅供存量幂等键回放兼容，新单不再写入。 */
    private static String legacyPurchaseReturnFingerprint(Long operatorId,
                                                          CreatePurchaseReturnRequest request) {
        return purchaseReturnFingerprint(request, operatorId);
    }

    private static String purchaseReturnFingerprint(CreatePurchaseReturnRequest request, Long operatorId) {
        java.util.List<String> lines = request.lines().stream()
                .map(l -> l.purchaseLineId() + "\u0001" + l.sourceAllocationId()
                        + "\u0001" + l.sourceBinId() + "\u0001" + l.quantity())
                .sorted()
                .toList();
        // 指纹不含 operatorId：换人重试同一幂等键应回放原单而非 409（操作人另落 operator_id 列）。
        String canonical = (operatorId == null ? "" : operatorId + "\u0002") + request.purchaseOrderId()
                + "\u0002" + trimToNull(request.notes())
                + "\u0002" + upperOrNull(request.reasonCategory())
                + "\u0002" + upperOrNull(request.responsibleParty()) 
                + "\u0002" + request.defective()
                + "\u0002" + String.join("\u0003", lines);
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 件→支换算溢出守卫：超大件数乘 packQty 回绕成小量/负量会错扣库存，fail-closed。 */
    private static int multiplyExactQty(int cases, int packQty) {
        try {
            return Math.multiplyExact(cases, packQty);
        } catch (ArithmeticException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退货数量超出可处理范围");
        }
    }

    /** 收货/退货共用：分配台账必须与订单行件→支总量及已退总量精确一致。 */
    private void validateAllocationTotals(PurchaseOrderLine line,
                                          List<PurchaseReceiveAllocation> allocations) {
        validateAllocationTotals(line, allocations, false);
    }

    private void validateAllocationTotals(PurchaseOrderLine line,
                                          List<PurchaseReceiveAllocation> allocations,
                                          boolean checkReturned) {
        int packQty = line.getPackQty() > 0 ? line.getPackQty() : 1;
        long expectedReceived = (long) line.getReceivedQty() * packQty;
        long expectedReturned = checkReturned ? (long) line.getReturnedQty() * packQty : 0L;
        long actualReceived = allocations.stream().mapToLong(PurchaseReceiveAllocation::getReceivedQty).sum();
        long actualReturned = checkReturned
                ? allocations.stream().mapToLong(PurchaseReceiveAllocation::getReturnedQty).sum() : 0L;
        if (actualReceived != expectedReceived || actualReturned != expectedReturned) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "采购收货分配与订单行数量不一致，禁止继续收货/退货：lineId=" + line.getLineId()
                            + " expectedReceived=" + expectedReceived
                            + " actualReceived=" + actualReceived
                            + " expectedReturned=" + expectedReturned
                            + " actualReturned=" + actualReturned);
        }
    }

    @Transactional
    public PurchaseOrderDto receivePurchaseOrder(Long operatorId, Long purchaseOrderId,
                                                 ReceivePurchaseOrderRequest request) {
        requireWarehouseWrite(operatorId);
        // 中危21 同族：运营收货过仓范围（卫星仓收货走负责人仓校验，不经此闸）。
        PurchaseOrder snapshot = purchaseOrderRepository.findById(purchaseOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
        requireWarehouseInScope(operatorId, snapshot.getWarehouseId());
        if (request != null && request.receiveWarehouseId() != null
                && !request.receiveWarehouseId().isBlank()) {
            requireWarehouseInScope(operatorId, request.receiveWarehouseId().trim());
        }
        return runWithPurchaseOrderLock(purchaseOrderId,
                () -> doReceivePurchaseOrder(operatorId, purchaseOrderId, request));
    }

    private PurchaseOrderDto doReceivePurchaseOrder(Long operatorId, Long purchaseOrderId,
                                                    ReceivePurchaseOrderRequest request) {
        PurchaseOrder order = purchaseOrderRepository.findByIdForUpdate(purchaseOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, PURCHASE_ORDER_NOT_FOUND));
        if (!"CREATED".equals(order.getStatus()) && !PARTIAL_RECEIVED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前采购单不能收货");
        }
        // V612 证照闸（入库最小接入点：采购收货，含卫星仓收货同路）：无有效证照且无宽限硬拦，
        // 宽限期内/到期前 30 天告警放行。手工入库无供应商维度，不在此闸内。
        if (supplierCredentialService != null) {
            Supplier supplier = supplierRepository.findById(order.getSupplierId()).orElse(null);
            supplierCredentialService.assertInboundAllowed(supplier);
        }
        List<PurchaseOrderLine> existing = purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderByLineIdAsc(purchaseOrderId);
        // 第10轮批次3 P3：收货改显式——空明细/0 不再等于全收。全收也须逐行填实收件数，
        // 避免误触/旧客户端空请求把整单收货入账。
        if (request.lines() == null || request.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "收货明细必填：请逐行填写实收件数（全收也须显式填满，不再以空明细代全收）");
        }
        List<PurchaseOrderLineDto> received = request.lines();
        // 同一行重复出现会按递增累计分两次入库/建两条分配，批次还可能不一致；明确拒绝。
        java.util.Set<Long> seenLineIds = new java.util.HashSet<>();
        for (PurchaseOrderLineDto receiveLine : received) {
            if (receiveLine.lineId() != null && !seenLineIds.add(receiveLine.lineId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "收货明细重复行 lineId=" + receiveLine.lineId());
            }
        }
        long receivedValueCents = 0L;
        String warehouseId = resolveReceiveWarehouse(order, request);
        for (PurchaseOrderLineDto receiveLine : received) {
            receivedValueCents += processReceiveLine(operatorId, order, existing, receiveLine, warehouseId);
        }
        finalizePurchaseOrderReceive(operatorId, purchaseOrderId, order, request, warehouseId, receivedValueCents);
        return toPurchaseDto(purchaseOrderRepository.save(order));
    }

    private long processReceiveLine(Long operatorId, PurchaseOrder order, List<PurchaseOrderLine> existing,
                                    PurchaseOrderLineDto receiveLine, String warehouseId) {
        PurchaseOrderLine line = matchLine(existing, receiveLine);
        // P1-1：批次/效期收货可覆盖——请求值优先，缺省沿用订单行（下单预估/上次收货值）
        String batchNo = receiveLine.batchNo() != null && !receiveLine.batchNo().isBlank()
                ? receiveLine.batchNo().trim() : line.getBatchNo();
        LocalDate expiryDate = receiveLine.expiryDate() != null
                ? receiveLine.expiryDate() : line.getExpiryDate();
        LocalDate productionDate = receiveLine.productionDate() != null
                ? receiveLine.productionDate() : line.getProductionDate();
        validatePurchaseLine(new PurchaseOrderLineDto(line.getLineId(), line.getSkuId(), batchNo,
                productionDate, expiryDate, 0, 0, line.getUnitCostCents(), 0, line.getPackQty()), true);
        line.setBatchNo(batchNo);
        line.setExpiryDate(expiryDate);
        line.setProductionDate(productionDate);
        int qty = receiveLine.receivedQty();
        if (qty <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "收货数量须显式填写实收件数（0/空不再代全收）：sku=" + line.getSkuId());
        }
        if (qty > line.getOrderedQty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "收货数量不合法");
        }
        if (qty < line.getReceivedQty()) {
            // 累计收货回退不是幂等重放：此前静默 return 0 回成功，运营以为已冲正。
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "累计收货数量不能小于已收数量：sku=" + line.getSkuId());
        }
        if (qty == line.getReceivedQty()) {
            return 0L;
        }
        int deltaCases = qty - line.getReceivedQty();

        // CB-061：采购按件（箱）、库存/销售按支，成本按支折。
        // orderedQty/receivedQty 以「件」为单位，入库时需换算为「支」。
        int packQty = line.getPackQty() > 0 ? line.getPackQty() : 1;
        // R19-11：入参侧已有上限，这里兜历史脏数据（老单 packQty 可能是夸张值）——
        // multiplyExact 溢出即 400，绝不把回绕结果写进库存。
        int stockDeltaPieces;
        try {
            stockDeltaPieces = Math.multiplyExact(deltaCases, packQty);
        } catch (ArithmeticException overflow) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "入库件数换算溢出：件数 " + deltaCases + " × 件装数 " + packQty);
        }

        // 历史分配由 V510 从收货流水回填；新旧混合收货前先校验旧总量，
        // 不完整/歧义台账直接 409，绝不能拿新分配覆盖后继续猜仓批。
        List<PurchaseReceiveAllocation> allocations =
                purchaseReceiveAllocationMapper.findByPurchaseLineIdForUpdate(line.getLineId());
        validateAllocationTotals(line, allocations);

        // 成本折算（第10轮批次3）：unitCostCents 为「每件成本」。每支展示价用整数
        // 分摊（余数不丢的口径在总成本）：本次总成本 = 件数 × 每件价精确传递，
        // 仓库批次以 cost_remaining_cents 携带，扣减时精确分摊。旧 float 取整
        // （100分/3支→33，1分/24支→0）会丢余数甚至记 0。
        long totalCostCents = (long) deltaCases * line.getUnitCostCents();
        int unitCostPerPiece = (int) com.aicabinet.trade.support.BatchCostAllocator.allocate(
                totalCostCents, stockDeltaPieces, 1);

        QualityResult quality = inspectPurchaseLine(line, deltaCases);
        if (!quality.accepted()) {
            // R6-H1：本事务将因下方 CONFLICT 回滚 —— 原写法「save 留痕+throw」是死写，
            // 拒收零留痕。改走 REQUIRES_NEW 独立事务的审计行（operatorId 为收货操作人）。
            auditService.appendLogIndependent(operatorId, "PURCHASE_QUALITY_REJECTED", "PURCHASE_ORDER",
                    String.valueOf(order.getPurchaseOrderId()),
                    "sku=" + line.getSkuId() + " qty=" + deltaCases + " reason=" + quality.note());
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "purchase quality rejected sku=" + line.getSkuId() + " reason=" + quality.note());
        }
        line.setReceivedQty(qty);
        line.setQualityStatus("PASSED");
        line.setQualityNote(quality.note());
        line.setRejectedQty(0);
        purchaseOrderLineRepository.save(line);
        warehouseService.receivePurchaseStock(new WarehouseService.PurchaseReceiveCommand(
                warehouseId,
                new WarehouseService.LotSpec(line.getSkuId(), line.getBatchNo(),
                        line.getProductionDate(), line.getExpiryDate()),
                stockDeltaPieces,  // 库存以支为单位
                unitCostPerPiece,   // 成本按支计算
                operatorId,
                BIZ_PURCHASE_ORDER,
                String.valueOf(order.getPurchaseOrderId()),
                totalCostCents));
        PurchaseReceiveAllocation allocation = new PurchaseReceiveAllocation();
        allocation.setPurchaseOrderId(order.getPurchaseOrderId());
        allocation.setPurchaseLineId(line.getLineId());
        allocation.setSkuId(line.getSkuId());
        allocation.setWarehouseId(warehouseId);
        allocation.setBatchNo(line.getBatchNo());
        allocation.setReceivedQty(stockDeltaPieces);
        allocation.setReturnedQty(0);
        allocation.setCreatedAt(Instant.now());
        purchaseReceiveAllocationMapper.save(allocation);
        return (long) deltaCases * line.getUnitCostCents();
    }

    private void finalizePurchaseOrderReceive(Long operatorId, Long purchaseOrderId, PurchaseOrder order,
                                              ReceivePurchaseOrderRequest request, String receiveWarehouseId,
                                              long receivedValueCents) {
        boolean allReceived = purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(purchaseOrderId)
                .stream()
                .allMatch(line -> line.getReceivedQty() >= line.getOrderedQty());
        order.setStatus(allReceived ? "RECEIVED" : PARTIAL_RECEIVED);
        if (allReceived) {
            order.setReceivedAt(Instant.now());
        }
        // 收货备注进审计，不覆盖采购单原备注（此前整单备注被收货备注冲掉且无留痕）。
        if (receivedValueCents > 0) {
            auditService.appendLog(operatorId, "PURCHASE_ORDER_RECEIVE", BIZ_PURCHASE_ORDER,
                    String.valueOf(purchaseOrderId),
                    "warehouse=" + receiveWarehouseId + " valueCents=" + receivedValueCents
                            + " status=" + order.getStatus()
                            + (request.notes() == null || request.notes().isBlank()
                                    ? "" : " notes=" + request.notes().trim()));
        }
        // 实际收货仓回写订单，保证后续退货从同一仓扣减（H33）
        if (!receiveWarehouseId.equals(order.getWarehouseId())) {
            log.warn("purchase order receive warehouse changed orderId={} from={} to={}",
                    purchaseOrderId, order.getWarehouseId(), receiveWarehouseId);
            order.setWarehouseId(receiveWarehouseId);
        }
        supplierPayableService.recordReceive(operatorId, order, receivedValueCents);
    }

    private String resolveReceiveWarehouse(PurchaseOrder order, ReceivePurchaseOrderRequest request) {
        String target = request.receiveWarehouseId() == null || request.receiveWarehouseId().isBlank()
                ? order.getWarehouseId()
                : request.receiveWarehouseId().trim();
        if (target == null || target.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "收货仓库未指定");
        }
        // 审计 P2-5：运营侧转投收货仓同样必须「已指定负责人」——货收入无主仓后
        // resolveOutboundWarehouseId 会拒绝从无主仓出库，库存就此搁浅。
        Warehouse targetWarehouse = warehouseRepository.findById(target)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "仓库不存在"));
        requireManagedWarehouse(targetWarehouse);
        return target;
    }

    private PurchaseOrderLine matchLine(List<PurchaseOrderLine> existing, PurchaseOrderLineDto dto) {
        if (dto.lineId() != null) {
            return existing.stream()
                    .filter(l -> dto.lineId().equals(l.getLineId()))
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, PURCHASE_LINE_NOT_FOUND));
        }
        // P1-1：批次可空且收货可覆盖——请求批次先按 sku+batch 精确匹配；
        // 失配（覆盖场景：请求带的是新批次）回退按 sku 匹配，同 sku 多行须传 lineId
        List<PurchaseOrderLine> bySku = existing.stream()
                .filter(l -> l.getSkuId().equals(dto.skuId()))
                .toList();
        if (dto.batchNo() != null && !dto.batchNo().isBlank()) {
            java.util.Optional<PurchaseOrderLine> exact = bySku.stream()
                    .filter(l -> dto.batchNo().equals(l.getBatchNo()))
                    .findFirst();
            if (exact.isPresent()) {
                return exact.get();
            }
        }
        if (bySku.size() > 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "同商品存在多行，请按 lineId 指定收货行: " + dto.skuId());
        }
        return bySku.stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, PURCHASE_LINE_NOT_FOUND));
    }

    /**
     * P1-1：批次/效期两段语义——下单（receiving=false）选填（预估批次可填），
     * 收货（receiving=true）必填且可覆盖（真实采购到货验收时才知道批次）。
     */
    private void validatePurchaseLine(PurchaseOrderLineDto dto, boolean receiving) {
        if (dto.skuId() == null || dto.skuId().isBlank()) throw bad("skuId required");
        // SKU 存在性只在下单路径校验：收货行必然引用已存在的订单行（SKU 下单时已验），
        // 收货重验会改变行为（P1-1 引入收货校验时误带出，CI ProcurementReceiveWarehouseTest 抓出）
        if (!receiving && !skuCatalogRepository.existsById(dto.skuId().trim())) {
            throw bad("sku not found: " + dto.skuId());
        }
        if (receiving) {
            if (dto.batchNo() == null || dto.batchNo().isBlank()) throw bad("批次号必填：下单未填时须在收货时录入");
            if (dto.expiryDate() == null) throw bad("到期日期必填：下单未填时须在收货时录入");
        } else if (dto.batchNo() != null && dto.batchNo().isBlank()) {
            throw bad("batchNo cannot be blank (omit instead)");
        }
        if (dto.expiryDate() != null && !dto.expiryDate().isAfter(LocalDate.now())) {
            throw bad("expiryDate must be in future");
        }
        if (dto.productionDate() != null && dto.expiryDate() != null
                && dto.productionDate().isAfter(dto.expiryDate())) {
            throw bad("productionDate cannot be after expiryDate");
        }
        if (!receiving && dto.orderedQty() <= 0) throw bad("orderedQty must be positive");
        if (dto.unitCostCents() <= 0) throw bad("unitCostCents must be positive");
        // R19-11（2026-11-12）：件装数无上界时，deltaCases * packQty 的 int 乘法会静默回绕
        // （100000 件 × 50000 支 = 5e9 → +705,032,704 支），库存被凭空抬高。
        // 上限是**自己的设计判断**：件装数 1000 支/件、单行 1000 万支都远超真实采购规模。
        if (dto.packQty() > MAX_PACK_QTY) {
            throw bad("packQty 超过上限 " + MAX_PACK_QTY);
        }
        long pieces = (long) dto.orderedQty() * Math.max(1, dto.packQty());
        if (pieces > MAX_STOCK_DELTA_PIECES) {
            throw bad("单行入库支数 " + pieces + " 超过上限 " + MAX_STOCK_DELTA_PIECES);
        }
    }

    /** 单行件装数上限（支/件）：真实采购远低于此值，仅用于挡住溢出型入参。 */
    private static final int MAX_PACK_QTY = 1000;
    /** 单行入库支数上限：与 int 列域留足余量，同时保证 int 乘法不接近回绕点。 */
    private static final long MAX_STOCK_DELTA_PIECES = 10_000_000L;

    private QualityResult inspectPurchaseLine(PurchaseOrderLine line, int receiveQty) {
        LocalDate today = LocalDate.now();
        if (line.getExpiryDate() == null) {
            return new QualityResult(false, "EXPIRY_REQUIRED");
        }
        if (!line.getExpiryDate().isAfter(today)) {
            return new QualityResult(false, "EXPIRED");
        }
        if (line.getProductionDate() != null && line.getProductionDate().isAfter(line.getExpiryDate())) {
            return new QualityResult(false, "INVALID_DATE_RANGE");
        }
        if (line.getExpiryDate().isBefore(today.plusDays(7))) {
            return new QualityResult(false, "SHELF_LIFE_TOO_SHORT");
        }
        if (line.getUnitCostCents() <= 0) {
            return new QualityResult(false, "UNIT_COST_REQUIRED");
        }
        if (receiveQty < line.getOrderedQty()) {
            return new QualityResult(true, "PARTIAL_RECEIVE");
        }
        return new QualityResult(true, "OK");
    }

    private record QualityResult(boolean accepted, String note) {}

    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * 引用转名称（2026-12-07 用户要求）：列表/详情一律展示名称，不暴露编号。
     *
     * <p>原实现只回 {@code supplierId}/{@code warehouseId}，名称由前端「先拉全量列表再映射」补齐——
     * 拉不到就静默退化成编号（采购单列表实测出现「供应商 338645532800」）。同族
     * {@link com.aicabinet.common.dto.SupplierPayableDto} 早已带名称，此处对齐。
     * 查不到不抛错（历史脏数据不应让整页 500），回落编号由调用方决定展示。
     */
    private String supplierName(String supplierId) {
        if (supplierId == null || supplierId.isBlank()) {
            return null;
        }
        Supplier supplier = supplierRepository.findById(supplierId).orElse(null);
        return supplier == null ? null : supplier.getSupplierName();
    }

    private String warehouseName(String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            return null;
        }
        Warehouse warehouse = warehouseRepository.findById(warehouseId).orElse(null);
        return warehouse == null ? null : warehouse.getWarehouseName();
    }

    private PurchaseOrderDto toPurchaseDto(PurchaseOrder order) {
        return toPurchaseDto(order, null);
    }

    private PurchaseOrderDto toPurchaseDto(PurchaseOrder order, ApprovalWorkflowService.ApprovalPendingView view) {
        List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderByLineIdAsc(order.getPurchaseOrderId());
        // 商品展示字段（名称/图/单位）按 skuId 一次批量点查回填，禁逐行查目录（N+1）；
        // SKU 已删除（逻辑删除不返回）或查不到时展示字段回落 null，调用方以 skuId 兜底，
        // 历史单不因主数据删除让整页报错（与 supplierName/warehouseName 同口径）。
        java.util.Map<String, SkuCatalog> skuById = lines.isEmpty() ? java.util.Map.of()
                : skuCatalogRepository.findBySkuIds(
                                lines.stream().map(PurchaseOrderLine::getSkuId).distinct().toList())
                        .stream().collect(java.util.stream.Collectors.toMap(
                                SkuCatalog::getSkuId, s -> s, (first, duplicate) -> first));
        return new PurchaseOrderDto(
                order.getPurchaseOrderId(),
                order.getSupplierId(),
                supplierName(order.getSupplierId()),
                order.getWarehouseId(),
                warehouseName(order.getWarehouseId()),
                order.getStatus(),
                order.getRefNo(),
                order.getOperatorId(),
                order.getNotes(),
                order.getCreatedAt(),
                order.getReceivedAt(),
                lines.stream().map(l -> toPurchaseLineDto(l, skuById.get(l.getSkuId()))).toList(),
                view != null ? view.currentNodeName() : null,
                view != null ? view.pendingForUser() : null,
                view != null ? view.pendingAssigneeNames() : List.of(),
                view != null ? view.selfSubmitted() : null,
                view != null ? view.submitterId() : null,
                // 批次2 驳回原因回填：仅 REJECTED 单查审批实例 remark，提交人可见
                "REJECTED".equals(order.getStatus())
                        ? approvalWorkflowService.approvalRejectReason(
                                BIZ_PURCHASE_ORDER, String.valueOf(order.getPurchaseOrderId()))
                                .orElse(null)
                        : null
        );
    }

    private PurchaseOrderLineDto toPurchaseLineDto(PurchaseOrderLine line) {
        return toPurchaseLineDto(line, null);
    }

    /** sku 为 null（SKU 已删除/查不到/入参侧构造）时展示字段回落 null，不抛错。 */
    private PurchaseOrderLineDto toPurchaseLineDto(PurchaseOrderLine line, SkuCatalog sku) {
        return new PurchaseOrderLineDto(
                line.getLineId(), line.getSkuId(), line.getBatchNo(),
                line.getProductionDate(), line.getExpiryDate(),
                line.getOrderedQty(), line.getReceivedQty(), line.getUnitCostCents(),
                line.getReturnedQty(), line.getPackQty(),
                sku != null ? sku.getSkuName() : null,
                sku != null ? sku.getImageUrl() : null,
                sku != null ? sku.getUnit() : null
        );
    }

    private PurchaseReturnDto toPurchaseReturnDto(PurchaseReturn ret) {
        return new PurchaseReturnDto(
                ret.getReturnId(),
                ret.getPurchaseOrderId(),
                ret.getWarehouseId(),
                warehouseName(ret.getWarehouseId()),
                ret.getSupplierId(),
                supplierName(ret.getSupplierId()),
                ret.getStatus(),
                ret.getNotes(),
                // V318：归因字段必须回传，否则前端看不到「填了没有」，
                // 分类会退化成永远为空的死字段。
                ret.getReasonCategory(),
                ret.getResponsibleParty(),
                ret.getDefectiveFlag(),
                ret.getOperatorId(),
                ret.getCreatedAt(),
                purchaseReturnLineRepository.findByReturnIdOrderByLineIdAsc(ret.getReturnId()).stream()
                        .map(l -> new PurchaseReturnLineDto(
                                l.getLineId(), l.getPurchaseLineId(), l.getSkuId(), l.getBatchNo(), l.getQuantity(),
                                l.getSourceAllocationId(), l.getSourceBinId()))
                        .toList()
        );
    }

    /**
     * 脱敏车道：供应商 DTO 一律后端脱敏（列表/卫星仓/保存回执同口径，与商户列表
     * 一致），不再靠前端遮罩——此前 contactPhone/证照号/证照图 URL 明文下发，
     * CSV 导出也随之落盘。编辑回传掩码由 {@link #keepIfMasked} 保原值。
     */
    private SupplierDto toSupplierDto(Supplier supplier) {
        return new SupplierDto(
                supplier.getSupplierId(), supplier.getSupplierName(),
                com.aicabinet.common.util.SensitiveMask.name(supplier.getContactName()),
                com.aicabinet.common.util.PhoneMask.mask(supplier.getContactPhone()),
                supplier.getStatus(),
                supplier.getPaymentTermsDays(), supplier.getCreditLimitCents(), supplier.getCreatedAt(),
                com.aicabinet.common.util.SensitiveMask.identifier(supplier.getBusinessLicenseNo()),
                com.aicabinet.common.util.SensitiveMask.identifier(supplier.getFoodBusinessLicenseNo()),
                supplier.getLicenseValidUntil(),
                com.aicabinet.common.util.SensitiveMask.url(supplier.getLicenseImageUrl()),
                supplier.getCredentialGraceUntil()
        );
    }

    /** null=未提供保留存量，空串=明确清空；掩码星号视为未修改保原值，无存量时拒绝掩码落库。 */
    private static String keepIfMasked(String incoming, String existing) {
        if (incoming == null) return existing;
        String trimmed = trimToNull(incoming);
        if (trimmed != null && trimmed.contains("*")) {
            if (existing != null && !existing.isBlank()) {
                return existing;
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "脱敏值不能直接保存，请填写完整信息");
        }
        return trimmed;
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

    /** 归因枚举落库口径为大写（validateEnumOrNull），指纹同口径归一防大小写误判异载荷。 */
    private static String upperOrNull(String value) {
        String trimmed = trimToNull(value);
        return trimmed == null ? null : trimmed.toUpperCase();
    } 

    /** 归因字段可空（未分类）但不可任意值：脏枚举会污染退货原因/责任方统计且前端无标签。 */
    private static String validateEnumOrNull(String value, java.util.Set<String> allowed, String label) {
        String trimmed = trimToNull(value);
        if (trimmed == null) return null;
        String normalized = trimmed.toUpperCase();
        if (!allowed.contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "不合法：" + trimmed);
        }
        return normalized;
    }

    private PurchaseOrderDto persistNewPurchaseOrder(
            Long operatorId, CreatePurchaseOrderRequest request, String warehouseId) {
        Supplier supplier = supplierRepository.findById(required(request.supplierId(), "supplierId"))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "supplier not found"));
        if (!"ACTIVE".equalsIgnoreCase(supplier.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "supplier inactive");
        }
        if (request.lines() == null || request.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "purchase lines required");
        }

        PurchaseOrder order = new PurchaseOrder();
        order.setSupplierId(supplier.getSupplierId());
        order.setWarehouseId(warehouseId);
        order.setRefNo(trimToNull(request.refNo()));
        order.setNotes(trimToNull(request.notes()));
        order.setOperatorId(operatorId);
        order.setStatus(PENDING_APPROVAL);
        order = purchaseOrderRepository.save(order);
        if (order.getRefNo() == null || order.getRefNo().isBlank()) {
            order.setRefNo(String.valueOf(order.getPurchaseOrderId()));
            order = purchaseOrderRepository.save(order);
        }

        for (PurchaseOrderLineDto lineDto : request.lines()) {
            validatePurchaseLine(lineDto, false);
            PurchaseOrderLine line = new PurchaseOrderLine();
            line.setPurchaseOrderId(order.getPurchaseOrderId());
            line.setSkuId(lineDto.skuId().trim());
            line.setBatchNo(trimToNull(lineDto.batchNo()));
            line.setProductionDate(lineDto.productionDate());
            line.setExpiryDate(lineDto.expiryDate());
            line.setOrderedQty(lineDto.orderedQty());
            line.setReceivedQty(0);
            line.setReturnedQty(0);
            line.setUnitCostCents(lineDto.unitCostCents());
            // CB-061：快照件装数（防止后续修改 SKU 主数据导致历史订单换算错乱）
            line.setPackQty(lineDto.packQty() > 0 ? lineDto.packQty() : 1);
            purchaseOrderLineRepository.save(line);
        }
        approvalWorkflowService.start(
                BIZ_PURCHASE_ORDER,
                String.valueOf(order.getPurchaseOrderId()),
                operatorId,
                "采购单 " + order.getRefNo());
        // S9 P2：采购建单成功留痕（商户分仓采购与运营采购共用本入口）
        auditService.appendLog(operatorId, "PURCHASE_ORDER_CREATE", "PURCHASE_ORDER",
                String.valueOf(order.getPurchaseOrderId()),
                "supplier=" + order.getSupplierId() + " warehouse=" + order.getWarehouseId()
                        + " lines=" + request.lines().size());
        return toPurchaseDto(order);
    }

    private Warehouse requireOperatorManagedWarehouse(Long operatorId) {
        return warehouseRepository.findFirstActiveByManagerUserId(operatorId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, ApiMessages.SATELLITE_WAREHOUSE_REQUIRED));
    }

    /**
     * 本人负责的全部启用分仓（warehouse_manager 集合）。此前卫星采购只认按仓号
     * 排序的第一仓：负责人同时管多仓时，其余仓的采购单在商户端不可见、不可
     * 收货（后台建的待收货单只剩撤回/无收货入口，2026-12-29 验收）。列表/收货/
     * 撤回一律按「单据仓 ∈ 本人负责仓集合」判定，集合外 fail-closed。
     */
    private List<Warehouse> operatorManagedWarehouses(Long operatorId) {
        List<Warehouse> warehouses = warehouseRepository.findActiveByManagerUserId(operatorId);
        if (warehouses != null && !warehouses.isEmpty()) {
            return warehouses;
        }
        return warehouseRepository.findFirstActiveByManagerUserId(operatorId)
                .map(List::of)
                .orElseGet(List::of);
    }

    private List<Warehouse> requireOperatorManagedWarehouses(Long operatorId) {
        List<Warehouse> warehouses = operatorManagedWarehouses(operatorId);
        if (warehouses.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, ApiMessages.SATELLITE_WAREHOUSE_REQUIRED);
        }
        return warehouses;
    }

    private boolean isOperatorManagedWarehouse(Long operatorId, String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            return false;
        }
        return operatorManagedWarehouses(operatorId).stream()
                .anyMatch(w -> warehouseId.trim().equals(w.getWarehouseId()));
    }

    private List<PurchaseOrderLineDto> fillSatelliteLineCosts(List<PurchaseOrderLineDto> lines) {
        if (lines == null) {
            return List.of();
        }
        // 目录价批量点查（禁逐行 findById N+1）；报错仍按行序判定，口径不变。
        java.util.Map<String, SkuCatalog> skuById = lines.isEmpty() ? java.util.Map.of()
                : skuCatalogRepository.findBySkuIds(
                        lines.stream()
                                .map(l -> l.skuId() == null ? null : l.skuId().trim())
                                .filter(id -> id != null && !id.isEmpty())
                                .distinct().toList())
                .stream().collect(java.util.stream.Collectors.toMap(
                        SkuCatalog::getSkuId, s -> s, (first, duplicate) -> first));
        return lines.stream().map(line -> {
            if (line.skuId() == null || line.skuId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品未指定，无法下单");
            }
            // 审计 P1-8：分仓采购单价一律以服务端目录价为准。请求里的 unitCostCents 不作信任——
            // 该路径面向无 ops:procurement:edit 权限的补货员，客户端传正单价照单全收会扭曲
            // 供应商应付（receivedValueCents → recordReceive）与成本口径。
            // packQty 同理不信客户端：件装数决定收货件→支换算与每支成本，客户端传小
            // 会少入库存、传大则凭空抬高库存；一律取服务端 SKU 快照落订单行。
            SkuCatalog sku = skuById.get(line.skuId().trim());
            if (sku == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "商品未维护采购价，无法下单");
            }
            int cost = catalogUnitCost(sku);
            return new PurchaseOrderLineDto(
                    line.lineId(),
                    line.skuId(),
                    line.batchNo(),
                    line.productionDate(),
                    line.expiryDate(),
                    line.orderedQty(),
                    line.receivedQty(),
                    cost,
                    line.returnedQty(),
                    Math.max(1, sku.getPackQty()),
                    sku.getSkuName(),
                    sku.getImageUrl(),
                    sku.getUnit());
        }).toList();
    }

    private static int catalogUnitCost(SkuCatalog sku) {
        if (sku.getPurchaseCostCents() != null && sku.getPurchaseCostCents() > 0) {
            return sku.getPurchaseCostCents();
        }
        // 审计批次4（原 P3 升 P2）：售价兜底会把零售价当采购成本，虚增供应商应付与损耗
        // 金额口径。Demo 种子/后台建 SKU 均已要求采购价，缺失即数据不完整——阻断下单
        // 而非兜底（先补目录采购价再采购）。
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "商品「" + sku.getSkuName() + "」未维护采购价，请先在商品目录补录后再采购");
    }

    /**
     * 日常采购必须入「已指定负责人」的分仓。
     * 未传仓库时，默认当前操作人作为负责人的仓；没有则拒绝（禁止落到无主中心仓）。
     */
    private String resolveManagedWarehouseId(Long operatorId, String requested) {
        if (requested != null && !requested.isBlank()) {
            Warehouse warehouse = warehouseRepository.findById(requested.trim())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "仓库不存在"));
            requireManagedWarehouse(warehouse);
            return warehouse.getWarehouseId();
        }
        return warehouseRepository.findFirstActiveByManagerUserId(operatorId)
                .map(Warehouse::getWarehouseId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "没有已指定负责人的分仓，请先在仓库概览绑定负责人"));
    }

    /** V412：负责人是集合（warehouse_manager），只要有任意一位即可作为日常采购入库仓。 */
    private void requireManagedWarehouse(Warehouse warehouse) {
        if (!warehouseService.hasAnyManager(warehouse.getWarehouseId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该仓库未指定负责人，不能作为日常采购入库仓");
        }
    }

    private void requireWarehouseRead(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:procurement:list");
    }

    private void requireWarehouseWrite(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:procurement:edit");
    }

    static String purchaseOrderLockKey(Long purchaseOrderId) {
        return "procurement:po:" + purchaseOrderId;
    }

    private <T> T runWithPurchaseOrderLock(Long purchaseOrderId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(purchaseOrderLockKey(purchaseOrderId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "采购单处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(purchaseOrderLockKey(purchaseOrderId));
        }
    }
}
