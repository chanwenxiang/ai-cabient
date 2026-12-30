package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OpsUserDeviceScope;
import com.aicabinet.trade.domain.OpsUserDeviceScopePref;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserDeviceScopeMapper;
import com.aicabinet.trade.mapper.OpsUserDeviceScopePrefMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.OpsUserRouteScopeMapper;
import com.aicabinet.trade.domain.OpsUserRouteScope;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 运营账号商户数据范围（DC-14，2026-10-19 拍板：<b>deny-by-default</b>）——
 * 旧口径「未绑定商户 = 全局」是 AU-087/088/089 的横切根因，已废除：
 * 全局 = admin 角色 <b>或</b> ops:admin 权限码（与 PermissionService 超管判据统一，
 * 2026-12-25 太严放宽：只认角色时持 ops:admin 的自定义角色界面报全局、数据却零范围）；
 * 未绑定的非全局账号 = <b>零范围</b>（任何商户数据不可见），
 * 需要数据视角就必须绑定商户（或由管理员授角色）。演示账号由 V395 显式绑定演示商户。
 */
@Service
public class MerchantScopeService {

    private final OpsUserMerchantMapper userMerchantRepository;
    private final OpsUserRoleMapper userRoleRepository;
    private final OpsRoleMapper roleRepository;
    private final DeviceInfoMapper deviceRepository;
    private final MerchantMapper merchantRepository;
    private final OpsUserDeviceScopeMapper deviceScopeMapper;
    private final OpsUserDeviceScopePrefMapper deviceScopePrefMapper;
    private final OpsUserRouteScopeMapper routeScopeMapper;
    private final CabinetMetrics cabinetMetrics;
    private final MerchantScopeService self;

    public MerchantScopeService(OpsUserMerchantMapper userMerchantRepository,
                                OpsUserRoleMapper userRoleRepository,
                                OpsRoleMapper roleRepository,
                                DeviceInfoMapper deviceRepository,
                                MerchantMapper merchantRepository,
                                OpsUserDeviceScopeMapper deviceScopeMapper,
                                OpsUserDeviceScopePrefMapper deviceScopePrefMapper,
                                OpsUserRouteScopeMapper routeScopeMapper,
                                CabinetMetrics cabinetMetrics,
                                @Lazy MerchantScopeService self) {
        this.userMerchantRepository = userMerchantRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.deviceRepository = deviceRepository;
        this.merchantRepository = merchantRepository;
        this.deviceScopeMapper = deviceScopeMapper;
        this.deviceScopePrefMapper = deviceScopePrefMapper;
        this.routeScopeMapper = routeScopeMapper;
        this.cabinetMetrics = cabinetMetrics;
        this.self = self;
    }

    /** ops:admin 权限码查询（setter 注入，存量构造器不变；未注入时仅认 admin 角色）。 */
    private OpsPermissionMapper permissionRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPermissionRepository(OpsPermissionMapper permissionRepository) {
        this.permissionRepository = permissionRepository;
    }

    @Transactional(readOnly = true)
    public boolean isGlobalScope(Long operatorId) {
        // DC-14：全局须显式授予。「未绑定 = 全局」旧口径已废除（AU-089 根因）——
        // 未绑定的非全局账号按 allowedMerchantIds 返回空集处理（零范围），不再隐式放行。
        // 2026-12-25 scope 统一：admin 角色 OR ops:admin 码，与 PermissionService 的
        // 超管通配判据同源；只认角色会让持 ops:admin 的账号界面显示全局、数据零范围。
        return hasAdminRole(operatorId) || hasOpsAdminPermission(operatorId);
    }

    private boolean hasOpsAdminPermission(Long operatorId) {
        if (operatorId == null || permissionRepository == null) {
            return false;
        }
        java.util.Set<String> codes = permissionRepository.findPermCodesByUserId(operatorId);
        return codes != null && codes.contains("ops:admin");
    }

