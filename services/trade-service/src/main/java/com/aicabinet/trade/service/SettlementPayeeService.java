package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SettlementPayeeAccountDto;
import com.aicabinet.common.dto.SettlementPayeeAccountUpsertRequest;
import com.aicabinet.common.dto.SettlementPayeeDto;
import com.aicabinet.common.dto.SettlementPayeeUpsertRequest;
import com.aicabinet.trade.domain.SettlementPayee;
import com.aicabinet.trade.domain.SettlementPayeeAccount;
import com.aicabinet.trade.mapper.SettlementPayeeAccountMapper;
import com.aicabinet.trade.mapper.SettlementPayeeMapper;
import com.aicabinet.trade.mapper.SiteContractMapper;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class SettlementPayeeService {
    private static final Set<String> PAYEE_TYPES = Set.of("COMPANY", "PERSONAL");
    private static final Set<String> CATEGORIES = Set.of("SUPPLIER", "SITE", "OPERATOR", "OTHER");
    private static final Set<String> CHANNELS = Set.of("ALIPAY", "BANK");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");

    private final SettlementPayeeMapper payeeMapper;
    private final SettlementPayeeAccountMapper accountMapper;
    private final SupplierMapper supplierMapper;
    private final SiteContractMapper siteContractMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final MerchantScopeService merchantScopeService;
    private final PayoutFieldCipher cipher;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;

    public SettlementPayeeService(SettlementPayeeMapper payeeMapper,
                                  SettlementPayeeAccountMapper accountMapper,
                                  SupplierMapper supplierMapper,
                                  SiteContractMapper siteContractMapper,
                                  DeviceInfoMapper deviceInfoMapper,
                                  MerchantScopeService merchantScopeService,
                                  PayoutFieldCipher cipher,
                                  PermissionService permissionService,
                                  AdminAuditService auditService) {
        this.payeeMapper = payeeMapper;
        this.accountMapper = accountMapper;
        this.supplierMapper = supplierMapper;
        this.siteContractMapper = siteContractMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.merchantScopeService = merchantScopeService;
        this.cipher = cipher;
        this.permissionService = permissionService;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<SettlementPayeeDto> list(Long operatorId, String category, String status, String keyword,
                                         String supplierId, Long siteContractId, String deviceId) {
        permissionService.requirePermission(operatorId, "ops:settlement:view");
        if (category != null && !category.isBlank()) requireOne(category, CATEGORIES, "category");
        if (status != null && !status.isBlank()) requireOne(status, STATUSES, "status");
        merchantScopeService.requireDeviceFilter(operatorId, deviceId);
        // 5-3：过滤/范围下推 SQL（选择器按主体取全量仍走此路，但不再全表拉回内存过滤）
        return toDtos(payeeMapper.searchFiltered(normalize(category), normalize(status), keyword,
                supplierId, siteContractId, deviceId,
                merchantScopeService.allowedDeviceIds(operatorId), false));
    }

    /**
     * 分页列表（wire page 0 起）：SQL 过滤/范围/分页后只为本页批量查账户。
     */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<SettlementPayeeDto> listPage(
            Long operatorId, String category, String status, String keyword,
            String supplierId, Long siteContractId, String deviceId, int page, int size) {
        return listPage(operatorId, category, status, keyword, supplierId, siteContractId,
                deviceId, page, size, null);
    }

    /**
     * 分页 + 排序（5-3）：sortDir 只认 asc，其余降序；过滤/范围/排序/分页
     * 全部下推 SQL（LIMIT + COUNT），跨页一致（此前前端 local 排序只排当前页、
     * 后端全量内存过滤 subList）。
     */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<SettlementPayeeDto> listPage(
            Long operatorId, String category, String status, String keyword,
            String supplierId, Long siteContractId, String deviceId, int page, int size,
            String sortDir) {
        permissionService.requirePermission(operatorId, "ops:settlement:view");
        if (category != null && !category.isBlank()) requireOne(category, CATEGORIES, "category");
        if (status != null && !status.isBlank()) requireOne(status, STATUSES, "status");
        merchantScopeService.requireDeviceFilter(operatorId, deviceId);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        // 5-3：过滤/范围/排序/分页下推 SQL（LIMIT + COUNT），不再全量内存过滤切片
        var result = payeeMapper.searchPage(normalize(category), normalize(status), keyword,
                supplierId, siteContractId, deviceId,
                merchantScopeService.allowedDeviceIds(operatorId),
                "asc".equalsIgnoreCase(sortDir == null ? "" : sortDir.trim()),
                safePage, safeSize);
        return new com.aicabinet.common.dto.PageResult<>(
                toDtos(result.getRecords()), safePage, safeSize, result.getTotal());
    }

    /** 批量组 DTO：账户一次 IN 查询分组，不再逐收款方查账户（N+1）。 */
    private List<SettlementPayeeDto> toDtos(List<SettlementPayee> payees) {
        if (payees.isEmpty()) {
            return List.of();
        }
        List<Long> ids = payees.stream().map(SettlementPayee::getPayeeId).toList();
        Map<Long, List<SettlementPayeeAccountDto>> accountsByPayee =
                accountMapper.findByPayeeIds(ids).stream()
                        .collect(java.util.stream.Collectors.groupingBy(
                                SettlementPayeeAccount::getPayeeId,
                                java.util.stream.Collectors.mapping(
                                        SettlementPayeeService::toAccountDto,
                                        java.util.stream.Collectors.toList())));
        return payees.stream().map(p -> new SettlementPayeeDto(
                p.getPayeeId(), p.getPayeeType(), p.getCategory(), p.getPayeeName(),
                p.getSupplierId(), p.getSiteContractId(), p.getDeviceId(),
                p.getContactName(), p.getContactPhone(), p.getStatus(), p.getRemark(),
                p.getCreatedAt(), p.getUpdatedAt(),
                accountsByPayee.getOrDefault(p.getPayeeId(), List.of()))).toList();
    }

    @Transactional
    public SettlementPayeeDto create(Long operatorId, SettlementPayeeUpsertRequest request) {
        permissionService.requirePermission(operatorId, "ops:settlement:edit");
        SettlementPayee payee = new SettlementPayee();
        apply(payee, request, operatorId);
        payee.setCreatedBy(operatorId);
        payee.setCreatedAt(Instant.now());
        payeeMapper.insert(payee);
        auditService.appendLog(operatorId, "SETTLEMENT_PAYEE_CREATE", "SETTLEMENT_PAYEE",
                String.valueOf(payee.getPayeeId()), "category=" + payee.getCategory());
        return toDto(payee);
    }

    @Transactional
    public SettlementPayeeDto update(Long operatorId, Long payeeId, SettlementPayeeUpsertRequest request) {
        // CONCURRENCY: 收款方行 FOR UPDATE 串行化绑定/状态变更，账户存在性检查与更新同事务。
        permissionService.requirePermission(operatorId, "ops:settlement:edit");
        SettlementPayee payee = payeeMapper.findByIdForUpdate(payeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款方不存在"));
        requirePayeeAccess(operatorId, payee);
        String previousStatus = payee.getStatus();
        String previousType = payee.getPayeeType();
        String previousCategory = payee.getCategory();
        String previousSupplierId = payee.getSupplierId();
        Long previousSiteContractId = payee.getSiteContractId();
        String previousDeviceId = payee.getDeviceId();
        String previousName = payee.getPayeeName();
        String previousContactName = payee.getContactName();
        String previousContactPhone = payee.getContactPhone();
        apply(payee, request, operatorId);
        if (request.status() == null || request.status().isBlank()) {
            payee.setStatus(previousStatus);
        }
        boolean bindingChanged = !java.util.Objects.equals(previousType, payee.getPayeeType())
                || !java.util.Objects.equals(previousCategory, payee.getCategory())
                || !java.util.Objects.equals(previousSupplierId, payee.getSupplierId())
                || !java.util.Objects.equals(previousSiteContractId, payee.getSiteContractId())
                || !java.util.Objects.equals(previousDeviceId, payee.getDeviceId());
        if (bindingChanged && !accountMapper.findByPayeeId(payeeId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已有收款账户时不能修改收款方类型或绑定主体");
        }
        payee.setUpdatedBy(operatorId);
        payee.setUpdatedAt(Instant.now());
        payeeMapper.updateById(payee);
        // updateById 跳 null：切换绑定主体/清空联系人备注必须显式清列，
        // 否则旧 supplier/site/device 绑定残留，付款主体校验读到双绑定脏数据。
        var clear = com.baomidou.mybatisplus.core.toolkit.Wrappers.<SettlementPayee>lambdaUpdate()
                .eq(SettlementPayee::getPayeeId, payeeId);
        boolean needClear = false;
        if (payee.getSupplierId() == null) { clear.set(SettlementPayee::getSupplierId, null); needClear = true; }
        if (payee.getSiteContractId() == null) {
            clear.set(SettlementPayee::getSiteContractId, null); needClear = true;
        }
        if (payee.getDeviceId() == null) { clear.set(SettlementPayee::getDeviceId, null); needClear = true; }
        if (payee.getContactName() == null) { clear.set(SettlementPayee::getContactName, null); needClear = true; }
        if (payee.getContactPhone() == null) {
            clear.set(SettlementPayee::getContactPhone, null); needClear = true;
        }
        if (payee.getRemark() == null) { clear.set(SettlementPayee::getRemark, null); needClear = true; }
        if (needClear) {
            payeeMapper.update(null, clear);
        }
        if ("DISABLED".equals(payee.getStatus()) && !"DISABLED".equals(previousStatus)) {
            accountMapper.selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<SettlementPayeeAccount>lambdaQuery()
                    .eq(SettlementPayeeAccount::getPayeeId, payeeId)
                    .eq(SettlementPayeeAccount::getStatus, "ACTIVE"))
                    .forEach(account -> {
                        account.setStatus("DISABLED");
                        account.setIsDefault(false);
                        account.setUpdatedBy(operatorId);
                        account.setUpdatedAt(Instant.now());
                        accountMapper.updateById(account);
                    });
        }
        auditService.appendLog(operatorId, "SETTLEMENT_PAYEE_UPDATE", "SETTLEMENT_PAYEE",
                String.valueOf(payeeId),
                "name=" + previousName + "->" + payee.getPayeeName()
                        + ",type=" + previousType + "->" + payee.getPayeeType()
                        + ",category=" + previousCategory + "->" + payee.getCategory()
                        + ",supplierId=" + previousSupplierId + "->" + payee.getSupplierId()
                        + ",siteContractId=" + previousSiteContractId + "->" + payee.getSiteContractId()
                        + ",deviceId=" + previousDeviceId + "->" + payee.getDeviceId()
                        + ",contactName=" + previousContactName + "->" + payee.getContactName()
                        + ",contactPhone=" + com.aicabinet.common.util.PhoneMask.mask(previousContactPhone)
                        + "->" + com.aicabinet.common.util.PhoneMask.mask(payee.getContactPhone())
                        + ",status=" + previousStatus + "->" + payee.getStatus());
        return toDto(payee);
    }

    @Transactional
    public SettlementPayeeAccountDto createAccount(Long operatorId,
                                                   SettlementPayeeAccountUpsertRequest request) {
        // CONCURRENCY: 收款方行 FOR UPDATE 串行化同收款方的新增账户与默认账户切换。
        permissionService.requirePermission(operatorId, "ops:settlement:edit");
        SettlementPayee payee = payeeMapper.findByIdForUpdate(request.payeeId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款方不存在"));
        requirePayeeAccess(operatorId, payee);
        if (!"ACTIVE".equals(payee.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方已停用，不能新增账户");
        }
        ValidatedAccount validated = validateAccount(request, payee.getPayeeType());
        SettlementPayeeAccount account = new SettlementPayeeAccount();
        account.setPayeeId(payee.getPayeeId());
        account.setChannel(validated.channel());
        account.setAccountType(validated.accountType());
        account.setAccountName(validated.accountName());
        account.setAccountNoCipher(cipher.encrypt(validated.accountNo()));
        account.setAccountNoMask(cipher.mask(validated.accountNo()));
        account.setBankName(optional(request.bankName(), "bankName", 128));
        account.setBankProvince(optional(request.bankProvince(), "bankProvince", 64));
        account.setBankCity(optional(request.bankCity(), "bankCity", 64));
        account.setBankBranch(optional(request.bankBranch(), "bankBranch", 128));
        account.setBankCode(optional(request.bankCode(), "bankCode", 32));
        account.setStatus("ACTIVE");
        account.setIsDefault(false);
        account.setCreatedBy(operatorId);
        account.setCreatedAt(Instant.now());
        account.setUpdatedAt(Instant.now());
        boolean first = accountMapper.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<SettlementPayeeAccount>lambdaQuery()
                .eq(SettlementPayeeAccount::getPayeeId, payee.getPayeeId())
                .eq(SettlementPayeeAccount::getStatus, "ACTIVE")) == 0;
        boolean makeDefault = Boolean.TRUE.equals(request.asDefault()) || first;
        accountMapper.insert(account);
        if (makeDefault) {
            accountMapper.clearDefault(payee.getPayeeId());
            account.setIsDefault(true);
            accountMapper.updateById(account);
        }
        auditService.appendLog(operatorId, "SETTLEMENT_PAYEE_ACCOUNT_CREATE", "SETTLEMENT_PAYEE_ACCOUNT",
                String.valueOf(account.getAccountId()), "payeeId=" + payee.getPayeeId()
                        + ",channel=" + account.getChannel() + ",mask=" + account.getAccountNoMask());
        return toAccountDto(account);
    }

    @Transactional
    public SettlementPayeeAccountDto setDefault(Long operatorId, Long payeeId, Long accountId) {
        // CONCURRENCY: 收款方与账户行均 FOR UPDATE，清默认/设默认与停用操作串行。
        permissionService.requirePermission(operatorId, "ops:settlement:edit");
        SettlementPayee payee = payeeMapper.findByIdForUpdate(payeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款方不存在"));
        requirePayeeAccess(operatorId, payee);
        SettlementPayeeAccount account = accountMapper.findByIdForUpdate(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款账户不存在"));
        // 批次1卡死修复：收款方已停用时即使存量账户仍 ACTIVE 也不许设默认，
        // 否则默认标记指向付不出去的主体，付款时才在 resolveForOffline 被拦（误报已配好）。
        if (!"ACTIVE".equals(payee.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方已停用，不能设默认账户");
        }
        if (!payee.getPayeeId().equals(account.getPayeeId()) || !"ACTIVE".equals(account.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账户不属于该收款方或已停用");
        }
        accountMapper.clearDefault(payeeId);
        account.setIsDefault(true);
        account.setUpdatedBy(operatorId);
        account.setUpdatedAt(Instant.now());
        accountMapper.updateById(account);
        auditService.appendLog(operatorId, "SETTLEMENT_PAYEE_ACCOUNT_DEFAULT", "SETTLEMENT_PAYEE_ACCOUNT",
                String.valueOf(accountId), "payeeId=" + payeeId);
        return toAccountDto(account);
    }

    @Transactional
    public void disableAccount(Long operatorId, Long payeeId, Long accountId) {
        // CONCURRENCY: 收款方与账户行 FOR UPDATE，停用与设默认/新增不能交错。
        permissionService.requirePermission(operatorId, "ops:settlement:edit");
        SettlementPayee payee = payeeMapper.findByIdForUpdate(payeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款方不存在"));
        requirePayeeAccess(operatorId, payee);
        SettlementPayeeAccount account = accountMapper.findByIdForUpdate(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款账户不存在"));
        if (!payeeId.equals(account.getPayeeId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账户不属于该收款方");
        }
        if ("DISABLED".equals(account.getStatus())) {
            // 存量脏数据：已停用却仍挂默认标记会误导列表/选择器，幂等调用顺手清掉。
            if (Boolean.TRUE.equals(account.getIsDefault())) {
                account.setIsDefault(false);
                account.setUpdatedBy(operatorId);
                account.setUpdatedAt(Instant.now());
                accountMapper.updateById(account);
                auditService.appendLog(operatorId, "SETTLEMENT_PAYEE_ACCOUNT_DISABLE",
                        "SETTLEMENT_PAYEE_ACCOUNT", String.valueOf(accountId),
                        "payeeId=" + payeeId + ",clearedStaleDefault=true");
            }
            return;
        }
        account.setStatus("DISABLED");
        account.setIsDefault(false);
        account.setUpdatedBy(operatorId);
        account.setUpdatedAt(Instant.now());
        accountMapper.updateById(account);
        auditService.appendLog(operatorId, "SETTLEMENT_PAYEE_ACCOUNT_DISABLE", "SETTLEMENT_PAYEE_ACCOUNT",
                String.valueOf(accountId), "payeeId=" + payeeId);
    }

    @Transactional(readOnly = true)
    public OfflinePayeeSnapshot resolveForOffline(Long payeeId, Long accountId,
                                                   String supplierId, Long siteContractId, String deviceId) {
        supplierId = trimToNull(supplierId);
        deviceId = trimToNull(deviceId);
        SettlementPayee payee = payeeMapper.findById(payeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款方不存在"));
        SettlementPayeeAccount account = accountMapper.findById(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款账户不存在"));
        if (!"ACTIVE".equals(payee.getStatus()) || !"ACTIVE".equals(account.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方或账户已停用");
        }
        if (!payee.getPayeeId().equals(account.getPayeeId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "收款账户不属于所选收款方");
        }
        if (!java.util.Objects.equals(payee.getPayeeType(), account.getAccountType())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方类型与账户类型不一致");
        }
        // 审计 §10#66：同一收款方可并存多张 ACTIVE 卡，付款时由操作人任选 ⇒ 可把钱打到
        // 已被替换的旧卡（旧卡仍是 ACTIVE，只是不再默认）。口径收口为：**付款只认默认账户**，
        // 换卡必须先 setDefault（留审计 SETTLEMENT_PAYEE_ACCOUNT_DEFAULT）再付款。
        if (!Boolean.TRUE.equals(account.getIsDefault())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "只能付到该收款方的默认账户，请先在「收款账户」设默认后再付款");
        }
        int subjects = (supplierId != null ? 1 : 0) + (siteContractId != null ? 1 : 0)
                + (deviceId != null ? 1 : 0);
        if (subjects != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "付款必须指定且只能指定一个账单主体");
        }
        if (supplierId != null) {
            if (!"SUPPLIER".equals(payee.getCategory()) || !supplierId.equals(payee.getSupplierId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方未绑定当前供应商");
            }
        } else if (siteContractId != null) {
            if (!"SITE".equals(payee.getCategory()) || !siteContractId.equals(payee.getSiteContractId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方未绑定当前场地合同");
            }
        } else if ("OPERATOR".equals(payee.getCategory())) {
            if (!deviceId.equals(payee.getDeviceId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方未绑定当前柜机");
            }
        } else if ("SITE".equals(payee.getCategory())) {
            com.aicabinet.trade.domain.SiteContract contract = siteContractMapper.findById(payee.getSiteContractId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "收款方绑定的场地合同不存在"));
            if (!deviceId.equals(contract.getDeviceId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方未绑定当前柜机");
            }
        } else {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "收款方类别不适用于当前账单");
        }
        return new OfflinePayeeSnapshot(payee.getPayeeId(), account.getAccountId(), payee.getPayeeName(),
                account.getAccountName(), account.getAccountNoMask(), account.getChannel());
    }

    private void apply(SettlementPayee payee, SettlementPayeeUpsertRequest request, Long operatorId) {
        payee.setPayeeType(requireOne(request.payeeType(), PAYEE_TYPES, "payeeType"));
        payee.setCategory(requireOne(request.category(), CATEGORIES, "category"));
        payee.setPayeeName(required(request.payeeName(), "payeeName", 128));
        payee.setSupplierId(trimToNull(request.supplierId()));
        payee.setSiteContractId(request.siteContractId());
        payee.setDeviceId(trimToNull(request.deviceId()));
        validateBinding(payee);
        requirePayeeAccess(operatorId, payee);
        payee.setContactName(optional(request.contactName(), "contactName", 64));
        payee.setContactPhone(optional(request.contactPhone(), "contactPhone", 32));
        payee.setStatus(request.status() == null || request.status().isBlank()
                ? "ACTIVE" : requireOne(request.status(), STATUSES, "status"));
        payee.setRemark(optional(request.remark(), "remark", 500));
        payee.setUpdatedBy(operatorId);
        payee.setUpdatedAt(Instant.now());
    }

    private void requirePayeeAccess(Long operatorId, SettlementPayee payee) {
        if ("OPERATOR".equals(payee.getCategory())) {
            merchantScopeService.requireDeviceAccess(operatorId, payee.getDeviceId());
            return;
        }
        if ("SITE".equals(payee.getCategory())) {
            com.aicabinet.trade.domain.SiteContract contract = siteContractMapper.findById(payee.getSiteContractId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "收款方绑定的场地合同不存在"));
            merchantScopeService.requireDeviceAccess(operatorId, contract.getDeviceId());
        }
    }

    private void validateBinding(SettlementPayee payee) {
        String category = payee.getCategory();
        if ("SUPPLIER".equals(category)) {
            if (payee.getSupplierId() == null || payee.getSiteContractId() != null || payee.getDeviceId() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "供应商收款方必须且只能绑定供应商");
            }
            if (supplierMapper.findById(payee.getSupplierId()).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定的供应商不存在");
            }
            return;
        }
        if ("SITE".equals(category)) {
            if (payee.getSiteContractId() == null || payee.getSupplierId() != null || payee.getDeviceId() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "点位收款方必须且只能绑定场地合同");
            }
            if (siteContractMapper.findById(payee.getSiteContractId()).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定的场地合同不存在");
            }
            return;
        }
        if ("OPERATOR".equals(category)) {
            if (payee.getDeviceId() == null || payee.getSupplierId() != null || payee.getSiteContractId() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "运营商收款方必须且只能绑定柜机");
            }
            if (deviceInfoMapper.findById(payee.getDeviceId()).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定的柜机不存在");
            }
            return;
        }
        if (payee.getSupplierId() != null || payee.getSiteContractId() != null || payee.getDeviceId() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "其他收款方不能绑定供应商、合同或柜机");
        }
    }

    private record ValidatedAccount(String channel, String accountType, String accountName, String accountNo) {}

    private static ValidatedAccount validateAccount(SettlementPayeeAccountUpsertRequest request, String payeeType) {
        String channel = requireOne(request.channel(), CHANNELS, "channel");
        String accountType = requireOne(request.accountType(), PAYEE_TYPES, "accountType");
        if (!payeeType.equals(accountType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "账户类型必须与收款方类型一致");
        }
        String accountName = required(request.accountName(), "accountName", 128);
        String accountNo = required(request.accountNo(), "accountNo", 128);
        if (accountNo.startsWith("DEMO-ENCRYPTED-PLACEHOLDER")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "演示占位账号不能用于真实收款方档案");
        }
        if ("BANK".equals(channel)) {
            if (!accountNo.matches("\\d{8,32}")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "银行卡号须为 8–32 位数字");
            }
            required(request.bankName(), "bankName", 128);
        }
        String bankCode = trimToNull(request.bankCode());
        if (bankCode != null && !bankCode.matches("\\d{12}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "联行号须为 12 位数字");
        }
        return new ValidatedAccount(channel, accountType, accountName, accountNo);
    }

    private SettlementPayeeDto toDto(SettlementPayee payee) {
        return new SettlementPayeeDto(payee.getPayeeId(), payee.getPayeeType(), payee.getCategory(),
                payee.getPayeeName(), payee.getSupplierId(), payee.getSiteContractId(), payee.getDeviceId(),
                payee.getContactName(), payee.getContactPhone(), payee.getStatus(),
                payee.getRemark(), payee.getCreatedAt(), payee.getUpdatedAt(),
                accountMapper.findByPayeeId(payee.getPayeeId()).stream().map(SettlementPayeeService::toAccountDto).toList());
    }

    private static SettlementPayeeAccountDto toAccountDto(SettlementPayeeAccount account) {
        return new SettlementPayeeAccountDto(account.getAccountId(), account.getPayeeId(), account.getChannel(),
                account.getAccountType(), account.getAccountName(), account.getAccountNoMask(),
                account.getBankName(), account.getBankProvince(), account.getBankCity(), account.getBankBranch(),
                account.getBankCode(), account.getIsDefault(), account.getStatus(),
                account.getCreatedAt(), account.getUpdatedAt());
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String requireOne(String raw, Set<String> allowed, String field) {
        String value = normalize(raw);
        if (value == null || !allowed.contains(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 取值非法");
        }
        return value;
    }

    private static String required(String raw, String field, int max) {
        String value = optional(raw, field, max);
        if (value == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 不能为空");
        }
        return value;
    }

    private static String optional(String raw, String field, int max) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.isEmpty()) return null;
        if (value.length() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 长度不能超过 " + max);
        }
        return value;
    }

    private static String trimToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }

    public record OfflinePayeeSnapshot(Long payeeId, Long payeeAccountId, String payeeName,
                                       String accountName, String accountNoMask, String channel) {}
}
