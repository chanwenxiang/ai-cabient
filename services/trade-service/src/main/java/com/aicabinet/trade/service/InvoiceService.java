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

/**
 * 发票申请服务（V604 受理语义）。
 *
 * <p>税控对接接口约定（未接入，留待排期；详见 docs/INVOICE_AND_PHONE_REBIND.md）：
 * 接入方实现 {@code issueToTaxChannel(InvoiceRequest) -> channelInvoiceNo/pdfUrl} 后，
 * 运营「开具」改为调用通道并落通道票号，通道/邮件交付回执驱动 ISSUED→DELIVERED；
 * 红冲同理以 RED_FLUSH_PENDING 为待办队列，通道红冲成功后另设终态。在此之前
 * ISSUED 仅表示开具已受理，禁止对用户宣称票面已交付。</p>
 */
@Service
public class InvoiceService {
    private static final String PERM_OPS_INVOICE_LIST = "ops:invoice:list";
    private static final String PERM_OPS_FINANCE_VIEW = "ops:finance:view";
    private static final String STATUS_PENDING = "PENDING";
    static final String STATUS_ISSUED = "ISSUED";
    static final String STATUS_DELIVERED = "DELIVERED";
    static final String STATUS_RED_FLUSH_PENDING = "RED_FLUSH_PENDING";
    /** V618（C11）：红冲完成终态；不再占订单开票名额，可按剩余金额重新申请。 */
    static final String STATUS_RED_FLUSHED = "RED_FLUSHED";
    /** 承诺交付时限：受理后 5 个工作日（Asia/Shanghai，周一至周五；法定节假日历未接入）。 */
    static final int PROMISE_WORKING_DAYS = 5;
    private static final java.time.ZoneId BIZ_ZONE = java.time.ZoneId.of("Asia/Shanghai");
    private static final java.util.regex.Pattern TAX_NO_RE =
            java.util.regex.Pattern.compile("^[0-9A-Z]{15,20}$");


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

