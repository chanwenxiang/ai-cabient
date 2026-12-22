package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateInvoiceRequest;
import com.aicabinet.common.dto.InvoiceRequestDto;
import com.aicabinet.common.dto.MerchantTaxProfileDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.InvoiceRequest;
import com.aicabinet.trade.domain.MerchantTaxProfile;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.InvoiceRequestMapper;
import com.aicabinet.trade.mapper.MerchantTaxProfileMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;

@Service
public class InvoiceService {
    private static final String PERM_OPS_INVOICE_LIST = "ops:invoice:list";
    private static final String PERM_OPS_FINANCE_VIEW = "ops:finance:view";
    private static final String STATUS_PENDING = "PENDING";


    private static final Set<String> INVOICEABLE = Set.of("PAID", "COMPLETED", "PARTIAL_REFUNDED");

    private final InvoiceRequestMapper invoiceRepository;
    private final MerchantTaxProfileMapper taxProfileRepository;
    private final CabinetOrderMapper orderRepository;
    private final DeviceInfoMapper deviceRepository;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final DistributedLockService distributedLockService;
    private final com.aicabinet.trade.support.MerchantPortalGuard merchantPortalGuard;
    private final AdminAuditService auditService;

    public InvoiceService(InvoiceRequestMapper invoiceRepository,
                          MerchantTaxProfileMapper taxProfileRepository,
                          CabinetOrderMapper orderRepository,
                          DeviceInfoMapper deviceRepository,
                          PermissionService permissionService,
                          MerchantScopeService merchantScopeService,
                          DistributedLockService distributedLockService,
                          com.aicabinet.trade.support.MerchantPortalGuard merchantPortalGuard,
                          AdminAuditService auditService) {
        this.invoiceRepository = invoiceRepository;
        this.taxProfileRepository = taxProfileRepository;
        this.orderRepository = orderRepository;
        this.deviceRepository = deviceRepository;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.distributedLockService = distributedLockService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.auditService = auditService;
    }

    @Transactional
    public InvoiceRequestDto applyByConsumer(Long userId, String orderId, CreateInvoiceRequest body) {
        if (body == null || body.title() == null || body.title().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写发票抬头");
        }
        return runWithOrderInvoiceLock(orderId, () -> doApplyByConsumer(userId, orderId, body));
    }

    private InvoiceRequestDto doApplyByConsumer(Long userId, String orderId, CreateInvoiceRequest body) {
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在"));
        if (!userId.equals(order.getUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权开票该订单");
        }
        String st = order.getStatus() == null ? "" : order.getStatus().toUpperCase();
        if (!INVOICEABLE.contains(st)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前订单状态不可开票");
        }
        // M22(a): 部分退款订单只按未退部分开票（全额退款订单不在 INVOICEABLE 内）
        int amount = Math.max(0, order.getTotalAmountCents());
        if ("PARTIAL_REFUNDED".equals(st)) {
            amount = Math.max(0, amount - Math.max(0, order.getRefundedCents()));
        }
        if (amount <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单金额为 0，无法开票");
        }
        if (invoiceRepository.findActiveByOrderIdForUpdate(orderId).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该订单已有开票申请");
        }
        InvoiceRequest row = new InvoiceRequest();
        row.setOrderId(orderId);
        row.setUserId(userId);
        row.setTitle(body.title().trim());
        row.setTaxNo(blankToNull(body.taxNo()));
        row.setEmail(blankToNull(body.email()));
        row.setAmountCents(amount);
        row.setStatus(STATUS_PENDING);
        row.setCreatedAt(Instant.now());
        row.setUpdatedAt(Instant.now());
        invoiceRepository.insert(row);
        return toDto(row);
    }

    @Transactional(readOnly = true)
    public List<InvoiceRequestDto> listMine(Long userId) {
        return invoiceRepository.findByUserIdOrderByCreatedAtDesc(userId).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public List<InvoiceRequestDto> listForOps(Long operatorId, String status) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_INVOICE_LIST, PERM_OPS_FINANCE_VIEW);
        return invoiceRepository.findByStatusOrderByCreatedAtDesc(status, 100).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public PageResult<InvoiceRequestDto> listForOpsPage(Long operatorId, String status, int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_INVOICE_LIST, PERM_OPS_FINANCE_VIEW);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Page<InvoiceRequest> result = invoiceRepository.search(status, p, s);
        return new PageResult<>(result.getRecords().stream().map(this::toDto).toList(), p, s, result.getTotal());
    }

