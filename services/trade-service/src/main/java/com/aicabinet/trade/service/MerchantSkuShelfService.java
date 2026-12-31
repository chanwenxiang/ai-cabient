package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantSkuShelfRequest;
import com.aicabinet.common.dto.MerchantSkuShelfResultDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuPriceMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 商户端商品下架/上架（V677）。
 *
 * <p><b>为什么是「标记位」而不是删库存行</b>：后台单柜下架（{@code AdminDashboardService.removeDeviceSkuInventory}）
 * 是删 {@code device_sku_inventory} 行，且只在账面=0 且批次剩余=0 时才允许——删行会把账面数量与原售价
 * 一起丢掉。商户端要求「下架不销毁账面库存、上架后数量与价格与下架前一致」，所以复用既有台账行，
 * 只加下架标记三列（{@code off_shelf_at / off_shelf_scope / off_shelf_by_user_id}，同 V599
 * {@code expiry_sale_blocked_at} 的柜×SKU 粒度标记模式）：下架置标记、上架清标记，quantity 与
 * device_sku_price 从不被本服务改动。所有可售判定入口（消费者目录/附近柜预览/补货建议/低库存/
 * 设备详情在售清单/将邑在售面下发）都排除 {@code off_shelf_at IS NOT NULL} 的行。</p>
 *
 * <p><b>全店上架为何不会复活此前单柜下架的柜</b>：{@code off_shelf_scope} 记录「这一行是被哪种范围带下架的」。
 * 全店下架只给在售行打 {@code STORE} 标记（已被单柜下架的 {@code CABINET} 行原样不动）；全店上架只清
 * {@code scope='STORE'} 的行（SQL 谓词 CAS）；单柜上架清该行（任意 scope）。</p>
 *
 * <p><b>幂等与并发</b>：置/清标记都是带谓词的单条 UPDATE（{@code AND off_shelf_at IS NULL} /
 * {@code AND off_shelf_at IS NOT NULL}），返回 1 才算实际跃迁——重复提交与并发双提交只有一个赢家，
 * 输家 0 行 ⇒ 返回 alreadyOffShelf/alreadyOnShelf 且不写审计；全店范围在同一事务内逐柜 CAS，
 * 任何一步抛错整体回滚，不留半下架状态。</p>
 *
 * <p><b>不改 sku_catalog.status</b>：商品档案是全平台共享的（无商户归属列），改它会波及其他商户；
 * 商户下架只作用于本商户柜机的柜×商品行。同理，上架只清柜×商品的下架标记，不校验也不改档案态——
 * 若档案本身非 ACTIVE，上架结果文案会显式提示消费者端仍不可见。</p>
 *
 * <p><b>STORE 非持久禁售（明示口径）</b>：全店下架只对「执行时该商户在操作者可见柜机范围内、且已有
 * 库存行的柜×SKU」打 STORE 标记，不建立持久禁售名单。若某柜当时没有该 SKU 库存行、事后补货新建行，
 * 新行 {@code off_shelf_at} 默认 NULL（在售）——新建库存行默认在售与既有台账语义一致，不在此隐式拦截。</p>
 *
 * <p><b>STORE 可见范围（scopeLimited）</b>：STORE 范围 = 可见柜机 ∩ 锚点商户柜机（含柜机收窄）。
 * 当可见柜机数少于该商户柜机总数时，结果 {@code scopeLimited=true} 且文案明示仅覆盖可见范围，
 * 不冒充覆盖全店；不因此直接 403（收窄是账号的合法柜机权限，不应禁止其在可见范围内操作）。</p>
 *
 * <p><b>在途订单</b>：下架不碰库存扣减/结算链（与后台下架后「物理取出被识别仍按最后售价结算」的
 * 既有口径一致：结算只认批次/账面，不看档案状态）；生效后新售卖入口（消费者目录/附近预览/
 * 将邑在售面/补货建议）不再出现该商品。</p>
 */
@Service
public class MerchantSkuShelfService {

    public static final String SCOPE_CABINET = "CABINET";
    public static final String SCOPE_STORE = "STORE";

    public static final String TARGET_OFF_SHELF = "OFF_SHELF";
    public static final String TARGET_ON_SHELF = "ON_SHELF";

    public static final String PERM_OFF_SHELF = "merchant:pricing:off-shelf";
    public static final String PERM_ON_SHELF = "merchant:pricing:on-shelf";

