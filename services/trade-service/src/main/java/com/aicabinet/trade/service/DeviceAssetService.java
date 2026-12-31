package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceLifecycleEventDto;
import com.aicabinet.common.dto.DeviceLifecycleRequest;
import com.aicabinet.common.dto.StockHealthPageDto;
import com.aicabinet.common.dto.StockHealthRowDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceLifecycleEvent;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceLifecycleEventMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.PagingSupport;
import com.aicabinet.trade.support.SkuOnShelf;
import com.aicabinet.trade.support.SkuStockLevel;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class DeviceAssetService {
    private static final String NEAR_EXPIRY = "NEAR_EXPIRY";
    private static final String RETURNING = "RETURNING";
    private static final String STOCKOUT = "STOCKOUT";
    /** 缺货复合维度：STOCKOUT + LOW，不含临期行（工作台缺货下钻口径）。 */
    static final String SHORTAGE = "SHORTAGE";
    private static final String DEPLOYED = "DEPLOYED";
    private static final String INBOUND = "INBOUND";
    private static final String RETIRED = "RETIRED";


    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> LIFECYCLE = Set.of(INBOUND, "IDLE", DEPLOYED, RETURNING, RETIRED);
    private static final Set<String> COOP = Set.of("SELF", "FRANCHISE", "CONSIGN", "RENTAL");

    private final DeviceInfoMapper deviceInfoMapper;
    private final DeviceLifecycleEventMapper lifecycleEventMapper;
    private final DeviceSkuInventoryMapper inventoryMapper;
    private final DeviceSkuLotMapper lotMapper;
    private final InventoryLotService inventoryLotService;
    private final SkuCatalogMapper skuCatalogMapper;
    private final MerchantMapper merchantMapper;
    private final MerchantScopeService merchantScopeService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final MerchantDeviceIncidentNotifyService incidentNotifyService;
        /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final DeviceAssetService self;
    /** 生命周期前置检查用（setter 可选注入，手工构造测试零改动；Spring 下必注入）。 */
    private ReplenishmentTaskMapper replenishmentTaskMapper;
    private ShoppingSessionMapper shoppingSessionMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLifecycleGuardMappers(ReplenishmentTaskMapper replenishmentTaskMapper,
                                  ShoppingSessionMapper shoppingSessionMapper) {
        this.replenishmentTaskMapper = replenishmentTaskMapper;
        this.shoppingSessionMapper = shoppingSessionMapper;
    }

    public DeviceAssetService(DeviceInfoMapper deviceInfoMapper,
                              DeviceLifecycleEventMapper lifecycleEventMapper,
                              DeviceSkuInventoryMapper inventoryMapper,
                              DeviceSkuLotMapper lotMapper,
                              InventoryLotService inventoryLotService,
                              SkuCatalogMapper skuCatalogMapper,
                              MerchantMapper merchantMapper,
                              MerchantScopeService merchantScopeService,
                              PermissionService permissionService,
                              AdminAuditService auditService,
                              DistributedLockService distributedLockService,
                              MerchantDeviceIncidentNotifyService incidentNotifyService,
                              @Lazy DeviceAssetService self) {
        this.deviceInfoMapper = deviceInfoMapper;
        this.lifecycleEventMapper = lifecycleEventMapper;
        this.inventoryMapper = inventoryMapper;
        this.lotMapper = lotMapper;
        this.inventoryLotService = inventoryLotService;
        this.skuCatalogMapper = skuCatalogMapper;
        this.merchantMapper = merchantMapper;
        this.merchantScopeService = merchantScopeService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.incidentNotifyService = incidentNotifyService;
        this.self = self;
    }

    @Transactional
    public DeviceInfo applyLifecycle(Long operatorId, String deviceId, DeviceLifecycleRequest request) {
        return runWithDeviceAssetLock(deviceId, () -> doApplyLifecycle(operatorId, deviceId, request));
    }

    private DeviceInfo doApplyLifecycle(Long operatorId, String deviceId, DeviceLifecycleRequest request) {
        permissionService.requirePermission(operatorId, "ops:device:edit");
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        if (request == null || request.action() == null || request.action().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少 action");
        }
        DeviceInfo device = deviceInfoMapper.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        String action = request.action().trim().toUpperCase(Locale.ROOT);
        String from = normalizeLifecycle(device.getLifecycleStatus());
        String remark = blankToNull(request.remark());
        LifecycleTransition transition = resolveLifecycleTransition(operatorId, device, action, from, remark, request);
        if (transition.noop()) {
            return device;
        }
        guardLifecycleExit(deviceId, action);
        device.setLifecycleStatus(transition.toStatus());
        String salesLockChange = applyLifecycleSalesLock(device, action);
        if (remark != null) {
            device.setLifecycleRemark(remark);
        }
        device.setUpdatedAt(Instant.now());
        deviceInfoMapper.save(device);
        // save=updateById 跳过 null：锁态元数据的置空必须显式落库，否则重投放解锁后
        // 库里仍残留 LIFECYCLE 锁因/撤柜文案（与 sales_locked=false 自相矛盾），
        // 撤柜新锁也会残留旧的解锁宽限时刻与维修预计恢复时间。
        if ("LOCKED".equals(salesLockChange)) {
            deviceInfoMapper.clearSalesUnlockedAt(deviceId);
            deviceInfoMapper.clearSalesLockExpectedRecoveryAt(deviceId);
        } else if ("UNLOCKED".equals(salesLockChange)) {
            deviceInfoMapper.clearSalesLockReason(deviceId);
            deviceInfoMapper.clearSalesLockMeta(deviceId);
        }
        // R2-D2：解绑把 merchantId 置 null，但 save=updateById 跳过 null ⇒ 库里清不掉，
        // 原商户的设备列表/异常/报表仍含该柜且能继续操作（未复绑窗口期的越权面）。
        if ("UNBIND".equals(action) && device.getMerchantId() == null) {
            deviceInfoMapper.clearMerchantId(deviceId);
        }
        // 换绑/退役/移除后恢复信号可能缺失，主动清离线/停售告警的边沿标记，避免 30 天 TTL 内静默。
        if ("BIND".equals(action) || "UNBIND".equals(action) || "RETIRE".equals(action)) {
            incidentNotifyService.clearAllIncidentAlerts(deviceId);
        }
        recordEvent(deviceId, from, transition.toStatus(), action, operatorId, remark);
        auditService.appendLog(operatorId, "DEVICE_LIFECYCLE", "DEVICE", deviceId,
                action + ":" + from + "->" + transition.toStatus());
        return device;
    }

    /**
     * 撤柜类流转前置检查（2026-12-24 拍板）：带货/带单不许退役返厂解绑。
     * 错误码前缀 DEVICE_LIFECYCLE_BLOCKED_*，处置提示随文案返回运营。
     */
    private void guardLifecycleExit(String deviceId, String action) {
        if (!Set.of("UNDEPLOY", "IDLE", "RETURN", "RETIRE", "UNBIND").contains(action)) {
            return;
        }
        var stockRows = inventoryMapper.selectList(Wrappers.<DeviceSkuInventory>lambdaQuery()
                .eq(DeviceSkuInventory::getDeviceId, deviceId)
                .gt(DeviceSkuInventory::getQuantity, 0));
        int stockQty = stockRows == null ? 0
                : stockRows.stream().mapToInt(DeviceSkuInventory::getQuantity).sum();
        // 高危12：撤柜守卫须同时看批次账本——SKU 汇总行可能为 0/缺失而 lot 仍有量
        // （两账不一致时以任一有货为准），只看汇总会带货撤柜、批次库存成孤儿。
        var lotRows = lotMapper.selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .eq(DeviceSkuLot::getDeviceId, deviceId)
                .gt(DeviceSkuLot::getQuantity, 0));
        int lotQty = lotRows == null ? 0
                : lotRows.stream().mapToInt(DeviceSkuLot::getQuantity).sum();
        stockQty = Math.max(stockQty, lotQty);
        if (stockQty > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "DEVICE_LIFECYCLE_BLOCKED_INVENTORY: 柜内仍有库存 " + stockQty
                            + " 件，请先清仓/退库（盘点出柜或调拨回收）后再流转");
        }
        if (replenishmentTaskMapper != null
                && !replenishmentTaskMapper.findByDeviceIdAndStatusIn(
                        deviceId, List.of("PENDING", "IN_PROGRESS")).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "DEVICE_LIFECYCLE_BLOCKED_TASK: 存在活跃补货任务，请先完成或取消后再流转");
        }
        if (shoppingSessionMapper != null
                && shoppingSessionMapper.countByDeviceIdAndStateIn(deviceId, List.of(
                        com.aicabinet.common.enums.SessionState.CREATED,
                        com.aicabinet.common.enums.SessionState.OPENING,
                        com.aicabinet.common.enums.SessionState.SHOPPING,
                        com.aicabinet.common.enums.SessionState.WAITING_UPLOAD,
                        com.aicabinet.common.enums.SessionState.RECOGNIZING,
                        com.aicabinet.common.enums.SessionState.SETTLING,
                        com.aicabinet.common.enums.SessionState.DISPUTED)) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "DEVICE_LIFECYCLE_BLOCKED_SESSION: 存在未结会话/争议单，请先结案后再流转");
        }
    }

    /**
     * 撤柜自动锁机；重新投放/绑定时只解生命周期锁，不误解维修/人工锁。
     * <p>已锁柜机撤柜时<b>不覆盖原锁因</b>（与电源锁同口径）：原先无条件改写为
     * LIFECYCLE，欠费/维修/人工锁的归属被吞，重新投放时又按 LIFECYCLE 解掉，
     * 欠费未清也恢复营业、只能等次日执法重锁（表现为「解锁后又自己锁上」）。
     * @return LOCKED=本次新上生命周期锁；UNLOCKED=本次解生命周期锁；null=锁态未动
     */
    private static String applyLifecycleSalesLock(DeviceInfo device, String action) {
        if (Set.of("UNDEPLOY", "IDLE", "RETURN", "RETIRE", "UNBIND").contains(action)) {
            if (device.salesLockedEnabled()) {
                return null;
            }
            device.setSalesLocked(true);
            device.setSalesLockReasonCode("LIFECYCLE");
            device.setSalesLockReason("设备已撤柜（" + action + "），暂停营业");
            device.setSalesLockExpectedRecoveryAt(null);
            device.setSalesUnlockedAt(null);
            return "LOCKED";
        }
        if (("DEPLOY".equals(action) || "BIND".equals(action))
                && device.salesLockedEnabled()
                && "LIFECYCLE".equals(device.getSalesLockReasonCode())) {
            device.setSalesLocked(false);
            device.setSalesLockReasonCode(null);
            device.setSalesLockReason(null);
            device.setSalesLockExpectedRecoveryAt(null);
            // 与其它解锁路径同口径写解锁时刻：离线自动锁的宽限判据读它，
            // 缺写会让刚重投放的离线柜立刻被离线巡检重锁。
            device.setSalesUnlockedAt(Instant.now());
            return "UNLOCKED";
        }
        return null;
    }

    private LifecycleTransition resolveLifecycleTransition(Long operatorId, DeviceInfo device, String action,
                                                           String from, String remark,
                                                           DeviceLifecycleRequest request) {
        return switch (action) {
            case INBOUND -> applyInboundTransition(from);
            case "UNDEPLOY", "IDLE" -> applyUndeployTransition(from);
            case "DEPLOY" -> applyDeployTransition(device, from);
            case "RETURN" -> applyReturnTransition(from);
            case "RETIRE" -> applyRetireTransition(from, remark);
            case "BIND" -> applyBindTransition(operatorId, device, from, request);
            case "UNBIND" -> applyUnbindTransition(device, from);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "action 支持 BIND/UNBIND/DEPLOY/UNDEPLOY/RETURN/RETIRE/INBOUND");
        };
    }

    private static LifecycleTransition applyInboundTransition(String from) {
        if (RETIRED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已退役柜不可入库");
        }
        if (DEPLOYED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "投放中请先撤回或解绑后再入库");
        }
        if (!INBOUND.equals(from) && !"IDLE".equals(from) && !RETURNING.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "当前状态不可入库：" + from);
        }
        return new LifecycleTransition(INBOUND, INBOUND.equals(from));
    }

    private static LifecycleTransition applyUndeployTransition(String from) {
        if (!DEPLOYED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅投放中的柜可撤回未投放");
        }
        return new LifecycleTransition("IDLE", false);
    }

    private LifecycleTransition applyDeployTransition(DeviceInfo device, String from) {
        if (DEPLOYED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已是投放状态，无需重复投放");
        }
        if (RETURNING.equals(from) || RETIRED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "返厂/退役柜不可直接投放");
        }
        if (!INBOUND.equals(from) && !"IDLE".equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前状态不可投放：" + from);
        }
        if (blankToNull(device.getMerchantId()) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先绑定商户再投放");
        }
        device.setDeployedAt(Instant.now());
        return new LifecycleTransition(DEPLOYED, false);
    }

    private static LifecycleTransition applyReturnTransition(String from) {
        if (RETIRED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已退役柜不可返厂");
        }
        if (RETURNING.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已在返厂中");
        }
        if (!INBOUND.equals(from) && !"IDLE".equals(from) && !DEPLOYED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前状态不可返厂：" + from);
        }
        return new LifecycleTransition(RETURNING, false);
    }

    private static LifecycleTransition applyRetireTransition(String from, String remark) {
        if (RETIRED.equals(from)) {
            return new LifecycleTransition(RETIRED, true);
        }
        if (remark == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退役需填写备注");
        }
        return new LifecycleTransition(RETIRED, false);
    }

    private LifecycleTransition applyBindTransition(Long operatorId, DeviceInfo device, String from,
                                                    DeviceLifecycleRequest request) {
        if (DEPLOYED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前状态为投放，请先解绑后再绑定商户");
        }
        if (RETURNING.equals(from) || RETIRED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "返厂/退役柜不可绑定商户");
        }
        if (!INBOUND.equals(from) && !"IDLE".equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前状态不可绑定商户：" + from);
        }
        String merchantId = blankToNull(request.merchantId());
        if (merchantId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定需指定商户");
        }
        if (!merchantMapper.existsById(merchantId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        device.setMerchantId(merchantId);
        device.setDeployedAt(Instant.now());
        return new LifecycleTransition(DEPLOYED, false);
    }

    private static LifecycleTransition applyUnbindTransition(DeviceInfo device, String from) {
        if (RETIRED.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已退役柜不可解绑");
        }
        if (RETURNING.equals(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "返厂中不可解绑，请先入库");
        }
        // R9 拍板（用户 2026-11-11 授权按推荐）：RETIRE 不清 merchantId 是**有意的资产留痕**——
        // 退役后归属历史可查；解绑（UNBIND）才清（clearMerchantId）。勿「顺手统一」。
        boolean hasMerchant = blankToNull(device.getMerchantId()) != null;
        if (DEPLOYED.equals(from)) {
            device.setMerchantId(null);
            return new LifecycleTransition("IDLE", false);
        }
        if ("IDLE".equals(from)) {
            if (!hasMerchant) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前未绑定商户");
            }
            device.setMerchantId(null);
            return new LifecycleTransition("IDLE", false);
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前状态不可解绑：" + from);
    }

    private record LifecycleTransition(String toStatus, boolean noop) {}

    @Transactional(readOnly = true)
    public List<DeviceLifecycleEventDto> listLifecycleEvents(Long operatorId, String deviceId, int limit) {
        permissionService.requirePermission(operatorId, "ops:device:list");
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        int lim = Math.min(Math.max(limit, 1), 100);
        return lifecycleEventMapper.selectList(Wrappers.<DeviceLifecycleEvent>lambdaQuery()
                        .eq(DeviceLifecycleEvent::getDeviceId, deviceId)
                        .orderByDesc(DeviceLifecycleEvent::getCreatedAt)
                        .last("LIMIT " + lim))
                .stream()
                .map(e -> new DeviceLifecycleEventDto(
                        e.getEventId(), e.getDeviceId(), e.getFromStatus(), e.getToStatus(),
                        e.getAction(), e.getOperatorId(), e.getRemark(), e.getCreatedAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<StockHealthRowDto> stockHealth(Long operatorId, String dimension,
                                               String merchantId, String routeCode, String lifecycleStatus) {
        return self.stockHealth(operatorId, dimension, merchantId, routeCode, lifecycleStatus, null);
    }

    @Transactional(readOnly = true)
    public List<StockHealthRowDto> stockHealth(Long operatorId, String dimension,
                                               String merchantId, String routeCode, String lifecycleStatus,
                                               String deviceId) {
        return self.stockHealth(operatorId, dimension, merchantId, routeCode, lifecycleStatus, deviceId, null);
    }

    @Transactional(readOnly = true)
    public List<StockHealthRowDto> stockHealth(Long operatorId, String dimension,
                                               String merchantId, String routeCode, String lifecycleStatus,
                                               String deviceId, String skuId) {
        return self.stockHealth(operatorId, dimension, merchantId, routeCode, lifecycleStatus,
                deviceId, skuId, null);
    }

    @Transactional(readOnly = true)
    public List<StockHealthRowDto> stockHealth(Long operatorId, String dimension,
                                               String merchantId, String routeCode, String lifecycleStatus,
                                               String deviceId, String skuId, String keyword) {
        // 批次 Q：导出端点注解是 ops:stock-health:export，此前这一串只认三个读码 ⇒ 只有导出码的人必 403
        permissionService.requireAnyPermission(operatorId, "ops:stock-health:list", "ops:stock-health:export", "ops:device:list", "ops:replenishment:list");
        Set<String> allowed = merchantScopeService.allowedDeviceIds(operatorId);
        String dim = normalizeStockHealthDimension(dimension);
        Map<String, DeviceInfo> devices = loadFilteredDevices(
                allowed, deviceId, merchantId, routeCode, lifecycleStatus);
        if (devices.isEmpty()) {
            return List.of();
        }
        Map<String, SkuCatalog> skus = skuCatalogMapper.findAll().stream()
                .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a, java.util.HashMap::new));
        List<StockHealthRowDto> rows = new ArrayList<>();
        Map<String, Set<String>> lotSkusByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        // 商户名只按已 scope 过滤设备的 merchantId 批量补齐，不扩大可见范围；
        // 此前 DTO 只下发 merchantId，库存健康商户列只能显示编号。
        Map<String, String> merchantNames = loadMerchantNames(devices.values());
        if (!NEAR_EXPIRY.equals(dim)) {
            appendInventoryHealthRows(rows, devices, skus, dim, lotSkusByDevice, sellableByDevice,
                    merchantNames);
        }
        if (NEAR_EXPIRY.equals(dim) || "ALL".equals(dim)) {
            appendNearExpiryRows(rows, devices, skus, loadCapacityByDeviceSku(devices.keySet()),
                    merchantNames);
        }
        if (skuId != null && !skuId.isBlank()) {
            String focusSku = skuId.trim();
            rows.removeIf(r -> !focusSku.equals(r.skuId()));
        }
        if (keyword != null && !keyword.isBlank()) {
            // 关键词在已 scope 过滤的行上再筛（与数据范围取交集）：设备编号·名称 /
            // 商户编号·名称 / 路线 / SKU 编号·名称，大小写不敏感包含匹配。
            String kw = keyword.trim().toLowerCase(Locale.ROOT);
            rows.removeIf(r -> !matchesStockHealthKeyword(r, kw));
        }
        // 维度字母序会把 STOCKOUT 排最后：按严重度 断货>低库存>临期
        rows.sort(Comparator
                .comparingInt((StockHealthRowDto r) -> STOCKOUT.equals(r.dimension()) ? 0
                        : "LOW".equals(r.dimension()) ? 1 : 2)
                .thenComparing(StockHealthRowDto::deviceId)
                .thenComparing(StockHealthRowDto::skuId));
        return rows;
    }

    private static boolean matchesStockHealthKeyword(StockHealthRowDto r, String kwLower) {
        return containsLower(r.deviceId(), kwLower)
                || containsLower(r.deviceName(), kwLower)
                || containsLower(r.merchantId(), kwLower)
                || containsLower(r.merchantName(), kwLower)
                || containsLower(r.routeCode(), kwLower)
                || containsLower(r.skuId(), kwLower)
                || containsLower(r.skuName(), kwLower);
    }

    private static boolean containsLower(String value, String kwLower) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(kwLower);
    }

    // 包内可见供单测。SHORTAGE=STOCKOUT+LOW（不含临期，临期只在 NEAR_EXPIRY/ALL 追加）；
    // ALL 语义不变（缺货+低库存+临期）。
    static String normalizeStockHealthDimension(String dimension) {
        String dim = dimension == null || dimension.isBlank() ? "ALL" : dimension.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ALL", STOCKOUT, "LOW", NEAR_EXPIRY, SHORTAGE).contains(dim)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "dimension 仅支持 ALL/STOCKOUT/LOW/NEAR_EXPIRY/SHORTAGE");
        }
        return dim;
    }

    private Map<String, DeviceInfo> loadFilteredDevices(Set<String> allowed, String deviceId,
                                                        String merchantId, String routeCode,
                                                        String lifecycleStatus) {
        String deviceFilter = deviceId == null ? "" : deviceId.trim();
        return deviceInfoMapper.findAll().stream()
                .filter(d -> allowed == null || allowed.contains(d.getDeviceId()))
                .filter(d -> deviceFilter.isEmpty() || deviceFilter.equalsIgnoreCase(d.getDeviceId()))
                .filter(d -> merchantId == null || merchantId.isBlank()
                        || merchantId.equalsIgnoreCase(String.valueOf(d.getMerchantId())))
                .filter(d -> routeCode == null || routeCode.isBlank()
                        || routeCode.equalsIgnoreCase(String.valueOf(d.getRouteCode())))
                .filter(d -> lifecycleStatus == null || lifecycleStatus.isBlank()
                        || lifecycleStatus.equalsIgnoreCase(normalizeLifecycle(d.getLifecycleStatus())))
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a, b) -> a, java.util.HashMap::new));
    }

    private Map<String, String> loadMerchantNames(Collection<DeviceInfo> devices) {
        Set<String> merchantIds = devices.stream()
                .map(DeviceInfo::getMerchantId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
        if (merchantIds.isEmpty()) {
            return new HashMap<>();
        }
        return merchantMapper.findAllById(merchantIds).stream()
                .filter(m -> m.getMerchantName() != null && !m.getMerchantName().isBlank())
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName,
                        (a, b) -> a, HashMap::new));
    }

    // 包内可见供单测：名称缺失（商户已删/未填名）回 null，前端回退编号，不编造名称。
    static String merchantNameFor(Map<String, String> merchantNames, String merchantId) {
        if (merchantNames == null || merchantId == null || merchantId.isBlank()) {
            return null;
        }
        String name = merchantNames.get(merchantId);
        return name == null || name.isBlank() ? null : name;
    }

    private void appendInventoryHealthRows(List<StockHealthRowDto> rows,
                                           Map<String, DeviceInfo> devices,
                                           Map<String, SkuCatalog> skus,
                                           String dim,
                                           Map<String, Set<String>> lotSkusByDevice,
                                           Map<String, Map<String, Integer>> sellableByDevice,
                                           Map<String, String> merchantNames) {
        List<DeviceSkuInventory> inv = inventoryMapper.selectList(Wrappers.<DeviceSkuInventory>lambdaQuery()
                .in(DeviceSkuInventory::getDeviceId, devices.keySet()));
        for (DeviceSkuInventory row : inv) {
            DeviceInfo device = devices.get(row.getDeviceId());
            // 在架判据与 lowStockPredicate / 开门柜指标同一条（2026-10-30）：下架 SKU 不进缺货/低库存面
            SkuCatalog catalog = skus.get(row.getSkuId());
            if (!SkuOnShelf.isOnShelf(catalog)) {
                continue;
            }
            // V677：商户端已下架（off_shelf_at 非空）的柜×商品不进缺货/低库存面
            if (row.isOffShelf()) {
                continue;
            }
            if (device != null) {
                int qty = effectiveSellableQty(row, lotSkusByDevice, sellableByDevice);
                // 两档判定单源（CB-076）：缺货=可售≤0；低库存=0<可售≤阈值。
                SkuStockLevel level = SkuStockLevel.of(qty, row.getLowThreshold());
                boolean stockout = level == SkuStockLevel.OOS;
                boolean low = level == SkuStockLevel.LOW;
                if (matchesInventoryHealthDimension(dim, stockout, low)) {
                    String kind = stockout ? STOCKOUT : "LOW";
                    rows.add(buildInventoryHealthRow(device, row, skus, qty, kind, stockout,
                            merchantNames));
                }
            }
        }
    }

    // 包内可见供单测。SHORTAGE 与 ALL 在库存行上同为 stockout||low，差异只在临期行
    // （stockHealth 仅 NEAR_EXPIRY/ALL 追加临期，SHORTAGE 不追加）。
    static boolean matchesInventoryHealthDimension(String dim, boolean stockout, boolean low) {
        if (STOCKOUT.equals(dim)) {
            return stockout;
        }
        if ("LOW".equals(dim)) {
            return low;
        }
        return stockout || low;
    }

    private StockHealthRowDto buildInventoryHealthRow(DeviceInfo device, DeviceSkuInventory row,
                                                      Map<String, SkuCatalog> skus, int qty,
                                                      String kind, boolean stockout,
                                                      Map<String, String> merchantNames) {
        int capacity = Math.max(row.getCapacity(), 0);
        double rate;
        if (capacity <= 0) {
            rate = stockout ? 100d : 0d;
        } else {
            rate = Math.min(100d, Math.max(0d, (1d - (qty * 1d / capacity)) * 100d)); // 负库存封顶 100%
        }
        Integer daysOut = stockout ? estimateDaysOut(row.getUpdatedAt()) : null;
        SkuCatalog sku = skus.get(row.getSkuId());
        return new StockHealthRowDto(
                kind,
                device.getDeviceId(),
                device.getDeviceName(),
                device.getMerchantId(),
                merchantNameFor(merchantNames, device.getMerchantId()),
                device.getRouteCode(),
                normalizeLifecycle(device.getLifecycleStatus()),
                row.getSkuId(),
                sku == null ? row.getSkuId() : sku.getSkuName(),
                qty,
                capacity,
                row.getLowThreshold(),
                Math.round(rate * 10d) / 10d,
                daysOut,
                null,
                row.getUpdatedAt(),
                null,
                null
        );
    }

    private Map<String, Integer> loadCapacityByDeviceSku(Set<String> deviceIds) {
        Map<String, Integer> capacityByDeviceSku = new HashMap<>();
        List<DeviceSkuInventory> caps = inventoryMapper.selectList(Wrappers.<DeviceSkuInventory>lambdaQuery()
                .in(DeviceSkuInventory::getDeviceId, deviceIds));
        for (DeviceSkuInventory inv : caps) {
            capacityByDeviceSku.put(inv.getDeviceId() + "\0" + inv.getSkuId(), Math.max(inv.getCapacity(), 0));
        }
        return capacityByDeviceSku;
    }

    private void appendNearExpiryRows(List<StockHealthRowDto> rows,
                                      Map<String, DeviceInfo> devices,
                                      Map<String, SkuCatalog> skus,
                                      Map<String, Integer> capacityByDeviceSku,
                                      Map<String, String> merchantNames) {
        LocalDate today = LocalDate.now(ZONE);
        List<DeviceSkuLot> lots = lotMapper.selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .in(DeviceSkuLot::getDeviceId, devices.keySet())
                .gt(DeviceSkuLot::getQuantity, 0)
                .isNotNull(DeviceSkuLot::getExpiryDate));
        for (DeviceSkuLot lot : lots) {
            DeviceInfo device = devices.get(lot.getDeviceId());
            if (device != null && lot.getExpiryDate() != null) {
                SkuCatalog sku = skus.get(lot.getSkuId());
                int nearDays = sku != null ? Math.max(sku.getNearExpiryDays(), 0) : 7;
                long daysLeft = ChronoUnit.DAYS.between(today, lot.getExpiryDate());
                if (daysLeft <= nearDays) {
                    int capacity = capacityByDeviceSku.getOrDefault(lot.getDeviceId() + "\0" + lot.getSkuId(), 0);
                    rows.add(new StockHealthRowDto(
                            NEAR_EXPIRY,
                            device.getDeviceId(),
                            device.getDeviceName(),
                            device.getMerchantId(),
                            merchantNameFor(merchantNames, device.getMerchantId()),
                            device.getRouteCode(),
                            normalizeLifecycle(device.getLifecycleStatus()),
                            lot.getSkuId(),
                            sku == null ? lot.getSkuId() : sku.getSkuName(),
                            lot.getQuantity(),
                            capacity,
                            null,
                            0d,
                            null,
                            lot.getExpiryDate(),
                            lot.getUpdatedAt(),
                            lot.getLotId(),
                            lot.getBatchNo()
                    ));
                }
            }
        }
    }

    /**
     * 库存健康分页：先按筛选算全量（含 KPI / 一键补货柜机），再切片返回当前页。
     */
    @Transactional(readOnly = true)
    public StockHealthPageDto stockHealthPage(Long operatorId, StockHealthPageQuery query) {
        List<StockHealthRowDto> all = self.stockHealth(
                operatorId, query.dimension(), query.merchantId(), query.routeCode(),
                query.lifecycleStatus(), query.deviceId(), query.skuId(), query.keyword());
        // KPI/一键补货柜机须为全维度口径：此前随 dimension 筛选，选 LOW 时断货/临期 tile 假显 0、
        // 选 NEAR_EXPIRY 时补货规划入口消失。其它筛选（设备/商户/路线/生命周期/SKU/关键词）保持一致。
        List<StockHealthRowDto> kpiRows = "ALL".equals(normalizeStockHealthDimension(query.dimension()))
                ? all
                : self.stockHealth(operatorId, "ALL", query.merchantId(), query.routeCode(),
                        query.lifecycleStatus(), query.deviceId(), query.skuId(), query.keyword());
        int p = Math.max(query.page(), 0);
        int s = Math.min(Math.max(query.size(), 1), 100);
        long stockoutCount = kpiRows.stream().filter(r -> STOCKOUT.equals(r.dimension())).count();
        long lowCount = kpiRows.stream().filter(r -> "LOW".equals(r.dimension())).count();
        long nearExpiryCount = kpiRows.stream().filter(r -> NEAR_EXPIRY.equals(r.dimension())).count();
        long deviceCount = kpiRows.stream().map(StockHealthRowDto::deviceId).filter(id -> id != null && !id.isBlank()).distinct().count();
        List<String> planDeviceIds = kpiRows.stream()
                .filter(r -> STOCKOUT.equals(r.dimension()) || "LOW".equals(r.dimension()))
                .map(StockHealthRowDto::deviceId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.collectingAndThen(Collectors.toCollection(LinkedHashSet::new), ArrayList::new));
        int from = PagingSupport.offset(p, s, all.size());
        int to = Math.min(from + s, all.size());
        return new StockHealthPageDto(all.subList(from, to), p, s, all.size(),
                stockoutCount, lowCount, nearExpiryCount, deviceCount, planDeviceIds);
    }

    public record StockHealthPageQuery(
            String dimension, String merchantId, String routeCode, String lifecycleStatus,
            String deviceId, int page, int size, String skuId, String keyword) {
        public StockHealthPageQuery(String dimension, String merchantId, String routeCode,
                                    String lifecycleStatus, String deviceId, int page, int size) {
            this(dimension, merchantId, routeCode, lifecycleStatus, deviceId, page, size, null, null);
        }

        public StockHealthPageQuery(String dimension, String merchantId, String routeCode,
                                    String lifecycleStatus, String deviceId, int page, int size,
                                    String skuId) {
            this(dimension, merchantId, routeCode, lifecycleStatus, deviceId, page, size, skuId, null);
        }
    }

    public static String normalizeLifecycle(String status) {
        if (status == null || status.isBlank()) {
            return DEPLOYED;
        }
        String s = status.trim().toUpperCase(Locale.ROOT);
        // 高危12：未知状态不得归一为 DEPLOYED——脏数据/新状态会被当成投放中，
        // 可被撤柜/解绑且展示假营业。保留原值，流转校验对未知 from 一律拒绝
        // （fail-closed），展示层也能暴露脏数据而非掩盖。
        return s;
    }

    public static String normalizeCoop(String mode) {
        if (mode == null || mode.isBlank()) {
            return null;
        }
        String s = mode.trim().toUpperCase(Locale.ROOT);
        return COOP.contains(s) ? s : null;
    }

    /**
     * 库存健康页的「账面量」：SKU 级判据（D28-A6）。
     *
     * <p>只有**这个 SKU 进过批次账本**才以账本可售为准（卖光/过期=0 是事实）；
     * 没进过账本的 SKU 一律回退 {@code device_sku_inventory.quantity}。
     * 🔴 禁止按设备级 {@code deviceUsesLotLedger}（整机有没有任意 lot 行）一刀切——
     * 那会把同柜从未进过账本的 SKU 读成 0（假缺货），与补货建议量（{@code bookQtyForSuggest}）
     * 和商户端库存页两套数字当面打架。
     */
    private int effectiveSellableQty(DeviceSkuInventory row,
                                     Map<String, Set<String>> lotSkusByDevice,
                                     Map<String, Map<String, Integer>> sellableByDevice) {
        String deviceId = row.getDeviceId();
        Set<String> lotSkus = lotSkusByDevice.computeIfAbsent(deviceId,
                inventoryLotService::lotLedgerSkuIds);
        if (!lotSkus.contains(row.getSkuId())) {
            return row.getQuantity();
        }
        Map<String, Integer> bySku = sellableByDevice.computeIfAbsent(deviceId,
                inventoryLotService::sellableQtyBySku);
        return SkuStockLevel.sellableQty(row, lotSkus, bySku);
    }

    private Integer estimateDaysOut(Instant updatedAt) {
        if (updatedAt == null) return null;
        long days = ChronoUnit.DAYS.between(updatedAt.atZone(ZONE).toLocalDate(), LocalDate.now(ZONE));
        return (int) Math.max(days, 0);
    }

    private void recordEvent(String deviceId, String from, String to, String action, Long operatorId, String remark) {
        DeviceLifecycleEvent e = new DeviceLifecycleEvent();
        e.setDeviceId(deviceId);
        e.setFromStatus(from);
        e.setToStatus(to);
        e.setAction(action);
        e.setOperatorId(operatorId);
        e.setRemark(remark);
        e.setCreatedAt(Instant.now());
        lifecycleEventMapper.insert(e);
    }

    private static String blankToNull(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    static String deviceAssetLockKey(String deviceId) {
        return "device:asset:" + deviceId;
    }

    private <T> T runWithDeviceAssetLock(String deviceId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(deviceAssetLockKey(deviceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备资产处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(deviceAssetLockKey(deviceId));
        }
    }
}
