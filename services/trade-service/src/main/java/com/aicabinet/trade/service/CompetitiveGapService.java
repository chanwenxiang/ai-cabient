package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.mapper.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class CompetitiveGapService {
    private static final String PERM_OPS_PHONE_VERIFY_LIST = "ops:phone-verify:list";
    private static final String PERM_OPS_RBAC_ASSIGN = "ops:rbac:assign";
    private static final String PERM_OPS_RBAC_ASSIGN_DEVICE = "ops:rbac:assign:device";
    private static final String PERM_OPS_PHONE_VERIFY_EDIT = "ops:phone-verify:edit";
    private static final String PERM_OPS_PHONE_VERIFY_DELETE = "ops:phone-verify:delete";
    private static final String PERM_OPS_USER_LIST = "ops:user:list";
    private static final String DEVICE_IDS = "DEVICE_IDS";
    private static final String LIMIT_2000 = "LIMIT 2000";
    private static final String PRODUCT = "PRODUCT";
    private static final String DEVICE = "DEVICE";
    /** 7-5：销售报表全量列表维度行数上限（分页/导出分块拉取不受此限）。
     *  列表查询只取上限+1 行判超限，超限 fail-closed 提示收窄范围，不静默截断冒充全量。 */
    static final int SALES_REPORT_MAX_ROWS = 20_000;


    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * MA-658 销售报表计入营收/退款的状态：可计状态 + 全额退款（保留退款与退款率展示）；
     * PENDING/CANCELLED/FAILED 等未收款或已取消订单不入报表，避免有收入无成本的虚高毛利。
     */
    private static final Set<String> SALES_REPORT_STATUSES = java.util.stream.Stream.concat(
                    CommissionBaseCalc.COUNTABLE_STATUSES.stream(), java.util.stream.Stream.of("REFUNDED"))
            .collect(Collectors.toUnmodifiableSet());

    private final OpsUserDeviceScopeMapper deviceScopeMapper;
    private final OpsUserDeviceScopePrefMapper deviceScopePrefMapper;
    private final MerchantOpsConfigMapper opsConfigMapper;
    private final MerchantRoleTemplateMapper roleTemplateMapper;
    private final DeviceOpsEventMapper deviceOpsEventMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final PhoneVerifyLogMapper phoneVerifyLogMapper;
    private final MerchantMapper merchantMapper;
    private final CabinetOrderMapper orderMapper;
    private final CabinetOrderLineMapper lineMapper;
    private final MerchantScopeService merchantScopeService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DeviceSalesLockService salesLockService;
    private final SecurityProperties securityProperties;
    private final OpsUserRouteScopeMapper routeScopeMapper;
    private final DistributedLockService distributedLockService;
    private final SkuCatalogMapper skuCatalogMapper;
    private final SysDictService sysDictService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final CompetitiveGapService self;

    public CompetitiveGapService(OpsUserDeviceScopeMapper deviceScopeMapper,
                                 OpsUserDeviceScopePrefMapper deviceScopePrefMapper,
                                 MerchantOpsConfigMapper opsConfigMapper,
                                 MerchantRoleTemplateMapper roleTemplateMapper,
                                 DeviceOpsEventMapper deviceOpsEventMapper,
                                 DeviceInfoMapper deviceInfoMapper,
                                 PhoneVerifyLogMapper phoneVerifyLogMapper,
                                 MerchantMapper merchantMapper,
                                 CabinetOrderMapper orderMapper,
                                 CabinetOrderLineMapper lineMapper,
                                 MerchantScopeService merchantScopeService,
                                 PermissionService permissionService,
                                 AdminAuditService auditService,
                                 DeviceSalesLockService salesLockService,
                                 SecurityProperties securityProperties,
                                 OpsUserRouteScopeMapper routeScopeMapper,
                                 DistributedLockService distributedLockService,
                                 SkuCatalogMapper skuCatalogMapper,
                                 SysDictService sysDictService, @Lazy CompetitiveGapService self) {
        this.deviceScopeMapper = deviceScopeMapper;
        this.deviceScopePrefMapper = deviceScopePrefMapper;
        this.opsConfigMapper = opsConfigMapper;
        this.roleTemplateMapper = roleTemplateMapper;
        this.deviceOpsEventMapper = deviceOpsEventMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.phoneVerifyLogMapper = phoneVerifyLogMapper;
        this.merchantMapper = merchantMapper;
        this.orderMapper = orderMapper;
        this.lineMapper = lineMapper;
        this.merchantScopeService = merchantScopeService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.salesLockService = salesLockService;
        this.securityProperties = securityProperties;
        this.routeScopeMapper = routeScopeMapper;
        this.distributedLockService = distributedLockService;
        this.skuCatalogMapper = skuCatalogMapper;
        this.sysDictService = sysDictService;
        this.self = self;
    }

    // ---- M2 device scope ----

    @Transactional(readOnly = true)
    public OpsUserDeviceScopeDto getUserDeviceScope(Long operatorId, Long userId) {
        // 批次 Q：与写侧 assignUserDeviceScope 同形，否则 ops:rbac:assign:device 角色「能改范围却看不到范围」
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ASSIGN_DEVICE, PERM_OPS_RBAC_ASSIGN);
        String mode = deviceScopePrefMapper.findById(userId)
                .map(OpsUserDeviceScopePref::getScopeMode)
                .orElse("ALL");
        if ("PARTIAL".equalsIgnoreCase(mode)) {
            mode = DEVICE_IDS;
        }
        List<String> devices = deviceScopeMapper.findByUserId(userId).stream()
                .map(OpsUserDeviceScope::getDeviceId)
                .toList();
        List<String> routes = routeScopeMapper.findByUserId(userId).stream()
                .map(OpsUserRouteScope::getRouteCode)
                .toList();
        // 候选柜机清单（对话框按它过滤、保存按它校验）：null = 该账号是显式 admin，全部柜机可勾
        Set<String> candidates = merchantScopeService.assignableDeviceCandidates(userId);
        List<String> allowed = candidates == null ? null
                : candidates.stream().sorted().toList();
        return new OpsUserDeviceScopeDto(userId, mode, devices, routes, allowed);
    }

    @Transactional
    public OpsUserDeviceScopeDto assignUserDeviceScope(Long operatorId, Long userId, OpsUserDeviceScopeDto body) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ASSIGN_DEVICE, PERM_OPS_RBAC_ASSIGN);
        return runWithDeviceScopeLock(userId, () -> doAssignUserDeviceScope(operatorId, userId, body));
    }

    private OpsUserDeviceScopeDto doAssignUserDeviceScope(Long operatorId, Long userId, OpsUserDeviceScopeDto body) {
        String mode = normalizeScopeMode(body.scopeMode());
        // CB-101：超管账号会**整段忽略**货柜范围（MerchantScopeService.intersectDeviceCabinetScope
        // 对 admin 直接返回原集合），配了也是无效脏数据 —— 与商户绑定同一口径：
        // 收窄模式（DEVICE_IDS / ROUTE）一律拒绝；ALL 放行，那是默认/清理动作。
        if (!"ALL".equals(mode) && merchantScopeService.isGlobalScope(userId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "超级管理员账号已是全局范围，货柜范围会被忽略，不能配置：若确需数据视角，请先摘掉超级管理员角色，或改用非超管账号");
        }
        // G2-12 ⑥L3/L4 实测修复：勾选必须在「该账号商户范围（绑定+下级闭包）名下柜机」内——
        // 否则与商户范围静默交集为 0（运营无感知）；幽灵号则撞 ops_user_device_scope_device_id_fkey 成 500。
        // 校验先于任何写入（本方法在 runWithDeviceScopeLock 的事务里，失败即整体回滚）。
        if (DEVICE_IDS.equals(mode)) {
            validateDeviceIdsInScope(userId, body.deviceIds());
        } else if ("ROUTE".equals(mode)) {
            validateRouteCodesInScope(userId, body.routeCodes());
        }
        // 防自扩权/越权转授：上面只校验目标商户范围，操作者本人范围更窄时
        // 此前可把自己（或他人）改成 ALL 或勾选自己看不见的柜机。新增范围
        // 必须落在操作者自己的 allowedDeviceIds 内；存量保留不查。
        requireOperatorCanGrantScope(operatorId, userId, mode, body);
        saveScopePreference(userId, mode);
        deviceScopeMapper.deleteByUserId(userId);
        routeScopeMapper.deleteByUserId(userId);
        persistDeviceScopes(userId, mode, body.deviceIds());
        persistRouteScopes(userId, mode, body.routeCodes());
        auditService.appendLog(operatorId, "OPS_USER_DEVICE_SCOPE", "USER", String.valueOf(userId),
                scopeAuditDetail(mode, body));
        return self.getUserDeviceScope(operatorId, userId);
    }

    /** 货柜范围审计必须可复原「改了什么」：此前 detail 只有 mode，改完查不到勾了哪些柜机（G2-12 ⑥ 六档全踩） */
    private static String scopeAuditDetail(String mode, OpsUserDeviceScopeDto body) {
        List<String> devices = body.deviceIds() == null ? List.of()
                : body.deviceIds().stream().filter(d -> d != null && !d.isBlank()).map(String::trim).sorted().toList();
        List<String> routes = body.routeCodes() == null ? List.of()
                : body.routeCodes().stream().filter(r -> r != null && !r.isBlank()).map(String::trim).sorted().toList();
        if ("ALL".equalsIgnoreCase(mode)) {
            return "mode=" + mode;
        }
        return "mode=" + mode + ", devices=" + devices + ", routes=" + routes;
    }

    private void requireOperatorCanGrantScope(Long operatorId, Long userId, String mode,
                                              OpsUserDeviceScopeDto body) {
        Set<String> allowed = merchantScopeService.allowedDeviceIds(operatorId);
        if (allowed == null) {
            return;
        }
        String beforeMode = deviceScopePrefMapper.findById(userId)
                .map(OpsUserDeviceScopePref::getScopeMode).orElse("ALL");
        if ("PARTIAL".equalsIgnoreCase(beforeMode)) {
            beforeMode = DEVICE_IDS;
        }
        if (DEVICE_IDS.equals(mode)) {
            Set<String> before = deviceScopeMapper.findByUserId(userId).stream()
                    .map(OpsUserDeviceScope::getDeviceId).collect(Collectors.toSet());
            for (String deviceId : body.deviceIds() == null ? List.<String>of() : body.deviceIds()) {
                if (deviceId == null || deviceId.isBlank()) {
                    continue;
                }
                String id = deviceId.trim();
                if (!before.contains(id) && !allowed.contains(id)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "不能分配自己数据范围外的货柜：" + id);
                }
            }
        } else if ("ROUTE".equals(mode)) {
            Set<String> beforeRoutes = routeScopeMapper.findByUserId(userId).stream()
                    .map(OpsUserRouteScope::getRouteCode)
                    .filter(r -> r != null && !r.isBlank()).map(String::trim)
                    .collect(Collectors.toSet());
            Set<String> newRoutes = (body.routeCodes() == null ? List.<String>of() : body.routeCodes()).stream()
                    .filter(r -> r != null && !r.isBlank()).map(String::trim)
                    .filter(r -> !beforeRoutes.contains(r)).collect(Collectors.toSet());
            if (!newRoutes.isEmpty()) {
                Set<String> candidates = merchantScopeService.assignableDeviceCandidates(userId);
                List<DeviceInfo> devices = candidates == null ? deviceInfoMapper.selectList(null)
                        : candidates.isEmpty() ? List.of() : deviceInfoMapper.selectBatchIds(candidates);
                for (DeviceInfo d : devices) {
                    if (d.getRouteCode() != null && newRoutes.contains(d.getRouteCode().trim())
                            && !allowed.contains(d.getDeviceId())) {
                        throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                                "不能分配自己数据范围外的线路：" + d.getRouteCode().trim());
                    }
                }
            }
        } else if ("ALL".equals(mode) && !"ALL".equalsIgnoreCase(beforeMode)) {
            Set<String> candidates = merchantScopeService.assignableDeviceCandidates(userId);
            if (candidates == null || !allowed.containsAll(candidates)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "不能把货柜范围扩大到自己数据范围之外（全部）");
            }
        }
    }

    private void validateDeviceIdsInScope(Long userId, List<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return;
        }
        Set<String> requested = deviceIds.stream()
                .filter(d -> d != null && !d.isBlank())
                .map(String::trim)
                .collect(Collectors.toSet());
        if (requested.isEmpty()) {
            return;
        }
        Set<String> candidates = merchantScopeService.assignableDeviceCandidates(userId);
        if (candidates == null) {
            // 显式 admin 目标：不限商户范围，但仍必须真实存在（否则 DB 外键成 500）
            Set<String> existing = deviceInfoMapper.selectBatchIds(requested).stream()
                    .map(DeviceInfo::getDeviceId)
                    .collect(Collectors.toSet());
            for (String deviceId : requested) {
                if (!existing.contains(deviceId)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "货柜 " + deviceId + " 不存在，无法勾选");
                }
            }
            return;
        }
        for (String deviceId : requested) {
            if (!candidates.contains(deviceId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "货柜 " + deviceId + " 不在该账号的商户范围内或不存在，无法勾选");
            }
        }
    }

    private void validateRouteCodesInScope(Long userId, List<String> routeCodes) {
        if (routeCodes == null || routeCodes.isEmpty()) {
            return;
        }
        Set<String> candidates = merchantScopeService.assignableDeviceCandidates(userId);
        Set<String> existingRoutes = existingRouteCodes(candidates);
        for (String route : routeCodes) {
            if (route == null || route.isBlank()) {
                continue;
            }
            if (!existingRoutes.contains(route.trim())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "线路编码 " + route.trim() + " 在该账号的商户范围内不存在（没有设备挂此线路），无法保存");
            }
        }
    }

    /** 候选柜机上真实挂着的线路编码集合；candidates 为 null（显式 admin 目标）= 对照全部设备 */
    private Set<String> existingRouteCodes(Set<String> candidateDeviceIds) {
        List<DeviceInfo> devices = candidateDeviceIds == null
                ? deviceInfoMapper.selectList(Wrappers.<DeviceInfo>lambdaQuery().isNotNull(DeviceInfo::getRouteCode))
                : candidateDeviceIds.isEmpty() ? List.<DeviceInfo>of() : deviceInfoMapper.selectBatchIds(candidateDeviceIds);
        return devices.stream()
                .map(DeviceInfo::getRouteCode)
                .filter(r -> r != null && !r.isBlank())
                .map(String::trim)
                .collect(Collectors.toSet());
    }

    private static String normalizeScopeMode(String rawMode) {
        String mode = rawMode == null || rawMode.isBlank()
                ? "ALL" : rawMode.trim().toUpperCase();
        if ("PARTIAL".equals(mode)) {
            mode = DEVICE_IDS;
        }
        if (!Set.of("ALL", DEVICE_IDS, "ROUTE").contains(mode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "scopeMode 仅支持 ALL / DEVICE_IDS / ROUTE");
        }
        return mode;
    }

    private void saveScopePreference(Long userId, String mode) {
        OpsUserDeviceScopePref pref = deviceScopePrefMapper.findByIdForUpdate(userId).orElseGet(OpsUserDeviceScopePref::new);
        pref.setUserId(userId);
        pref.setScopeMode(mode);
        pref.setUpdatedAt(Instant.now());
        deviceScopePrefMapper.save(pref);
    }

    private void persistDeviceScopes(Long userId, String mode, List<String> deviceIds) {
        if (!DEVICE_IDS.equals(mode) || deviceIds == null) {
            return;
        }
        for (String deviceId : deviceIds) {
            if (deviceId == null || deviceId.isBlank()) {
                continue;
            }
            OpsUserDeviceScope row = new OpsUserDeviceScope();
            row.setUserId(userId);
            row.setDeviceId(deviceId.trim());
            deviceScopeMapper.insert(row);
        }
    }

    private void persistRouteScopes(Long userId, String mode, List<String> routeCodes) {
        if (!"ROUTE".equals(mode) || routeCodes == null) {
            return;
        }
        for (String route : routeCodes) {
            if (route == null || route.isBlank()) {
                continue;
            }
            OpsUserRouteScope row = new OpsUserRouteScope();
            row.setUserId(userId);
            row.setRouteCode(route.trim());
            routeScopeMapper.insert(row);
        }
    }

    // ---- M2 org ops config + role templates ----

    @Transactional(readOnly = true)
    public MerchantOpsConfigDto getOpsConfig(Long operatorId, String merchantId) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:list", "ops:merchant:edit");
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        requireMerchantExists(merchantId);
        return getOpsConfigInternal(merchantId);
    }

    private void requireMerchantExists(String merchantId) {
        if (merchantId == null || merchantId.isBlank()
                || merchantMapper.findById(merchantId.trim()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商户不存在");
        }
    }

    /** 无权限检查版本：供商户门户复用（门户侧自行校验成员身份与商户范围）。 */
    @Transactional(readOnly = true)
    public MerchantOpsConfigDto getOpsConfigInternal(String merchantId) {
        return opsConfigMapper.findById(merchantId)
                .map(this::toOpsConfigDto)
                .orElseGet(() -> defaultOpsConfig(merchantId));
    }

    @Transactional
    public MerchantOpsConfigDto saveOpsConfig(Long operatorId, String merchantId, MerchantOpsConfigDto body) {
        permissionService.requirePermission(operatorId, "ops:merchant:edit");
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        requireMerchantExists(merchantId);
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        return saveOpsConfigInternal(operatorId, merchantId, body, true);
    }

    /**
     * 无权限检查版本：供商户门户复用（门户侧自行校验成员身份与商户范围）。
     *
     * <p>🔴 商户门户路径**显式忽略** {@code stockoutThresholdPct}（2026-10-28 拍板「按后台阈值为准统一」）：
     * 不依赖前端剔除作为唯一防线，即使商户端传入该字段也不生效；运营后台路径（{@link #saveOpsConfig}）不受影响。
     */
    @Transactional
    public MerchantOpsConfigDto saveOpsConfigInternal(Long operatorId, String merchantId, MerchantOpsConfigDto body) {
        return saveOpsConfigInternal(operatorId, merchantId, body, false);
    }

    private MerchantOpsConfigDto saveOpsConfigInternal(
            Long operatorId, String merchantId, MerchantOpsConfigDto body, boolean allowStockoutThresholdPct) {
        return runWithMerchantLock(merchantId,
                () -> doSaveOpsConfig(operatorId, merchantId, body, allowStockoutThresholdPct));
    }

    private MerchantOpsConfigDto doSaveOpsConfig(
            Long operatorId, String merchantId, MerchantOpsConfigDto body, boolean allowStockoutThresholdPct) {
        MerchantOpsConfig cfg = opsConfigMapper.findByIdForUpdate(merchantId).orElseGet(MerchantOpsConfig::new);
        cfg.setMerchantId(merchantId);
        // 2026-12-01：备货类型已在后台下线（全仓无任何业务消费点，只存库+拼审计日志），
        // 前端不再传值。按下方 stockoutThresholdPct 同一模式改成「未传则保留现值」——
        // 否则商户保存其他开关时，存量 SALES 会被静默重置成默认 CAPACITY（改写数据，不是展示问题）。
        if (body.stockingType() != null && !body.stockingType().isBlank()) {
            cfg.setStockingType(requireMaxLen(body.stockingType().trim(), 32, "备货类型"));
        } else if (cfg.getStockingType() == null || cfg.getStockingType().isBlank()) {
            cfg.setStockingType("CAPACITY"); // 首次建档仍给默认值；已有值一律不动
        }
        // 百分比阈值口径（2026-10-28 拍板「按后台阈值为准统一」）：
        // · 商户门户路径（allowStockoutThresholdPct=false）**显式忽略入参**，只保留库中现值（首次默认 50）——
        //   前端剔除该字段只是防线之一，后端不能信任调用方，商户传值一律不生效；
        // · 运营后台路径（true）仍可按入参保存；未传（<=0）时保留库中现值，不回落 50。
        // 🔴 该字段依赖「货道容量」，开门柜（无货道）不参与判定，仅存量货道柜还在用。
        if (allowStockoutThresholdPct && body.stockoutThresholdPct() > 0) {
            cfg.setStockoutThresholdPct(Math.min(100, body.stockoutThresholdPct()));
        } else if (cfg.getStockoutThresholdPct() <= 0) {
            cfg.setStockoutThresholdPct(50);
        }
        // 同上：理货模式同样已下线，未传则保留现值，避免存量 ONCE 被重置为 INDEPENDENT。
        if (body.tallyMode() != null && !body.tallyMode().isBlank()) {
            cfg.setTallyMode(requireMaxLen(body.tallyMode().trim(), 32, "理货模式"));
        } else if (cfg.getTallyMode() == null || cfg.getTallyMode().isBlank()) {
            cfg.setTallyMode("INDEPENDENT"); // 首次建档默认值；已有值不动
        }
        cfg.setUseStockingList(body.useStockingList());
        // 补货录入口径（P1）：只认 ADD_QTY/AFTER_QTY，非法值 400 不落库；
        // 未传保留现值（同上方 stockingType 模式），不得把已配的 AFTER_QTY 静默重置成 ADD_QTY。
        if (body.replenishInputType() != null && !body.replenishInputType().isBlank()) {
            String inputType = body.replenishInputType().trim();
            if (!"ADD_QTY".equals(inputType) && !"AFTER_QTY".equals(inputType)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "补货输入方式只能是 ADD_QTY（本次补充量）或 AFTER_QTY（补后总量）");
            }
            cfg.setReplenishInputType(inputType);
        } else if (cfg.getReplenishInputType() == null || cfg.getReplenishInputType().isBlank()) {
            cfg.setReplenishInputType("ADD_QTY"); // 首次建档默认值；已有值不动
        }
        cfg.setPhotoStocktake(body.photoStocktake());
        cfg.setPhotoReplenish(body.photoReplenish());
        cfg.setMaxInflightOrders(Math.max(0, Math.min(2, body.maxInflightOrders())));
        cfg.setUpdatedAt(Instant.now());
        opsConfigMapper.save(cfg);
        auditService.appendLog(operatorId, "MERCHANT_OPS_CONFIG_SAVE", "MERCHANT_OPS_CONFIG", merchantId,
                "stockingType=" + cfg.getStockingType() + ",stockoutThresholdPct=" + cfg.getStockoutThresholdPct()
                        + ",tallyMode=" + cfg.getTallyMode() + ",useStockingList=" + cfg.getUseStockingList()
                        + ",replenishInputType=" + cfg.getReplenishInputType()
                        + ",maxInflightOrders=" + cfg.getMaxInflightOrders());
        return toOpsConfigDto(cfg);
    }

    @Transactional(readOnly = true)
    public List<MerchantRoleTemplateDto> listRoleTemplates(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:list", PERM_OPS_RBAC_ASSIGN);
        return roleTemplateMapper.findAllOrdered().stream()
                .map(this::toRoleTemplateDto)
                .toList();
    }

    @Transactional
    public MerchantRoleTemplateDto createRoleTemplate(Long operatorId, MerchantRoleTemplateDto body) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:update", PERM_OPS_RBAC_ASSIGN);
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String key = normalizeTemplateKey(body.templateKey());
        String name = requireTemplateName(body.templateName());
        if (roleTemplateMapper.findById(key).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "推荐岗位编码已存在：" + key);
        }
        MerchantRoleTemplate entity = new MerchantRoleTemplate();
        entity.setTemplateKey(key);
        entity.setTemplateName(name);
        entity.setDescription(requireMaxLen(trimOrEmpty(body.description(), 10000), 255, "岗位说明"));
        entity.setPermissionHint(requireMaxLen(trimOrEmpty(body.permissionHint(), 10000), 500, "关联角色"));
        entity.setSortOrder(Math.max(0, Math.min(9999, body.sortOrder())));
        roleTemplateMapper.insert(entity);
        auditService.appendLog(operatorId, "MERCHANT_ROLE_TEMPLATE_CREATE", "MERCHANT_ROLE_TEMPLATE", key,
                "name=" + name + ",sortOrder=" + entity.getSortOrder());
        return toRoleTemplateDto(entity);
    }

    @Transactional
    public MerchantRoleTemplateDto updateRoleTemplate(Long operatorId, String templateKey,
                                                      MerchantRoleTemplateDto body) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:update", PERM_OPS_RBAC_ASSIGN);
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String key = normalizeTemplateKey(templateKey);
        MerchantRoleTemplate entity = roleTemplateMapper.findById(key)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "推荐岗位不存在：" + key));
        String name = requireTemplateName(body.templateName());
        entity.setTemplateName(name);
        entity.setDescription(requireMaxLen(trimOrEmpty(body.description(), 10000), 255, "岗位说明"));
        entity.setPermissionHint(requireMaxLen(trimOrEmpty(body.permissionHint(), 10000), 500, "关联角色"));
        entity.setSortOrder(Math.max(0, Math.min(9999, body.sortOrder())));
        roleTemplateMapper.updateById(entity);
        auditService.appendLog(operatorId, "MERCHANT_ROLE_TEMPLATE_UPDATE", "MERCHANT_ROLE_TEMPLATE", key,
                "name=" + name + ",sortOrder=" + entity.getSortOrder());
        return toRoleTemplateDto(entity);
    }

    @Transactional
    public void deleteRoleTemplate(Long operatorId, String templateKey) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:update", PERM_OPS_RBAC_ASSIGN);
        String key = normalizeTemplateKey(templateKey);
        MerchantRoleTemplate existing = roleTemplateMapper.findById(key)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "推荐岗位不存在：" + key));
        roleTemplateMapper.deleteById(key);
        auditService.appendLog(operatorId, "MERCHANT_ROLE_TEMPLATE_DELETE", "MERCHANT_ROLE_TEMPLATE", key,
                "name=" + existing.getTemplateName());
    }

    private MerchantRoleTemplateDto toRoleTemplateDto(MerchantRoleTemplate t) {
        return new MerchantRoleTemplateDto(
                t.getTemplateKey(), t.getTemplateName(), t.getDescription(),
                t.getPermissionHint(), t.getSortOrder());
    }

    private static String normalizeTemplateKey(String raw) {
        String key = raw == null ? "" : raw.trim();
        if (key.isEmpty() || key.length() > 64 || !key.matches("[A-Za-z0-9_\\-]+")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "岗位编码必填，仅支持 1-64 位字母、数字、下划线或连字符");
        }
        return key;
    }

    private static String requireTemplateName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "岗位名称必填且不超过 64 字");
        }
        return name;
    }

    private static String trimOrEmpty(String raw, int maxLen) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    // ---- M3 device ops + policy ----

    @Transactional
    public PageResult<DeviceOpsEventDto> listDeviceOpsEvents(Long operatorId, String eventType,
                                                             int page, int size, boolean eventIdAsc) {
        // 商户端理货-盘点走这里：不带时间范围 ⇒ 保持既有 14 天默认窗口（MA-010 拍板：默认不变）
        return self.listDeviceOpsEvents(operatorId, eventType, null, null, page, size, eventIdAsc, null, null, null);
    }

    @Transactional
    public PageResult<DeviceOpsEventDto> listDeviceOpsEvents(Long operatorId, String eventType,
                                                             String severity, String deviceId,
                                                             int page, int size, boolean eventIdAsc) {
        return self.listDeviceOpsEvents(operatorId, eventType, severity, deviceId, page, size, eventIdAsc,
                null, null, null);
    }

    @Transactional
    public PageResult<DeviceOpsEventDto> listDeviceOpsEvents(
            Long operatorId,
            String eventType,
            String severity,
            String deviceId,
            int page,
            int size,
            boolean eventIdAsc,
            /** 可选时间范围（MA-010）：两者都空时回落既有「近 14 天」默认窗口，商户端行为不变。 */
            Instant from,
            Instant to,
            /** 关键词（MA-011）：原先在前端对本页过滤，跨页搜不到；现进 SQL。 */
            String keyword) {
        // CB-050：商户端理货记录-盘点复用本查询——商户用户凭 merchant:devices:detail 也可读
        // （范围仍被 allowedDeviceIds 收敛到本人可见设备，无越权面）
        permissionService.requireAnyPermission(operatorId, "ops:device-ops:list", "ops:device:list",
                "ops:sla", "merchant:devices:detail");
        Set<String> allowed = merchantScopeService.allowedDeviceIds(operatorId);
        if (allowed != null && allowed.isEmpty()) {
            return new PageResult<>(List.of(), page, size, 0);
        }
        if (deviceId != null && !deviceId.isBlank()) {
            merchantScopeService.requireDeviceAccess(operatorId, deviceId.trim());
        }
        // 仅本地 mock：列表为空时补演示事件；生产应由真实心跳/扫描任务写事件，禁止读接口写库
        if (securityProperties.mockEnabled()) {
            ensureSyntheticOfflineEvents(allowed);
            ensureNoSalesEvents(allowed);
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Instant now = Instant.now();
        Instant toBound = to != null ? to : now;
        Instant fromBound = from != null ? from : toBound.minusSeconds(86400L * 14);
        if (fromBound.isAfter(toBound)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "开始时间不能晚于结束时间");
        }
        // to 为含界（mapper 用 le）：前端已把右端取到当天 23:59:59.999，
        // 此前再 +1s 会把次日首秒事件漏进所选日期。
        var result = deviceOpsEventMapper.search(new DeviceOpsEventMapper.DeviceOpsEventSearchCriteria(
                allowed,
                eventType == null ? null : eventType.trim().toUpperCase(),
                severity == null ? null : severity.trim().toUpperCase(),
                deviceId,
                fromBound, toBound,
                p, s, eventIdAsc, keyword));
        Set<String> nameIds = result.getRecords().stream()
                .map(DeviceOpsEvent::getDeviceId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        // deviceName 可空：Collectors.toMap 对 null 值抛 NPE，整页事件会因一台无名设备 500
        Map<String, String> names = new java.util.HashMap<>();
        for (DeviceInfo d : deviceInfoMapper.findByDeviceIdIn(nameIds)) {
            names.putIfAbsent(d.getDeviceId(), d.getDeviceName());
        }
        List<DeviceOpsEventDto> items = result.getRecords().stream()
                .map(e -> new DeviceOpsEventDto(
                        e.getEventId(), e.getDeviceId(), names.get(e.getDeviceId()),
                        e.getEventType(), e.getSeverity(), e.getTitle(), e.getDetail(), e.getCreatedAt()))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public DevicePolicyDto getDevicePolicy(Long operatorId, String deviceId) {
        permissionService.requireAnyPermission(operatorId, "ops:device:list", "ops:device:edit");
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        DeviceInfo d = deviceInfoMapper.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
        return toPolicy(d);
    }

    @Transactional
    public DevicePolicyDto updateDevicePolicy(Long operatorId, String deviceId, DevicePolicyDto body) {
        permissionService.requirePermission(operatorId, "ops:device:edit");
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        return runWithDevicePolicyLock(deviceId, () -> doUpdateDevicePolicy(operatorId, deviceId, body));
    }

    private DevicePolicyDto doUpdateDevicePolicy(Long operatorId, String deviceId, DevicePolicyDto body) {
        DeviceInfo d = deviceInfoMapper.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
        d.setPriceLocked(body.priceLocked());
        d.setSkuEditForbidden(body.skuEditForbidden());

        // 禁售 ⇒ 营业锁机；二者与运维「锁机停售」共用 DeviceSalesLockService（DB + MQTT）
        boolean wantForbidden = body.saleForbidden();
        boolean wantLocked = body.salesLocked() || wantForbidden;
        boolean wasLocked = d.salesLockedEnabled();

        d.setSaleForbidden(wantForbidden);
        deviceInfoMapper.save(d);

        if (wantLocked != wasLocked) {
            String reason;
            if (wantForbidden) {
                reason = "policy:saleForbidden→lock";
            } else if (wantLocked) {
                reason = "policy:salesLocked=on";
            } else {
                reason = "policy:salesLocked=off";
            }
            salesLockService.applySalesLock(operatorId, d, wantLocked, reason, true);
            if (wantForbidden) {
                // 解锁逻辑会清禁售；此处锁机+禁售需保持禁售标记
                d.setSaleForbidden(true);
                deviceInfoMapper.save(d);
            }
        }

        auditService.appendLog(operatorId, "DEVICE_POLICY", DEVICE, deviceId,
                "priceLocked=" + body.priceLocked()
                        + ";skuEdit=" + body.skuEditForbidden()
                        + ";saleForbidden=" + wantForbidden
                        + ";salesLocked=" + wantLocked);
        return toPolicy(deviceInfoMapper.findById(deviceId).orElse(d));
    }

    private <T> T runWithDevicePolicyLock(String deviceId, Supplier<T> action) {
        return runWithLock(DeviceSalesLockService.deviceSalesLockKey(deviceId), action);
    }

    // ---- M4 sales reports + phone verify ----

    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReport(Long operatorId, String dim, String fromDate, String toDate) {
        return self.salesReport(operatorId, dim, fromDate, toDate, null);
    }

    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReport(Long operatorId, String dim, String fromDate, String toDate,
                                               String deviceId) {
        permissionService.requireAnyPermission(operatorId, "ops:sales-report:list", "ops:analytics:view", "ops:finance:view");
        LocalDate[] range = salesReportRange(fromDate, toDate);
        Instant start = range[0].atStartOfDay(ZONE).toInstant();
        Instant end = range[1].plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<String> deviceIds = scopedSalesDeviceIds(operatorId, deviceId);
        if (deviceIds != null && deviceIds.isEmpty()
                && deviceId != null && !deviceId.isBlank()) {
            // 指定柜机不在可见范围内：空报表（不泄漏该柜是否存在/有无销售）
            return List.of();
        }
        String dimension = normalizeSalesDimension(dim, true);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        // 7-5：全量列表/导出也走统一 SQL 分组，只取上限+1 行判超限，
        // 不再把全窗口维度行拉进 JVM 归并（品类维原先还全表扫 sku_catalog）。
        List<java.util.LinkedHashMap<String, Object>> rows = lineMapper.selectSalesReportGrouped(
                deviceIds, start, end, SALES_REPORT_STATUSES,
                CommissionBaseCalc.COUNTABLE_STATUSES, dimension, null, "DEFAULT", false,
                SALES_REPORT_MAX_ROWS + 1, 0L);
        if (!rows.isEmpty() && salesNum(rows.get(0), "total_rows") > SALES_REPORT_MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "销售报表维度行数超过 " + SALES_REPORT_MAX_ROWS
                            + " 行，请收窄日期范围或指定柜机后重试");
        }
        return rows.stream().map(CompetitiveGapService::toSalesRow).toList();
    }

    /** 关键词 → ILIKE 包含模式：转义 LIKE 元字符，%/_ 按字面匹配不放大成全表命中。 */
    static String salesKeywordPattern(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String kw = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + kw + "%";
    }

    /** 7-5 行数上限守卫（包可见供单测）：超限 400，不截断。 */
    static List<SalesReportRowDto> requireSalesReportRowCap(List<SalesReportRowDto> rows) {
        if (rows != null && rows.size() > SALES_REPORT_MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "销售报表维度行数超过 " + SALES_REPORT_MAX_ROWS
                            + " 行，请收窄日期范围或指定柜机后重试");
        }
        return rows;
    }

    @Transactional(readOnly = true)
    public SalesReportPageDto salesReportPage(Long operatorId, String dim, String fromDate,
                                              String toDate, String deviceId, int page, int size) {
        return self.salesReportPage(operatorId, dim, fromDate, toDate, deviceId, null, null, page, size);
    }

    @Transactional(readOnly = true)
    public SalesReportPageDto salesReportPage(Long operatorId, String dim, String fromDate,
                                              String toDate, String deviceId, String sortBy,
                                              String sortDir, int page, int size) {
        return self.salesReportPage(operatorId, dim, fromDate, toDate, deviceId, null,
                sortBy, sortDir, page, size);
    }

    /**
     * 首页排行榜（CB-110）：商品/货柜/商户 Top N，直接复用销售报表同一分组 SQL、
     * 同一状态集与净额口径（口径与 /sales-reports 逐字同源），时间范围 1-90 天可切换。
     * 空范围返回空列表（不以 0 冒充），basis/asOf 随包下发。
     */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.DashboardRankingsDto dashboardRankings(
            Long operatorId, int days, int limit) {
        permissionService.requireAnyPermission(operatorId, "ops:dashboard:view",
                "ops:sales-report:list", "ops:analytics:view", "ops:finance:view");
        int window = Math.min(Math.max(days, 1), 90);
        int lim = Math.min(Math.max(limit, 1), 20);
        LocalDate to = LocalDate.now(ZONE);
        LocalDate from = to.minusDays(window - 1L);
        Instant start = from.atStartOfDay(ZONE).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZONE).toInstant();
        Instant asOf = Instant.now();
        String basis = com.aicabinet.common.dto.ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND;
        Set<String> deviceIds = scopedSalesDeviceIds(operatorId, null);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new com.aicabinet.common.dto.DashboardRankingsDto(
                    List.of(), List.of(), List.of(), basis, asOf, window);
        }
        return new com.aicabinet.common.dto.DashboardRankingsDto(
                rankingRows(deviceIds, start, end, PRODUCT, lim),
                rankingRows(deviceIds, start, end, DEVICE, lim),
                rankingRows(deviceIds, start, end, "MERCHANT", lim),
                basis, asOf, window);
    }

    private List<SalesReportRowDto> rankingRows(Set<String> deviceIds, Instant start, Instant end,
                                                String dimension, int limit) {
        List<java.util.LinkedHashMap<String, Object>> rows = lineMapper.selectSalesReportGrouped(
                deviceIds, start, end, SALES_REPORT_STATUSES,
                CommissionBaseCalc.COUNTABLE_STATUSES, dimension, null, "REVENUE", false,
                limit, 0L);
        return rows.stream().map(CompetitiveGapService::toSalesRow).toList();
    }

    @Transactional(readOnly = true)
    public SalesReportPageDto salesReportPage(Long operatorId, String dim, String fromDate,
                                              String toDate, String deviceId, String keyword,
                                              String sortBy, String sortDir, int page, int size) {
        // 7-5 真 SQL 分页：权限/日期窗/范围/维度校验与 salesReport 同门同序，
        // 分组/排序/LIMIT/OFFSET/窗口合计全下推，不再每页把全窗口聚合拉进 JVM 切片。
        permissionService.requireAnyPermission(operatorId, "ops:sales-report:list", "ops:analytics:view", "ops:finance:view");
        LocalDate[] range = salesReportRange(fromDate, toDate);
        Instant start = range[0].atStartOfDay(ZONE).toInstant();
        Instant end = range[1].plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<String> deviceIds = scopedSalesDeviceIds(operatorId, deviceId);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        // 批次3：口径标识+数据时点随包下发（净额对账，与实付口径导出区分）
        Instant asOf = Instant.now();
        String basis = com.aicabinet.common.dto.ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND;
        if (deviceIds != null && deviceIds.isEmpty()
                && deviceId != null && !deviceId.isBlank()) {
            // 指定柜机不在可见范围内：空报表（不泄漏该柜是否存在/有无销售），同 salesReport
            return new SalesReportPageDto(List.of(), p, s, 0,
                    new SalesReportSummaryDto(0, 0, 0, 0, 0, 0, 0, 0, 0), basis, asOf);
        }
        String dimension = normalizeSalesDimension(dim, true);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new SalesReportPageDto(List.of(), p, s, 0,
                    new SalesReportSummaryDto(0, 0, 0, 0, 0, 0, 0, 0, 0), basis, asOf);
        }
        String[] sort = normalizeSalesSort(sortBy, sortDir);
        long offset = (long) p * s;
        String keywordPattern = salesKeywordPattern(keyword);
        List<java.util.LinkedHashMap<String, Object>> rows = lineMapper.selectSalesReportGrouped(
                deviceIds, start, end, SALES_REPORT_STATUSES,
                CommissionBaseCalc.COUNTABLE_STATUSES, dimension, keywordPattern, sort[0],
                Boolean.parseBoolean(sort[1]), s, offset);
        java.util.Map<String, Object> totals;
        if (!rows.isEmpty()) {
            totals = rows.get(0);
        } else if (offset == 0) {
            totals = java.util.Map.of();
        } else {
            // 空页无窗口合计行，补一次同口径合计查询（total/summary 不能假 0）
            List<java.util.LinkedHashMap<String, Object>> totalRows =
                    lineMapper.selectSalesReportTotals(deviceIds, start, end,
                            SALES_REPORT_STATUSES, CommissionBaseCalc.COUNTABLE_STATUSES,
                            dimension, keywordPattern);
            totals = totalRows.isEmpty() ? java.util.Map.of() : totalRows.get(0);
        }
        // 合计订单数/退款单数必须去重：商品/品类维行求和会把多商品订单重复计数，
        // KPI「订单数」与订单列表对不上（金额/销量可加总，订单数不可）。
        long[] distinctCounts = lineMapper.salesReportOrderCounts(
                deviceIds, start, end, SALES_REPORT_STATUSES, dimension, keywordPattern);
        long totalRevenue = salesNum(totals, "total_revenue_cents");
        long totalRefunded = salesNum(totals, "total_refunded_cents");
        SalesReportSummaryDto summary = new SalesReportSummaryDto(
                salesNum(totals, "total_rows"), distinctCounts[0],
                salesNum(totals, "total_qty"), totalRevenue, totalRefunded,
                distinctCounts[1],
                // 净额不钳 0，同 SalesReportSummaryDto.from：退款>营收时合计净额为负可勾稽
                totalRevenue - totalRefunded,
                salesNum(totals, "total_cogs_cents"),
                salesNum(totals, "total_margin_cents"));
        return new SalesReportPageDto(
                rows.stream().map(CompetitiveGapService::toSalesRow).toList(),
                p, s, salesNum(totals, "total_rows"), summary, basis, asOf);
    }

    /** 维度白名单归一（下推 SQL 的固定分支键，禁止原始参数进 SQL）。 */
    private static String normalizeSalesDimension(String dim, boolean ops) {
        String dimension = dim == null ? PRODUCT : dim.trim().toUpperCase();
        return switch (dimension) {
            case "CABINET", DEVICE -> DEVICE;
            case "CHANNEL", "PAY_CHANNEL" -> ops ? "CHANNEL" : invalidSalesDimension(ops);
            case "MERCHANT" -> ops ? "MERCHANT" : invalidSalesDimension(ops);
            case "MARGIN" -> "MARGIN";
            case "CATEGORY" -> "CATEGORY";
            case PRODUCT, "SKU" -> PRODUCT;
            default -> invalidSalesDimension(ops);
        };
    }

    private static String invalidSalesDimension(boolean ops) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ops
                ? "dim 支持 PRODUCT/SKU/CABINET/MERCHANT/CHANNEL/MARGIN/CATEGORY"
                : "商户报表 dim 支持 PRODUCT/CABINET/MARGIN/CATEGORY");
    }

    /** 表头排序白名单：营收/退款/毛利；未指定或非法保持聚合默认顺序（同原 sortSalesRows）。 */
    private static String[] normalizeSalesSort(String sortBy, String sortDir) {
        if (sortBy == null || sortBy.isBlank()) {
            return new String[]{"DEFAULT", "false"};
        }
        String key = switch (sortBy.trim().toUpperCase()) {
            case "REVENUE", "REVENUECENTS" -> "REVENUE";
            case "REFUND", "REFUNDED", "REFUNDEDCENTS" -> "REFUND";
            case "MARGIN", "MARGINCENTS" -> "MARGIN";
            default -> "DEFAULT";
        };
        return new String[]{key, String.valueOf("asc".equalsIgnoreCase(sortDir))};
    }

    private static long salesNum(java.util.Map<String, Object> row, String key) {
        Object v = row == null ? null : row.get(key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static SalesReportRowDto toSalesRow(java.util.Map<String, Object> row) {
        Object key = row.get("dim_key");
        Object label = row.get("dim_label");
        return new SalesReportRowDto(
                key == null ? "null" : String.valueOf(key),
                // 商品维名称 MAX(sku_name) 可为 null，原内存路径 String.valueOf 给 "null"，
                // 页面/导出保持一致不悄悄改名（其余维 SQL 已 COALESCE 标签）
                label == null ? "null" : String.valueOf(label),
                salesNum(row, "order_count"),
                salesNum(row, "qty"),
                salesNum(row, "revenue_cents"),
                salesNum(row, "cogs_cents"),
                salesNum(row, "margin_cents"),
                salesNum(row, "refunded_cents"),
                salesNum(row, "refund_order_count"));
    }

    /**
     * 销售报表日期窗：缺省近 7 天（含今日，与前端「近7天」预设同口径；原先多减 1 天
     * 实为 8 天，清空日期筛选后页面与导出窗口悄悄变宽）。
     *
     * <p>非法日期/起止倒置/跨度超 366 天一律 400（同 FundBillService.requireValidRange）：
     * 原实现 LocalDate.parse 裸抛变 500、倒置静默空表被误读为无销售、无上限区间把
     * 全量聚合拉进内存（分页与导出都是内存聚合）。</p>
     */
    static LocalDate[] salesReportRange(String fromDate, String toDate) {
        LocalDate to = parseSalesDate(toDate, LocalDate.now(ZONE));
        LocalDate from = parseSalesDate(fromDate, to.minusDays(6));
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "开始日期不能晚于结束日期");
        }
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > 365) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报表跨度不能超过 366 天");
        }
        return new LocalDate[]{from, to};
    }

    private static LocalDate parseSalesDate(String raw, LocalDate fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "日期格式应为 yyyy-MM-dd");
        }
    }

    /**
     * 可见设备范围与单柜筛选的交集。null=全平台；空集=无可见设备或指定柜机越界
     * （调用方据 deviceId 是否非空区分空报表与零范围）。
     */
    private Set<String> scopedSalesDeviceIds(Long operatorId, String deviceId) {
        Set<String> allowed = merchantScopeService.allowedDeviceIds(operatorId);
        if (deviceId == null || deviceId.isBlank()) {
            return allowed;
        }
        String did = deviceId.trim();
        if (allowed != null && !allowed.contains(did)) {
            return Set.of();
        }
        return Set.of(did);
    }

    /**
     * 同筛选条件下去重订单数/退款单数（合计与导出合计行共用）。
     * 权限与 salesReport 同门：导出路径先经 salesReport 校验，本方法再校验一次防直调绕过。
     */
    @Transactional(readOnly = true)
    public long[] salesReportDistinctOrderCounts(Long operatorId, String fromDate, String toDate,
                                                 String deviceId) {
        return self.salesReportDistinctOrderCounts(operatorId, null, fromDate, toDate, deviceId, null);
    }

    @Transactional(readOnly = true)
    public long[] salesReportDistinctOrderCounts(Long operatorId, String dim, String fromDate,
                                                 String toDate, String deviceId, String keyword) {
        permissionService.requireAnyPermission(operatorId, "ops:sales-report:list", "ops:analytics:view", "ops:finance:view");
        LocalDate[] range = salesReportRange(fromDate, toDate);
        Set<String> deviceIds = scopedSalesDeviceIds(operatorId, deviceId);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new long[]{0L, 0L};
        }
        String dimension = normalizeSalesDimension(dim, true);
        return lineMapper.salesReportOrderCounts(deviceIds,
                range[0].atStartOfDay(ZONE).toInstant(),
                range[1].plusDays(1).atStartOfDay(ZONE).toInstant(),
                SALES_REPORT_STATUSES, dimension, salesKeywordPattern(keyword));
    }

    /**
     * 导出行：与页面同筛选同排序（排序下推 SQL，与分页同序）。
     * 7-5 修正：此前经 salesReport 全量列表，维度行 &gt;20000 直接 400 导出不了；
     * 现按 5000 行分块分页拉取直至 total_rows，不设 20000 硬顶（维度行数由
     * SKU/柜机/商户基数决定，调用方本就组装整份 CSV）。全量列表接口的上限不变。
     */
    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReportExportRows(Long operatorId, String dim, String fromDate,
                                                         String toDate, String deviceId,
                                                         String sortBy, String sortDir) {
        return self.salesReportExportRows(operatorId, dim, fromDate, toDate, deviceId, null,
                sortBy, sortDir);
    }

    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReportExportRows(Long operatorId, String dim, String fromDate,
                                                         String toDate, String deviceId, String keyword,
                                                         String sortBy, String sortDir) {
        permissionService.requireAnyPermission(operatorId, "ops:sales-report:list", "ops:analytics:view", "ops:finance:view");
        LocalDate[] range = salesReportRange(fromDate, toDate);
        Instant start = range[0].atStartOfDay(ZONE).toInstant();
        Instant end = range[1].plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<String> deviceIds = scopedSalesDeviceIds(operatorId, deviceId);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        String dimension = normalizeSalesDimension(dim, true);
        String[] sort = normalizeSalesSort(sortBy, sortDir);
        final int chunk = 5_000;
        List<SalesReportRowDto> out = new java.util.ArrayList<>();
        long offset = 0;
        while (true) {
            List<java.util.LinkedHashMap<String, Object>> rows = lineMapper.selectSalesReportGrouped(
                    deviceIds, start, end, SALES_REPORT_STATUSES,
                    CommissionBaseCalc.COUNTABLE_STATUSES, dimension, salesKeywordPattern(keyword),
                    sort[0], Boolean.parseBoolean(sort[1]), chunk, offset);
            if (rows.isEmpty()) {
                break;
            }
            rows.forEach(r -> out.add(toSalesRow(r)));
            long totalRows = salesNum(rows.get(0), "total_rows");
            offset += rows.size();
            if (rows.size() < chunk || (totalRows > 0 && offset >= totalRows)) {
                break;
            }
        }
        return out;
    }

    /** 商户可读子集：商品 / 货柜 / 毛利（不含跨商户 MERCHANT 维）。 */
    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReportForDevices(Set<String> deviceIds, String dim,
                                                         String fromDate, String toDate) {
        LocalDate[] range = salesReportRange(fromDate, toDate);
        Instant start = range[0].atStartOfDay(ZONE).toInstant();
        Instant end = range[1].plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<String> scoped = deviceIds == null ? Set.of() : deviceIds;
        String dimension = normalizeSalesDimension(dim, false);
        if (scoped.isEmpty()) {
            return List.of();
        }
        List<java.util.LinkedHashMap<String, Object>> rows = lineMapper.selectSalesReportGrouped(
                scoped, start, end, SALES_REPORT_STATUSES,
                CommissionBaseCalc.COUNTABLE_STATUSES, dimension, null, "DEFAULT", false,
                SALES_REPORT_MAX_ROWS + 1, 0L);
        if (!rows.isEmpty() && salesNum(rows.get(0), "total_rows") > SALES_REPORT_MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "销售报表维度行数超过 " + SALES_REPORT_MAX_ROWS
                            + " 行，请收窄日期范围或指定柜机后重试");
        }
        return rows.stream().map(CompetitiveGapService::toSalesRow).toList();
    }

    /** 短信/渠道验证成功后写入审计流水（无运营权限校验）。 */
    @Transactional
    public void auditPhoneVerify(Long userId, String phone, String channel) {
        if (phone == null || phone.isBlank()) {
            return;
        }
        PhoneVerifyLog log = new PhoneVerifyLog();
        log.setUserId(userId);
        log.setPhone(phone.trim());
        log.setChannel(channel == null || channel.isBlank() ? "SMS" : channel.trim().toUpperCase());
        log.setVerifiedAt(Instant.now());
        phoneVerifyLogMapper.insert(log);
    }

    public String salesReportCsv(List<SalesReportRowDto> rows) {
        return salesReportCsv(rows, null, null);
    }

    /**
     * @param distinctOrderCount       去重订单数（null=行求和，仅旧调用方兜底；
     *                                 商品/品类维行求和会重复计多商品订单）
     * @param distinctRefundOrderCount 去重退款单数（同上）
     */
    public String salesReportCsv(List<SalesReportRowDto> rows, Long distinctOrderCount,
                                 Long distinctRefundOrderCount) {
        // 第六轮路C 对账中文化：中文表头、金额元+分并存、合计行。柜维 dimLabel 已是柜名、
        // dimKey 为柜机编号，两列并存勾稽；净额口径同 MetricsDictionary（退款已冲减）。
        // 批次3：尾列带口径标识+数据时点，导出文件脱离页面后仍可判读口径（不改既有列序）
        String basis = com.aicabinet.common.dto.ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND;
        String asOf = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZONE).format(Instant.now());
        // BOM：无 BOM 的 UTF-8 CSV 在中文 Excel 打开表头乱码（前端 toCsv/库存健康导出均带 BOM）
        StringBuilder sb = new StringBuilder(
                "\uFEFF编号,名称,订单数,销售件数,销售额(元),销售额(分),商品成本(元),商品成本(分),毛利(元),毛利(分),退款(元),退款(分),退款订单数,营收净额(元),营收净额(分),口径标识,数据时点\n");
        long orders = 0, qty = 0, revenue = 0, cogs = 0, margin = 0, refunded = 0, refundOrders = 0, net = 0;
        for (SalesReportRowDto r : rows == null ? List.<SalesReportRowDto>of() : rows) {
            orders += r.orderCount();
            qty += r.qty();
            revenue += r.revenueCents();
            cogs += r.cogsCents();
            margin += r.marginCents();
            refunded += r.refundedCents();
            refundOrders += r.refundOrderCount();
            net += r.netRevenueCents();
            sb.append(csv(r.dimKey())).append(',')
                    .append(csvText(r.dimLabel())).append(',')
                    .append(r.orderCount()).append(',')
                    .append(r.qty());
            appendYuanCents(sb, r.revenueCents());
            appendYuanCents(sb, r.cogsCents());
            appendYuanCents(sb, r.marginCents());
            appendYuanCents(sb, r.refundedCents());
            sb.append(',').append(r.refundOrderCount());
            appendYuanCents(sb, r.netRevenueCents());
            sb.append(',').append(basis).append(',').append(asOf);
            sb.append('\n');
        }
        sb.append("合计,,").append(distinctOrderCount != null ? distinctOrderCount : orders)
                .append(',').append(qty);
        appendYuanCents(sb, revenue);
        appendYuanCents(sb, cogs);
        appendYuanCents(sb, margin);
        appendYuanCents(sb, refunded);
        sb.append(',').append(distinctRefundOrderCount != null ? distinctRefundOrderCount : refundOrders);
        appendYuanCents(sb, net);
        sb.append(',').append(basis).append(',').append(asOf);
        sb.append('\n');
        return sb.toString();
    }

    private static void appendYuanCents(StringBuilder sb, long cents) {
        sb.append(',').append(com.aicabinet.trade.service.support.ReconciliationCsv.yuan(cents))
                .append(',').append(cents);
    }

    private static String csv(String v) {
        // S3/审计 P1-7：统一走 CsvCells——补公式注入中和；引号包裹按需不再全量
        return com.aicabinet.trade.support.CsvCells.escape(v);
    }

    /** 自由文本列（维度名称：商户/柜机/品类名）：嵌入 PII 脱敏后再转义。 */
    private static String csvText(String v) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(v);
    }

    /** 手工登记/改号的手机号规范化：剥空格/连字符/+86 后须为 11 位完整号。 */
    private static String normalizePhoneVerifyPhone(String raw) {
        String phone = raw == null ? "" : raw.trim().replaceAll("[\\s-]", "")
                .replaceFirst("^\\+?86(?=1\\d{10}$)", "");
        if (!phone.matches("1\\d{10}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手机号须为 11 位完整手机号");
        }
        return phone;
    }

    private static String normalizePhoneVerifyChannel(String raw, String fallback) {
        String channel = raw == null || raw.isBlank() ? fallback : raw.trim().toUpperCase();
        if (channel == null || channel.isBlank() || channel.length() > 32) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "验证渠道不合法");
        }
        return channel;
    }

    private static Long normalizePhoneVerifyUserId(Long userId) {
        if (userId != null && userId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "用户ID须为正整数");
        }
        return userId;
    }

    private static String normalizePhoneVerifyMerchantId(String merchantId) {
        if (merchantId == null || merchantId.isBlank()) {
            return null;
        }
        String trimmed = merchantId.trim();
        if (trimmed.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户编号过长");
        }
        return trimmed;
    }

    @Transactional(readOnly = true)
    public PageResult<PhoneVerifyLogDto> listPhoneVerify(Long operatorId, String phone, String channel,
                                                         int page, int size) {
        return listPhoneVerify(operatorId, phone, channel, null, page, size);
    }

    public PageResult<PhoneVerifyLogDto> listPhoneVerify(Long operatorId, String phone, String channel,
                                                         String keyword, int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_PHONE_VERIFY_LIST, "ops:risk:list", PERM_OPS_USER_LIST);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        String safeChannel = channel == null || channel.isBlank() ? null : channel.trim().toUpperCase();
        var result = phoneVerifyLogMapper.search(phone, safeChannel, keyword, null, null, safePage, safeSize); 
        Map<String, String> merchantNames = merchantNamesForLogs(result.getRecords());
        List<PhoneVerifyLogDto> items = result.getRecords().stream()
                .map(l -> toPhoneVerifyDto(l, merchantNames))
                .toList();
        return new PageResult<>(items, safePage, safeSize, result.getTotal());
    }

    private Map<String, String> merchantNamesForLogs(List<PhoneVerifyLog> logs) {
        Set<String> ids = logs.stream()
                .map(PhoneVerifyLog::getMerchantId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return merchantMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
    }

    private PhoneVerifyLogDto toPhoneVerifyDto(PhoneVerifyLog log, Map<String, String> merchantNames) {
        String merchantId = log.getMerchantId();
        String merchantName = merchantId != null && !merchantId.isBlank()
                ? merchantNames.get(merchantId) : null;
        // 手机验证流水是审计面：列表/登记/编辑回包一律只回脱敏号，原文仅留在库内供精确检索，
        // 不得随 DTO 明文外露到管理端表格与 CSV 导出（前端展示层再过 phone-mask 兜底）。
        return new PhoneVerifyLogDto(log.getLogId(), log.getUserId(), PhoneMask.mask(log.getPhone()),
                log.getChannel(), merchantId, merchantName, log.getVerifiedAt());
    }

    @Transactional
    public PhoneVerifyLogDto recordPhoneVerify(Long operatorId, PhoneVerifyLogDto body) {
        // 批次 Q：写侧原本只按读码（list/user:list）上闸，真正的门只剩控制器注解
        permissionService.requirePermission(operatorId, PERM_OPS_PHONE_VERIFY_EDIT);
        if (body == null || body.phone() == null || body.phone().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手机号不能为空");
        }
        if (body.phone().contains("*")) {
            // 脱敏值不是手机号：登记时回传掩码会把流水写成不可检索的假号，直接拒绝。
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "手机号不能是脱敏值，请填写完整手机号");
        }
        PhoneVerifyLog log = new PhoneVerifyLog();
        log.setUserId(normalizePhoneVerifyUserId(body.userId()));
        log.setPhone(normalizePhoneVerifyPhone(body.phone()));
        // 默认渠道与前端/auditPhoneVerify 对齐 SMS（原 WECHAT 与页面默认不一致）
        log.setChannel(normalizePhoneVerifyChannel(body.channel(), "SMS"));
        log.setMerchantId(normalizePhoneVerifyMerchantId(body.merchantId()));
        log.setVerifiedAt(Instant.now());
        phoneVerifyLogMapper.insert(log);
        // S9 P2：验证记录可被改/删，新增必须留 admin 审计（不落手机号原文）
        auditService.appendLog(operatorId, "PHONE_VERIFY_CREATE", "PHONE_VERIFY",
                String.valueOf(log.getLogId()),
                "userId=" + log.getUserId() + " channel=" + log.getChannel()
                        + " merchant=" + log.getMerchantId());
        return toPhoneVerifyDto(log, merchantNamesForLogs(List.of(log)));
    }

    @Transactional
    public PhoneVerifyLogDto updatePhoneVerify(Long operatorId, Long logId, PhoneVerifyLogDto body) {
        permissionService.requirePermission(operatorId, PERM_OPS_PHONE_VERIFY_EDIT);
        // 审计在 doUpdate 内写（before 只有行锁内读到的现值才准，改挂 userId 必须留原挂靠）
        return runWithPhoneVerifyLogLock(logId, () -> doUpdatePhoneVerify(operatorId, logId, body));
    }

    private PhoneVerifyLogDto doUpdatePhoneVerify(Long operatorId, Long logId, PhoneVerifyLogDto body) {
        PhoneVerifyLog log = phoneVerifyLogMapper.findByIdForUpdate(logId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "验证记录不存在"));
        if (body == null || body.phone() == null || body.phone().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手机号不能为空");
        }
        String submittedPhone = body.phone().trim();
        if (submittedPhone.contains("*")) {
            // 列表只回脱敏号，编辑表单回传掩码是常态：与现值掩码一致 ⇒ 视为未改号，
            // 保留库内原文，绝不能把掩码写回去覆盖原值；不一致的掩码无法还原，拒绝。
            if (!submittedPhone.equals(PhoneMask.mask(log.getPhone()))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "手机号不能是脱敏值，如需更换请填写完整手机号");
            }
            submittedPhone = log.getPhone();
        } else {
            submittedPhone = normalizePhoneVerifyPhone(submittedPhone);
        }
        Long previousUserId = log.getUserId();
        String previousPhone = log.getPhone();
        String previousChannel = log.getChannel();
        String previousMerchantId = log.getMerchantId();
        log.setUserId(normalizePhoneVerifyUserId(body.userId()));
        log.setPhone(submittedPhone);
        log.setChannel(normalizePhoneVerifyChannel(body.channel(), log.getChannel()));
        log.setMerchantId(normalizePhoneVerifyMerchantId(body.merchantId()));
        phoneVerifyLogMapper.updateById(log);
        // R14-A2（MA-174 残余第 8 处）：显式清列——updateById 跳 null，编辑验证记录
        // 清空「商户编号/用户编号」后旧绑定永留（M01 家族）。行锁已在 findByIdForUpdate，无并发面。
        if (log.getMerchantId() == null || log.getUserId() == null) {
            phoneVerifyLogMapper.update(null, Wrappers.<PhoneVerifyLog>lambdaUpdate()
                    .eq(PhoneVerifyLog::getLogId, logId)
                    .set(log.getMerchantId() == null, PhoneVerifyLog::getMerchantId, null)
                    .set(log.getUserId() == null, PhoneVerifyLog::getUserId, null));
        }
        auditService.appendLog(operatorId, "PHONE_VERIFY_UPDATE", "PHONE_VERIFY",
                String.valueOf(logId),
                "userId=" + previousUserId + "->" + log.getUserId()
                        + " phone=" + PhoneMask.mask(previousPhone) + "->" + PhoneMask.mask(log.getPhone())
                        + " channel=" + previousChannel + "->" + log.getChannel()
                        + " merchant=" + previousMerchantId + "->" + log.getMerchantId());
        return toPhoneVerifyDto(log, merchantNamesForLogs(List.of(log)));
    }

    @Transactional
    public void deletePhoneVerify(Long operatorId, Long logId) {
        permissionService.requirePermission(operatorId, PERM_OPS_PHONE_VERIFY_DELETE);
        runWithPhoneVerifyLogLock(logId, () -> {
            doDeletePhoneVerify(logId);
            return null;
        });
        // S9 P2：删除验证记录必须留痕（事后可追责）
        auditService.appendLog(operatorId, "PHONE_VERIFY_DELETE", "PHONE_VERIFY",
                String.valueOf(logId), "deleted");
    }

    private void doDeletePhoneVerify(Long logId) {
        if (phoneVerifyLogMapper.findByIdForUpdate(logId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "验证记录不存在");
        }
        phoneVerifyLogMapper.deleteById(logId);
    }

    static String opsDeviceScopeLockKey(long userId) {
        return "ops:device-scope:" + userId;
    }

    static String phoneVerifyLogLockKey(long logId) {
        return "phone-verify:log:" + logId;
    }

    private <T> T runWithDeviceScopeLock(long userId, Supplier<T> action) {
        return runWithLock(opsDeviceScopeLockKey(userId), action);
    }

    private <T> T runWithMerchantLock(String merchantId, Supplier<T> action) {
        return runWithLock(MerchantService.merchantLockKey(merchantId), action);
    }

    private <T> T runWithPhoneVerifyLogLock(long logId, Supplier<T> action) {
        return runWithLock(phoneVerifyLogLockKey(logId), action);
    }

    private <T> T runWithLock(String lockKey, Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "配置处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    // ---- helpers ----

    private void ensureSyntheticOfflineEvents(Set<String> allowed) {
        Instant since = Instant.now().minusSeconds(3600);
        Long recent = deviceOpsEventMapper.selectCount(Wrappers.<DeviceOpsEvent>lambdaQuery()
                .ge(DeviceOpsEvent::getCreatedAt, since));
        if (recent != null && recent > 0) {
            return;
        }
        List<DeviceInfo> devices = allowed == null
                ? deviceInfoMapper.selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .orderByAsc(DeviceInfo::getDeviceId)
                .last(LIMIT_2000))
                : deviceInfoMapper.findByDeviceIdIn(allowed);
        for (DeviceInfo d : devices) {
            if (d.getOnlineStatus() != null && !"ONLINE".equalsIgnoreCase(d.getOnlineStatus())) {
                DeviceOpsEvent e = new DeviceOpsEvent();
                e.setDeviceId(d.getDeviceId());
                e.setEventType("OFFLINE");
                e.setSeverity("WARN");
                e.setTitle("设备离线");
                e.setDetail("在线状态：" + onlineStatusLabel(d.getOnlineStatus()));
                e.setCreatedAt(Instant.now());
                deviceOpsEventMapper.insert(e);
            }
            if (Boolean.TRUE.equals(d.getSaleForbidden()) || d.salesLockedEnabled()) {
                DeviceOpsEvent e = new DeviceOpsEvent();
                e.setDeviceId(d.getDeviceId());
                e.setEventType("FAULT");
                e.setSeverity("INFO");
                e.setTitle(d.salesLockedEnabled() ? "营业锁机" : "禁售");
                e.setDetail("策略锁生效中");
                e.setCreatedAt(Instant.now());
                deviceOpsEventMapper.insert(e);
            }
        }
    }

    private void ensureNoSalesEvents(Set<String> allowed) {
        Instant since = Instant.now().minusSeconds(86400L * 7);
        Instant hourAgo = Instant.now().minusSeconds(3600);
        Long recentNoSales = deviceOpsEventMapper.selectCount(Wrappers.<DeviceOpsEvent>lambdaQuery()
                .eq(DeviceOpsEvent::getEventType, "NO_SALES")
                .ge(DeviceOpsEvent::getCreatedAt, hourAgo));
        if (recentNoSales != null && recentNoSales > 0) {
            return;
        }
        List<DeviceInfo> devices = allowed == null
                ? deviceInfoMapper.selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .orderByAsc(DeviceInfo::getDeviceId)
                .last(LIMIT_2000))
                : deviceInfoMapper.findByDeviceIdIn(allowed);
        Set<String> sold = orderMapper.selectObjs(Wrappers.<CabinetOrder>query()
                        .select("DISTINCT device_id")
                        .ge("created_at", since))
                .stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .collect(Collectors.toSet());
        for (DeviceInfo d : devices) {
            if ("DEPLOYED".equalsIgnoreCase(DeviceAssetService.normalizeLifecycle(d.getLifecycleStatus()))
                    && !sold.contains(d.getDeviceId())) {
                DeviceOpsEvent e = new DeviceOpsEvent();
                e.setDeviceId(d.getDeviceId());
                e.setEventType("NO_SALES");
                e.setSeverity("WARN");
                e.setTitle("近7日无销售");
                e.setDetail("生命周期：已部署");
                e.setCreatedAt(Instant.now());
                deviceOpsEventMapper.insert(e);
            }
        }
    }

    private static String requireMaxLen(String value, int maxLen, String label) {
        if (value != null && value.length() > maxLen) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    label + "不能超过 " + maxLen + " 个字符");
        }
        return value;
    }

    private DevicePolicyDto toPolicy(DeviceInfo d) {
        return new DevicePolicyDto(
                d.getDeviceId(),
                d.salesLockedEnabled(),
                Boolean.TRUE.equals(d.getPriceLocked()),
                Boolean.TRUE.equals(d.getSkuEditForbidden()),
                Boolean.TRUE.equals(d.getSaleForbidden())
        );
    }

    private MerchantOpsConfigDto toOpsConfigDto(MerchantOpsConfig cfg) {
        return new MerchantOpsConfigDto(
                cfg.getMerchantId(),
                cfg.getStockingType(),
                cfg.getStockoutThresholdPct(),
                cfg.getTallyMode(),
                Boolean.TRUE.equals(cfg.getUseStockingList()),
                cfg.getReplenishInputType(),
                Boolean.TRUE.equals(cfg.getPhotoStocktake()),
                Boolean.TRUE.equals(cfg.getPhotoReplenish()),
                cfg.getMaxInflightOrders()
        );
    }

    private static MerchantOpsConfigDto defaultOpsConfig(String merchantId) {
        return new MerchantOpsConfigDto(merchantId, "CAPACITY", 50, "INDEPENDENT",
                true, "ADD_QTY", false, false, 0);
    }

    private static String onlineStatusLabel(String status) {
        if (status == null || status.isBlank()) {
            return "未知";
        }
        return switch (status.toUpperCase()) {
            case "ONLINE" -> "在线";
            case "OFFLINE" -> "离线";
            default -> status;
        };
    }

}
