package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.SkuCatalogDto;
import com.aicabinet.common.dto.UpsertSkuRequest;
import com.aicabinet.trade.domain.AliyunCategoryMapping;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.AliyunCategoryMappingMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.SkuIds;
import com.aicabinet.trade.support.SkuPriceBounds;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

/**
 * 运营 SKU 目录管理（原 AdminDashboardService 商品簇）。
 * Pass 3F：Analytics/Device 之后的低风险切片。
 */
@Service
public class OpsCatalogAdminService {

    private final PermissionService permissionService;
    private final SkuCatalogMapper skuCatalogRepository;
    private final AliyunCategoryMappingMapper aliyunCategoryMappingRepository;
    private final UserInfoMapper userInfoRepository;
    private final AdminAuditService auditService;
    private final FileAttachmentService fileAttachmentService;
    private final SkuSceneLimitService skuSceneLimitService;
    /** 召回回收任务用（setter 可选注入，手工构造零改动）。 */
    private com.aicabinet.trade.mapper.DeviceSkuInventoryMapper deviceInventoryMapper;
    private com.aicabinet.trade.mapper.ReplenishmentTaskMapper replenishmentTaskMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRecallMappers(com.aicabinet.trade.mapper.DeviceSkuInventoryMapper deviceInventoryMapper,
                          com.aicabinet.trade.mapper.ReplenishmentTaskMapper replenishmentTaskMapper) {
        this.deviceInventoryMapper = deviceInventoryMapper;
        this.replenishmentTaskMapper = replenishmentTaskMapper;
    }

    /** V612 召回通知已购消费者用（setter 可选注入，手工构造零改动）。 */
    private com.aicabinet.trade.mapper.CabinetOrderLineMapper orderLineMapper;
    private com.aicabinet.trade.mapper.CabinetOrderMapper orderMapper;
    private NotificationService notificationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRecallNotifyDeps(com.aicabinet.trade.mapper.CabinetOrderLineMapper orderLineMapper,
                             com.aicabinet.trade.mapper.CabinetOrderMapper orderMapper,
                             NotificationService notificationService) {
        this.orderLineMapper = orderLineMapper;
        this.orderMapper = orderMapper;
        this.notificationService = notificationService;
    }

    public OpsCatalogAdminService(PermissionService permissionService,
                                  SkuCatalogMapper skuCatalogRepository,
                                  AliyunCategoryMappingMapper aliyunCategoryMappingRepository,
                                  UserInfoMapper userInfoRepository,
                                  AdminAuditService auditService,
                                  FileAttachmentService fileAttachmentService,
                                  SkuSceneLimitService skuSceneLimitService) {
        this.permissionService = permissionService;
        this.skuCatalogRepository = skuCatalogRepository;
        this.aliyunCategoryMappingRepository = aliyunCategoryMappingRepository;
        this.userInfoRepository = userInfoRepository;
        this.auditService = auditService;
        this.fileAttachmentService = fileAttachmentService;
        this.skuSceneLimitService = skuSceneLimitService;
    }

    public List<SkuCatalogDto> listSkus(Long operatorId) {
        return listSkus(operatorId, null, null, null, null);
    }

    @Transactional(readOnly = true)
    public List<SkuCatalogDto> listSkus(Long operatorId, String q, String status, String category) {
        return listSkus(operatorId, q, status, category, null);
    }

    @Transactional(readOnly = true)
    public List<SkuCatalogDto> listSkus(
            Long operatorId, String q, String status, String category, String operationScope) {
        permissionService.requireAnyPermission(operatorId, "ops:sku:list", "ops:replenishment:list", "ops:warehouse:list");
        return listSkusPage(operatorId, q, status, category, operationScope, 0, 500).items();
    }

