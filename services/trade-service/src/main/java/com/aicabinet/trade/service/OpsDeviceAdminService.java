package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AdminDeviceDailyRevenueDto;
import com.aicabinet.common.dto.AdminDeviceDto;
import com.aicabinet.common.dto.AdminDeviceReportDto;
import com.aicabinet.common.dto.DeviceMapPointDto;
import com.aicabinet.common.dto.DeviceRefDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.UpdateDeviceRequest;
import com.aicabinet.common.dto.UpsertDeviceRequest;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceLifecycleEvent;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceDailyOnlineRateMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceLifecycleEventMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.support.AlertContactSupport;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.PagingSupport;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 运营设备管理（原 AdminDashboardService 设备簇）。
 * Pass 3F PR-D：从神类拆出，门面仍可委托本类。
 */
@Service
public class OpsDeviceAdminService {

    private static final String PERM_OPS_DEVICE_LIST = "ops:device:list";
    /** 报表自然日统一 Asia/Shanghai，不随服务器默认时区漂移（容器常为 UTC）。 */
    private static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String DEPLOYED = "DEPLOYED";
    private static final String INBOUND = "INBOUND";
    private static final List<SessionState> ACTIVE_STATES = List.of(
            SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING,
            SessionState.RECOGNIZING, SessionState.WAITING_UPLOAD, SessionState.SETTLING
    );

    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final DeviceInfoMapper deviceRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final MerchantMapper merchantRepository;
    private final ReplenishmentTaskMapper replenishmentTaskRepository;
    private final CabinetOrderMapper orderRepository;
    private final DeviceIdService deviceIdService;
    private final DeviceIdRenameService deviceIdRenameService;
    private final AdminAuditService auditService;
    private final RefundPolicyService refundPolicyService;
    private final WarehouseMapper warehouseRepository;
    private final DeviceDailyOnlineRateMapper onlineRateRepository;
    private final DeviceLifecycleEventMapper lifecycleEventMapper;
    private final JiangyiDeviceDirectory jiangyiDeviceDirectory;
    private final SkuSceneLimitService skuSceneLimitService;
    private final SysDictService sysDictService;

    public OpsDeviceAdminService(PermissionService permissionService,
                                 MerchantScopeService merchantScopeService,
                                 DeviceInfoMapper deviceRepository,
                                 ShoppingSessionMapper sessionRepository,
                                 MerchantMapper merchantRepository,
                                 ReplenishmentTaskMapper replenishmentTaskRepository,
                                 CabinetOrderMapper orderRepository,
                                 DeviceIdService deviceIdService,
                                 DeviceIdRenameService deviceIdRenameService,
                                 AdminAuditService auditService,
                                 RefundPolicyService refundPolicyService,
                                 WarehouseMapper warehouseRepository,
                                 DeviceDailyOnlineRateMapper onlineRateRepository,
                                 DeviceLifecycleEventMapper lifecycleEventMapper,
                                 JiangyiDeviceDirectory jiangyiDeviceDirectory,
                                 SkuSceneLimitService skuSceneLimitService,
                                 SysDictService sysDictService) {
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.deviceRepository = deviceRepository;
        this.sessionRepository = sessionRepository;
        this.merchantRepository = merchantRepository;
        this.replenishmentTaskRepository = replenishmentTaskRepository;
        this.orderRepository = orderRepository;
        this.deviceIdService = deviceIdService;
        this.deviceIdRenameService = deviceIdRenameService;
        this.auditService = auditService;
        this.refundPolicyService = refundPolicyService;
        this.warehouseRepository = warehouseRepository;
        this.onlineRateRepository = onlineRateRepository;
        this.lifecycleEventMapper = lifecycleEventMapper;
        this.jiangyiDeviceDirectory = jiangyiDeviceDirectory;
        this.skuSceneLimitService = skuSceneLimitService;
        this.sysDictService = sysDictService;
    }