    /** 驳回站内信（可选注入，不改既有构造器签名打挂测试桩）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notificationService;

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
        // V618（C11）：部分退款后 order.total_amount_cents 已是剩余应付
        // （SettlementPartialRefundService 按剩余行重算 total，refunded_cents 只是累计退款留痕），
        // 旧写法再减 refunded_cents 是双减（原价 5000 退 2000 后只开 1000）。
        // 可开票额 = 当前剩余应付；全额退款订单不在 INVOICEABLE 内且剩余为 0。
        int amount = invoiceableAmountCents(order);
        if (amount <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单金额为 0，无法开票");
        }
        if (invoiceRepository.findActiveByOrderIdForUpdate(orderId).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该订单已有开票申请");
        }
        String titleType = resolveTitleType(body);
        String taxNo = blankToNull(body.taxNo());
        if ("ENTERPRISE".equals(titleType)) {
            if (taxNo == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "企业抬头必须填写纳税人识别号（税号）");
            }
            if (!TAX_NO_RE.matcher(taxNo).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "税号应为 15-20 位数字或大写字母");
            }
        }
        // 掩码回传防覆盖：脱敏邮箱可能仍通过邮箱格式校验，禁止当原文存下
        if (body.email() != null && body.email().contains("*")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "邮箱含脱敏掩码，请填写完整邮箱");
        }
        InvoiceRequest row = new InvoiceRequest();
        row.setOrderId(orderId);
        row.setUserId(userId);
        row.setTitle(body.title().trim());
        row.setTitleType(titleType);
        row.setTaxNo(taxNo);
        row.setEmail(blankToNull(body.email()));
        row.setAmountCents(amount);
        row.setRefundedCentsSnapshot(Math.max(0, order.getRefundedCents()));
        row.setStatus(STATUS_PENDING);
        Instant now = Instant.now();
        row.setPromisedDeliverAt(promisedDeliverAt(now));
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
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
        // 脱敏车道：运营侧税号+邮箱后端脱敏（仅本人 listMine/申请回执保留全值）；
        // 此前只脱邮箱、税号原文下发，前端掩码只是遮显示，接口响应与前端关键词
        // 子串过滤都是可逐字枚举税号原文的 oracle（P1 开票 oracle）。
        return invoiceRepository.findByStatusOrderByCreatedAtDesc(status, 100).stream()
                .map(r -> toDto(r, true)).toList();
    }

    @Transactional(readOnly = true)
    public PageResult<InvoiceRequestDto> listForOpsPage(Long operatorId, String status, int page, int size) {
        return listForOpsPage(operatorId, status, null, page, size);
    }

    /** keyword：申请号/订单号/用户ID/抬头（税号/邮箱/手机号绝不参与，防 oracle）。 */
    @Transactional(readOnly = true)
    public PageResult<InvoiceRequestDto> listForOpsPage(Long operatorId, String status, String keyword,
                                                        int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_INVOICE_LIST, PERM_OPS_FINANCE_VIEW);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Page<InvoiceRequest> result = invoiceRepository.search(status, keyword, p, s); 
        return new PageResult<>(result.getRecords().stream().map(r -> toDto(r, true)).toList(),
                p, s, result.getTotal());
    }

    /**
     * 运营「受理开具」：PENDING→ISSUED 仅表示开具已受理，不生成税控票面 / PDF，也不发邮件；
     * 票面真正交付后走 {@link #deliver} 置 DELIVERED。税控通道接入点见类注释。
     */
    @Transactional
    public InvoiceRequestDto issue(Long operatorId, Long invoiceId) {
        return runWithInvoiceRequestLock(invoiceId, () -> {
            permissionService.requirePermission(operatorId, "ops:invoice:edit");
            InvoiceRequest row = invoiceRepository.findByIdForUpdate(invoiceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "开票申请不存在"));
            if (!STATUS_PENDING.equalsIgnoreCase(row.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已受理待开具申请可受理开具");
            }
            // V604+V618（C11）：受理后订单又退款时申请金额已失真，禁止按原金额开具；
            // 运营应驳回并请用户按剩余金额重新申请（已开具后退款走待红冲扫描）。
            // 判据双路：① 申请额 > 当前剩余应付 total（部分退已重算 total，不再减 refunded，
            //    旧式 total-refunded 是双减会误拦正常净额票）；② 累计退款超过受理快照
            //    （覆盖 total 未被某条退款路径重算的情形）。
            orderRepository.findById(row.getOrderId()).ifPresent(order -> {
                int refunded = Math.max(0, order.getRefundedCents());
                if (row.getAmountCents() > invoiceableAmountCents(order)
                        || refunded > Math.max(0, row.getRefundedCentsSnapshot())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "订单已退款，申请金额与未退金额不一致，请驳回后按未退金额重新申请");
                }
            });
            row.setStatus(STATUS_ISSUED);
            row.setIssuedAt(Instant.now());
            row.setUpdatedAt(Instant.now());
            invoiceRepository.updateById(row);
            // MA-092：开票是财务凭证动作，此前零留痕
            auditService.appendLog(operatorId, "INVOICE_ISSUE", "INVOICE_REQUEST",
                    String.valueOf(invoiceId), "order=" + row.getOrderId() + ",status=ISSUED");
            // 运营动作回执同样脱敏：否则点一次「受理开具」即可拿到税号/邮箱全值，绕过列表脱敏
            return toDto(row, true);
        });
    }

    /** 运营确认票面已交付（税控/邮件通道接入后由回执驱动同一状态迁移）。 */
    @Transactional
    public InvoiceRequestDto deliver(Long operatorId, Long invoiceId) {
        return runWithInvoiceRequestLock(invoiceId, () -> {
            permissionService.requirePermission(operatorId, "ops:invoice:edit");
            InvoiceRequest row = invoiceRepository.findByIdForUpdate(invoiceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "开票申请不存在"));
            if (!STATUS_ISSUED.equalsIgnoreCase(row.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅开具已受理申请可确认交付");
            }
            row.setStatus(STATUS_DELIVERED);
            row.setDeliveredAt(Instant.now());
            row.setUpdatedAt(Instant.now());
            invoiceRepository.updateById(row);
            auditService.appendLog(operatorId, "INVOICE_DELIVER", "INVOICE_REQUEST",
                    String.valueOf(invoiceId), "order=" + row.getOrderId() + ",status=DELIVERED");
            return toDto(row, true); // 运营回执脱敏，同 issue
        });
    }

    /**
     * V618（C11）：运营确认红冲完成（税控侧已红冲/作废原票）：RED_FLUSH_PENDING→RED_FLUSHED 终态。
     * 旧实现无此流转，待红冲行永久占住订单唯一开票名额（uk_invoice_order_active），
     * 剩余金额永远开不了票。终态后用户可重新申请，金额按当前剩余应付（invoiceableAmountCents）。
     */
    @Transactional
    public InvoiceRequestDto confirmRedFlush(Long operatorId, Long invoiceId) {
        return runWithInvoiceRequestLock(invoiceId, () -> {
            permissionService.requirePermission(operatorId, "ops:invoice:edit");
            InvoiceRequest row = invoiceRepository.findByIdForUpdate(invoiceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "开票申请不存在"));
            if (!STATUS_RED_FLUSH_PENDING.equalsIgnoreCase(row.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待红冲申请可确认红冲完成");
            }
            row.setStatus(STATUS_RED_FLUSHED);
            row.setRedFlushedAt(Instant.now());
            row.setUpdatedAt(Instant.now());
            invoiceRepository.updateById(row);
            auditService.appendLog(operatorId, "INVOICE_RED_FLUSH", "INVOICE_REQUEST",
                    String.valueOf(invoiceId), "order=" + row.getOrderId() + ",status=RED_FLUSHED");
            return toDto(row, true); // 运营回执脱敏，同 issue
        });
    }

    /** V618（C11）：可开票额 = 订单当前剩余应付（部分退已重算 total，禁止再减累计退款）。 */
    static int invoiceableAmountCents(CabinetOrder order) {
        return order == null ? 0 : Math.max(0, order.getTotalAmountCents());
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
            // reject_reason VARCHAR(256)：超长原因此前直达 DB 抛 value too long 变 500，
            // 且申请仍停 PENDING；入口先截断保驳回动作可完成（与审计 detail 同口径）。
            String rejectReason = reason == null || reason.isBlank() ? "不符合开票条件" : reason.trim();
            row.setRejectReason(rejectReason.length() > 256
                    ? rejectReason.substring(0, 256) : rejectReason);
            row.setUpdatedAt(Instant.now());
            invoiceRepository.updateById(row);
            auditService.appendLog(operatorId, "INVOICE_REJECT", "INVOICE_REQUEST",
                    String.valueOf(invoiceId),
                    "order=" + row.getOrderId() + ",reason=" + row.getRejectReason());
            notifyRejectedAfterCommit(row);
            return toDto(row, true); // 运营回执脱敏，同 issue
        });
    }

    /**
     * 发票驳回站内信（2026-12-30 残留闭环）：此前驳回只落状态+理由，消费者
     * 不进发票页就不知道被驳回。bizType=INVOICE、bizId=invoiceId，消息中心
     * 落发票页定位该条；幂等键按 invoiceId，重复驳回（状态守卫已挡）
     * 不重复落信。通知在驳回事务提交后发（notifyConsumerDirectInApp 是
     * REQUIRED，事务内吞异常会毒化 PostgreSQL 事务使驳回整单回滚）；
     * 通知失败不阻断驳回，发票页仍可见驳回理由。
     */
    private void notifyRejectedAfterCommit(InvoiceRequest row) {
        if (notificationService == null || row.getUserId() == null) {
            return;
        }
        Long notifyUserId = row.getUserId();
        Long invoiceId = row.getInvoiceId();
        String body = "您的开票申请（订单 " + row.getOrderId() + "）已被驳回："
                + row.getRejectReason() + "。可修改后重新申请。";
        Runnable notify = () -> {
            try {
                notificationService.notifyConsumerDirectInApp(notifyUserId,
                        "invoice_rejected", "开票申请已驳回", body, "INVOICE",
                        String.valueOf(invoiceId), "invoice-rejected:" + invoiceId);
            } catch (RuntimeException ignored) {
                // 通知失败不阻断驳回落库（发票页可见理由）
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    notify.run();
                                }
                            });
        } else {
            notify.run();
        }
    }

    /**
     * 批次2 消费者撤回开票申请：仅本人、仅 PENDING（未受理开具）可撤回；
     * 已受理/已交付须走红冲。撤回后订单开票名额释放（WITHDRAWN 不在 active 集合），可重新申请。
     */
    @Transactional
    public InvoiceRequestDto withdrawMine(Long userId, Long invoiceId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        return runWithInvoiceRequestLock(invoiceId, () -> {
            InvoiceRequest row = invoiceRepository.findByIdForUpdate(invoiceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "开票申请不存在"));
            if (!userId.equals(row.getUserId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权撤回他人的开票申请");
            }
            if ("WITHDRAWN".equalsIgnoreCase(row.getStatus())) {
                return toDto(row);
            }
            if (!STATUS_PENDING.equalsIgnoreCase(row.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仅待处理开票申请可撤回（当前 " + row.getStatus() + "），已开具请联系客服红冲");
            }
            row.setStatus("WITHDRAWN");
            row.setUpdatedAt(Instant.now());
            invoiceRepository.updateById(row);
            auditService.appendLog(userId, "INVOICE_WITHDRAW", "INVOICE_REQUEST",
                    String.valueOf(invoiceId), "order=" + row.getOrderId() + ",status=WITHDRAWN");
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
        // 掩码回传防覆盖：任一敏感字段含掩码星号即拒绝，禁止把脱敏值写回覆盖原文
        // （运营侧税档已脱敏下发，未来任何表单回填都不得把掩码当原文保存）。
        if (containsMask(body.taxNo()) || containsMask(body.bankAccount())
                || containsMask(body.phone())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "税号/银行账号/电话含脱敏掩码，请填写完整信息后再保存");
        }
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
        return toDto(r, false);
    }

    /** @param maskSensitive 运营侧（列表/动作回执）税号+邮箱一并脱敏；本人视图保留全值。 */
    private InvoiceRequestDto toDto(InvoiceRequest r, boolean maskSensitive) {
        return new InvoiceRequestDto(
                r.getInvoiceId(), r.getOrderId(), r.getUserId(), r.getTitle(),
                maskSensitive ? com.aicabinet.common.util.SensitiveMask.taxNo(r.getTaxNo())
                        : r.getTaxNo(),
                maskSensitive ? com.aicabinet.common.util.SensitiveMask.email(r.getEmail())
                        : r.getEmail(),
                r.getAmountCents(), r.getStatus(), r.getRejectReason(),
                r.getCreatedAt(), r.getIssuedAt(), r.getTitleType(), r.getPromisedDeliverAt(),
                PROMISE_WORKING_DAYS, r.getDeliveredAt(), statusLabel(r.getStatus()),
                r.getRedFlushRefundCents());
    }

    /** 对用户状态文案（受理语义）：ISSUED 不得宣称已拿到票。 */
    static String statusLabel(String status) {
        if (status == null) {
            return "";
        }
        return switch (status.toUpperCase()) {
            case STATUS_PENDING -> "已受理，待开具（承诺 " + PROMISE_WORKING_DAYS + " 个工作日内交付）";
            case STATUS_ISSUED -> "开具已受理，交付处理中（承诺 " + PROMISE_WORKING_DAYS + " 个工作日内交付）";
            case STATUS_DELIVERED -> "已交付";
            case STATUS_RED_FLUSH_PENDING -> "订单已退款，发票待红冲";
            case STATUS_RED_FLUSHED -> "已红冲，可按剩余金额重新申请开票";
            case "REJECTED" -> "已驳回";
            case "WITHDRAWN" -> "已撤回";
            default -> status;
        };
    }

    /** 老客户端不传 titleType 时按税号推断；显式 ENTERPRISE 无税号在 apply 处拒绝。 */
    static String resolveTitleType(CreateInvoiceRequest body) {
        String t = body.titleType() == null ? "" : body.titleType().trim().toUpperCase();
        if ("ENTERPRISE".equals(t) || "PERSONAL".equals(t)) {
            return t;
        }
        if (!t.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "抬头类型不正确");
        }
        return blankToNull(body.taxNo()) == null ? "PERSONAL" : "ENTERPRISE";
    }

    /** 受理后第 5 个工作日 23:59:59（Asia/Shanghai，周一至周五；节假日历未接入）。 */
    static Instant promisedDeliverAt(Instant acceptedAt) {
        java.time.LocalDate date = acceptedAt.atZone(BIZ_ZONE).toLocalDate();
        int remaining = PROMISE_WORKING_DAYS;
        while (remaining > 0) {
            date = date.plusDays(1);
            java.time.DayOfWeek dow = date.getDayOfWeek();
            if (dow != java.time.DayOfWeek.SATURDAY && dow != java.time.DayOfWeek.SUNDAY) {
                remaining--;
            }
        }
        return date.atTime(23, 59, 59).atZone(BIZ_ZONE).toInstant();
    }

    private static MerchantTaxProfileDto toTaxDto(MerchantTaxProfile p) {
        return toTaxDto(p, false);
    }

    /** @param maskSensitive 运营侧查看他人税档时脱敏税号/银行卡/电话（商户本人视图保留全值） */
    private static MerchantTaxProfileDto toTaxDto(MerchantTaxProfile p, boolean maskSensitive) {
        String bank = p.getBankAccount();
        String phone = p.getPhone();
        String taxNo = p.getTaxNo();
        if (maskSensitive) {
            bank = com.aicabinet.common.util.SensitiveMask.bankCard(bank);
            phone = com.aicabinet.common.util.PhoneMask.mask(phone);
            // 此前只脱银行卡/电话，运营凭任一订单号即可拿到商户税号全值
            taxNo = com.aicabinet.common.util.SensitiveMask.taxNo(taxNo);
        }
        return new MerchantTaxProfileDto(
                p.getMerchantId(), p.getCompanyName(), taxNo,
                p.getAddress(), p.getBankName(), bank, phone);
    }

    private static boolean containsMask(String s) {
        return s != null && s.contains("*");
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