    /** 审计 action（≤64 列宽）：与 MERCHANT_SKU_PRICE 同族前缀，便于后台按动作检索。 */
    public static final String AUDIT_ACTION_OFF = "MERCHANT_SKU_OFF_SHELF";
    public static final String AUDIT_ACTION_ON = "MERCHANT_SKU_ON_SHELF";
    public static final String AUDIT_TARGET_TYPE = "SKU_SHELF";
    /** 审计 detail 列宽 512：柜机清单只列前 N 台，其余折成 ...(+N)。 */
    static final int AUDIT_DETAIL_MAX_DEVICES = 8;
    private static final String SOURCE = "MERCHANT_MP";

    private final DeviceSkuInventoryMapper inventoryRepository;
    private final DeviceSkuPriceMapper priceRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final DeviceInfoMapper deviceRepository;
    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final AdminAuditService auditService;

    public MerchantSkuShelfService(DeviceSkuInventoryMapper inventoryRepository,
                                   DeviceSkuPriceMapper priceRepository,
                                   SkuCatalogMapper skuCatalogRepository,
                                   DeviceInfoMapper deviceRepository,
                                   PermissionService permissionService,
                                   MerchantPortalGuard merchantPortalGuard,
                                   MerchantFeaturePackService merchantFeaturePackService,
                                   AdminAuditService auditService) {
        this.inventoryRepository = inventoryRepository;
        this.priceRepository = priceRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.deviceRepository = deviceRepository;
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.auditService = auditService;
    }