    @Transactional(readOnly = true)
    public List<DeviceRefDto> listDeviceRefs(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DEVICE_LIST, "ops:device:ref");
        return merchantScopeService.allowedDevices(operatorId).stream()
                .sorted(Comparator.comparing(DeviceInfo::getDeviceId))
                .limit(500)
                .map(d -> new DeviceRefDto(d.getDeviceId(), d.getDeviceName(), d.getOnlineStatus(), d.getMerchantId()))
                .toList();
    }

    public List<AdminDeviceDto> listDevices(Long operatorId) {
        return listDevicesPaged(operatorId, 0, 5000, null, null).items();
    }

    @Transactional(readOnly = true)
    public AdminDeviceDto getDevice(Long operatorId, String deviceId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DEVICE_LIST);
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        DeviceInfo d = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        return toDeviceDto(d, findSessionForDeviceList(deviceId), replenishingDeviceIds().contains(deviceId));
    }

    public PageResult<AdminDeviceDto> listDevicesPaged(Long operatorId, int page, int size,
                                                       String q, String online) {
        return listDevicesPaged(operatorId, new DeviceListQuery(page, size, q, online, null, null, null, null));
    }

    public PageResult<AdminDeviceDto> listDevicesPaged(Long operatorId, int page, int size,
                                                       String q, String online, Boolean salesLocked) {
        return listDevicesPaged(operatorId,
                new DeviceListQuery(page, size, q, online, salesLocked, null, null, null));
    }

    public PageResult<AdminDeviceDto> listDevicesPaged(Long operatorId, DeviceListQuery query) {
        permissionService.requirePermission(operatorId, PERM_OPS_DEVICE_LIST);
        List<DeviceInfo> devices = merchantScopeService.allowedDevices(operatorId);
        Set<String> replenishing = replenishingDeviceIds();
        Map<String, ShoppingSession> sessionByDevice = sessionRepository.findByStateIn(ACTIVE_STATES, 2000).stream()
                .collect(Collectors.toMap(ShoppingSession::getDeviceId, s -> s, OpsDeviceAdminService::preferSessionForDeviceList, java.util.HashMap::new));
        Map<String, String> jiangyiSnByDevice = jiangyiDeviceDirectory.deviceSnByDeviceIds(
                devices.stream().map(DeviceInfo::getDeviceId).toList());

        DeviceListFilters filters = DeviceListFilters.from(
                query.q(), query.online(), query.salesLocked(),
                query.lifecycleStatus(), query.coopMode(), query.routeCode());
        List<AdminDeviceDto> filtered = devices.stream()
                // 脱敏车道：列表面告警联系人姓名/电话后端脱敏，详情（getDevice）看全供编辑
                .map(d -> toDeviceDto(d, sessionByDevice.get(d.getDeviceId()),
                        replenishing.contains(d.getDeviceId()), jiangyiSnByDevice.get(d.getDeviceId()), true))
                .filter(d -> matchesDeviceListFilters(d, filters))
                .toList();

        int safeSize = Math.min(Math.max(query.size(), 1), 200);
        int safePage = Math.max(query.page(), 0);
        int from = PagingSupport.offset(safePage, safeSize, filtered.size());
        int to = Math.min(from + safeSize, filtered.size());
        return new PageResult<>(filtered.subList(from, to), safePage, safeSize, filtered.size());
    }

    public record DeviceListQuery(int page, int size, String q, String online, Boolean salesLocked,
                                  String lifecycleStatus, String coopMode, String routeCode) {}

    record DeviceListFilters(String kw, String onlineFilter, Boolean salesLocked,
                             String lifeFilter, String coopFilter, String routeFilter) {
        static DeviceListFilters from(String q, String online, Boolean salesLocked,
                                      String lifecycleStatus, String coopMode, String routeCode) {
            return new DeviceListFilters(
                    q == null ? "" : q.trim().toLowerCase(),
                    online == null ? "" : online.trim().toUpperCase(),
                    salesLocked,
                    lifecycleStatus == null ? "" : lifecycleStatus.trim().toUpperCase(),
                    coopMode == null ? "" : coopMode.trim().toUpperCase(),
                    routeCode == null ? "" : routeCode.trim().toLowerCase()
            );
        }
    }

    static boolean matchesDeviceListFilters(AdminDeviceDto device, DeviceListFilters filters) {
        if (!filters.onlineFilter().isEmpty()
                && !filters.onlineFilter().equalsIgnoreCase(String.valueOf(device.onlineStatus()))) {
            return false;
        }
        if (filters.salesLocked() != null && device.salesLocked() != filters.salesLocked()) {
            return false;
        }
        if (!filters.lifeFilter().isEmpty()
                && !filters.lifeFilter().equalsIgnoreCase(
                String.valueOf(device.lifecycleStatus() == null ? DEPLOYED : device.lifecycleStatus()))) {
            return false;
        }
        if (!filters.coopFilter().isEmpty()
                && !filters.coopFilter().equalsIgnoreCase(
                String.valueOf(device.coopMode() == null ? "" : device.coopMode()))) {
            return false;
        }
        if (!filters.routeFilter().isEmpty()
                && !String.valueOf(device.routeCode() == null ? "" : device.routeCode())
                .toLowerCase().contains(filters.routeFilter())) {
            return false;
        }
        return matchesDeviceKeyword(device, filters.kw());
    }

    private static boolean matchesDeviceKeyword(AdminDeviceDto device, String kw) {
        if (kw.isEmpty()) {
            return true;
        }
        return containsIgnoreCase(device.deviceId(), kw)
                || containsIgnoreCase(device.deviceName(), kw)
                || containsIgnoreCase(device.merchantId(), kw)
                || containsIgnoreCase(device.merchantName(), kw)
                || containsIgnoreCase(device.imei(), kw)
                || containsIgnoreCase(device.assetOwner(), kw)
                || containsIgnoreCase(device.opsTags(), kw)
                || containsIgnoreCase(device.routeCode(), kw)
                // 页面展示地址列：按地址片段找柜（仍在 allowedDevices 范围内过滤）
                || containsIgnoreCase(device.address(), kw);
    }

    private static boolean containsIgnoreCase(Object value, String kw) {
        return String.valueOf(value == null ? "" : value).toLowerCase().contains(kw);
    }

    private static ShoppingSession preferSessionForDeviceList(ShoppingSession a, ShoppingSession b) {
        boolean aActive = ACTIVE_STATES.contains(a.getState());
        boolean bActive = ACTIVE_STATES.contains(b.getState());
        if (aActive != bActive) {
            return aActive ? a : b;
        }
        Instant au = sessionTouchTime(a);
        Instant bu = sessionTouchTime(b);
        return au.isAfter(bu) ? a : b;
    }

    private static Instant sessionTouchTime(ShoppingSession s) {
        if (s.getUpdatedAt() != null) {
            return s.getUpdatedAt();
        }
        return s.getCreatedAt() != null ? s.getCreatedAt() : Instant.EPOCH;
    }

    public PageResult<AdminDeviceReportDto> deviceReports(
            Long operatorId,
            int page,
            int size,
            String keyword,
            String online,
            String deviceId) {
        return deviceReports(operatorId, page, size, keyword, online, deviceId, "asc");
    }

    public PageResult<AdminDeviceReportDto> deviceReports(
            Long operatorId,
            int page,
            int size,
            String keyword,
            String online,
            String deviceId,
            String sortDir) {
        permissionService.requirePermission(operatorId, "ops:report:device");
        Instant todayStart = LocalDate.now(REPORT_ZONE)
                .atStartOfDay(REPORT_ZONE).toInstant();
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        // 7-3：范围/过滤/排序/分页下推 SQL（LIMIT + COUNT），不再 allowedDevices
        // 全量内存排序 subList；进行中会话/商户名/近7日在线率也只预取本页
        // （此前三者全平台预取，域受限账号也要扫全表）。
        var reportPage = deviceRepository.searchReportPage(
                merchantScopeService.allowedDeviceIds(operatorId), keyword, online, deviceId,
                !"desc".equalsIgnoreCase(sortDir == null ? "" : sortDir.trim()), p, s);
        List<DeviceInfo> pageDevices = reportPage.getRecords();
        long total = reportPage.getTotal();
        Map<String, Long> activeByDevice = new java.util.HashMap<>();
        Map<String, String> merchantNames = Map.of();
        Map<String, Double> onlineRate7d = Map.of();
        Map<String, long[]> orderAgg = new java.util.HashMap<>();
        Map<String, Long> sessionTotals = new java.util.HashMap<>();
        if (!pageDevices.isEmpty()) {
            List<String> pageIds = pageDevices.stream().map(DeviceInfo::getDeviceId).toList();
            // 进行中会话真实条数（分组计数）；旧版拉列表 LIMIT 2000 判存在，同柜多会话报 1、超限假 0
            for (Map<String, Object> row : sessionRepository.countActiveGroupByDeviceIds(
                    ACTIVE_STATES.stream().map(SessionState::name).toList(), pageIds)) {
                if (row.get("device_id") != null && row.get("active_count") instanceof Number n) {
                    activeByDevice.put(String.valueOf(row.get("device_id")), n.longValue());
                }
            }
            List<String> pageMerchantIds = pageDevices.stream()
                    .map(DeviceInfo::getMerchantId)
                    .filter(id -> id != null && !id.isBlank())
                    .distinct()
                    .toList();
            if (!pageMerchantIds.isEmpty()) {
                merchantNames = merchantRepository.selectBatchIds(pageMerchantIds).stream()
                        .collect(Collectors.toMap(
                                Merchant::getMerchantId,
                                m -> m.getMerchantName() == null ? "" : m.getMerchantName(),
                                (a, b) -> a, java.util.HashMap::new));
            }
            // CB-018 ②：近 7 日在线率（device_daily_online_rate，快照日=每日 01:10 落昨日）；
            // 无样本的设备 onlineRate7d=null（前端显示 —）
            onlineRate7d = java.util.Optional.ofNullable(
                            onlineRateRepository.avgRateByDeviceBetweenForDevices(pageIds,
                                    LocalDate.now(REPORT_ZONE).minusDays(7),
                                    LocalDate.now(REPORT_ZONE).minusDays(1)))
                    .orElse(Map.of());
            for (var row : orderRepository.selectDeviceReportOrderAgg(pageIds, todayStart)) {
                orderAgg.put(String.valueOf(row.get("c0")), new long[]{
                        ((Number) row.get("c1")).longValue(),
                        ((Number) row.get("c2")).longValue(),
                        ((Number) row.get("c3")).longValue(),
                        ((Number) row.get("c4")).longValue()});
            }
            for (var row : sessionRepository.countGroupByDeviceIds(pageIds)) {
                if (row.get("device_id") != null && row.get("total_count") instanceof Number n) {
                    sessionTotals.put(String.valueOf(row.get("device_id")), n.longValue());
                }
            }
        }
        // merchantNames/onlineRate7d 上方被重新赋值，非 effectively final，lambda 捕获须落 final 副本
        final Map<String, String> namesForDto = merchantNames;
        final Map<String, Double> rate7ForDto = onlineRate7d;
        List<AdminDeviceReportDto> items = pageDevices.stream()
                .map(d -> toDeviceReportDto(d, activeByDevice, namesForDto, rate7ForDto,
                        orderAgg.getOrDefault(d.getDeviceId(), new long[4]),
                        sessionTotals.getOrDefault(d.getDeviceId(), 0L)))
                .toList();
        return new PageResult<>(items, p, s, total);
    }

    private AdminDeviceReportDto toDeviceReportDto(
            DeviceInfo d,
            Map<String, Long> activeByDevice,
            Map<String, String> merchantNames,
            Map<String, Double> onlineRate7d,
            long[] orderAgg,
            long sessionTotal) {
        String id = d.getDeviceId();
        long orderTotal = orderAgg[0];
        long revenueTotal = orderAgg[1];
        long orderToday = orderAgg[2];
        long revenueToday = orderAgg[3];
        String merchantId = d.getMerchantId();
        String merchantName = merchantId == null ? null : merchantNames.get(merchantId);
        if (merchantName != null && merchantName.isBlank()) {
            merchantName = null;
        }
        return new AdminDeviceReportDto(
                id,
                d.getDeviceName(),
                d.getOnlineStatus(),
                orderTotal,
                revenueTotal,
                orderToday,
                revenueToday,
                sessionTotal,
                activeByDevice.getOrDefault(id, 0L),
                merchantId,
                merchantName,
                d.getRouteCode(),
                d.getAddress(),
                d.salesLockedEnabled(),
                d.getSalesLockReason(),
                d.getCurrentTempC(),
                d.getFirmwareVersion(),
                // 客单四舍五入到分（与客流页 Math.round 同口径）；整数除法截断会系统性报低
                orderToday > 0 ? Math.round(revenueToday / (double) orderToday) : 0,
                orderTotal > 0 ? Math.round(revenueTotal / (double) orderTotal) : 0,
                onlineRate7d.get(id)
        );
    }

    /**
     * CB-018①：柜机×日营收序列。口径与设备报表「累计/今日营收」一致（SUM(total_amount_cents)
     * 不过滤状态），日序列求和可与累计对平；天数走 {@link OpsAnalyticsQueryService#normalizeTrendDays}
     * 档位（7/30/90）。deviceId 参数可深链单台设备——scope 外的设备号<b>返回空列表不 404</b>，
     * 与报表页「无权限设备不显示」行为一致，同时防设备号探测。
     *
     * <p>🔴 口径声明（审计 §14#99 / P3-68，2026-12-06）：毛额 GMV，<b>有意保留、只作趋势展示不对账</b>；
     * 与财务/月账单净额口径（sumNetRevenue）对不平是设计，勿当对账口径复制。
     */
    public List<AdminDeviceDailyRevenueDto> deviceDailyRevenue(Long operatorId, String deviceId, int days) {
        permissionService.requirePermission(operatorId, "ops:report:device");
        int window = OpsAnalyticsQueryService.normalizeTrendDays(days);
        ZoneId zone = REPORT_ZONE;
        Instant since = LocalDate.now(zone).minusDays(window - 1L).atStartOfDay(zone).toInstant();

        Set<String> scoped = merchantScopeService.allowedDeviceIds(operatorId);
        if (scoped != null && scoped.isEmpty()) {
            return List.of();
        }
        String deviceFilter = deviceId == null || deviceId.isBlank() ? null : deviceId.trim();
        if (deviceFilter != null && scoped != null && !scoped.contains(deviceFilter)) {
            return List.of();
        }
        java.util.Collection<String> filter = deviceFilter != null ? List.of(deviceFilter) : scoped;
        List<java.util.LinkedHashMap<String, Object>> rows =
                orderRepository.selectRevenueDailyByDeviceSince(filter, since);
        return rows.stream()
                // 日期/营收/订单数缺失的行不落假 0 也不拼 "null" 日期，直接丢弃由覆盖标注暴露缺日
                .filter(r -> r.get("c1") != null && r.get("c2") instanceof Number
                        && r.get("c3") instanceof Number)
                .map(r -> new AdminDeviceDailyRevenueDto(
                        r.get("c0") == null ? "" : String.valueOf(r.get("c0")),
                        String.valueOf(r.get("c1")),
                        toLong(r.get("c2")),
                        toLong(r.get("c3"))))
                .toList();
    }

    /** PG SUM/COUNT 经 LinkedMap 返回可能是 Long/BigDecimal/Integer，统一收敛 long。 */
    private static long toLong(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        return 0L;
    }

    @Transactional
    public AdminDeviceDto createDevice(Long operatorId, UpsertDeviceRequest request) {
        // 与控制器注解（create OR edit）及档案页按钮（ops:device:create）对齐：
        // 此前服务层只认 edit，只有 create 权限的人能打开表单、提交必 403
        permissionService.requireAnyPermission(operatorId, "ops:device:create", "ops:device:edit");
        String sceneType = trimToNull(request.sceneType());
        if (sceneType == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择投放场景");
        }
        // V404 前建档路径对 sceneType 零校验（任意字符串可落库，与 update 路径的
        // assertSceneSwitchAllowed 白名单不对称）——补上同一字典门（G3 盘点发现）
        if (!sysDictService.isKnownDictValue(SysDictService.DEVICE_SCENE_TYPE, sceneType,
                SkuSceneLimitService.KNOWN_SCENES)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知投放场景：" + sceneType);
        }
        String deviceId = deviceIdService.resolveForCreate(request.deviceId());
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId(deviceId);
        device.setDeviceName(request.deviceName() != null && !request.deviceName().isBlank()
                ? request.deviceName().trim() : deviceId);
        device.setDeviceType(request.deviceType() != null && !request.deviceType().isBlank()
                ? request.deviceType().trim() : "AI_CABINET_V1");
        device.setSceneType(sceneType);
        String preauthTier = ConsumerPreauthService.normalizeTier(request.preauthTier());
        if (preauthTier == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知预授权档位：" + request.preauthTier());
        }
        device.setPreauthTier(preauthTier);
        device.setOnlineStatus("OFFLINE");
        device.setSalesLocked(false);
        // 点位坐标：此前 UpsertDeviceRequest 根本没有经纬度字段，createDevice 也从不 set，
        // 于是**每台新建柜机坐标恒为 null**，ReplenishmentService 判定「柜机无坐标」后
        // 直接跳过签到围栏 —— 地理围栏对新建柜机等于不存在。这里补上写入 + 部署必填。
        boolean deploying = request.merchantId() != null && !request.merchantId().isBlank();
        boolean hasAnyLocation = request.latitude() != null || request.longitude() != null;
        if (deploying || hasAnyLocation) {
            requireDeviceLocation(request.latitude(), request.longitude());
        }
        if (hasAnyLocation) {
            device.setLatitude(request.latitude());
            device.setLongitude(request.longitude());
        }
        device.setAddress(trimToNull(request.address()));
        applyHomeWarehouse(device, request.homeWarehouseId(), false);
        if (deploying) {
            String merchantId = request.merchantId().trim();
            requireMerchant(merchantId);
            merchantScopeService.requireMerchantAccess(operatorId, merchantId);
            device.setMerchantId(merchantId);
            device.setLifecycleStatus(DEPLOYED);
            device.setDeployedAt(Instant.now());
        } else {
            device.setLifecycleStatus(INBOUND);
        }
        deviceRepository.save(device);
        // 新建即投放此前不留痕，详情「投放流水」对存量是空的；从现在起补记首个事件
        DeviceLifecycleEvent created = new DeviceLifecycleEvent();
        created.setDeviceId(deviceId);
        created.setFromStatus(deploying ? INBOUND : null);
        created.setToStatus(device.getLifecycleStatus());
        created.setAction(deploying ? "DEPLOY" : "INBOUND");
        created.setOperatorId(operatorId);
        created.setRemark(deploying ? "新建设备并投放" : "新建设备入库");
        created.setCreatedAt(Instant.now());
        lifecycleEventMapper.insert(created);
        auditService.appendLog(operatorId, "DEVICE_CREATE", "DEVICE", deviceId, device.getDeviceName());
        return toDeviceDto(device, null, false);
    }

    @Transactional
    public AdminDeviceDto resetHardwareBinding(Long operatorId, String deviceId) {
        permissionService.requirePermission(operatorId, "ops:device:edit");
        DeviceInfo device = deviceRepository.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        device.setImei(null);
        device.setOnlineStatus("OFFLINE");
        device.setOnlineSince(null);
        device.markHeartbeatReceived();
        // 外部82条 2-3：指定列更新，不整行 save——只写本动作负责的列
        // （imei 清空/离线/online_since 清空/心跳锚点），不回写 sales_locked、
        // 温控、信号等派生字段，避免覆盖并发心跳/自动锁机。
        deviceRepository.update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getImei, null)
                .set(DeviceInfo::getOnlineStatus, "OFFLINE")
                .set(DeviceInfo::getOnlineSince, null)
                .set(DeviceInfo::getLastHeartbeatAt, device.getLastHeartbeatAt())
                .set(DeviceInfo::getUpdatedAt, device.getUpdatedAt()));
        auditService.appendLog(operatorId, "DEVICE_RESET_HARDWARE", "DEVICE", deviceId, "cleared imei for rebind");
        return toDeviceDto(device, null, replenishingDeviceIds().contains(deviceId));
    }

    @Transactional
    public AdminDeviceDto regenerateDeviceId(Long operatorId, String oldDeviceId) {
        permissionService.requirePermission(operatorId, "ops:device:edit");
        DeviceInfo device = deviceRepository.findByIdForUpdate(oldDeviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, oldDeviceId);
        if (!INBOUND.equalsIgnoreCase(device.getLifecycleStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅入库状态设备可重新生成编号");
        }
        deviceIdRenameService.assertRenumberAllowed(oldDeviceId);
        String newDeviceId = deviceIdService.allocateRandomDeviceId();
        String remark = appendRenumberRemark(device.getLifecycleRemark(), oldDeviceId, newDeviceId);
        deviceIdRenameService.renameInPlace(oldDeviceId, newDeviceId);
        Instant now = Instant.now();
        deviceRepository.update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, newDeviceId)
                .set(DeviceInfo::getLifecycleRemark, remark)
                .set(DeviceInfo::getUpdatedAt, now));
        DeviceInfo renamed = deviceRepository.findById(newDeviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "设备编号更新失败"));
        auditService.appendLog(operatorId, "DEVICE_REGENERATE_ID", "DEVICE", newDeviceId, "from=" + oldDeviceId);
        return toDeviceDto(renamed, null, false);
    }

    /** 编号更换备注追加（包可见，供单测）。 */
    static String appendRenumberRemark(String existing, String oldDeviceId, String newDeviceId) {
        String line = "编号已由 " + oldDeviceId + " 更换为 " + newDeviceId;
        if (existing == null || existing.isBlank()) {
            return line;
        }
        return existing.trim() + "；" + line;
    }

    @Transactional
    public AdminDeviceDto updateDevice(Long operatorId, String deviceId, UpdateDeviceRequest request) {
        // CONCURRENCY（外部82条 2-3）：行锁读 + 指定列更新。整行 save 会把
        // online_status/sales_locked/心跳/温控/信号等派生字段按读时旧值回写，
        // 覆盖并发心跳与自动锁机；下方 wrapper 只写本接口可编辑的主数据列，
        // 派生字段一律不进 SET。行锁保留，防主数据并发互盖。
        permissionService.requirePermission(operatorId, "ops:device:edit");
        DeviceInfo device = deviceRepository.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        String previousScene = device.getSceneType();
        // 投放场景变更预检（CB-049 扩展，2026-10-23 用户拍板「预检拒绝」）：
        // 1) 白名单 fail-closed（此前 update 路径不校验 KNOWN_SCENES，仅建档校验）；2) 换场景时
        // 按目标场景校验柜内在售商品容量（device_sku_inventory），任一超限 400 并列出全部超限商品。
        if (request.sceneType() != null && !request.sceneType().isBlank()) {
            String requestedScene = request.sceneType().trim();
            if (!requestedScene.equals(previousScene)) {
                skuSceneLimitService.assertSceneSwitchAllowed(deviceId, requestedScene);
            }
        }
        RefundPolicyPatch refundPatch = applyUpdateDeviceFields(operatorId, device, request);
        applyHomeWarehouse(device, request.homeWarehouseId(), true); // 清除走下方 wrapper set(null)
        // 投放场景清除需 wrapper 显式写 null：MP 默认字段策略不把 null 上库（同 homeWarehouseId 坑）
        boolean clearSceneType = request.sceneType() != null && request.sceneType().isBlank();
        Instant now = Instant.now();
        device.setUpdatedAt(now);
        if (refundPatch.touch()) {
            device.setRefundPolicy(refundPatch.stored());
        }
        if (clearSceneType) {
            device.setSceneType(null);
        }
        // 指定列更新（2-3）：只写 applyUpdateDeviceFields/applyHomeWarehouse
        // 可触达的主数据列（含显式清 null：scene/homeWarehouse/refundPolicy/
        // 告警联系人等，wrapper set(null) 真落库）。未传字段在 device 上保留
        // 行锁读现值，回写同值无害；派生字段（onlineStatus/onlineSince/
        // lastOfflineAt/lastHeartbeatAt/salesLocked 及锁机原因/温控/信号/
        // 门磁/电源/imei/lifecycle/merchantId/deployedAt）不在 SET 内。
        deviceRepository.update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getDeviceName, device.getDeviceName())
                .set(DeviceInfo::getDeviceType, device.getDeviceType())
                .set(DeviceInfo::getSceneType, device.getSceneType())
                .set(DeviceInfo::getRefundPolicy, device.getRefundPolicy())
                .set(DeviceInfo::getAssetOwner, device.getAssetOwner())
                .set(DeviceInfo::getCoopMode, device.getCoopMode())
                .set(DeviceInfo::getPreauthTier, device.getPreauthTier())
                .set(DeviceInfo::getDepositCents, device.getDepositCents())
                .set(DeviceInfo::getDataFeeCents, device.getDataFeeCents())
                .set(DeviceInfo::getRentCents, device.getRentCents())
                .set(DeviceInfo::getRentStartYm, device.getRentStartYm())
                .set(DeviceInfo::getOpsTags, device.getOpsTags())
                .set(DeviceInfo::getRouteCode, device.getRouteCode())
                .set(DeviceInfo::getLifecycleRemark, device.getLifecycleRemark())
                .set(DeviceInfo::getLatitude, device.getLatitude())
                .set(DeviceInfo::getLongitude, device.getLongitude())
                .set(DeviceInfo::getAddress, device.getAddress())
                .set(DeviceInfo::getAlertContactName, device.getAlertContactName())
                .set(DeviceInfo::getAlertContactPhone, device.getAlertContactPhone())
                .set(DeviceInfo::getHomeWarehouseId, device.getHomeWarehouseId())
                .set(DeviceInfo::getUpdatedAt, now));
        auditService.appendLog(operatorId, "DEVICE_UPDATE", "DEVICE", deviceId,
                device.getDeviceName() + "; refundPolicy=" + device.getRefundPolicy());
        DeviceInfo fresh = deviceRepository.findById(deviceId).orElse(device);
        ShoppingSession session = findSessionForDeviceList(deviceId);
        return toDeviceDto(fresh, session, replenishingDeviceIds().contains(fresh.getDeviceId()));
    }

    private record RefundPolicyPatch(boolean touch, String stored) {}

    private RefundPolicyPatch applyUpdateDeviceFields(Long operatorId, DeviceInfo device, UpdateDeviceRequest request) {
        if (request.deviceName() != null && !request.deviceName().isBlank()) {
            device.setDeviceName(request.deviceName().trim());
        }
        if (request.deviceType() != null && !request.deviceType().isBlank()) {
            device.setDeviceType(request.deviceType().trim());
        }
        // 投放场景（CB-049）：null=不改；非空=更新；空串=清除（清除走 updateDevice 里 wrapper 写 null）
        if (request.sceneType() != null && !request.sceneType().isBlank()) {
            device.setSceneType(request.sceneType().trim());
        }
        applyUpdateDeviceMerchant(operatorId, device, request.merchantId());
        boolean touchRefundPolicy = request.refundPolicy() != null;
        String storedRefundPolicy = null;
        if (touchRefundPolicy) {
            storedRefundPolicy = RefundPolicyService.normalizeStored(request.refundPolicy());
            device.setRefundPolicy(storedRefundPolicy);
        }
        applyUpdateDeviceOptionalFields(device, request);
        return new RefundPolicyPatch(touchRefundPolicy, storedRefundPolicy);
    }

    private void applyUpdateDeviceMerchant(Long operatorId, DeviceInfo device, String merchantId) {
        if (merchantId == null) {
            return;
        }
        // 归属变更统一走生命周期 BIND/UNBIND，避免旁路绕过状态机
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "请通过设备生命周期「绑定商户 / 解绑」变更归属，勿直接改 merchantId");
    }

    private static void applyUpdateDeviceOptionalFields(DeviceInfo device, UpdateDeviceRequest request) {
        if (request.imei() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "IMEI 仅能通过柜机心跳自动绑定，请使用「解绑硬件」后由柜机重新上报");
        }
        if (request.assetOwner() != null) {
            device.setAssetOwner(trimToNull(request.assetOwner()));
        }
        if (request.coopMode() != null) {
            device.setCoopMode(DeviceAssetService.normalizeCoop(request.coopMode()));
        }
        if (request.preauthTier() != null) {
            String preauthTier = ConsumerPreauthService.normalizeTier(request.preauthTier());
            if (preauthTier == null || request.preauthTier().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知预授权档位：" + request.preauthTier());
            }
            device.setPreauthTier(preauthTier);
        }
        if (request.depositCents() != null) {
            // MA-178：押金是预授权第二来源，必须有业务上界（与 checkout.preauth_cents 同源），
            // 不能只钳负——荒谬值会在开门时冻结消费者余额。
            device.setDepositCents(com.aicabinet.trade.support.CommissionParamBounds
                    .requirePreauthCents("depositCents", request.depositCents()));
        }
        if (request.dataFeeCents() != null) {
            device.setDataFeeCents(request.dataFeeCents() < 0 ? 0L : request.dataFeeCents());
        }
        if (request.rentCents() != null) {
            device.setRentCents(request.rentCents() < 0 ? 0L : request.rentCents());
        }
        if (request.rentStartYm() != null) {
            String ym = trimToNull(request.rentStartYm());
            if (ym != null && !ym.matches("\\d{4}-\\d{2}")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rentStartYm 须为 YYYY-MM");
            }
            device.setRentStartYm(ym);
        }
        if (request.opsTags() != null) {
            device.setOpsTags(trimToNull(request.opsTags()));
        }
        if (request.routeCode() != null) {
            device.setRouteCode(trimToNull(request.routeCode()));
        }
        if (request.lifecycleRemark() != null) {
            device.setLifecycleRemark(trimToNull(request.lifecycleRemark()));
        }
        if (request.latitude() != null || request.longitude() != null) {
            // 坐标更新此前零校验：越界/半截坐标直接落库，地图静默丢点、签到围栏失效。
            // 按更新后的成对坐标校验（只改一轴时另一轴取现值）。
            Double nextLat = request.latitude() != null ? request.latitude() : device.getLatitude();
            Double nextLng = request.longitude() != null ? request.longitude() : device.getLongitude();
            requireDeviceLocation(nextLat, nextLng);
            device.setLatitude(nextLat);
            device.setLongitude(nextLng);
        }
        if (request.address() != null) {
            device.setAddress(trimToNull(request.address()));
        }
        // 柜级告警联系人：null=不改；空串=清除（清除走 updateDevice 里 wrapper 写 null）；
        // 非空电话须过格式校验（与商户 PATCH 同口径）
        // 脱敏车道：列表掩码被编辑表单原样回传时保原值（改号须填完整新值），空串仍清除
        if (request.alertContactName() != null && !request.alertContactName().contains("*")) {
            device.setAlertContactName(AlertContactSupport.normalizeName(request.alertContactName()));
        }
        if (request.alertContactPhone() != null && !request.alertContactPhone().contains("*")) {
            device.setAlertContactPhone(AlertContactSupport.normalizePhone(request.alertContactPhone()));
        }
    }

    @Transactional(readOnly = true)
    public List<DeviceMapPointDto> listDeviceMapPoints(
            Long operatorId, String lifecycleStatus, String routeCode, String online) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DEVICE_LIST, "ops:device-map:view");
        String life = lifecycleStatus == null || lifecycleStatus.isBlank() ? DEPLOYED : lifecycleStatus.trim().toUpperCase();
        String route = routeCode == null ? "" : routeCode.trim();
        String onlineFilter = online == null ? "" : online.trim().toUpperCase();
        List<DeviceInfo> devices = merchantScopeService.allowedDevices(operatorId);
        return devices.stream()
                .filter(d -> d.getLatitude() != null && d.getLongitude() != null)
                .filter(d -> "ALL".equals(life)
                        || life.equalsIgnoreCase(DeviceAssetService.normalizeLifecycle(d.getLifecycleStatus())))
                .filter(d -> route.isEmpty() || route.equalsIgnoreCase(String.valueOf(d.getRouteCode())))
                .filter(d -> onlineFilter.isEmpty()
                        || onlineFilter.equalsIgnoreCase(String.valueOf(d.getOnlineStatus())))
                .map(d -> new DeviceMapPointDto(
                        d.getDeviceId(),
                        d.getDeviceName(),
                        d.getMerchantId(),
                        d.getOnlineStatus(),
                        DeviceAssetService.normalizeLifecycle(d.getLifecycleStatus()),
                        d.getRouteCode(),
                        d.salesLockedEnabled(),
                        d.getLatitude(),
                        d.getLongitude(),
                        d.getAddress(),
                        d.getCoopMode()
                ))
                .toList();
    }

    private Set<String> replenishingDeviceIds() {
        // 与商户端同源：判据下推 SQL（findRestockingNowTasks），别改回「取最早 500 条再内存过滤」——
        // 未签到的 IN_PROGRESS 脏行会越积越多，攒够 500 条后新签到的任务被 LIMIT 挤掉（B13）。
        return replenishmentTaskRepository.findRestockingNowTasks().stream()
                .filter(ReplenishmentTask::isRestockingNow)
                .map(ReplenishmentTask::getDeviceId)
                .collect(Collectors.toSet());
    }

    private ShoppingSession findActiveSession(String deviceId) {
        return sessionRepository.findByDeviceIdAndStateIn(deviceId, ACTIVE_STATES).stream()
                .findFirst().orElse(null);
    }

    private ShoppingSession findSessionForDeviceList(String deviceId) {
        ShoppingSession active = findActiveSession(deviceId);
        if (active != null) {
            return active;
        }
        var latest = sessionRepository
                .findByDeviceIdOrderByCreatedAtDesc(deviceId, PageRequest.of(0, 1));
        return latest == null ? null : latest.stream().findFirst().orElse(null);
    }

    private AdminDeviceDto toDeviceDto(DeviceInfo d, ShoppingSession active, boolean replenishmentInProgress) {
        return toDeviceDto(d, active, replenishmentInProgress, jiangyiSnOf(d.getDeviceId()));
    }

    private String jiangyiSnOf(String deviceId) {
        JiangyiDevice jiangyi = jiangyiDeviceDirectory.findDevice(deviceId);
        return jiangyi == null ? null : jiangyi.getDeviceSn();
    }

    private AdminDeviceDto toDeviceDto(DeviceInfo d, ShoppingSession active, boolean replenishmentInProgress,
                                       String jiangyiSn) {
        return toDeviceDto(d, active, replenishmentInProgress, jiangyiSn, false);
    }

    private AdminDeviceDto toDeviceDto(DeviceInfo d, ShoppingSession active, boolean replenishmentInProgress,
                                       String jiangyiSn, boolean maskAlertContact) {
        String merchantName = null;
        if (d.getMerchantId() != null) {
            merchantName = merchantRepository.findById(d.getMerchantId())
                    .map(Merchant::getMerchantName)
                    .orElse(null);
        }
        // 批次2 纯 ID 回填：所属分仓名称（列表逐行点查与 merchantName 同口径）
        String homeWarehouseName = null;
        if (d.getHomeWarehouseId() != null && warehouseRepository != null) {
            homeWarehouseName = warehouseRepository.findById(d.getHomeWarehouseId())
                    .map(w -> w.getWarehouseName())
                    .orElse(null);
        }
        return new AdminDeviceDto(
                d.getDeviceId(),
                d.getDeviceName(),
                d.getDeviceType(),
                d.getSceneType(),
                d.getOnlineStatus(),
                d.getMerchantId(),
                merchantName,
                active != null ? active.getSessionId() : null,
                active != null ? active.getState().name() : null,
                d.getUpdatedAt(),
                d.getOnlineSince(),
                d.getLastOfflineAt(),
                replenishmentInProgress,
                d.getRefundPolicy(),
                refundPolicyService.resolveForDevice(d.getDeviceId()).name(),
                d.salesLockedEnabled(),
                DeviceAssetService.normalizeLifecycle(d.getLifecycleStatus()),
                d.getImei(),
                d.getAssetOwner(),
                d.getCoopMode(),
                d.getDepositCents(),
                d.getDataFeeCents(),
                d.getOpsTags(),
                d.getRouteCode(),
                d.getDeployedAt(),
                d.getLifecycleRemark(),
                d.getLatitude(),
                d.getLongitude(),
                d.getAddress(),
                d.getId(),
                d.getCurrentTempC(),
                d.getTargetTempC(),
                d.getFirmwareVersion(),
                d.getSalesLockReason(),
                d.getSignalStrength(),
                d.getHomeWarehouseId(),
                jiangyiSn,
                ConsumerPreauthService.normalizeTier(d.getPreauthTier()),
                maskAlertContact
                        ? com.aicabinet.common.util.SensitiveMask.name(d.getAlertContactName())
                        : d.getAlertContactName(),
                maskAlertContact
                        ? com.aicabinet.common.util.PhoneMask.mask(d.getAlertContactPhone())
                        : d.getAlertContactPhone(),
                homeWarehouseName,
                d.getTempReportedAt()
        );
    }

    /**
     * 点位坐标必填 + 范围校验。经纬度是点位主数据（补货路线 / 签到围栏 / 地图都依赖它），
     * 不是可选项，因此缺失或越界一律 BAD_REQUEST，不允许写入半截数据。
     */
    private static void requireDeviceLocation(Double latitude, Double longitude) {
        if (latitude == null || longitude == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DEVICE_LOCATION_REQUIRED);
        }
        // NaN 与任何数比较都为 false，只查范围会放行 NaN；0,0 是无效点位（地图/围栏都不可用）
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90d || latitude > 90d || longitude < -180d || longitude > 180d
                || (latitude == 0d && longitude == 0d)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DEVICE_LOCATION_INVALID);
        }
    }

    private void requireMerchant(String merchantId) {
        if (!merchantRepository.existsById(merchantId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
    }

    /**
     * @param allowClear {@code true} 时空白字符串表示解绑所属仓（须随后 wrapper 写 null）
     * @return 是否需要把 home_warehouse_id 显式写成 null
     */
    private boolean applyHomeWarehouse(DeviceInfo device, String homeWarehouseId, boolean allowClear) {
        if (homeWarehouseId == null) {
            return false;
        }
        String id = trimToNull(homeWarehouseId);
        if (id == null) {
            if (!allowClear) {
                return false;
            }
            device.setHomeWarehouseId(null);
            return true;
        }
        if (!warehouseRepository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "所属仓库不存在");
        }
        device.setHomeWarehouseId(id);
        return false;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