    @Transactional(readOnly = true)
    public Set<String> allowedMerchantIds(Long operatorId) {
        if (self.isGlobalScope(operatorId)) {
            return merchantRepository.findAll().stream()
                    .map(Merchant::getMerchantId)
                    .collect(Collectors.toUnmodifiableSet());
        }
        Set<String> roots = userMerchantRepository.findByIdUserId(operatorId).stream()
                .map(m -> m.getId().getMerchantId())
                .collect(Collectors.toCollection(HashSet::new));
        return self.expandWithDescendants(roots);
    }

    /** 绑定商户 + 全部下级（parent_merchant_id 树） */
    @Transactional(readOnly = true)
    public Set<String> expandWithDescendants(Set<String> roots) {
        if (roots == null || roots.isEmpty()) {
            return Set.of();
        }
        Map<String, List<String>> children = new HashMap<>();
        for (Merchant m : merchantRepository.findAll()) {
            String parent = m.getParentMerchantId();
            if (parent == null || parent.isBlank()) {
                continue;
            }
            children.computeIfAbsent(parent.trim(), k -> new java.util.ArrayList<>()).add(m.getMerchantId());
        }
        Set<String> out = new HashSet<>(roots);
        Queue<String> q = new ArrayDeque<>(roots);
        while (!q.isEmpty()) {
            String id = q.poll();
            for (String child : children.getOrDefault(id, List.of())) {
                if (out.add(child)) {
                    q.add(child);
                }
            }
        }
        return out;
    }

    /** null = 全部设备；空集 = 无权限；非空 = 限定设备（商户范围 ∩ 货柜范围） */
    @Transactional(readOnly = true)
    public Set<String> allowedDeviceIds(Long operatorId) {
        if (self.isGlobalScope(operatorId)) {
            return self.intersectDeviceCabinetScope(operatorId, null);
        }
        Set<String> merchantIds = self.allowedMerchantIds(operatorId);
        if (merchantIds.isEmpty()) {
            return Set.of();
        }
        Set<String> byMerchant = deviceRepository.findByMerchantIdIn(merchantIds).stream()
                .map(DeviceInfo::getDeviceId)
                .collect(Collectors.toSet());
        return self.intersectDeviceCabinetScope(operatorId, byMerchant);
    }

    /**
     * 商户范围内的柜机集合（绑定商户 + 下级闭包名下全部柜机），**不叠加**货柜收窄
     * （DEVICE_IDS/ROUTE）与功能包裁剪。{@code null}=全局不限，空集=零商户范围。
     *
     * <p>用途：后台已明确指派给当前账号的待执行补货任务——指派本身是对该柜机的
     * 作业授权，不能被货柜收窄偏好/单商户未开包静默吞掉（2026-12-29 验收：
     * 后台 2 个待执行任务指派正确，商户小程序却显示暂无派发）。跨商户仍
     * fail-closed：柜机所属商户不在 allowedMerchantIds 内一律不可见。</p>
     */
    @Transactional(readOnly = true)
    public Set<String> merchantScopedDeviceIds(Long operatorId) {
        if (self.isGlobalScope(operatorId)) {
            return null;
        }
        Set<String> merchantIds = self.allowedMerchantIds(operatorId);
        if (merchantIds.isEmpty()) {
            return Set.of();
        }
        return deviceRepository.findByMerchantIdIn(merchantIds).stream()
                .map(DeviceInfo::getDeviceId)
                .collect(Collectors.toSet());
    }