    /**
     * 商户端下架（CABINET=仅本柜 / STORE=该柜所属商户的全部柜机）。幂等：已下架返回 alreadyOffShelf。
     */
    @Transactional
    public MerchantSkuShelfResultDto offShelf(Long userId, String skuId, MerchantSkuShelfRequest request) {
        permissionService.requirePermission(userId, PERM_OFF_SHELF);
        merchantPortalGuard.requireAccess(userId);
        String sku = requireSkuId(skuId);
        String scope = normalizeScope(request == null ? null : request.scope());
        String deviceId = requireDeviceId(request == null ? null : request.deviceId());
        // 归属 fail-closed 先于 SKU 存在性查询：越权柜机一律 403，不用 404/403 差异泄露 SKU 是否存在。
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.BIZ);
        DeviceInfo device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        SkuCatalog catalog = skuCatalogRepository.findById(sku)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SKU_NOT_FOUND));
        Instant now = Instant.now();

        if (SCOPE_CABINET.equals(scope)) {
            DeviceSkuInventory row = inventoryRepository
                    .findById(new DeviceSkuInventoryId(deviceId, sku)).orElse(null);
            if (row == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该柜机未上架此商品，无法下架");
            }
            if (row.isOffShelf()) {
                return alreadyResult(sku, scope, TARGET_OFF_SHELF, true, false, false,
                        "该商品在本柜已下架，无需重复操作");
            }
            int updated = inventoryRepository.markOffShelf(deviceId, sku, SCOPE_CABINET, userId, now);
            if (updated == 0) {
                // 并发败者：另一位操作者先落了下架标记 ⇒ 幂等成功（不写审计）
                DeviceSkuInventory fresh = inventoryRepository
                        .findById(new DeviceSkuInventoryId(deviceId, sku)).orElse(null);
                if (fresh != null && fresh.isOffShelf()) {
                    return alreadyResult(sku, scope, TARGET_OFF_SHELF, true, false, false,
                            "该商品在本柜已下架，无需重复操作");
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT, "库存状态已被并发修改，请刷新后重试");
            }
            List<DeviceSkuInventory> affectedRows = List.of(row);
            writeAudit(userId, AUDIT_ACTION_OFF, deviceId, scope, device.getMerchantId(), catalog,
                    affectedRows, TARGET_OFF_SHELF);
            return changedResult(sku, scope, TARGET_OFF_SHELF, List.of(deviceId), false,
                    "已从「" + deviceLabel(device, deviceId) + "」下架「" + catalog.getSkuName() + "」");
        }

        // STORE：该锚点柜所属商户的全部柜机（限定在操作者可见的柜机范围内，fail-closed）。
        String merchantId = device.getMerchantId();
        List<String> storeDevices = storeDeviceIds(userId, merchantId);
        boolean scopeLimited = isStoreScopeLimited(merchantId, storeDevices.size());
        String scopeSuffix = scopeLimited ? "（仅覆盖你可见的柜机）" : "";
        List<DeviceSkuInventory> rows = skuRowsOnDevices(storeDevices, sku);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    scopeLimited ? "该商品在你可见的本店柜机无库存行，无法下架" : "该商品在本店柜机无库存行，无法下架");
        }
        List<DeviceSkuInventory> onShelfRows = rows.stream().filter(r -> !r.isOffShelf()).toList();
        if (onShelfRows.isEmpty()) {
            return alreadyResult(sku, scope, TARGET_OFF_SHELF, true, false, scopeLimited,
                    "该商品在本店可见柜机已全部下架，无需重复操作");
        }
        List<String> affected = new ArrayList<>();
        for (DeviceSkuInventory row : onShelfRows) {
            if (inventoryRepository.markOffShelf(row.getDeviceId(), sku, SCOPE_STORE, userId, now) == 1) {
                affected.add(row.getDeviceId());
            }
        }
        if (affected.isEmpty()) {
            // 并发双提交：全部行都被先到的请求下架 ⇒ 幂等成功、不写重复审计
            return alreadyResult(sku, scope, TARGET_OFF_SHELF, true, false, scopeLimited,
                    "该商品在本店可见柜机已全部下架，无需重复操作");
        }
        List<DeviceSkuInventory> affectedRows = onShelfRows.stream()
                .filter(r -> affected.contains(r.getDeviceId())).toList();
        writeAudit(userId, AUDIT_ACTION_OFF, deviceId, scope, merchantId, catalog,
                affectedRows, TARGET_OFF_SHELF);
        return changedResult(sku, scope, TARGET_OFF_SHELF, affected, scopeLimited,
                "已从本店可见范围内 " + affected.size() + " 台柜机下架「" + catalog.getSkuName() + "」" + scopeSuffix);
    }

    /**
     * 商户端上架/恢复（CABINET=仅本柜 / STORE=只恢复全店下架带走的柜机）。
     * 幂等：已是在售态返回 alreadyOnShelf。恢复的是下架前的账面数量与原售价（下架期间从未改动）。
     */
    @Transactional
    public MerchantSkuShelfResultDto onShelf(Long userId, String skuId, MerchantSkuShelfRequest request) {
        permissionService.requirePermission(userId, PERM_ON_SHELF);
        merchantPortalGuard.requireAccess(userId);
        String sku = requireSkuId(skuId);
        String scope = normalizeScope(request == null ? null : request.scope());
        String deviceId = requireDeviceId(request == null ? null : request.deviceId());
        // 归属 fail-closed 先于 SKU 存在性查询（同 offShelf）
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.BIZ);
        DeviceInfo device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        SkuCatalog catalog = skuCatalogRepository.findById(sku)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SKU_NOT_FOUND));
        // 上架只清柜×商品下架标记；档案 status 非 ACTIVE 时如实提示消费者端仍不可见（不擅自改全局档案）。
        String catalogNote = catalogActive(catalog)
                ? "" : "；注意：该商品档案当前非在售状态，消费者端仍不会展示，需先在运营后台恢复商品档案";

        if (SCOPE_CABINET.equals(scope)) {
            DeviceSkuInventory row = inventoryRepository
                    .findById(new DeviceSkuInventoryId(deviceId, sku)).orElse(null);
            if (row == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该柜机无此商品库存行，无法上架");
            }
            if (!row.isOffShelf()) {
                return alreadyResult(sku, scope, TARGET_ON_SHELF, false, true, false,
                        "该商品在本柜已在售，无需重复操作" + catalogNote);
            }
            int updated = inventoryRepository.clearOffShelf(deviceId, sku, false);
            if (updated == 0) {
                DeviceSkuInventory fresh = inventoryRepository
                        .findById(new DeviceSkuInventoryId(deviceId, sku)).orElse(null);
                if (fresh != null && !fresh.isOffShelf()) {
                    return alreadyResult(sku, scope, TARGET_ON_SHELF, false, true, false,
                            "该商品在本柜已在售，无需重复操作" + catalogNote);
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT, "库存状态已被并发修改，请刷新后重试");
            }
            writeAudit(userId, AUDIT_ACTION_ON, deviceId, scope, device.getMerchantId(), catalog,
                    List.of(row), TARGET_ON_SHELF);
            return changedResult(sku, scope, TARGET_ON_SHELF, List.of(deviceId), false,
                    "已在「" + deviceLabel(device, deviceId) + "」恢复上架「" + catalog.getSkuName() + "」" + catalogNote);
        }

        String merchantId = device.getMerchantId();
        List<String> storeDevices = storeDeviceIds(userId, merchantId);
        boolean scopeLimited = isStoreScopeLimited(merchantId, storeDevices.size());
        String scopeSuffix = scopeLimited ? "（仅覆盖你可见的柜机）" : "";
        List<DeviceSkuInventory> rows = skuRowsOnDevices(storeDevices, sku);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    scopeLimited ? "该商品在你可见的本店柜机无库存行，无法上架" : "该商品在本店柜机无库存行，无法上架");
        }
        // 🔴 只恢复 scope=STORE 的行：此前被单柜下架（CABINET）的柜机不得被全店上架一并复活
        List<DeviceSkuInventory> storeOffRows = rows.stream()
                .filter(r -> r.isOffShelf() && SCOPE_STORE.equals(r.getOffShelfScope()))
                .toList();
        if (storeOffRows.isEmpty()) {
            boolean hasCabinetOff = rows.stream().anyMatch(r -> r.isOffShelf() && SCOPE_CABINET.equals(r.getOffShelfScope()));
            if (hasCabinetOff) {
                // 范围并未全部处于在售态：alreadyOnShelf 必须为 false，changed=false 表达未发生跃迁
                return noChangeResult(sku, scope, TARGET_ON_SHELF, false, false, scopeLimited,
                        "本店可见范围内没有全店下架的柜机可恢复（此前单柜下架的柜机不会被全店上架恢复，请到对应柜机单独上架）");
            }
            return alreadyResult(sku, scope, TARGET_ON_SHELF, false, true, scopeLimited,
                    "该商品在本店可见柜机已在售，无需重复操作" + catalogNote);
        }
        List<String> affected = new ArrayList<>();
        for (DeviceSkuInventory row : storeOffRows) {
            if (inventoryRepository.clearOffShelf(row.getDeviceId(), sku, true) == 1) {
                affected.add(row.getDeviceId());
            }
        }
        if (affected.isEmpty()) {
            return alreadyResult(sku, scope, TARGET_ON_SHELF, false, true, scopeLimited,
                    "该商品在本店可见柜机已在售，无需重复操作" + catalogNote);
        }
        List<DeviceSkuInventory> affectedRows = storeOffRows.stream()
                .filter(r -> affected.contains(r.getDeviceId())).toList();
        writeAudit(userId, AUDIT_ACTION_ON, deviceId, scope, merchantId, catalog,
                affectedRows, TARGET_ON_SHELF);
        return changedResult(sku, scope, TARGET_ON_SHELF, affected, scopeLimited,
                "已在本店可见范围内 " + affected.size() + " 台柜机恢复上架「" + catalog.getSkuName() + "」"
                        + scopeSuffix + catalogNote);
    }

    /** 该商户在操作者可见范围内（经营包 + 柜机收窄）的全部柜机，按 deviceId 升序保证加锁顺序确定。 */
    private List<String> storeDeviceIds(Long userId, String merchantId) {
        if (merchantId == null || merchantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
        Set<String> ids = new LinkedHashSet<>();
        for (DeviceInfo d : merchantFeaturePackService.allowedDevicesForPack(userId, MerchantFeaturePacks.BIZ)) {
            if (d != null && merchantId.equals(d.getMerchantId()) && d.getDeviceId() != null) {
                ids.add(d.getDeviceId());
            }
        }
        List<String> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator.naturalOrder());
        return sorted;
    }

    /** STORE 范围是否因柜机收窄而未覆盖锚点商户全部柜机（与 allowedDevicesForPack 同源 findByMerchantIdIn）。 */
    private boolean isStoreScopeLimited(String merchantId, int visibleCount) {
        if (merchantId == null || merchantId.isBlank()) {
            return false;
        }
        int total = deviceRepository.findByMerchantIdIn(Set.of(merchantId)).size();
        return visibleCount < total;
    }

    private List<DeviceSkuInventory> skuRowsOnDevices(List<String> deviceIds, String skuId) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return List.of();
        }
        // SQL 下推 device_id IN + sku_id（不拉整柜全部 SKU 到内存筛）；SQL 再按 device_id 排序
        return inventoryRepository.findRowsByDeviceIdsAndSkuId(deviceIds, skuId).stream()
                .filter(r -> r != null && skuId.equals(r.getSkuId()))
                .sorted(Comparator.comparing(DeviceSkuInventory::getDeviceId))
                .toList();
    }

    private static boolean catalogActive(SkuCatalog catalog) {
        return catalog != null && catalog.getStatus() != null
                && "ACTIVE".equalsIgnoreCase(catalog.getStatus().trim());
    }

    /**
     * 审计（复用既有 admin_audit_log / AdminAuditService）：操作者、商户、商品、scope、受影响柜机清单/数量、
     * 跃迁前后状态、库存快照（数量+当前生效覆盖价/目录价）、来源（商户小程序）、时间。
     * 只在发生实际跃迁（CAS 命中 ≥1 行）时调用一次——无操作重复请求不写审计。
     */
    private void writeAudit(Long userId, String action, String anchorDeviceId, String scope,
                            String merchantId, SkuCatalog catalog, List<DeviceSkuInventory> rows,
                            String targetState) {
        Map<String, Integer> overrideByDevice = new HashMap<>();
        List<String> deviceIds = rows.stream().map(DeviceSkuInventory::getDeviceId).toList();
        if (!deviceIds.isEmpty()) {
            for (DeviceSkuPrice p : priceRepository.findByIdDeviceIdIn(deviceIds)) {
                if (p != null && catalog.getSkuId().equals(p.getSkuId()) && p.isEnabled()) {
                    overrideByDevice.put(p.getDeviceId(), p.getPriceCents());
                }
            }
        }
        StringBuilder devices = new StringBuilder();
        int listed = 0;
        for (DeviceSkuInventory r : rows) {
            if (listed >= AUDIT_DETAIL_MAX_DEVICES) {
                break;
            }
            if (listed > 0) {
                devices.append(',');
            }
            int price = overrideByDevice.getOrDefault(r.getDeviceId(), catalog.getPriceCents());
            devices.append(r.getDeviceId()).append("(q=").append(r.getQuantity())
                    .append(",price=").append(price).append(')');
            listed++;
        }
        if (rows.size() > listed) {
            devices.append("...(+").append(rows.size() - listed).append(')');
        }
        String from = TARGET_OFF_SHELF.equals(targetState) ? TARGET_ON_SHELF : TARGET_OFF_SHELF;
        String detail = "source=" + SOURCE
                + ";operator=" + userId
                + ";merchant=" + (merchantId == null ? "" : merchantId)
                + ";sku=" + catalog.getSkuId()
                + ";scope=" + scope
                + ";from=" + from
                + ";to=" + targetState
                + ";devices=" + rows.size() + "[" + devices + "]"
                + ";at=" + Instant.now();
        // 双保险：admin_audit_log.detail 为 VARCHAR(512)，AdminAuditService 落库前亦截断 512；此处先自截断防长柜号撑爆拼接
        if (detail.length() > 512) {
            detail = detail.substring(0, 512);
        }
        auditService.appendLog(userId, action, AUDIT_TARGET_TYPE, anchorDeviceId + ":" + catalog.getSkuId(), detail);
    }

    private static MerchantSkuShelfResultDto changedResult(String skuId, String scope, String targetState,
                                                           List<String> affectedDeviceIds, boolean scopeLimited,
                                                           String message) {
        List<String> devices = List.copyOf(affectedDeviceIds);
        return new MerchantSkuShelfResultDto(skuId, scope, targetState, true,
                false, false,
                devices, devices.size(), message, scopeLimited);
    }

    private static MerchantSkuShelfResultDto alreadyResult(String skuId, String scope, String targetState,
                                                           boolean alreadyOffShelf, boolean alreadyOnShelf,
                                                           boolean scopeLimited, String message) {
        return noChangeResult(skuId, scope, targetState, alreadyOffShelf, alreadyOnShelf, scopeLimited, message);
    }

    private static MerchantSkuShelfResultDto noChangeResult(String skuId, String scope, String targetState,
                                                            boolean alreadyOffShelf, boolean alreadyOnShelf,
                                                            boolean scopeLimited, String message) {
        return new MerchantSkuShelfResultDto(skuId, scope, targetState, false,
                alreadyOffShelf, alreadyOnShelf,
                List.of(), 0, message, scopeLimited);
    }

    private static String deviceLabel(DeviceInfo device, String deviceId) {
        String name = device.getDeviceName();
        return name == null || name.isBlank() ? deviceId : name;
    }

    private static String requireSkuId(String skuId) {
        if (skuId == null || skuId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品 ID 不能为空");
        }
        return skuId.trim();
    }

    private static String requireDeviceId(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        return deviceId.trim();
    }

    static String normalizeScope(String raw) {
        String scope = raw == null ? "" : raw.trim().toUpperCase(java.util.Locale.ROOT);
        if (!SCOPE_CABINET.equals(scope) && !SCOPE_STORE.equals(scope)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "下架范围仅支持 CABINET（仅本柜）或 STORE（全店）");
        }
        return scope;
    }
}
