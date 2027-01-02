package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DistributeTemplateRequest;
import com.aicabinet.common.dto.DistributeTemplateResultDto;
import com.aicabinet.common.dto.DistributionTemplateDetailDto;
import com.aicabinet.common.dto.DistributionTemplateDto;
import com.aicabinet.common.dto.DistributionTemplateItemDto;
import com.aicabinet.common.dto.DistributionTemplateItemRequest;
import com.aicabinet.common.dto.DistributionTemplateSaveRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ProductLibraryItemDto;
import com.aicabinet.common.dto.ProductLibraryItemSaveRequest;
import com.aicabinet.common.dto.ProductLibraryOrgsRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DistributionTemplate;
import com.aicabinet.trade.domain.DistributionTemplateItem;
import com.aicabinet.trade.domain.DistributionPriceApplication;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.ProductLibraryItem;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuPriceMapper;
import com.aicabinet.trade.mapper.DistributionTemplateExportRow;
import com.aicabinet.trade.mapper.DistributionTemplateItemMapper;
import com.aicabinet.trade.mapper.DistributionTemplateItemRow;
import com.aicabinet.trade.mapper.DistributionTemplateMapper;
import com.aicabinet.trade.mapper.DistributionTemplateRow;
import com.aicabinet.trade.mapper.DistributionPriceApplicationMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ProductLibraryItemMapper;
import com.aicabinet.trade.mapper.ProductLibraryItemRow;
import com.aicabinet.trade.mapper.ProductLibraryOrgMapper;
import com.aicabinet.trade.mapper.ProductLibraryOrgRow;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.CsvCells;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 商品库 + 铺货模板（CB-109，V679）：后台与商户小程序共用同一套业务实现，
 * 差异只在权限码、门户闸与归属规则（{@link Actor}）。
 *
 * <p>口径（写入类注释同步）：</p>
 * <ul>
 *   <li>商品库条目必须引用既有 {@code sku_catalog.sku_id}；平台共享（PLATFORM）与商户自有（MERCHANT）
 *       分属不同 owner_type，商户对平台共享商品只读——编辑/铺货只落在自己的条目/模板与设备库存/覆盖价上，
 *       绝不改 sku_catalog 全局状态。</li>
 *   <li>组织可见性 fail-closed：PLATFORM 条目无组织关联=全平台共享可见；有组织关联=仅列出组织可见。
 *       商户端只能看到自己组织（merchantScope）的 MERCHANT 条目 + 可见的 PLATFORM 条目；
 *       写操作越权一律 403。</li>
 *   <li>铺货（一键到多柜）：缺库存行时新建 quantity=0 / capacity=生效容量 / low_threshold=2；
 *       已有行只同步 capacity（绝不动 quantity）；生效价=模板行覆盖价→条目价→不写覆盖价（按目录原价）；
 *       生效容量=模板行覆盖容量→条目 capacity→8。重复铺货幂等（唯一键/条件更新）。</li>
 * </ul>
 */
@Service
public class ProductLibraryService {

    public static final String OPS_PERM_LIST = "ops:product-library:list";
    public static final String OPS_PERM_EDIT = "ops:product-library:edit";
    public static final String OPS_PERM_EXPORT = "ops:product-library:export";
    public static final String MERCHANT_PERM_VIEW = "merchant:product-library:view";
    public static final String MERCHANT_PERM_EDIT = "merchant:product-library:edit";
    /** 商户端导出专用码（V682）：导出是列表的超集（不翻页直落盘），门槛与后台导出一致：view + export 双码。 */
    public static final String MERCHANT_PERM_EXPORT = "merchant:product-library:export";
    public static final String OPS_PERM_DEVICE_EDIT = "ops:device:edit";
    public static final String OPS_PERM_PRICING_EDIT = "ops:pricing:edit";
    public static final String MERCHANT_PERM_DEVICE_EDIT = "merchant:devices:edit";
    public static final String MERCHANT_PERM_PRICING_EDIT = "merchant:pricing:edit";

    static final int MAX_PAGE_SIZE = 100;
    static final int EXPORT_MAX_ROWS = 5000;
    static final int MAX_DISTRIBUTE_DEVICES = 50;
    static final int MAX_CAPACITY = 1000;
    static final int MAX_PRICE_CENTS = 100_000_000;
    static final int MAX_TEMPLATE_ITEMS = 200;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final MerchantScopeService merchantScopeService;
    private final ProductLibraryItemMapper itemMapper;
    private final ProductLibraryOrgMapper orgMapper;
    private final DistributionTemplateMapper templateMapper;
    private final DistributionTemplateItemMapper templateItemMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final DeviceSkuInventoryMapper inventoryMapper;
    private final DeviceSkuPriceMapper priceMapper;
    private final DistributionPriceApplicationMapper priceApplicationMapper;
    private final SkuCatalogMapper skuCatalogMapper;
    private final MerchantMapper merchantMapper;
    private final AdminAuditService auditService;

    public ProductLibraryService(PermissionService permissionService,
                                 MerchantPortalGuard merchantPortalGuard,
                                 MerchantScopeService merchantScopeService,
                                 ProductLibraryItemMapper itemMapper,
                                 ProductLibraryOrgMapper orgMapper,
                                 DistributionTemplateMapper templateMapper,
                                 DistributionTemplateItemMapper templateItemMapper,
                                 DeviceInfoMapper deviceInfoMapper,
                                 DeviceSkuInventoryMapper inventoryMapper,
                                 DeviceSkuPriceMapper priceMapper,
                                 DistributionPriceApplicationMapper priceApplicationMapper,
                                 SkuCatalogMapper skuCatalogMapper,
                                 MerchantMapper merchantMapper,
                                 AdminAuditService auditService) {
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.merchantScopeService = merchantScopeService;
        this.itemMapper = itemMapper;
        this.orgMapper = orgMapper;
        this.templateMapper = templateMapper;
        this.templateItemMapper = templateItemMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.inventoryMapper = inventoryMapper;
        this.priceMapper = priceMapper;
        this.priceApplicationMapper = priceApplicationMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.merchantMapper = merchantMapper;
        this.auditService = auditService;
    }

    private record Actor(Long userId, boolean merchantMode, boolean global, Set<String> merchantIds) {}