    /**
     * 运营「开具」：仅将申请状态 PENDING→ISSUED，不生成税控票面 / PDF，也不发邮件。
     * 真实开票需后续对接税控或邮件通道。
     */
    @Transactional
    public InvoiceRequestDto issue(Long operatorId, Long invoiceId) {
        return runWithInvoiceRequestLock(invoiceId, () -> {
            permissionService.requirePermission(operatorId, "ops:invoice:edit");
            InvoiceRequest row = invoiceRepository.findByIdForUpdate(invoiceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "开票申请不存在"));
            if (!STATUS_PENDING.equalsIgnoreCase(row.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待处理申请可开具");
            }
            row.setStatus("ISSUED");
            row.setIssuedAt(Instant.now());
            row.setUpdatedAt(Instant.now());
            invoiceRepository.updateById(row);
            // MA-092：开票是财务凭证动作，此前零留痕
            auditService.appendLog(operatorId, "INVOICE_ISSUE", "INVOICE_REQUEST",
                    String.valueOf(invoiceId), "order=" + row.getOrderId() + ",status=ISSUED");
            return toDto(row);
        });
    }

    @Transactional
    public InvoiceRequestDto reject(Long operatorId, Long invoiceId, String reason) {
        return runWithInvoiceRequestLock(invoiceId, () -> {
            permissionService.requirePermission(operatorId, "ops:invoice:edit");
            InvoiceRequest row = invoiceRepository.findByIdForUpdate(invoiceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "开票申请不存在"));
            if (!STATUS_PENDING.equalsIgnoreCase(row.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待处理申请可驳回");
            }
            row.setStatus("REJECTED");
            row.setRejectReason(reason == null || reason.isBlank() ? "不符合开票条件" : reason.trim());
            row.setUpdatedAt(Instant.now());
            invoiceRepository.updateById(row);
            auditService.appendLog(operatorId, "INVOICE_REJECT", "INVOICE_REQUEST",
                    String.valueOf(invoiceId),
                    "order=" + row.getOrderId() + ",reason=" + row.getRejectReason());
            return toDto(row);
        });
    }

    @Transactional(readOnly = true)
    public MerchantTaxProfileDto getTaxProfile(Long userId, String merchantId) {
        requireMerchantScope(userId, merchantId);
        MerchantTaxProfile p = taxProfileRepository.selectById(merchantId);
        if (p == null) {
            return new MerchantTaxProfileDto(merchantId, "", "", null, null, null, null);
        }
        return toTaxDto(p);
    }

    @Transactional
    public MerchantTaxProfileDto saveTaxProfile(Long userId, MerchantTaxProfileDto body) {
        if (body == null || body.merchantId() == null || body.merchantId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少商户编号");
        }
        String merchantId = body.merchantId().trim();
        return runWithTaxProfileLock(merchantId, () -> doSaveTaxProfile(userId, body, merchantId));
    }

    private MerchantTaxProfileDto doSaveTaxProfile(Long userId, MerchantTaxProfileDto body, String merchantId) {
        requireMerchantScope(userId, merchantId);
        MerchantTaxProfile p = taxProfileRepository.findByIdForUpdate(merchantId).orElse(null);
        boolean insert = p == null;
        if (insert) {
            p = new MerchantTaxProfile();
            p.setMerchantId(merchantId);
        }
        p.setCompanyName(body.companyName().trim());
        p.setTaxNo(body.taxNo().trim());
        p.setAddress(blankToNull(body.address()));
        p.setBankName(blankToNull(body.bankName()));
        p.setBankAccount(blankToNull(body.bankAccount()));
        p.setPhone(blankToNull(body.phone()));
        p.setUpdatedAt(Instant.now());
        if (insert) {
            taxProfileRepository.insert(p);
        } else {
            // M-7：updateById 默认跳过 null，用户清空地址/电话会被静默保留旧值；
            // 这里显式 set 全部字段（含 null），确保清空真实落库。
            taxProfileRepository.update(null, Wrappers.<MerchantTaxProfile>lambdaUpdate()
                    .eq(MerchantTaxProfile::getMerchantId, merchantId)
                    .set(MerchantTaxProfile::getCompanyName, p.getCompanyName())
                    .set(MerchantTaxProfile::getTaxNo, p.getTaxNo())
                    .set(MerchantTaxProfile::getAddress, p.getAddress())
                    .set(MerchantTaxProfile::getBankName, p.getBankName())
                    .set(MerchantTaxProfile::getBankAccount, p.getBankAccount())
                    .set(MerchantTaxProfile::getPhone, p.getPhone())
                    .set(MerchantTaxProfile::getUpdatedAt, p.getUpdatedAt()));
        }
        // MA-076：开票税务资料含**银行账号**（PII），此前零留痕。只记「谁改的 / 新建还是修改 /
        // 账号后四位 / 公司名」，不落完整账号与税号（审计表面向全员可读）。
        auditService.appendLog(userId, "MERCHANT_TAX_PROFILE_UPDATE", "MERCHANT_TAX_PROFILE", merchantId,
                (insert ? "新建" : "修改") + ",company=" + p.getCompanyName()
                        + ",bankAccount尾号=" + tail4(p.getBankAccount()));
        return toTaxDto(p);
    }

