package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SiteContractDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.UpsertSiteContractRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.SiteContract;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.SiteContractMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 点位场地合同：每个柜机一份合同，按到期时间自动标记 EXPIRING / EXPIRED。
 */
@Service
public class SiteContractService {

    private final SiteContractMapper contractRepository;
    private final DeviceInfoMapper deviceRepository;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    /** 数据范围 + 删除保护（setter 注入，存量构造器不变；Spring 必注入）。 */
    private MerchantScopeService merchantScopeService;
    private com.aicabinet.trade.mapper.SiteRentBillMapper rentBillMapper;
    private com.aicabinet.trade.mapper.SiteRentSplitRuleMapper rentSplitRuleMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantScopeService(MerchantScopeService merchantScopeService) {
        this.merchantScopeService = merchantScopeService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRentBillMapper(com.aicabinet.trade.mapper.SiteRentBillMapper rentBillMapper) {
        this.rentBillMapper = rentBillMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRentSplitRuleMapper(
            com.aicabinet.trade.mapper.SiteRentSplitRuleMapper rentSplitRuleMapper) {
        this.rentSplitRuleMapper = rentSplitRuleMapper;
    }

    private void requireDeviceScope(Long operatorId, String deviceId) {
        if (merchantScopeService != null) {
            merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        }
    }

    public SiteContractService(SiteContractMapper contractRepository,
                               DeviceInfoMapper deviceRepository,
                               PermissionService permissionService,
                               AdminAuditService auditService,
                               DistributedLockService distributedLockService) {
        this.contractRepository = contractRepository;
        this.deviceRepository = deviceRepository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
    }

    @Transactional(readOnly = true)
    public List<SiteContractDto> list(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:device:list");
        java.util.Set<String> allowed = merchantScopeService == null ? null
                : merchantScopeService.allowedDeviceIds(operatorId);
        List<SiteContract> contracts = contractRepository.findAllOrderByUpdatedDesc().stream()
                .filter(c -> allowed == null || allowed.contains(c.getDeviceId()))
                .toList();
        Map<String, String> deviceNames = deviceNamesFor(
                contracts.stream().map(SiteContract::getDeviceId).toList());
        return contracts.stream()
                .map(c -> toDto(c, deviceNames.getOrDefault(c.getDeviceId(), c.getDeviceId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<SiteContractDto> listPage(Long operatorId, int page, int size) {
        // 批次 Q：组织页（注解 ops:org:list）读站点合同此前被 device 域单码拦住
        permissionService.requireAnyPermission(operatorId, "ops:org:list", "ops:device:list");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        java.util.Set<String> allowed = merchantScopeService == null ? null
                : merchantScopeService.allowedDeviceIds(operatorId);
        Page<SiteContract> result = contractRepository.searchPageScoped(p, s, allowed);
        Map<String, String> deviceNames = deviceNamesFor(
                result.getRecords().stream().map(SiteContract::getDeviceId).toList());
        List<SiteContractDto> items = result.getRecords().stream()
                .map(c -> toDto(c, deviceNames.getOrDefault(c.getDeviceId(), c.getDeviceId())))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /**
     * 合同列表只需要「柜机名」这一列，却原来把整张 {@code device_info} 全表载入（R20 P2-16）——
     * 两处 list 各一次，一页 100 条合同却拉了全量设备。改成只取当页涉及的 deviceId。
     *
     * <p>返回 deviceId → 展示名；查不到（柜机已删/ID 写错）由调用方回落成 deviceId 本身，
     * 与旧行为一致（旧代码是 {@code getOrDefault(c.getDeviceId(), c.getDeviceId())}）。
     */
    private Map<String, String> deviceNamesFor(List<String> deviceIds) {
        Set<String> distinct = deviceIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        Map<String, String> names = new HashMap<>();
        if (distinct.isEmpty()) {
            return names;
        }
        for (DeviceInfo device : deviceRepository.findByDeviceIdIn(distinct)) {
            names.put(device.getDeviceId(),
                    device.getDeviceName() != null ? device.getDeviceName() : device.getDeviceId());
        }
        return names;
    }

    @Transactional
    public SiteContractDto upsert(Long operatorId, String deviceId, UpsertSiteContractRequest request) {
        // deviceId 大小写敏感（与 device_info 原样一致）；旧版 toUpperCase 会把小写 ID 转成不存在的柜机
        String id = deviceId.trim();
        return runWithContractLock(id, () -> doUpsert(operatorId, id, request));
    }

    private SiteContractDto doUpsert(Long operatorId, String id, UpsertSiteContractRequest request) {
        // MA-070 同族：原来 upsert 只认 ops:device:edit，而 delete(:119) 已是 any-permission
        // (org:edit, device:edit) ⇒ 「删比改松」的方向反常。按删除侧口径对齐。
        permissionService.requireAnyPermission(operatorId, "ops:org:edit", "ops:device:edit");
        requireDeviceScope(operatorId, id);
        DeviceInfo device = deviceRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在: " + id));
        if (request.monthlyFeeCents() < 0) {
            // 负月费旧版 Math.max(0,...) 静默变 0 元合同（假 0）；显式拒绝让运营改对
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "月费不能为负数");
        }
        if (request.startDate() != null && request.endDate() != null
                && request.endDate().isBefore(request.startDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "合同结束日期不能早于开始日期");
        }
        SiteContract contract = contractRepository.findByDeviceIdForUpdate(id).orElseGet(SiteContract::new);
        boolean created = contract.getContractId() == null;
        // 脱敏车道：列表 DTO 已后端脱敏，编辑表单回传掩码时保原值（同供应商口径），
        // 运营改号须填完整新值；空串仍表示清空。
        String landlordPhone = keepIfMasked(request.landlordPhone(), contract.getLandlordPhone());
        contract.setDeviceId(id);
        contract.setSiteName(request.siteName().trim());
        contract.setAddress(blankToNull(request.address()));
        contract.setLandlordName(blankToNull(request.landlordName()));
        contract.setLandlordPhone(landlordPhone);
        contract.setStartDate(request.startDate());
        contract.setEndDate(request.endDate());
        contract.setMonthlyFeeCents(request.monthlyFeeCents());
        contract.setStatus(statusFor(request.endDate()));
        contract.setRemark(blankToNull(request.remark()));
        contract.setUpdatedAt(Instant.now());
        if (created) {
            contract.setCreatedAt(Instant.now());
            contractRepository.insert(contract);
        } else {
            // MA-224（M01 清列家族）：MyBatis-Plus 全仓无 FieldStrategy，updateById 会跳过 null 列
            // ⇒ 运营把起租/到期清空时 DB 仍留旧日期，而 status 已按 null 重算成 ACTIVE，
            // 页面与状态分叉（未生效/已到期合同被当成有效，MA-273 的出账判据也跟着错）。
            // 可空列一律用 wrapper 显式 set（含 null），与 updateById 的「跳 null」互补。
            contractRepository.updateById(contract);
            contractRepository.update(null, Wrappers.<SiteContract>lambdaUpdate()
                    .eq(SiteContract::getContractId, contract.getContractId())
                    .set(SiteContract::getAddress, blankToNull(request.address()))
                    .set(SiteContract::getLandlordName, blankToNull(request.landlordName()))
                    .set(SiteContract::getLandlordPhone, landlordPhone)
                    .set(SiteContract::getStartDate, request.startDate())
                    .set(SiteContract::getEndDate, request.endDate())
                    .set(SiteContract::getRemark, blankToNull(request.remark())));
        }
        auditService.appendLog(operatorId, created ? "SITE_CONTRACT_CREATE" : "SITE_CONTRACT_UPDATE",
                "SITE_CONTRACT", String.valueOf(contract.getContractId()),
                "device=" + id + " site=" + contract.getSiteName());
        String deviceName = device.getDeviceName() != null ? device.getDeviceName() : id;
        return toDto(contract, deviceName);
    }

    @Transactional
    public void delete(Long operatorId, Long contractId) {
        permissionService.requireAnyPermission(operatorId, "ops:org:edit", "ops:device:edit");
        SiteContract probe = contractRepository.findById(contractId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "合同不存在"));
        // 与 upsert 同一把设备合同锁：旧版无锁，删除可与并发保存/出账交错出孤儿账单
        runWithContractLock(probe.getDeviceId(), () -> {
            SiteContract contract = contractRepository.findByIdForUpdate(contractId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "合同不存在"));
            requireDeviceScope(operatorId, contract.getDeviceId());
            if (rentBillMapper != null) {
                long bills = rentBillMapper.selectCount(
                        Wrappers.<com.aicabinet.trade.domain.SiteRentBill>lambdaQuery()
                                .eq(com.aicabinet.trade.domain.SiteRentBill::getContractId, contractId));
                if (bills > 0) {
                    // 已出账的合同是付款台账的锚点：删掉会让账单变孤儿、对账无源头
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "该合同已有租金账单（" + bills + " 条），不可删除；如需停用请改到期日");
                }
            }
            if (rentSplitRuleMapper != null) {
                rentSplitRuleMapper.deleteByContractId(contractId);
            }
            contractRepository.deleteById(contractId);
            auditService.appendLog(operatorId, "SITE_CONTRACT_DELETE", "SITE_CONTRACT",
                    String.valueOf(contractId), "device=" + contract.getDeviceId());
            return null;
        });
    }

    static String statusFor(LocalDate endDate) {
        if (endDate == null) {
            return "ACTIVE";
        }
        // 业务时区显式 Asia/Shanghai（裸 LocalDate.now() 随 JVM 时区漂移，临界日状态会错一天）
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        if (endDate.isBefore(today)) {
            return "EXPIRED";
        }
        if (!endDate.isAfter(today.plusDays(30))) {
            return "EXPIRING";
        }
        return "ACTIVE";
    }

    static String contractLockKey(String deviceId) {
        return "device:contract:" + deviceId;
    }

    private <T> T runWithContractLock(String deviceId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(contractLockKey(deviceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "场地合同处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(contractLockKey(deviceId));
        }
    }

    /** 入参含掩码星号且存量非空 ⇒ 视为「未修改」保原值；无存量时拒绝掩码落库。 */
    private static String keepIfMasked(String incoming, String existing) {
        String trimmed = incoming == null ? null : incoming.trim();
        if (trimmed != null && trimmed.contains("*")) {
            if (existing != null && !existing.isBlank()) {
                return existing;
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "脱敏值不能直接保存，请填写完整信息");
        }
        return trimmed == null || trimmed.isEmpty() ? null : trimmed;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private SiteContractDto toDto(SiteContract contract, String deviceName) {
        // 房东电话后端脱敏：列表/分页/保存回执同口径，只读角色不再拿到明文；
        // 编辑回传掩码由 keepIfMasked 保原值。
        return new SiteContractDto(
                contract.getContractId(),
                contract.getDeviceId(),
                deviceName,
                contract.getSiteName(),
                contract.getAddress(),
                contract.getLandlordName(),
                com.aicabinet.common.util.PhoneMask.mask(contract.getLandlordPhone()),
                contract.getStartDate(),
                contract.getEndDate(),
                contract.getMonthlyFeeCents(),
                // 状态按到期日实时重算：落库 status 只在保存时更新，合同到期后列表仍显 ACTIVE 是假状态
                statusFor(contract.getEndDate()),
                contract.getRemark(),
                contract.getUpdatedAt());
    }
}