    /** 柜机所属商户是否在当前账号商户范围内（不看货柜收窄/功能包，见上）。 */
    @Transactional(readOnly = true)
    public boolean isDeviceInMerchantScope(Long operatorId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return false;
        }
        if (self.isGlobalScope(operatorId)) {
            return true;
        }
        Set<String> scoped = self.merchantScopedDeviceIds(operatorId);
        return scoped == null || scoped.contains(deviceId.trim());
    }

    /**
     * 列表取数的**范围下推集合**：{@code null} = 不限（全局账号），空集 = 范围内没有柜机。
     *
     * <p>契约与 {@code ReplenishmentTaskMapper#findWorkbenchTasks} 一类「已下推」查询一致：
     * {@code null} 表示不加 {@code device_id IN (…)} 谓词，空集表示「一台都看不见」由调用方直接返回空页。
     * 之所以不物化「不限」为全表 ID 集合：那是几千个占位符，而且新柜机立刻落在集合外
     * （等于给新设备设了个隐形的不可见期）。
     *
     * <p>🔴 为什么要有这个统一入口（R23X C43/C44 的教训）：同一个「把范围塞进列表取数」的动作
     * 此前在补货路线 / 履约任务 / 到期下架 / 领货未上柜 / 理货台账 / 资费账单 / 租机账单 各写一遍，
     * 结果五个地方写成了「把 operatorId 收下再丢掉」。收在一处后，新列表只要调它，
     * 顺带把「请求里的单值 deviceId 必须先过范围」也一并做掉——越权 deviceId 直接 403，
     * 而不是静默返回空表（空表会让运营以为这柜机没数据）。
     */
    @Transactional(readOnly = true)
    public Collection<String> pushdownDeviceIds(Long operatorId, String requestedDeviceId) {
        if (requestedDeviceId != null && !requestedDeviceId.isBlank()) {
            String dev = requestedDeviceId.trim();
            self.requireDeviceAccess(operatorId, dev);
            return List.of(dev);
        }
        return self.allowedDeviceIds(operatorId);
    }

    /**
     * 货柜级数据范围：DEVICE_IDS（含历史 PARTIAL）与勾选柜求交；ROUTE 与路线编码求交；ALL 不额外限制。
     * admin 全局账号不受货柜范围限制。
     */
    @Transactional(readOnly = true)
    public Set<String> intersectDeviceCabinetScope(Long operatorId, Set<String> merchantScopedDevices) {
        // 与 isGlobalScope 同判据（admin 角色 OR ops:admin），全局账号不受货柜范围收窄
        if (self.isGlobalScope(operatorId)) {
            return merchantScopedDevices;
        }
        String mode = deviceScopePrefMapper.findById(operatorId)
                .map(OpsUserDeviceScopePref::getScopeMode)
                .orElse("ALL");
        if (mode == null || mode.isBlank() || "ALL".equalsIgnoreCase(mode)) {
            return merchantScopedDevices;
        }
        Set<String> picked;
        if ("ROUTE".equalsIgnoreCase(mode)) {
            Set<String> routes = routeScopeMapper.findByUserId(operatorId).stream()
                    .map(OpsUserRouteScope::getRouteCode)
                    .filter(r -> r != null && !r.isBlank())
                    .map(String::trim)
                    .collect(Collectors.toCollection(HashSet::new));
            if (routes.isEmpty()) {
                return Set.of();
            }
            List<DeviceInfo> candidates;
            if (merchantScopedDevices == null) {
                candidates = deviceRepository.findAll();
            } else if (merchantScopedDevices.isEmpty()) {
                candidates = List.of();
            } else {
                candidates = deviceRepository.findByDeviceIdIn(merchantScopedDevices);
            }
            picked = candidates.stream()
                    .filter(d -> d.getRouteCode() != null && routes.contains(d.getRouteCode().trim()))
                    .map(DeviceInfo::getDeviceId)
                    .collect(Collectors.toCollection(HashSet::new));
            return picked;
        }
        // DEVICE_IDS / PARTIAL
        picked = deviceScopeMapper.findByUserId(operatorId).stream()
                .map(OpsUserDeviceScope::getDeviceId)
                .collect(Collectors.toCollection(HashSet::new));
        if (merchantScopedDevices == null) {
            return picked;
        }
        picked.retainAll(merchantScopedDevices);
        return picked;
    }

    @Transactional(readOnly = true)
    public List<DeviceInfo> allowedDevices(Long operatorId) {
        Set<String> deviceIds = self.allowedDeviceIds(operatorId);
        if (deviceIds == null) {
            return deviceRepository.findAll();
        }
        if (deviceIds.isEmpty()) {
            return List.of();
        }
        return deviceRepository.findByDeviceIdIn(deviceIds);
    }

    /**
     * 可分配给该账号的「货柜范围」候选柜机（对话框清单与勾选校验的唯一真源）：
     * null = 显式 admin 角色，全部柜机可勾；非空 = 商户范围（绑定 + 下级闭包）名下柜机。
     * G2-12 ⑥L3/L4 实测：超出此集合的勾选此前不拦——与商户范围静默交集为 0（运营无感知），
     * 幽灵号则撞 DB 外键成 500；改为服务层先校验（CompetitiveGapService 调用）。
     */
    @Transactional(readOnly = true)
    public Set<String> assignableDeviceCandidates(Long operatorId) {
        if (self.isGlobalScope(operatorId)) {
            return null;
        }
        Set<String> merchantIds = self.allowedMerchantIds(operatorId);
        if (merchantIds.isEmpty()) {
            return Set.of();
        }
        return deviceRepository.findByMerchantIdIn(merchantIds).stream()
                .map(DeviceInfo::getDeviceId)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Transactional(readOnly = true)
    public void requireMerchantAccess(Long operatorId, String merchantId) {
        if (self.isGlobalScope(operatorId)) {
            return;
        }
        Set<String> allowed = self.allowedMerchantIds(operatorId);
        if (merchantId == null || !allowed.contains(merchantId)) {
            cabinetMetrics.recordMerchantScopeDenied("merchant");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
    }

    /**
     * 只回答「这台柜机是否在我数据范围内」，判据与 requireDeviceAccess 完全一致。
     * 给需要**业务化文案**的入口用（自主发起补货要指名柜机编号，见 CB-070）。
     */
    @Transactional(readOnly = true)
    public boolean canAccessDevice(Long operatorId, String deviceId) {
        if (self.isGlobalScope(operatorId)) {
            return true;
        }
        Set<String> allowedDevices = self.allowedDeviceIds(operatorId);
        if (allowedDevices == null) {
            return true;
        }
        if (deviceId != null && allowedDevices.contains(deviceId)) {
            return true;
        }
        cabinetMetrics.recordMerchantScopeDenied("device");
        return false;
    }

    @Transactional(readOnly = true)
    public void requireDeviceAccess(Long operatorId, String deviceId) {
        // 拒绝计数在 canAccessDevice 内，勿在此重复记
        if (!self.canAccessDevice(operatorId, deviceId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
    }

    /**
     * 仓库范围闸（2026-12-25 审查补齐）：判据与 OpsWarehouseAdminService.
     * pushdownWarehouseIds 同源——仓表无 merchant_id，经可见设备 home_warehouse_id
     * 反推仓集合；全局账号不限，零范围/范围外/空仓号一律 403 fail-closed。
     * 给仓库侧报损提交/审批/按单查看等此前只有权限闸、无数据范围的入口用。
     */
    @Transactional(readOnly = true)
    public void requireWarehouseAccess(Long operatorId, String warehouseId) {
        if (self.isGlobalScope(operatorId)) {
            return;
        }
        String wh = warehouseId == null ? "" : warehouseId.trim();
        boolean inScope = !wh.isEmpty() && self.allowedDevices(operatorId).stream()
                .map(DeviceInfo::getHomeWarehouseId)
                .anyMatch(w -> w != null && wh.equals(w.trim()));
        if (!inScope) {
            cabinetMetrics.recordMerchantScopeDenied("warehouse");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
    }

    /**
     * 商户自助仓访问判据（中危17）：调拨收货等商户面动作不能只按本人柜机
     * home_warehouse_id 推导——共享仓被多商户柜机共用时，各商户都能列单/
     * 收货/登记损耗。口径：仓已配置归属商户（V658 merchant_id）时只认该商户
     * 在本人范围内；未配置归属时须本人商户柜机独占该仓（仓内全部柜机均属
     * 本人商户范围且至少一台本人柜机），共享仓一律拒绝商户自助、走运营收货。
     */
    @Transactional(readOnly = true)
    public boolean canMerchantAccessWarehouse(Long userId, String warehouseId,
                                              String warehouseMerchantId) {
        String wh = warehouseId == null ? "" : warehouseId.trim();
        if (wh.isEmpty() || userId == null) {
            return false;
        }
        Set<String> allowedMerchants = self.allowedMerchantIds(userId);
        if (allowedMerchants == null || allowedMerchants.isEmpty()) {
            return false;
        }
        if (warehouseMerchantId != null && !warehouseMerchantId.isBlank()) {
            return allowedMerchants.contains(warehouseMerchantId.trim());
        }
        boolean hasOwnDevice = false;
        for (DeviceInfo device : deviceRepository.findAll()) {
            if (device.getHomeWarehouseId() == null
                    || !wh.equals(device.getHomeWarehouseId().trim())) {
                continue;
            }
            if (device.getMerchantId() == null
                    || !allowedMerchants.contains(device.getMerchantId().trim())) {
                return false;
            }
            hasOwnDevice = true;
        }
        return hasOwnDevice;
    }

    @Transactional(readOnly = true)
    public void requireMerchantWarehouseAccess(Long userId, String warehouseId,
                                               String warehouseMerchantId) {
        if (!self.canMerchantAccessWarehouse(userId, warehouseId, warehouseMerchantId)) {
            cabinetMetrics.recordMerchantScopeDenied("warehouse");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "该仓库不在你的商户范围内或为多商户共享仓，调拨收货请联系运营处理");
        }
    }

    /**
     * 设备存在性闸：requireDeviceAccess 对全局域直接放行、不查存在，定向投放填错
     * 柜机号会落成永不命中的计划且界面显示已定向。大小写敏感与 device_info 原样一致。
     */
    @Transactional(readOnly = true)
    public void requireDevicesExist(Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return;
        }
        Set<String> found = deviceRepository.findByDeviceIdIn(deviceIds).stream()
                .map(DeviceInfo::getDeviceId)
                .collect(Collectors.toSet());
        for (String deviceId : deviceIds) {
            if (!found.contains(deviceId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "设备不存在: " + deviceId);
            }
        }
    }

    @Transactional(readOnly = true)
    public void requireDeviceFilter(Long operatorId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        self.requireDeviceAccess(operatorId, deviceId.trim());
    }

    @Transactional(readOnly = true)
    public Collection<String> intersectDeviceFilter(Long operatorId, String requestedDeviceId) {
        Set<String> allowed = self.allowedDeviceIds(operatorId);
        if (requestedDeviceId != null && !requestedDeviceId.isBlank()) {
            String dev = requestedDeviceId.trim();
            self.requireDeviceAccess(operatorId, dev);
            return List.of(dev);
        }
        if (allowed == null) {
            return self.allowedDevices(operatorId).stream()
                    .map(DeviceInfo::getDeviceId)
                    .toList();
        }
        return allowed.isEmpty() ? Collections.emptyList() : allowed;
    }

    /**
     * CB-101：该账号是否配置了<b>收窄</b>的货柜范围（{@code scope_mode} 非 ALL）。
     *
     * <p>判据与 {@link #intersectDeviceCabinetScope} 同源：mode 为 null / 空 / ALL 时不收窄；
     * 其余（DEVICE_IDS / ROUTE / 历史 PARTIAL）才收窄。admin 账号会<b>整段跳过</b>货柜范围
     * （{@code hasAdminRole} 直接返回原集合）⇒ 给 admin 配收窄范围是无效脏数据，
     * 授 admin 之前也必须先把它清回「全部」。</p>
     */
    @Transactional(readOnly = true)
    public boolean hasNarrowingDeviceScope(Long operatorId) {
        String mode = deviceScopePrefMapper.findById(operatorId)
                .map(OpsUserDeviceScopePref::getScopeMode)
                .orElse("ALL");
        return mode != null && !mode.isBlank() && !"ALL".equalsIgnoreCase(mode);
    }

    private boolean hasAdminRole(Long operatorId) {
        return userRoleRepository.findByIdUserId(operatorId).stream()
                .anyMatch(ur -> roleRepository.findById(ur.getId().getRoleId())
                        .map(r -> "admin".equals(r.getRoleKey()))
                        .orElse(false));
    }
}