    @Transactional(readOnly = true)
    public PageResult<SkuCatalogDto> listSkusPage(
            Long operatorId, String q, String status, String category, int page, int size) {
        return listSkusPage(operatorId, q, status, category, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<SkuCatalogDto> listSkusPage(
            Long operatorId, String q, String status, String category,
            String operationScope, int page, int size) {
        return listSkusPage(operatorId, q, status, category, operationScope, page, size, null);
    }

    /** sortDir = asc/desc：商品管理列表按添加时间排序；null 保持既有 SKU 编号升序。 */
    @Transactional(readOnly = true)
    public PageResult<SkuCatalogDto> listSkusPage(
            Long operatorId, String q, String status, String category,
            String operationScope, int page, int size, String sortDir) {
        return listSkusPage(operatorId, q, status, category, null, operationScope, page, size, sortDir);
    }

    /**
     * categoryLabel：类目筛选同时按字典键值与标签命中（历史行存标签、新行存键值），
     * 见 {@link SkuCatalogMapper#search(String, String, String, String, String, int, int, String)}。
     */
    @Transactional(readOnly = true)
    public PageResult<SkuCatalogDto> listSkusPage(
            Long operatorId, String q, String status, String category, String categoryLabel,
            String operationScope, int page, int size, String sortDir) {
        permissionService.requireAnyPermission(operatorId, "ops:sku:list", "ops:replenishment:list", "ops:warehouse:list");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 500);
        var result = skuCatalogRepository.search(q, status, category, categoryLabel, operationScope, p, s, sortDir);
        // 商品×场景限额批量回填（CB-049 扩展）：一查全量，避免 N+1
        var limits = skuSceneLimitService.limitsBySku(
                result.getRecords().stream().map(SkuCatalog::getSkuId).toList());
        List<SkuCatalogDto> items = result.getRecords().stream()
                .map(sku -> sku.toDto(limits.get(sku.getSkuId())))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional
    public SkuCatalogDto createSku(Long operatorId, UpsertSkuRequest request) {
        permissionService.requirePermission(operatorId, "ops:sku:edit");
        AllocatedSkuId allocated = allocateSkuId(request.skuId());
        String barcode = trimToNull(request.barcode());
        assertBarcodeUnique(barcode, null);
        assertNameSpecUnique(request.skuName(), request.spec(), null);
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId(allocated.skuId());
        sku.setSkuCode(allocated.skuCode());
        applySkuRequest(sku, request);
        syncSkuCategoryId(sku);
        touchSkuUpdater(sku, operatorId);
        if (sku.getCreatedAt() == null) {
            sku.setCreatedAt(Instant.now());
        }
        skuCatalogRepository.save(sku);
        // 商品×场景限额（CB-049 扩展）：新建必须至少配一个场景；整单替换
        skuSceneLimitService.validateRequestItems(request.sceneLimits());
        skuSceneLimitService.replaceLimits(sku.getSkuId(), request.sceneLimits());
        auditService.appendLog(operatorId, "SKU_CREATE", "SKU", sku.getSkuId(),
                "code=" + sku.getSkuCode() + " " + sku.getSkuName() + " price=" + sku.getPriceCents());
        return sku.toDto(request.sceneLimits());
    }

    /**
     * 商品召回（2026-12-24 拍板）：立即停售（status=INACTIVE，读面按 ACTIVE 过滤）
     * + 对每台仍有账面库存的柜生成 HIGH 回收任务（复用补货任务表，notes 标 RECALL，
     * dueAt=now+24h）。普通下架默认停补卖完为止，不走此路。
     *
     * @return 生成回收任务数
     */
    @Transactional
    public int recallSku(Long operatorId, String skuId, String reason) {
        permissionService.requirePermission(operatorId, "ops:sku:edit");
        SkuCatalog sku = skuCatalogRepository.findById(skuId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, ApiMessages.SKU_NOT_FOUND));
        sku.setStatus("INACTIVE");
        sku.setOffShelfMode("RECALL");
        sku.setRecalledAt(Instant.now());
        touchSkuUpdater(sku, operatorId);
        skuCatalogRepository.save(sku);
        int created = 0;
        if (deviceInventoryMapper != null && replenishmentTaskMapper != null) {
            var rows = deviceInventoryMapper.selectList(
                    Wrappers.<com.aicabinet.trade.domain.DeviceSkuInventory>lambdaQuery()
                            .eq(com.aicabinet.trade.domain.DeviceSkuInventory::getSkuId, skuId)
                            .gt(com.aicabinet.trade.domain.DeviceSkuInventory::getQuantity, 0));
            if (rows != null) {
                for (var row : rows) {
                    var task = new com.aicabinet.trade.domain.ReplenishmentTask();
                    task.setDeviceId(row.getDeviceId());
                    task.setStatus("PENDING");
                    task.setPriority("HIGH");
                    task.setDueAt(Instant.now().plus(24, java.time.temporal.ChronoUnit.HOURS));
                    task.setNotes("RECALL 商品召回回收 sku=" + skuId + " qty=" + row.getQuantity()
                            + (reason == null || reason.isBlank() ? "" : " 原因：" + reason.trim()));
                    task.setCreatedAt(Instant.now());
                    replenishmentTaskMapper.insert(task);
                    created++;
                }
            }
        }
        int notified = notifyRecallPurchasers(sku, reason);
        auditService.appendLog(operatorId, "SKU_RECALL", "SKU", skuId,
                "recallTasks=" + created + " recallNotified=" + notified
                        + (reason == null ? "" : " reason=" + reason));
        return created;
    }

    /**
     * V612 召回通知已购消费者：按 SKU 反查订单行（含批次号汇总进正文），
     * 按订单去重发站内信直发（模板缺失也不丢，category=SAFETY 不走营销闸）。
     * 幂等键 sku-recall:{skuId}:{orderId}，重复召回同一订单不重复推送；
     * 新订单（再次上架后购买）订单号不同，仍会收到。单条失败不回滚召回本身。
     *
     * @return 本次尝试通知的订单数
     */
    int notifyRecallPurchasers(SkuCatalog sku, String reason) {
        if (orderLineMapper == null || orderMapper == null || notificationService == null) {
            return 0;
        }
        var lines = orderLineMapper.selectList(
                Wrappers.<com.aicabinet.trade.domain.CabinetOrderLine>lambdaQuery()
                        .eq(com.aicabinet.trade.domain.CabinetOrderLine::getSkuId, sku.getSkuId())
                        .orderByDesc(com.aicabinet.trade.domain.CabinetOrderLine::getId)
                        .last("LIMIT 5000"));
        if (lines == null || lines.isEmpty()) {
            return 0;
        }
        var batchesByOrder = new java.util.LinkedHashMap<String, java.util.LinkedHashSet<String>>();
        for (var line : lines) {
            if (line.getOrderId() == null || line.getOrderId().isBlank()) {
                continue;
            }
            var batches = batchesByOrder.computeIfAbsent(line.getOrderId(),
                    k -> new java.util.LinkedHashSet<>());
            if (line.getBatchNo() != null && !line.getBatchNo().isBlank()) {
                batches.add(line.getBatchNo().trim());
            }
        }
        int notified = 0;
        for (var entry : batchesByOrder.entrySet()) {
            String orderId = entry.getKey();
            try {
                var order = orderMapper.findById(orderId).orElse(null);
                if (order == null || order.getUserId() == null
                        || "CANCELLED".equalsIgnoreCase(order.getStatus())) {
                    continue;
                }
                String batchText = entry.getValue().isEmpty()
                        ? "" : "（批次 " + String.join("、", entry.getValue()) + "）";
                String reasonText = reason == null || reason.isBlank()
                        ? "" : "，原因：" + reason.trim();
                String traceText = sku.getManufacturer() == null || sku.getManufacturer().isBlank()
                        ? "" : "生产厂家：" + sku.getManufacturer()
                        + (sku.getProductionLicenseNo() == null
                                || sku.getProductionLicenseNo().isBlank()
                                ? "" : "，生产许可证号：" + sku.getProductionLicenseNo()) + "。";
                notificationService.notifyConsumerDirectInApp(
                        order.getUserId(), "sku_recall_safety",
                        "商品召回通知：" + sku.getSkuName(),
                        "您购买的「" + sku.getSkuName() + "" + batchText + "（订单 " + orderId
                                + "）已被召回" + reasonText + "。请勿食用/使用该商品，可联系客服办理退款。"
                                + traceText,
                        "SKU_RECALL", orderId,
                        "sku-recall:" + sku.getSkuId() + ":" + orderId);
                notified++;
            } catch (Exception e) {
                // 单个消费者通知失败不回滚召回停售/回收任务；幂等键保证重试召回可补发未成功的。
                org.slf4j.LoggerFactory.getLogger(OpsCatalogAdminService.class)
                        .warn("recall notify failed skuId={} orderId={}", sku.getSkuId(), orderId, e);
            }
        }
        return notified;
    }

    @Transactional
    public SkuCatalogDto updateSku(Long operatorId, String skuId, UpsertSkuRequest request) {
        permissionService.requirePermission(operatorId, "ops:sku:edit");
        SkuCatalog sku = skuCatalogRepository.findById(skuId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SKU_NOT_FOUND));
        String oldImageUrl = sku.getImageUrl();
        // 审计留痕取改前值：status 变化（上下架）此前完全无痕（MA-R1 下架无留痕），先存快照
        String beforeStatus = sku.getStatus();
        Integer beforePriceCents = sku.getPriceCents();
        String beforeCategory = sku.getCategory();
        String barcode = trimToNull(request.barcode());
        assertBarcodeUnique(barcode, skuId);
        assertNameSpecUnique(request.skuName(), request.spec(), skuId);
        applySkuRequest(sku, request);
        syncSkuCategoryId(sku);
        touchSkuUpdater(sku, operatorId);
        skuCatalogRepository.save(sku);
        // R2-E1：save=updateById 默认跳过 null ⇒ 「清除主图/描述/分类/条码/品牌」不会落库。
        // 必须先用显式 UPDATE 把清空写进库，再释放旧图（顺序反了就是「文件已删、URL 还在」的悬空引用）。
        // 只处理**请求里明确给了值的字段**（含空串=清空）：字段缺省(null)仍按「不改」处理，
        // 保留 CSV/局部更新等调用方的既有语义。
        clearExplicitlyBlankColumns(sku, request);
        // 编辑路径：sceneLimits=null = 未提供（CSV 导入等局部更新）→ 保留既有限额；
        // 非 null（含空数组）= 整单替换（空数组被 validateRequestItems 拒绝，场景不可清空）
        if (request.sceneLimits() != null) {
            skuSceneLimitService.replaceLimits(sku.getSkuId(), request.sceneLimits());
        }
        String newImageUrl = trimToNull(request.imageUrl());
        // R15-L1：uploadSkuImage 按 sha256 去重——多个 SKU 共用同一 fileId，而
        // releaseSkuImageIfUnused 的存活判定只数 file_attachment 行（去重后恒 1 行），
        // 档案层零引用计数 ⇒ 换 B 的图会物理删掉 A 还在用的图（跨 SKU 悬空引用）。
        // 故释放前必须判档案层存活：任何 SKU（**含自己**——imageUrl=null=不改的请求
        // 也会走到 release，此时自己仍引用旧图，不得删）仍引用该 URL 就只换引用不删对象。
        // 以释放时刻的库态为准（clearExplicitlyBlankColumns 已先行落库，清空场景不受影响）。
        if (oldImageUrl != null && !oldImageUrl.equals(newImageUrl)
                && !skuCatalogRepository.existsByImageUrl(oldImageUrl, null)) {
            fileAttachmentService.releaseSkuImageIfUnused(oldImageUrl);
        }
        // MA-R1：status/price/category 变化此前完全无痕（100016-18 何时下架全靠猜），逐字段记前后值
        StringBuilder changed = new StringBuilder();
        if (!java.util.Objects.equals(beforeStatus, sku.getStatus())) {
            changed.append(" status:").append(beforeStatus).append("->").append(sku.getStatus());
        }
        if (!java.util.Objects.equals(beforePriceCents, sku.getPriceCents())) {
            changed.append(" price:").append(beforePriceCents).append("->").append(sku.getPriceCents());
        }
        if (!java.util.Objects.equals(beforeCategory, sku.getCategory())) {
            changed.append(" category:").append(beforeCategory).append("->").append(sku.getCategory());
        }
        auditService.appendLog(operatorId, "SKU_UPDATE", "SKU", sku.getSkuId(),
                "code=" + sku.getSkuCode() + " " + sku.getSkuName() + " price=" + sku.getPriceCents()
                        + changed);
        return sku.toDto(request.sceneLimits());
    }