    // ── 后台入口 ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResult<ProductLibraryItemDto> adminListItems(Long operatorId, String keyword,
                                                            String ownerType, String merchantId,
                                                            int page, int size) {
        permissionService.requirePermission(operatorId, OPS_PERM_LIST);
        return doListItems(adminActor(operatorId), keyword, ownerType, merchantId, page, size);
    }

    @Transactional
    public ProductLibraryItemDto adminCreateItem(Long operatorId, ProductLibraryItemSaveRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doCreateItem(adminActor(operatorId), req);
    }

    @Transactional
    public ProductLibraryItemDto adminUpdateItem(Long operatorId, Long itemId,
                                                 ProductLibraryItemSaveRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doUpdateItem(adminActor(operatorId), itemId, req);
    }

    @Transactional
    public void adminDeleteItem(Long operatorId, Long itemId) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        doDeleteItem(adminActor(operatorId), itemId);
    }

    @Transactional
    public ProductLibraryItemDto adminSetOrgs(Long operatorId, Long itemId,
                                              ProductLibraryOrgsRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doSetOrgs(adminActor(operatorId), itemId, req);
    }

    @Transactional(readOnly = true)
    public List<String> adminGetOrgs(Long operatorId, Long itemId) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        Actor actor = adminActor(operatorId);
        if (!actor.global) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "平台共享商品的组织关联仅全局运营可查看");
        }
        ProductLibraryItem item = requireItem(itemId);
        if (!ProductLibraryItem.OWNER_PLATFORM.equals(item.getOwnerType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅平台共享商品可查看关联组织");
        }
        return orgMapper.findByItemId(itemId).stream()
                .map(ProductLibraryOrgRow::getMerchantId).sorted().toList();
    }

    @Transactional(readOnly = true)
    public byte[] adminExportItemsCsv(Long operatorId, String keyword, String ownerType,
                                      String merchantId) {
        permissionService.requirePermission(operatorId, OPS_PERM_LIST);
        permissionService.requirePermission(operatorId, OPS_PERM_EXPORT);
        return doExportItemsCsv(adminActor(operatorId), keyword, ownerType, merchantId);
    }

    @Transactional(readOnly = true)
    public PageResult<DistributionTemplateDto> adminListTemplates(Long operatorId, String keyword,
                                                                  String ownerType, String merchantId,
                                                                  int page, int size) {
        permissionService.requirePermission(operatorId, OPS_PERM_LIST);
        return doListTemplates(adminActor(operatorId), keyword, ownerType, merchantId, page, size);
    }

    @Transactional(readOnly = true)
    public DistributionTemplateDetailDto adminTemplateDetail(Long operatorId, Long templateId) {
        permissionService.requirePermission(operatorId, OPS_PERM_LIST);
        return doTemplateDetail(adminActor(operatorId), templateId);
    }

    @Transactional
    public DistributionTemplateDto adminCreateTemplate(Long operatorId,
                                                       DistributionTemplateSaveRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doCreateTemplate(adminActor(operatorId), req);
    }

    @Transactional
    public DistributionTemplateDto adminUpdateTemplate(Long operatorId, Long templateId,
                                                       DistributionTemplateSaveRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doUpdateTemplate(adminActor(operatorId), templateId, req);
    }

    @Transactional
    public void adminDeleteTemplate(Long operatorId, Long templateId) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        doDeleteTemplate(adminActor(operatorId), templateId);
    }

    @Transactional
    public DistributionTemplateDetailDto adminAddTemplateItem(Long operatorId, Long templateId,
                                                              DistributionTemplateItemRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doAddTemplateItem(adminActor(operatorId), templateId, req);
    }

    @Transactional
    public DistributionTemplateDetailDto adminUpdateTemplateItem(Long operatorId, Long templateId,
                                                                 Long itemId,
                                                                 DistributionTemplateItemRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doUpdateTemplateItem(adminActor(operatorId), templateId, itemId, req);
    }

    @Transactional
    public DistributionTemplateDetailDto adminRemoveTemplateItem(Long operatorId, Long templateId,
                                                                 Long itemId) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        return doRemoveTemplateItem(adminActor(operatorId), templateId, itemId);
    }

    @Transactional
    public DistributeTemplateResultDto adminDistribute(Long operatorId, Long templateId,
                                                       DistributeTemplateRequest req) {
        permissionService.requirePermission(operatorId, OPS_PERM_EDIT);
        // 铺货会写设备库存行/容量，并可能写 device_sku_price：模板编辑权不能替代设备与定价写权。
        permissionService.requirePermission(operatorId, OPS_PERM_DEVICE_EDIT);
        permissionService.requirePermission(operatorId, OPS_PERM_PRICING_EDIT);
        return doDistribute(adminActor(operatorId), templateId, req);
    }

    @Transactional(readOnly = true)
    public byte[] adminExportTemplatesCsv(Long operatorId, String keyword, String ownerType,
                                          String merchantId) {
        permissionService.requirePermission(operatorId, OPS_PERM_LIST);
        permissionService.requirePermission(operatorId, OPS_PERM_EXPORT);
        return doExportTemplatesCsv(adminActor(operatorId), keyword, ownerType, merchantId);
    }

    // ── 商户小程序入口 ──────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResult<ProductLibraryItemDto> merchantListItems(Long userId, String keyword,
                                                               String ownerType, String merchantId,
                                                               int page, int size) {
        permissionService.requirePermission(userId, MERCHANT_PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        return doListItems(merchantActor(userId), keyword, ownerType, merchantId, page, size);
    }

    @Transactional
    public ProductLibraryItemDto merchantCreateItem(Long userId, ProductLibraryItemSaveRequest req) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doCreateItem(merchantActor(userId), req);
    }

    @Transactional
    public ProductLibraryItemDto merchantUpdateItem(Long userId, Long itemId,
                                                    ProductLibraryItemSaveRequest req) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doUpdateItem(merchantActor(userId), itemId, req);
    }

    @Transactional
    public void merchantDeleteItem(Long userId, Long itemId) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        doDeleteItem(merchantActor(userId), itemId);
    }

    @Transactional(readOnly = true)
    public PageResult<DistributionTemplateDto> merchantListTemplates(Long userId, String keyword,
                                                                     String ownerType, String merchantId,
                                                                     int page, int size) {
        permissionService.requirePermission(userId, MERCHANT_PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        return doListTemplates(merchantActor(userId), keyword, ownerType, merchantId, page, size);
    }

    @Transactional(readOnly = true)
    public DistributionTemplateDetailDto merchantTemplateDetail(Long userId, Long templateId) {
        permissionService.requirePermission(userId, MERCHANT_PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        return doTemplateDetail(merchantActor(userId), templateId);
    }

    @Transactional
    public DistributionTemplateDto merchantCreateTemplate(Long userId,
                                                          DistributionTemplateSaveRequest req) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doCreateTemplate(merchantActor(userId), req);
    }

    @Transactional
    public DistributionTemplateDto merchantUpdateTemplate(Long userId, Long templateId,
                                                          DistributionTemplateSaveRequest req) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doUpdateTemplate(merchantActor(userId), templateId, req);
    }

    @Transactional
    public void merchantDeleteTemplate(Long userId, Long templateId) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        doDeleteTemplate(merchantActor(userId), templateId);
    }

    @Transactional
    public DistributionTemplateDetailDto merchantAddTemplateItem(Long userId, Long templateId,
                                                                 DistributionTemplateItemRequest req) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doAddTemplateItem(merchantActor(userId), templateId, req);
    }

    @Transactional
    public DistributionTemplateDetailDto merchantUpdateTemplateItem(Long userId, Long templateId,
                                                                    Long itemId,
                                                                    DistributionTemplateItemRequest req) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doUpdateTemplateItem(merchantActor(userId), templateId, itemId, req);
    }

    @Transactional
    public DistributionTemplateDetailDto merchantRemoveTemplateItem(Long userId, Long templateId,
                                                                    Long itemId) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doRemoveTemplateItem(merchantActor(userId), templateId, itemId);
    }

    @Transactional
    public DistributeTemplateResultDto merchantDistribute(Long userId, Long templateId,
                                                          DistributeTemplateRequest req) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EDIT);
        // 与后台同构：铺货写柜机库存/容量与覆盖价，必须同时具备柜机设置与定价写权。
        permissionService.requirePermission(userId, MERCHANT_PERM_DEVICE_EDIT);
        permissionService.requirePermission(userId, MERCHANT_PERM_PRICING_EDIT);
        merchantPortalGuard.requireAccess(userId);
        return doDistribute(merchantActor(userId), templateId, req);
    }

    @Transactional(readOnly = true)
    public byte[] merchantExportItemsCsv(Long userId, String keyword, String ownerType,
                                         String merchantId) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EXPORT);
        permissionService.requirePermission(userId, MERCHANT_PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        return doExportItemsCsv(merchantActor(userId), keyword, ownerType, merchantId);
    }

    @Transactional(readOnly = true)
    public byte[] merchantExportTemplatesCsv(Long userId, String keyword, String ownerType,
                                             String merchantId) {
        permissionService.requirePermission(userId, MERCHANT_PERM_EXPORT);
        permissionService.requirePermission(userId, MERCHANT_PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        return doExportTemplatesCsv(merchantActor(userId), keyword, ownerType, merchantId);
    }

    // ── Actor 构造 ──────────────────────────────────────────────────────────

    private Actor adminActor(Long operatorId) {
        boolean global = merchantScopeService.isGlobalScope(operatorId);
        Set<String> allowed = global ? null : merchantScopeService.allowedMerchantIds(operatorId);
        return new Actor(operatorId, false, global, allowed == null ? Set.of() : Set.copyOf(allowed));
    }

    private Actor merchantActor(Long userId) {
        Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (allowed == null || allowed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号未绑定商户组织");
        }
        return new Actor(userId, true, false, Set.copyOf(allowed));
    }

    // ── 商品库实现 ──────────────────────────────────────────────────────────

    private PageResult<ProductLibraryItemDto> doListItems(Actor actor, String keyword, String ownerType,
                                                          String merchantId, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String ot = normalizeOwnerTypeFilter(ownerType);
        String mf = merchantId == null ? null : merchantId.trim();
        Collection<String> merchantScope = actor.merchantMode ? actor.merchantIds
                : (actor.global ? null : actor.merchantIds);
        Page<ProductLibraryItemRow> result = itemMapper.searchPage(new Page<>(p + 1L, s),
                ot, mf, keywordPattern(keyword),
                !actor.merchantMode, actor.merchantMode, merchantScope);
        List<ProductLibraryItemDto> items = mapItemRows(result.getRecords());
        return new PageResult<>(items, p, s, result.getTotal());
    }

    private List<ProductLibraryItemDto> mapItemRows(List<ProductLibraryItemRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rows.stream().map(ProductLibraryItemRow::getItemId).toList();
        Map<Long, Integer> orgCountByItem = new HashMap<>();
        for (ProductLibraryOrgRow org : orgMapper.findByItemIds(ids)) {
            orgCountByItem.merge(org.getItemId(), 1, Integer::sum);
        }
        return rows.stream().map(row -> {
            int orgCount = orgCountByItem.getOrDefault(row.getItemId(), 0);
            return new ProductLibraryItemDto(
                    row.getItemId(), row.getOwnerType(), row.getOwnerMerchantId(),
                    row.getOwnerMerchantName(), row.getSkuId(), row.getSkuName(),
                    row.getDisplayName(), row.getBarcode(), row.getCategory(),
                    row.getCatalogPriceCents(), row.getPriceCents(),
                    row.getCapacity() == null ? ProductLibraryItem.DEFAULT_CAPACITY : row.getCapacity(),
                    row.getStatus(), row.getRemark(), List.of(), List.of(), orgCount,
                    row.getCreatedAt(), row.getUpdatedAt());
        }).toList();
    }

    private ProductLibraryItemDto doCreateItem(Actor actor, ProductLibraryItemSaveRequest req) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求不能为空");
        }
        String skuId = req.skuId() == null ? "" : req.skuId().trim();
        if (skuId.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择商品（skuId 必填）");
        }
        SkuCatalog sku = skuCatalogMapper.selectById(skuId);
        if (sku == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品不存在：" + skuId);
        }
        String ownerType;
        String ownerMerchantId;
        if (actor.merchantMode) {
            ownerType = ProductLibraryItem.OWNER_MERCHANT;
            ownerMerchantId = resolveMerchantForWrite(actor, req.merchantId());
        } else {
            ownerType = req.ownerType() == null || req.ownerType().isBlank()
                    ? ProductLibraryItem.OWNER_PLATFORM : req.ownerType().trim().toUpperCase();
            if (!ProductLibraryItem.OWNER_PLATFORM.equals(ownerType)
                    && !ProductLibraryItem.OWNER_MERCHANT.equals(ownerType)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "ownerType 仅支持 PLATFORM / MERCHANT");
            }
            ownerMerchantId = ProductLibraryItem.OWNER_PLATFORM.equals(ownerType)
                    ? null : resolveMerchantForWrite(actor, req.merchantId());
        }
        if (ProductLibraryItem.OWNER_PLATFORM.equals(ownerType) && !actor.global) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "平台共享商品仅全局运营可新建；范围账号请新建商户自有商品");
        }
        long exists = itemMapper.selectCount(Wrappers.<ProductLibraryItem>lambdaQuery()
                .eq(ProductLibraryItem::getOwnerType, ownerType)
                .eq(ownerMerchantId != null, ProductLibraryItem::getOwnerMerchantId, ownerMerchantId)
                .eq(ProductLibraryItem::getSkuId, skuId));
        if (exists > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ProductLibraryItem.OWNER_PLATFORM.equals(ownerType)
                            ? "该商品已在平台商品库中" : "该商品已在本商户商品库中");
        }
        ProductLibraryItem item = new ProductLibraryItem();
        item.setOwnerType(ownerType);
        item.setOwnerMerchantId(ownerMerchantId);
        item.setSkuId(skuId);
        item.setDisplayName(normalizeText(req.displayName(), 128, "展示名"));
        item.setPriceCents(validatePrice(req.priceCents()));
        item.setCapacity(req.capacity() == null
                ? ProductLibraryItem.DEFAULT_CAPACITY : validateCapacity(req.capacity()));
        item.setStatus(normalizeStatus(req.status(), ProductLibraryItem.STATUS_ACTIVE));
        item.setRemark(normalizeText(req.remark(), 255, "备注"));
        item.setCreatedBy(actor.userId);
        item.setCreatedAt(Instant.now());
        item.setUpdatedBy(actor.userId);
        item.setUpdatedAt(Instant.now());
        item.setDeleted(false);
        try {
            itemMapper.insert(item);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该商品已在商品库中");
        }
        auditService.appendLog(actor.userId, "PRODUCT_LIBRARY_ITEM_CREATE", "PRODUCT_LIBRARY_ITEM",
                String.valueOf(item.getItemId()),
                "owner=" + ownerType + ":" + ownerMerchantId + ";sku=" + skuId);
        return loadItemDto(item.getItemId());
    }

    private ProductLibraryItemDto doUpdateItem(Actor actor, Long itemId,
                                               ProductLibraryItemSaveRequest req) {
        ProductLibraryItem item = requireItem(itemId);
        requireItemEditable(actor, item);
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求不能为空");
        }
        requireOwnershipUnchanged(item.getOwnerType(), item.getOwnerMerchantId(),
                req.ownerType(), req.merchantId());
        if (req.displayName() != null) {
            item.setDisplayName(normalizeText(req.displayName(), 128, "展示名"));
        }
        // 本端点为全量可变字段更新：priceCents=null 表示清除库内覆盖价、回落目录原价。
        Integer previousPrice = item.getPriceCents();
        item.setPriceCents(validatePrice(req.priceCents()));
        if (req.capacity() != null) {
            item.setCapacity(validateCapacity(req.capacity()));
        }
        if (req.status() != null && !req.status().isBlank()) {
            item.setStatus(normalizeStatus(req.status(), item.getStatus()));
        }
        if (req.remark() != null) {
            item.setRemark(normalizeText(req.remark(), 255, "备注"));
        }
        item.setUpdatedBy(actor.userId);
        item.setUpdatedAt(Instant.now());
        itemMapper.updateById(item);
        int clearedPrices = previousPrice != null && item.getPriceCents() == null
                ? clearAppliedPricesForLibraryItem(itemId) : 0;
        auditService.appendLog(actor.userId, "PRODUCT_LIBRARY_ITEM_UPDATE", "PRODUCT_LIBRARY_ITEM",
                String.valueOf(itemId),
                "owner=" + item.getOwnerType() + ";status=" + item.getStatus()
                        + ";price=" + item.getPriceCents() + ";capacity=" + item.getCapacity()
                        + ";clearedDevicePrices=" + clearedPrices);
        return loadItemDto(itemId);
    }

    private void doDeleteItem(Actor actor, Long itemId) {
        ProductLibraryItem item = requireItem(itemId);
        requireItemEditable(actor, item);
        int clearedPrices = clearAppliedPricesForLibraryItem(itemId);
        itemMapper.deleteById(itemId);
        auditService.appendLog(actor.userId, "PRODUCT_LIBRARY_ITEM_DELETE", "PRODUCT_LIBRARY_ITEM",
                String.valueOf(itemId), "owner=" + item.getOwnerType() + ";sku=" + item.getSkuId()
                        + ";clearedDevicePrices=" + clearedPrices);
    }

    private ProductLibraryItemDto doSetOrgs(Actor actor, Long itemId, ProductLibraryOrgsRequest req) {
        if (actor.merchantMode) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "商户端不可设置平台商品的关联组织");
        }
        if (!actor.global) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "平台共享商品的组织关联仅全局运营可修改");
        }
        ProductLibraryItem item = requireItem(itemId);
        if (!ProductLibraryItem.OWNER_PLATFORM.equals(item.getOwnerType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅平台共享商品可关联组织");
        }
        List<String> merchantIds = req == null || req.merchantIds() == null ? List.of()
                : req.merchantIds().stream().filter(s -> s != null && !s.isBlank())
                        .map(String::trim).distinct().sorted().toList();
        if (!merchantIds.isEmpty()) {
            Map<String, Merchant> found = new HashMap<>();
            for (Merchant m : merchantMapper.selectBatchIds(merchantIds)) {
                found.put(m.getMerchantId(), m);
            }
            for (String mid : merchantIds) {
                if (!found.containsKey(mid)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户不存在：" + mid);
                }
                if (!actor.global && !actor.merchantIds.contains(mid)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "商户不在你的数据范围内：" + mid);
                }
            }
        }
        orgMapper.deleteByItemId(itemId);
        for (String mid : merchantIds) {
            orgMapper.insertIfAbsent(itemId, mid);
        }
        auditService.appendLog(actor.userId, "PRODUCT_LIBRARY_ITEM_SET_ORGS", "PRODUCT_LIBRARY_ITEM",
                String.valueOf(itemId), "orgs=" + String.join(",", merchantIds));
        return loadItemDto(itemId);
    }

    private byte[] doExportItemsCsv(Actor actor, String keyword, String ownerType, String merchantId) {
        String ot = normalizeOwnerTypeFilter(ownerType);
        String mf = merchantId == null ? null : merchantId.trim();
        Collection<String> merchantScope = actor.merchantMode ? actor.merchantIds
                : (actor.global ? null : actor.merchantIds);
        Page<ProductLibraryItemRow> result = itemMapper.searchPage(
                new Page<>(1, EXPORT_MAX_ROWS + 1L), ot, mf, keywordPattern(keyword),
                !actor.merchantMode, actor.merchantMode, merchantScope);
        if (result.getTotal() > EXPORT_MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "匹配 " + result.getTotal() + " 行，超过导出上限 " + EXPORT_MAX_ROWS
                            + " 行，请加筛选条件后重试");
        }
        List<ProductLibraryItemDto> items = mapItemRows(result.getRecords());
        StringBuilder sb = new StringBuilder(
                "\uFEFF条目ID,归属类型,归属商户编号,归属商户名称,SKU,商品名称,展示名,条码,类目,库内价(分),目录原价(分),容量,状态,关联组织数,备注,创建时间\n");
        for (ProductLibraryItemDto d : items) {
            sb.append(d.itemId()).append(',')
                    .append(CsvCells.escape(d.ownerType())).append(',')
                    .append(CsvCells.escape(d.ownerMerchantId())).append(',')
                    .append(CsvCells.escapeFreeText(d.ownerMerchantName())).append(',')
                    .append(CsvCells.escape(d.skuId())).append(',')
                    .append(CsvCells.escapeFreeText(d.skuName())).append(',')
                    .append(CsvCells.escapeFreeText(d.displayName())).append(',')
                    .append(CsvCells.escape(d.barcode())).append(',')
                    .append(CsvCells.escapeFreeText(d.category())).append(',')
                    .append(d.priceCents() == null ? "" : d.priceCents()).append(',')
                    .append(d.catalogPriceCents() == null ? "" : d.catalogPriceCents()).append(',')
                    .append(d.capacity()).append(',')
                    .append(CsvCells.escape(d.status())).append(',')
                    .append(d.orgCount()).append(',')
                    .append(CsvCells.escapeFreeText(d.remark())).append(',')
                    .append(fmt(d.createdAt())).append('\n');
        }
        auditService.appendLog(actor.userId, "PRODUCT_LIBRARY_ITEMS_EXPORT", "PRODUCT_LIBRARY_ITEM",
                actor.merchantMode ? "MERCHANT" : "OPS",
                "rows=" + items.size() + ";ownerType=" + (ot == null ? "" : ot)
                        + ";merchantId=" + (mf == null ? "" : mf)
                        + ";hasKeyword=" + (keyword != null && !keyword.isBlank()));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ── 铺货模板实现 ────────────────────────────────────────────────────────

    private PageResult<DistributionTemplateDto> doListTemplates(Actor actor, String keyword,
                                                                String ownerType, String merchantId,
                                                                int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String ot = normalizeOwnerTypeFilter(ownerType);
        String mf = merchantId == null ? null : merchantId.trim();
        Collection<String> merchantScope = actor.global ? null : actor.merchantIds;
        Page<DistributionTemplateRow> result = templateMapper.searchPage(new Page<>(p + 1L, s),
                ot, mf, keywordPattern(keyword), merchantScope);
        List<DistributionTemplateDto> items = result.getRecords().stream()
                .map(ProductLibraryService::toTemplateDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    private DistributionTemplateDetailDto doTemplateDetail(Actor actor, Long templateId) {
        DistributionTemplate template = requireTemplate(templateId);
        requireTemplateVisible(actor, template);
        return buildTemplateDetail(actor, template);
    }

    private DistributionTemplateDto doCreateTemplate(Actor actor, DistributionTemplateSaveRequest req) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求不能为空");
        }
        String name = normalizeText(req.templateName(), 64, "模板名称");
        if (name == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "模板名称不能为空");
        }
        String ownerType;
        String ownerMerchantId;
        if (actor.merchantMode) {
            ownerType = DistributionTemplate.OWNER_MERCHANT;
            ownerMerchantId = resolveMerchantForWrite(actor, req.merchantId());
        } else {
            ownerType = req.ownerType() == null || req.ownerType().isBlank()
                    ? DistributionTemplate.OWNER_PLATFORM : req.ownerType().trim().toUpperCase();
            if (!DistributionTemplate.OWNER_PLATFORM.equals(ownerType)
                    && !DistributionTemplate.OWNER_MERCHANT.equals(ownerType)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "ownerType 仅支持 PLATFORM / MERCHANT");
            }
            ownerMerchantId = DistributionTemplate.OWNER_PLATFORM.equals(ownerType)
                    ? null : resolveMerchantForWrite(actor, req.merchantId());
        }
        if (DistributionTemplate.OWNER_PLATFORM.equals(ownerType) && !actor.global) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "平台共享模板仅全局运营可新建；范围账号请新建商户自有模板");
        }
        long exists = templateMapper.selectCount(Wrappers.<DistributionTemplate>lambdaQuery()
                .eq(DistributionTemplate::getOwnerType, ownerType)
                .eq(ownerMerchantId != null, DistributionTemplate::getOwnerMerchantId, ownerMerchantId)
                .eq(DistributionTemplate::getTemplateName, name));
        if (exists > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同名铺货模板已存在");
        }
        DistributionTemplate template = new DistributionTemplate();
        template.setTemplateName(name);
        template.setOwnerType(ownerType);
        template.setOwnerMerchantId(ownerMerchantId);
        template.setRemark(normalizeText(req.remark(), 255, "备注"));
        template.setCreatedBy(actor.userId);
        template.setCreatedAt(Instant.now());
        template.setUpdatedBy(actor.userId);
        template.setUpdatedAt(Instant.now());
        template.setDeleted(false);
        try {
            templateMapper.insert(template);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同名铺货模板已存在");
        }
        auditService.appendLog(actor.userId, "DISTRIBUTION_TEMPLATE_CREATE", "DISTRIBUTION_TEMPLATE",
                String.valueOf(template.getTemplateId()),
                "owner=" + ownerType + ":" + ownerMerchantId + ";name=" + name);
        return toTemplateDto(template, 0);
    }

    private DistributionTemplateDto doUpdateTemplate(Actor actor, Long templateId,
                                                     DistributionTemplateSaveRequest req) {
        DistributionTemplate template = requireTemplate(templateId);
        requireTemplateEditable(actor, template);
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求不能为空");
        }
        requireOwnershipUnchanged(template.getOwnerType(), template.getOwnerMerchantId(),
                req.ownerType(), req.merchantId());
        if (req.templateName() != null && !req.templateName().isBlank()) {
            String name = normalizeText(req.templateName(), 64, "模板名称");
            long exists = templateMapper.selectCount(Wrappers.<DistributionTemplate>lambdaQuery()
                    .eq(DistributionTemplate::getOwnerType, template.getOwnerType())
                    .eq(template.getOwnerMerchantId() != null,
                            DistributionTemplate::getOwnerMerchantId, template.getOwnerMerchantId())
                    .eq(DistributionTemplate::getTemplateName, name)
                    .ne(DistributionTemplate::getTemplateId, templateId));
            if (exists > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "同名铺货模板已存在");
            }
            template.setTemplateName(name);
        }
        if (req.remark() != null) {
            template.setRemark(normalizeText(req.remark(), 255, "备注"));
        }
        template.setUpdatedBy(actor.userId);
        template.setUpdatedAt(Instant.now());
        templateMapper.updateById(template);
        auditService.appendLog(actor.userId, "DISTRIBUTION_TEMPLATE_UPDATE", "DISTRIBUTION_TEMPLATE",
                String.valueOf(templateId), "name=" + template.getTemplateName());
        long itemCount = templateItemMapper.selectCount(Wrappers.<DistributionTemplateItem>lambdaQuery()
                .eq(DistributionTemplateItem::getTemplateId, templateId));
        return toTemplateDto(template, (int) itemCount);
    }

    private void doDeleteTemplate(Actor actor, Long templateId) {
        DistributionTemplate template = requireTemplate(templateId);
        requireTemplateEditable(actor, template);
        int clearedPrices = clearAppliedPricesForTemplate(templateId);
        templateMapper.deleteById(templateId);
        auditService.appendLog(actor.userId, "DISTRIBUTION_TEMPLATE_DELETE", "DISTRIBUTION_TEMPLATE",
                String.valueOf(templateId), "name=" + template.getTemplateName()
                        + ";clearedDevicePrices=" + clearedPrices);
    }

    private DistributionTemplateDetailDto doAddTemplateItem(Actor actor, Long templateId,
                                                            DistributionTemplateItemRequest req) {
        DistributionTemplate template = requireTemplate(templateId);
        requireTemplateEditable(actor, template);
        if (req == null || req.libraryItemId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要添加的商品库条目");
        }
        ProductLibraryItem library = requireItem(req.libraryItemId());
        requireItemVisibleForUse(actor, library);
        long existing = templateItemMapper.selectCount(Wrappers.<DistributionTemplateItem>lambdaQuery()
                .eq(DistributionTemplateItem::getTemplateId, templateId)
                .eq(DistributionTemplateItem::getLibraryItemId, req.libraryItemId()));
        if (existing > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该商品已在模板中，请直接修改其覆盖值");
        }
        long total = templateItemMapper.selectCount(Wrappers.<DistributionTemplateItem>lambdaQuery()
                .eq(DistributionTemplateItem::getTemplateId, templateId));
        if (total >= MAX_TEMPLATE_ITEMS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单个模板最多 " + MAX_TEMPLATE_ITEMS + " 种商品");
        }
        DistributionTemplateItem item = new DistributionTemplateItem();
        item.setTemplateId(templateId);
        item.setLibraryItemId(req.libraryItemId());
        item.setPriceCents(validatePrice(req.priceCents()));
        item.setCapacity(req.capacity() == null ? null : validateCapacity(req.capacity()));
        item.setSortOrder(req.sortOrder() == null ? (int) total : req.sortOrder());
        try {
            templateItemMapper.insert(item);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该商品已在模板中");
        }
        touchTemplate(template, actor.userId);
        auditService.appendLog(actor.userId, "DISTRIBUTION_TEMPLATE_ITEM_ADD", "DISTRIBUTION_TEMPLATE",
                String.valueOf(templateId), "libraryItemId=" + req.libraryItemId());
        return buildTemplateDetail(actor, template);
    }

    private DistributionTemplateDetailDto doUpdateTemplateItem(Actor actor, Long templateId, Long itemId,
                                                               DistributionTemplateItemRequest req) {
        DistributionTemplate template = requireTemplate(templateId);
        requireTemplateEditable(actor, template);
        DistributionTemplateItem item = requireTemplateItem(templateId, itemId);
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求不能为空");
        }
        // 模板行 PUT 为覆盖字段全量更新：null 表示清除覆盖，回落条目价/容量。
        item.setPriceCents(validatePrice(req.priceCents()));
        item.setCapacity(req.capacity() == null ? null : validateCapacity(req.capacity()));
        if (req.sortOrder() != null) {
            item.setSortOrder(req.sortOrder());
        }
        templateItemMapper.updateById(item);
        touchTemplate(template, actor.userId);
        ProductLibraryItem library = requireItem(item.getLibraryItemId());
        int clearedPrices = req.priceCents() == null
                ? clearAppliedPricesForTemplateSku(templateId, library.getSkuId()) : 0;
        auditService.appendLog(actor.userId, "DISTRIBUTION_TEMPLATE_ITEM_UPDATE", "DISTRIBUTION_TEMPLATE",
                String.valueOf(templateId), "itemId=" + itemId + ";price=" + item.getPriceCents()
                        + ";capacity=" + item.getCapacity() + ";clearedDevicePrices=" + clearedPrices);
        return buildTemplateDetail(actor, template);
    }

    private DistributionTemplateDetailDto doRemoveTemplateItem(Actor actor, Long templateId, Long itemId) {
        DistributionTemplate template = requireTemplate(templateId);
        requireTemplateEditable(actor, template);
        DistributionTemplateItem item = requireTemplateItem(templateId, itemId);
        ProductLibraryItem library = requireItem(item.getLibraryItemId());
        int clearedPrices = clearAppliedPricesForTemplateSku(templateId, library.getSkuId());
        templateItemMapper.deleteById(item.getItemId());
        touchTemplate(template, actor.userId);
        auditService.appendLog(actor.userId, "DISTRIBUTION_TEMPLATE_ITEM_REMOVE", "DISTRIBUTION_TEMPLATE",
                String.valueOf(templateId), "itemId=" + itemId + ";clearedDevicePrices=" + clearedPrices);
        return buildTemplateDetail(actor, template);
    }

    private DistributeTemplateResultDto doDistribute(Actor actor, Long templateId,
                                                     DistributeTemplateRequest req) {
        DistributionTemplate template = requireTemplate(templateId);
        requireTemplateVisible(actor, template);
        List<String> deviceIds = req == null || req.deviceIds() == null ? List.of()
                : req.deviceIds().stream().filter(s -> s != null && !s.isBlank())
                        .map(String::trim).distinct().toList();
        if (deviceIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要铺货的柜机");
        }
        if (deviceIds.size() > MAX_DISTRIBUTE_DEVICES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单次最多铺货 " + MAX_DISTRIBUTE_DEVICES + " 台柜机");
        }
        List<DistributionTemplateItemRow> rows = templateItemMapper.findDetailRows(templateId);
        List<DistributionTemplateItemRow> usable = visibleTemplateRows(actor, rows);
        if (usable.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "模板没有可铺货的商品");
        }
        // 范围闸先整批校验（越权整单 403，事务回滚不留半铺状态）
        for (String deviceId : deviceIds) {
            merchantScopeService.requireDeviceAccess(actor.userId, deviceId);
        }
        Map<String, DeviceInfo> deviceById = new HashMap<>();
        for (DeviceInfo device : deviceInfoMapper.selectBatchIds(deviceIds)) {
            if (device != null && device.getDeviceId() != null) {
                deviceById.put(device.getDeviceId(), device);
            }
        }
        // 归属一致性：商户自有模板只能铺到该商户柜机；模板内的商户自有条目也只能落到同商户柜机，
        // 防止全局/跨范围操作把 A 商户的价格或库存行写到 B 商户柜机。
        for (DeviceInfo device : deviceById.values()) {
            if (DistributionTemplate.OWNER_MERCHANT.equals(template.getOwnerType())
                    && !java.util.Objects.equals(template.getOwnerMerchantId(), device.getMerchantId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "模板归属商户与目标柜机不一致：" + device.getDeviceId());
            }
            for (DistributionTemplateItemRow row : usable) {
                if (ProductLibraryItem.OWNER_MERCHANT.equals(row.getLibraryOwnerType())
                        && !java.util.Objects.equals(row.getLibraryOwnerMerchantId(), device.getMerchantId())) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "商品归属商户与目标柜机不一致：" + device.getDeviceId() + "/" + row.getSkuId());
                }
            }
        }
        List<DistributeTemplateResultDto.DeviceResult> results = new ArrayList<>();
        int createdTotal = 0;
        int updatedTotal = 0;
        int priceTotal = 0;
        for (String deviceId : deviceIds) {
            DeviceInfo device = deviceById.get(deviceId);
            if (device == null) {
                results.add(new DistributeTemplateResultDto.DeviceResult(
                        deviceId, deviceId, false, "柜机不存在", 0, 0, 0));
                continue;
            }
            int created = 0;
            int updated = 0;
            int priceRows = 0;
            for (DistributionTemplateItemRow row : usable) {
                int capacity = resolveCapacity(row);
                Integer price = row.getPriceCents() != null ? row.getPriceCents() : row.getLibraryPriceCents();
                int ins = inventoryMapper.insertInventoryRowIfAbsent(deviceId, row.getSkuId(), capacity);
                if (ins == 1) {
                    created++;
                } else if (inventoryMapper.updateCapacityIfDifferent(deviceId, row.getSkuId(), capacity) == 1) {
                    updated++;
                }
                if (price != null && price > 0) {
                    priceRows += priceMapper.upsertPriceIfChanged(deviceId, row.getSkuId(), price, actor.userId);
                    priceApplicationMapper.upsert(templateId, deviceId, row.getSkuId(),
                            row.getLibraryItemId(), price);
                } else {
                    // 无覆盖价=按目录原价；只清理本模板此前写入且未被后续改写的覆盖价。
                    clearAppliedPrice(templateId, deviceId, row.getSkuId());
                }
            }
            createdTotal += created;
            updatedTotal += updated;
            priceTotal += priceRows;
            String name = device.getDeviceName() == null || device.getDeviceName().isBlank()
                    ? deviceId : device.getDeviceName();
            results.add(new DistributeTemplateResultDto.DeviceResult(deviceId, name, true,
                    "已铺货 " + usable.size() + " 种商品（新建库存行 " + created + "，同步容量 " + updated
                            + "，写入覆盖价 " + priceRows + "）",
                    created, updated, priceRows));
        }
        auditService.appendLog(actor.userId, "PRODUCT_TEMPLATE_DISTRIBUTE", "DISTRIBUTION_TEMPLATE",
                String.valueOf(templateId),
                "devices=" + deviceIds.size() + ";items=" + usable.size()
                        + ";created=" + createdTotal + ";updatedCapacity=" + updatedTotal
                        + ";priceUpserts=" + priceTotal);
        return new DistributeTemplateResultDto(templateId, deviceIds.size(), usable.size(),
                createdTotal, updatedTotal, priceTotal, results);
    }

    private byte[] doExportTemplatesCsv(Actor actor, String keyword, String ownerType,
                                        String merchantId) {
        String ot = normalizeOwnerTypeFilter(ownerType);
        String mf = merchantId == null ? null : merchantId.trim();
        Collection<String> merchantScope = actor.global ? null : actor.merchantIds;
        List<DistributionTemplateExportRow> rows = templateMapper.searchExportRows(
                ot, mf, keywordPattern(keyword), merchantScope, EXPORT_MAX_ROWS + 1);
        rows = visibleExportRows(actor, rows);
        if (rows.size() > EXPORT_MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "导出结果超过上限 " + EXPORT_MAX_ROWS + " 行，请加筛选条件后重试");
        }
        StringBuilder sb = new StringBuilder(
                "\uFEFF模板ID,模板名称,归属类型,归属商户编号,归属商户名称,条目ID,SKU,商品名称,展示名,模板覆盖价(分),模板覆盖容量,生效价(分),生效容量,排序,备注\n");
        for (DistributionTemplateExportRow r : rows) {
            Integer effectivePrice = r.getPriceCents() != null ? r.getPriceCents()
                    : (r.getLibraryPriceCents() != null ? r.getLibraryPriceCents()
                    : r.getCatalogPriceCents());
            int effectiveCapacity = resolveCapacity(r);
            sb.append(r.getTemplateId()).append(',')
                    .append(CsvCells.escapeFreeText(r.getTemplateName())).append(',')
                    .append(CsvCells.escape(r.getOwnerType())).append(',')
                    .append(CsvCells.escape(r.getOwnerMerchantId())).append(',')
                    .append(CsvCells.escapeFreeText(r.getOwnerMerchantName())).append(',')
                    .append(r.getItemId() == null ? "" : r.getItemId()).append(',')
                    .append(CsvCells.escape(r.getSkuId())).append(',')
                    .append(CsvCells.escapeFreeText(r.getSkuName())).append(',')
                    .append(CsvCells.escapeFreeText(r.getDisplayName())).append(',')
                    .append(r.getPriceCents() == null ? "" : r.getPriceCents()).append(',')
                    .append(r.getCapacity() == null ? "" : r.getCapacity()).append(',')
                    .append(effectivePrice == null ? "" : effectivePrice).append(',')
                    .append(r.getItemId() == null ? "" : effectiveCapacity).append(',')
                    .append(r.getSortOrder() == null ? "" : r.getSortOrder()).append(',')
                    .append(CsvCells.escapeFreeText(r.getTemplateRemark())).append('\n');
        }
        auditService.appendLog(actor.userId, "DISTRIBUTION_TEMPLATES_EXPORT", "DISTRIBUTION_TEMPLATE",
                actor.merchantMode ? "MERCHANT" : "OPS",
                "rows=" + rows.size() + ";ownerType=" + (ot == null ? "" : ot)
                        + ";merchantId=" + (mf == null ? "" : mf)
                        + ";hasKeyword=" + (keyword != null && !keyword.isBlank()));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ── 校验 / 归属 / 可见性 ────────────────────────────────────────────────

    private ProductLibraryItem requireItem(Long itemId) {
        ProductLibraryItem item = itemId == null ? null : itemMapper.selectById(itemId);
        if (item == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品库条目不存在");
        }
        return item;
    }

    private DistributionTemplate requireTemplate(Long templateId) {
        DistributionTemplate template = templateId == null ? null : templateMapper.selectById(templateId);
        if (template == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "铺货模板不存在");
        }
        return template;
    }

    private DistributionTemplateItem requireTemplateItem(Long templateId, Long itemId) {
        DistributionTemplateItem item = itemId == null ? null : templateItemMapper.selectById(itemId);
        if (item == null || !templateId.equals(item.getTemplateId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "模板商品行不存在");
        }
        return item;
    }

    /**
     * 编辑请求带错归属一律 400（fail-closed）：归属类型/归属商户在编辑时不可改，
     * 前端串上下文（切换商户未清表单）或旧客户端把错归属带上来时不得静默忽略、更不得改到别的商户名下。
     */
    private static void requireOwnershipUnchanged(String currentOwnerType, String currentMerchantId,
                                                  String reqOwnerType, String reqMerchantId) {
        if (reqOwnerType != null && !reqOwnerType.isBlank()
                && !reqOwnerType.trim().equalsIgnoreCase(currentOwnerType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "归属类型不可修改");
        }
        if (reqMerchantId != null && !reqMerchantId.isBlank()
                && !reqMerchantId.trim().equals(currentMerchantId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "归属商户不可修改");
        }
    }

    private String resolveMerchantForWrite(Actor actor, String requestedMerchantId) {
        String mid = requestedMerchantId == null ? "" : requestedMerchantId.trim();
        if (mid.isEmpty()) {
            if (actor.merchantMode && actor.merchantIds.size() == 1) {
                mid = actor.merchantIds.iterator().next();
            } else {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择归属组织（merchantId 必填）");
            }
        }
        if (actor.merchantMode || !actor.global) {
            if (!actor.merchantIds.contains(mid)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "归属组织不在你的数据范围内");
            }
        }
        if (merchantMapper.selectById(mid) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户不存在：" + mid);
        }
        return mid;
    }

    private void requireItemEditable(Actor actor, ProductLibraryItem item) {
        if (ProductLibraryItem.OWNER_PLATFORM.equals(item.getOwnerType())) {
            if (!actor.global) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "平台共享商品仅全局运营可修改；范围账号请新建商户自有商品");
            }
            return;
        }
        if (!actor.global && !actor.merchantIds.contains(item.getOwnerMerchantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "商品库条目不在你的数据范围内");
        }
    }

    private void requireItemVisibleForUse(Actor actor, ProductLibraryItem item) {
        if (ProductLibraryItem.OWNER_PLATFORM.equals(item.getOwnerType())) {
            if (!actor.merchantMode) {
                return;
            }
            if (!ProductLibraryItem.STATUS_ACTIVE.equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该平台共享商品已停用");
            }
            List<ProductLibraryOrgRow> orgs = orgMapper.findByItemId(item.getItemId());
            if (orgs.isEmpty()) {
                return;
            }
            boolean hit = orgs.stream().anyMatch(o -> actor.merchantIds.contains(o.getMerchantId()));
            if (!hit) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该平台共享商品未关联你的组织");
            }
            return;
        }
        if (!actor.global && !actor.merchantIds.contains(item.getOwnerMerchantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "商品库条目不在你的数据范围内");
        }
    }

    private void requireTemplateVisible(Actor actor, DistributionTemplate template) {
        if (DistributionTemplate.OWNER_PLATFORM.equals(template.getOwnerType())) {
            return;
        }
        if (!actor.global && !actor.merchantIds.contains(template.getOwnerMerchantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "铺货模板不在你的数据范围内");
        }
    }

    private void requireTemplateEditable(Actor actor, DistributionTemplate template) {
        if (DistributionTemplate.OWNER_PLATFORM.equals(template.getOwnerType())) {
            if (!actor.global) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "平台共享模板仅全局运营可修改；范围账号请新建商户自有模板");
            }
            return;
        }
        if (!actor.global && !actor.merchantIds.contains(template.getOwnerMerchantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "铺货模板不在你的数据范围内");
        }
    }

    private int clearAppliedPrice(Long templateId, String deviceId, String skuId) {
        DistributionPriceApplication app = priceApplicationMapper.findByTemplateDeviceSku(
                templateId, deviceId, skuId);
        if (app == null) {
            return 0;
        }
        int deleted = priceMapper.deleteIfPriceMatches(deviceId, skuId, app.getPriceCents());
        priceApplicationMapper.deleteByTemplateDeviceSku(templateId, deviceId, skuId);
        return deleted;
    }

    private int clearAppliedPricesForTemplateSku(Long templateId, String skuId) {
        List<DistributionPriceApplication> apps =
                priceApplicationMapper.findByTemplateIdAndSkuId(templateId, skuId);
        int deleted = 0;
        for (DistributionPriceApplication app : apps) {
            deleted += clearAppliedPrice(templateId, app.getDeviceId(), skuId);
        }
        return deleted;
    }

    private int clearAppliedPricesForTemplate(Long templateId) {
        List<DistributionPriceApplication> apps = priceApplicationMapper.findByTemplateId(templateId);
        int deleted = 0;
        for (DistributionPriceApplication app : apps) {
            deleted += clearAppliedPrice(templateId, app.getDeviceId(), app.getSkuId());
        }
        return deleted;
    }

    private int clearAppliedPricesForLibraryItem(Long libraryItemId) {
        List<DistributionPriceApplication> apps =
                priceApplicationMapper.findByLibraryItemId(libraryItemId);
        int deleted = 0;
        for (DistributionPriceApplication app : apps) {
            deleted += clearAppliedPrice(app.getTemplateId(), app.getDeviceId(), app.getSkuId());
        }
        return deleted;
    }

    private void touchTemplate(DistributionTemplate template, Long operatorId) {
        template.setUpdatedBy(operatorId);
        template.setUpdatedAt(Instant.now());
        templateMapper.updateById(template);
    }

    private List<DistributionTemplateItemRow> visibleTemplateRows(
            Actor actor, List<DistributionTemplateItemRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        if (actor.global) {
            return rows;
        }
        List<DistributionTemplateItemRow> active = rows.stream()
                .filter(r -> !Boolean.TRUE.equals(r.getLibraryDeleted())
                        && r.getSkuId() != null && !r.getSkuId().isBlank())
                .filter(r -> ProductLibraryItem.STATUS_ACTIVE.equals(r.getLibraryStatus()))
                .toList();
        Set<Long> platformIds = active.stream()
                .filter(r -> ProductLibraryItem.OWNER_PLATFORM.equals(r.getLibraryOwnerType()))
                .map(DistributionTemplateItemRow::getLibraryItemId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Set<Long> visiblePlatformIds = visiblePlatformItemIds(actor, platformIds);
        return active.stream().filter(r -> {
            if (ProductLibraryItem.OWNER_MERCHANT.equals(r.getLibraryOwnerType())) {
                return actor.merchantIds.contains(r.getLibraryOwnerMerchantId());
            }
            return visiblePlatformIds.contains(r.getLibraryItemId());
        }).toList();
    }

    private List<DistributionTemplateExportRow> visibleExportRows(
            Actor actor, List<DistributionTemplateExportRow> rows) {
        if (actor.global || rows == null || rows.isEmpty()) {
            return rows == null ? List.of() : rows;
        }
        List<DistributionTemplateExportRow> active = rows.stream()
                .filter(r -> !Boolean.TRUE.equals(r.getLibraryDeleted())
                        && r.getSkuId() != null && !r.getSkuId().isBlank())
                .filter(r -> ProductLibraryItem.STATUS_ACTIVE.equals(r.getLibraryStatus()))
                .toList();
        Set<Long> platformIds = active.stream()
                .filter(r -> ProductLibraryItem.OWNER_PLATFORM.equals(r.getLibraryOwnerType()))
                .map(DistributionTemplateExportRow::getLibraryItemId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Set<Long> visiblePlatformIds = visiblePlatformItemIds(actor, platformIds);
        return active.stream().filter(r -> {
            if (ProductLibraryItem.OWNER_MERCHANT.equals(r.getLibraryOwnerType())) {
                return actor.merchantIds.contains(r.getLibraryOwnerMerchantId());
            }
            return visiblePlatformIds.contains(r.getLibraryItemId());
        }).toList();
    }

    private Set<Long> visiblePlatformItemIds(Actor actor, Collection<Long> platformIds) {
        if (!actor.merchantMode) {
            return new java.util.HashSet<>(platformIds);
        }
        Map<Long, List<String>> orgsByItem = new HashMap<>();
        if (!platformIds.isEmpty()) {
            for (ProductLibraryOrgRow org : orgMapper.findByItemIds(platformIds)) {
                orgsByItem.computeIfAbsent(org.getItemId(), k -> new ArrayList<>())
                        .add(org.getMerchantId());
            }
        }
        Set<Long> visible = new java.util.HashSet<>();
        for (Long id : platformIds) {
            List<String> orgs = orgsByItem.getOrDefault(id, List.of());
            if (orgs.isEmpty() || orgs.stream().anyMatch(actor.merchantIds::contains)) {
                visible.add(id);
            }
        }
        return visible;
    }

    private DistributionTemplateDetailDto buildTemplateDetail(Actor actor,
                                                               DistributionTemplate template) {
        List<DistributionTemplateItemRow> rows = visibleTemplateRows(actor,
                templateItemMapper.findDetailRows(template.getTemplateId()));
        List<DistributionTemplateItemDto> items = rows.stream().map(r -> {
            Integer effectivePrice = r.getPriceCents() != null ? r.getPriceCents()
                    : (r.getLibraryPriceCents() != null ? r.getLibraryPriceCents()
                    : r.getCatalogPriceCents());
            int libCap = resolveLibraryCapacity(r.getLibraryCapacity());
            int effectiveCap = r.getCapacity() != null && r.getCapacity() > 0 ? r.getCapacity() : libCap;
            return new DistributionTemplateItemDto(
                    r.getItemId(), r.getLibraryItemId(), r.getSkuId(),
                    r.getSkuName() == null ? r.getSkuId() : r.getSkuName(),
                    r.getDisplayName(), r.getBarcode(), r.getImageUrl(),
                    r.getPriceCents(), r.getCapacity(), effectivePrice, effectiveCap,
                    r.getLibraryPriceCents(), libCap,
                    r.getSortOrder() == null ? 0 : r.getSortOrder());
        }).toList();
        String merchantName = template.getOwnerMerchantId() == null ? null
                : loadMerchantNames(List.of(template.getOwnerMerchantId()))
                        .get(template.getOwnerMerchantId());
        return new DistributionTemplateDetailDto(
                template.getTemplateId(), template.getTemplateName(), template.getOwnerType(),
                template.getOwnerMerchantId(), merchantName, template.getRemark(),
                items.size(), template.getCreatedAt(), template.getUpdatedAt(), items);
    }

    private ProductLibraryItemDto loadItemDto(Long itemId) {
        ProductLibraryItem item = requireItem(itemId);
        SkuCatalog sku = skuCatalogMapper.selectById(item.getSkuId());
        Merchant ownerMerchant = item.getOwnerMerchantId() == null ? null
                : merchantMapper.selectById(item.getOwnerMerchantId());
        int orgCount = orgMapper.findByItemId(itemId).size();
        return new ProductLibraryItemDto(
                item.getItemId(), item.getOwnerType(), item.getOwnerMerchantId(),
                ownerMerchant == null ? null : ownerMerchant.getMerchantName(),
                item.getSkuId(), sku == null ? item.getSkuId() : sku.getSkuName(),
                item.getDisplayName(), sku == null ? null : sku.getBarcode(),
                sku == null ? null : sku.getCategory(),
                sku == null ? null : sku.getPriceCents(), item.getPriceCents(),
                item.getCapacity(), item.getStatus(), item.getRemark(),
                List.of(), List.of(), orgCount, item.getCreatedAt(), item.getUpdatedAt());
    }

    private Map<String, String> loadMerchantNames(Collection<String> merchantIds) {
        Map<String, String> out = new HashMap<>();
        if (merchantIds == null || merchantIds.isEmpty()) {
            return out;
        }
        for (Merchant m : merchantMapper.selectBatchIds(merchantIds)) {
            if (m.getMerchantName() != null) {
                out.put(m.getMerchantId(), m.getMerchantName());
            }
        }
        return out;
    }

    private static DistributionTemplateDto toTemplateDto(DistributionTemplateRow r) {
        return new DistributionTemplateDto(
                r.getTemplateId(), r.getTemplateName(), r.getOwnerType(), r.getOwnerMerchantId(),
                r.getOwnerMerchantName(), r.getRemark(),
                r.getItemCount() == null ? 0 : r.getItemCount(), r.getCreatedAt(), r.getUpdatedAt());
    }

    private static DistributionTemplateDto toTemplateDto(DistributionTemplate t, int itemCount) {
        return new DistributionTemplateDto(
                t.getTemplateId(), t.getTemplateName(), t.getOwnerType(), t.getOwnerMerchantId(),
                null, t.getRemark(), itemCount, t.getCreatedAt(), t.getUpdatedAt());
    }

    // ── 通用校验 ────────────────────────────────────────────────────────────

    static String normalizeOwnerTypeFilter(String ownerType) {
        if (ownerType == null || ownerType.isBlank() || "ALL".equalsIgnoreCase(ownerType.trim())) {
            return null;
        }
        String ot = ownerType.trim().toUpperCase();
        if (!ProductLibraryItem.OWNER_PLATFORM.equals(ot)
                && !ProductLibraryItem.OWNER_MERCHANT.equals(ot)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "ownerType 仅支持 PLATFORM / MERCHANT");
        }
        return ot;
    }

    static String keywordPattern(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String kw = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + kw + "%";
    }

    private static String normalizeText(String raw, int maxLen, String label) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > maxLen) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    label + "最多 " + maxLen + " 个字符");
        }
        return text;
    }

    private static Integer validatePrice(Integer priceCents) {
        if (priceCents == null) {
            return null;
        }
        if (priceCents <= 0 || priceCents > MAX_PRICE_CENTS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "价格须在 1~" + MAX_PRICE_CENTS + " 分之间（整数分）");
        }
        return priceCents;
    }

    private static int resolveCapacity(DistributionTemplateItemRow row) {
        if (row.getCapacity() != null && row.getCapacity() > 0) {
            return row.getCapacity();
        }
        return resolveLibraryCapacity(row.getLibraryCapacity());
    }

    private static int resolveCapacity(DistributionTemplateExportRow row) {
        if (row.getCapacity() != null && row.getCapacity() > 0) {
            return row.getCapacity();
        }
        return resolveLibraryCapacity(row.getLibraryCapacity());
    }

    /** 容量缺失必须 fail-closed：条目建单时已有合法默认值，运行期脏数据不允许静默按 8 铺货。 */
    private static int resolveLibraryCapacity(Integer capacity) {
        if (capacity == null || capacity <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "模板商品容量未配置，请先修正商品库条目容量后再铺货");
        }
        return capacity;
    }

    private static int validateCapacity(int capacity) {
        if (capacity <= 0 || capacity > MAX_CAPACITY) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "容量须在 1~" + MAX_CAPACITY + " 之间");
        }
        return capacity;
    }

    private static String normalizeStatus(String status, String fallback) {
        if (status == null || status.isBlank()) {
            return fallback;
        }
        String st = status.trim().toUpperCase();
        if (!ProductLibraryItem.STATUS_ACTIVE.equals(st)
                && !ProductLibraryItem.STATUS_INACTIVE.equals(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE / INACTIVE");
        }
        return st;
    }

    private static String fmt(Instant value) {
        return value == null ? "" : TIME_FMT.format(value.atZone(ZONE));
    }
}