    /** 只取后四位，避免把 PII 写进审计。 */
    private static String tail4(String value) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        String v = value.trim();
        return v.length() <= 4 ? "****" : v.substring(v.length() - 4);
    }

    /**
     * AU-087：税资料读写走门户统一闸——旧实现「全局态短路」让未绑定账号可读写
     * 任意商户（BOLA）。requireAccess 拒绝全局/未绑定态，再要求 merchantId
     * 落在自身范围（绑定商户+下级），与门户其余 60+ 处守卫口径对齐。
     */
    private void requireMerchantScope(Long userId, String merchantId) {
        merchantPortalGuard.requireAccess(userId);
        if (!merchantScopeService.allowedMerchantIds(userId).contains(merchantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
    }

    /** 按订单设备反查商户税号资料（运营开票参考）。 */
    @Transactional(readOnly = true)
    public MerchantTaxProfileDto taxProfileForOrder(Long operatorId, String orderId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_INVOICE_LIST, PERM_OPS_FINANCE_VIEW);
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在"));
        DeviceInfo device = deviceRepository.findById(order.getDeviceId()).orElse(null);
        if (device == null || device.getMerchantId() == null) {
            return new MerchantTaxProfileDto(null, "", "", null, null, null, null);
        }
        MerchantTaxProfile p = taxProfileRepository.selectById(device.getMerchantId());
        return p == null
                ? new MerchantTaxProfileDto(device.getMerchantId(), "", "", null, null, null, null)
                : toTaxDto(p, true);
    }

    private InvoiceRequestDto toDto(InvoiceRequest r) {
        return new InvoiceRequestDto(
                r.getInvoiceId(), r.getOrderId(), r.getUserId(), r.getTitle(), r.getTaxNo(),
                r.getEmail(), r.getAmountCents(), r.getStatus(), r.getRejectReason(),
                r.getCreatedAt(), r.getIssuedAt());
    }

    private static MerchantTaxProfileDto toTaxDto(MerchantTaxProfile p) {
        return toTaxDto(p, false);
    }

    /** @param maskSensitive 运营侧查看他人税档时脱敏银行卡/电话 */
    private static MerchantTaxProfileDto toTaxDto(MerchantTaxProfile p, boolean maskSensitive) {
        String bank = p.getBankAccount();
        String phone = p.getPhone();
        if (maskSensitive) {
            bank = com.aicabinet.common.util.SensitiveMask.bankCard(bank);
            phone = com.aicabinet.common.util.PhoneMask.mask(phone);
        }
        return new MerchantTaxProfileDto(
                p.getMerchantId(), p.getCompanyName(), p.getTaxNo(),
                p.getAddress(), p.getBankName(), bank, phone);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static String orderInvoiceLockKey(String orderId) {
        return "invoice:order:" + orderId;
    }

    static String invoiceRequestLockKey(Long invoiceId) {
        return "invoice:request:" + invoiceId;
    }

    static String taxProfileLockKey(String merchantId) {
        return "merchant:tax:" + merchantId;
    }

    private <T> T runWithOrderInvoiceLock(String orderId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(orderInvoiceLockKey(orderId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "开票申请处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(orderInvoiceLockKey(orderId));
        }
    }

    private <T> T runWithInvoiceRequestLock(Long invoiceId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(invoiceRequestLockKey(invoiceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "开票申请处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(invoiceRequestLockKey(invoiceId));
        }
    }

    private <T> T runWithTaxProfileLock(String merchantId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(taxProfileLockKey(merchantId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "商户税号资料处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(taxProfileLockKey(merchantId));
        }
    }
}