    /**
     * R2-E1：把「用户明确清空」的文本列真正写进库。
     *
     * <p>{@code updateById} 默认跳过 null（全仓无 FieldStrategy 覆盖），前端「清除主图」发 '' ⇒
     * trimToNull 后是 null，库里的旧值原地不动；而随后的 {@code releaseSkuImageIfUnused} 已按
     * 「图片已移除」删掉附件行与对象存储文件 ⇒ 商品图 404 且不可恢复。
     * 只处理请求里**出现过**的字段（null=未提供，语义仍是「不改」）。</p>
     */
    private void clearExplicitlyBlankColumns(SkuCatalog sku, UpsertSkuRequest request) {
        var wrapper = Wrappers.<SkuCatalog>lambdaUpdate().eq(SkuCatalog::getSkuId, sku.getSkuId());
        boolean any = false;
        if (request.imageUrl() != null) {
            wrapper.set(SkuCatalog::getImageUrl, sku.getImageUrl());
            any = true;
        }
        if (request.description() != null) {
            wrapper.set(SkuCatalog::getDescription, sku.getDescription());
            any = true;
        }
        if (request.category() != null) {
            wrapper.set(SkuCatalog::getCategory, sku.getCategory());
            wrapper.set(SkuCatalog::getCategoryId, sku.getCategoryId());
            any = true;
        }
        if (request.barcode() != null) {
            wrapper.set(SkuCatalog::getBarcode, sku.getBarcode());
            any = true;
        }
        if (request.brand() != null) {
            wrapper.set(SkuCatalog::getBrand, sku.getBrand());
            any = true;
        }
        // R12-MA-170：经营归属（空=未分类）此前不在清列列表 ⇒ 用户清空后 updateById 跳 null 永不可清
        if (request.operationScope() != null) {
            wrapper.set(SkuCatalog::getOperationScope, sku.getOperationScope());
            any = true;
        }
        if (any) {
            skuCatalogRepository.update(null, wrapper);
        }
    }

    private void assertBarcodeUnique(String barcode, String excludeSkuId) {
        if (skuCatalogRepository.existsByBarcode(barcode, excludeSkuId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SKU_BARCODE_EXISTS);
        }
    }

    private void assertNameSpecUnique(String skuName, String spec, String excludeSkuId) {
        if (skuCatalogRepository.existsByNameAndSpec(skuName, spec, excludeSkuId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SKU_NAME_EXISTS);
        }
    }

    private AllocatedSkuId allocateSkuId(String requested) {
        String trimmed = trimToNull(requested);
        long code;
        String skuId;
        if (trimmed == null) {
            code = skuCatalogRepository.nextSkuCode();
            skuId = SkuIds.fromCode(code);
        } else {
            SkuIds.requireNumeric(trimmed);
            skuId = trimmed;
            code = Long.parseLong(trimmed);
        }
        if (skuCatalogRepository.existsById(skuId) || skuCatalogRepository.existsBySkuCode(code, null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SKU_EXISTS);
        }
        return new AllocatedSkuId(skuId, code);
    }

    private record AllocatedSkuId(String skuId, long skuCode) {}

    static void applySkuRequest(SkuCatalog sku, UpsertSkuRequest request) {
        sku.setSkuName(request.skuName().trim());
        sku.setPriceCents(request.priceCents());
        sku.setWeightGrams(request.weightGrams());
        sku.setVisionEnabled(request.visionEnabled());
        sku.setImageUrl(trimToNull(request.imageUrl()));
        sku.setDescription(trimToNull(request.description()));
        sku.setCategory(trimToNull(request.category()));
        sku.setBarcode(trimToNull(request.barcode()));
        sku.setBrand(trimToNull(request.brand()));
        sku.setSpec(request.spec() == null || request.spec().isBlank() ? "" : request.spec().trim());
        sku.setUnit(request.unit() != null && !request.unit().isBlank() ? request.unit().trim() : "件");
        // CB-061：件装数（每件的支数），用于采购按件、库存/销售按支的换算；默认 1 表示无箱规。
        sku.setPackQty(request.packQty() > 0 ? request.packQty() : 1);
        // 下架只改档案，不清柜×商品账面：货还在柜里，清零会让重新上架时账面凭空 0 ⇒ 过量补货。
        // 出柜是另一个动作（CB-051 removeDeviceSkuInventory / 临期 PullOffTask），读面自己按 ACTIVE 过滤。
        sku.setStatus(request.status());
        // 下架默认停补（卖完为止）；召回走 recallSku 显式动作，不经普通编辑触发。
        if (!"ACTIVE".equalsIgnoreCase(request.status())
                && !"RECALL".equals(sku.getOffShelfMode())) {
            sku.setOffShelfMode("STOP_REPLENISH");
        }
        sku.setShelfLifeDays(request.shelfLifeDays());
        sku.setNearExpiryDays(request.nearExpiryDays());
        sku.setBlockSaleDaysBeforeExpiry(request.blockSaleDaysBeforeExpiry());
        sku.setStorageType(request.storageType());
        sku.setPurchaseCostCents(request.purchaseCostCents());
        sku.setNearExpiryPriceCents(request.nearExpiryPriceCents());
        if (request.minChargeConfidence() != null) {
            sku.setMinChargeConfidence(request.minChargeConfidence());
        }
        if (request.detectionMinConfidence() != null) {
            sku.setDetectionMinConfidence(request.detectionMinConfidence());
        }
        // 经营归属（V349）：空=未分类；取值合法性由 UpsertSkuRequest @Pattern 兜底
        sku.setOperationScope(trimToNull(request.operationScope()));
        // 限价设置（V350，CB-037）：admin 侧首次获得 max/min 限价入口；自洽性 fail-closed
        SkuPriceBounds.validateBounds(request.minPriceCents(), request.maxPriceCents());
        sku.setMaxPriceCents(request.maxPriceCents());
        sku.setMinPriceCents(request.minPriceCents());
        // V612 溯源字段：null=未提供保留存量（CSV/局部更新），空串=清空（clearExplicitlyBlankColumns 落库）
        if (request.manufacturer() != null) {
            sku.setManufacturer(trimToNull(request.manufacturer()));
        }
        if (request.productionLicenseNo() != null) {
            sku.setProductionLicenseNo(trimToNull(request.productionLicenseNo()));
        }
        if (request.originPlace() != null) {
            sku.setOriginPlace(trimToNull(request.originPlace()));
        }
        // 全局基准价同样受限价约束（历史缺陷：admin 改基准价无任何校验，手抖全局生效）
        SkuPriceBounds.validatePrice(sku, request.priceCents());
    }

    private void touchSkuUpdater(SkuCatalog sku, Long operatorId) {
        if (operatorId == null || operatorId <= 0L) {
            sku.setUpdatedByUserId(null);
            sku.setUpdatedByName("系统");
            return;
        }
        sku.setUpdatedByUserId(operatorId);
        UserInfo user = userInfoRepository.findById(operatorId).orElse(null);
        String name = user != null ? user.getName() : null;
        String phone = user != null ? user.getPhoneNumber() : null;
        if (name == null || name.isBlank()) {
            name = phone != null && !phone.isBlank() ? phone : ("账号 " + operatorId);
        }
        sku.setUpdatedByName(name);
    }

    private void syncSkuCategoryId(SkuCatalog sku) {
        String category = sku.getCategory();
        if (category == null || category.isBlank()) {
            sku.setCategoryId(null);
            return;
        }
        AliyunCategoryMapping mapping = aliyunCategoryMappingRepository.selectOne(
                Wrappers.<AliyunCategoryMapping>lambdaQuery()
                        .eq(AliyunCategoryMapping::getCategoryName, category.trim())
                        .last("LIMIT 1"));
        sku.setCategoryId(mapping != null ? mapping.getCategoryId() : null);
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
