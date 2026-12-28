package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.domain.MerchantSettlementBillAdjustment;
import com.aicabinet.trade.domain.MerchantSettlementBillAdjustmentAudit;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.dto.SettlementBillAdjustmentDtos;
import com.aicabinet.trade.dto.SettlementBillAdjustmentDtos.CreateRequest;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.MerchantSettlementBillAdjustmentAuditMapper;
import com.aicabinet.trade.mapper.MerchantSettlementBillAdjustmentMapper;
import com.aicabinet.trade.mapper.MerchantSettlementBillMapper;
import com.aicabinet.trade.support.ScheduleZones;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

/**
 * MA-487：CONFIRMED 月结的独立调整单。原账单永不回写，调整业务字段不可变；
 * 复用审批工作流，只有实例 APPROVED 才把金额带入汇总。
 */
@Service
public class MerchantSettlementBillAdjustmentService {
    public static final String APPROVAL_BIZ_TYPE = "SETTLEMENT_BILL_ADJUSTMENT";
    private static final Logger log = LoggerFactory.getLogger(MerchantSettlementBillAdjustmentService.class);

    private final MerchantSettlementBillMapper billRepository;
    private final MerchantSettlementBillAdjustmentMapper adjustmentRepository;
    private final MerchantSettlementBillAdjustmentAuditMapper auditRepository;
    private final CabinetOrderMapper orderRepository;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final AdminAuditService adminAuditService;
    private final DistributedLockService distributedLockService;

    public MerchantSettlementBillAdjustmentService(MerchantSettlementBillMapper billRepository,
            MerchantSettlementBillAdjustmentMapper adjustmentRepository,
            MerchantSettlementBillAdjustmentAuditMapper auditRepository,
            CabinetOrderMapper orderRepository, PermissionService permissionService,
            MerchantScopeService merchantScopeService, ApprovalWorkflowService approvalWorkflowService,
            AdminAuditService adminAuditService, DistributedLockService distributedLockService) {
        this.billRepository = billRepository;
        this.adjustmentRepository = adjustmentRepository;
        this.auditRepository = auditRepository;
        this.orderRepository = orderRepository;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.adminAuditService = adminAuditService;
        this.distributedLockService = distributedLockService;
    }

    @Transactional
    public SettlementBillAdjustmentDtos.Item create(Long operatorId, CreateRequest request) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:review");
        return createInternal(operatorId, request);
    }

    /** 退款/补差链调用：无登录人，记系统操作；调用方事务与本调整单同生共死。 */
    @Transactional
    public SettlementBillAdjustmentDtos.Item recordOrderChange(String orderId, OrderRevenueSplit before,
                                                               long newGrossCents, long newPlatformCents,
                                                               long newMerchantCents, boolean fullRefund) {
        // 2026-12-02（二审）：金额与分账行当前值完全一致 = 本次无实质变更（典型形态：
        // 上游事务提交后重试）。直接跳过——否则 delta=0 会在幂等命中/校验处报 409/400，
        // 把退款或改单流程卡住。
        if (newGrossCents == before.getGrossCents() && newPlatformCents == before.getPlatformCents()
                && newMerchantCents == before.getMerchantCents()) {
            return null;
        }
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在"));
        if (order.getCreatedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单缺少创建时间，无法归属月结账期");
        }
        YearMonth period = YearMonth.from(order.getCreatedAt().atZone(ScheduleZones.ZONE));
        String billNo = MerchantSettlementBillService.buildBillNo(period, before.getMerchantId());
        // 与月结重建/确认共用账期锁，避免“读到未确认→并发确认→漏调整”。
        return withLock(MerchantSettlementBillService.settlementBillLockKey(period), 120, () -> {
            List<MerchantSettlementBill> bills = billRepository.selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<MerchantSettlementBill>lambdaQuery().eq(MerchantSettlementBill::getBillNo, billNo));
            if (bills.isEmpty() || !"CONFIRMED".equalsIgnoreCase(bills.get(0).getStatus())) {
                return null;
            }
            boolean full = fullRefund || newGrossCents == 0;
            // 2026-12-02（三审 P1 修正）：原键 = split + 调整后金额，订单净额回到历史值（争议改单
            // 先降后升再降）时键碰撞：同额静默吞、异额 409 卡流程。改为「split + 金额 + 该订单
            // 已有调整单序号」——不同事件序号递增不碰撞；同一事件的重试由上方「金额未变即跳过」
            // 与账期锁保证幂等。
            // 🔴 计数列必须是 source_id（= 本方法落库时传的 orderId，见下方 CreateRequest 第 4 参），
            // 并按 billNo + 只数系统生成的 REFUND/SUPPLEMENT，避免运营手工 MANUAL 单干扰序号。
            long seq = adjustmentRepository.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<MerchantSettlementBillAdjustment>lambdaQuery()
                    .eq(MerchantSettlementBillAdjustment::getBillNo, billNo)
                    .eq(MerchantSettlementBillAdjustment::getSourceId, orderId)
                    .in(MerchantSettlementBillAdjustment::getSourceType, "REFUND", "SUPPLEMENT"));
            String key = before.getSplitId() + (full ? ":full" : ":g" + newGrossCents) + ":" + seq;
            return createInternal(null, new CreateRequest(
                    billNo, key,
                    full ? "REFUND" : (newGrossCents < before.getGrossCents() ? "REFUND" : "SUPPLEMENT"), orderId,
                    newGrossCents - before.getGrossCents(), newPlatformCents - before.getPlatformCents(),
                    newMerchantCents - before.getMerchantCents(),
                    full ? "订单全额退款，冲正已确认月结" : "订单退款/补差，调整已确认月结",
                    "orderId=" + orderId + ";splitId=" + before.getSplitId()));
        });
    }

    private SettlementBillAdjustmentDtos.Item createInternal(Long operatorId, CreateRequest request) {
        if (request == null || request.billNo() == null || request.billNo().isBlank()
                || request.idempotencyKey() == null || request.idempotencyKey().isBlank()
                || request.sourceType() == null || request.sourceType().isBlank()
                || request.sourceId() == null || request.sourceId().isBlank()
                || request.reason() == null || request.reason().isBlank()
                || request.grossDeltaCents() == null || request.platformDeltaCents() == null
                || request.merchantDeltaCents() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整单必填字段不能为空");
        }
        String key = request.idempotencyKey().trim();
        if (key.length() > 160) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "幂等键过长");
        }
        // 锁覆盖到提交后，避免两个同键请求都读到空集；数据库唯一键是最终兜底。
        return withBillLock(request.billNo().trim(), () -> doCreate(operatorId, request, key));
    }

    private SettlementBillAdjustmentDtos.Item doCreate(Long operatorId, CreateRequest request, String key) {
        MerchantSettlementBill bill = requireConfirmedBill(request.billNo().trim());
        if (operatorId != null) {
            merchantScopeService.requireMerchantAccess(operatorId, bill.getMerchantId());
        }
        var replay = adjustmentRepository.findByMerchantAndKey(bill.getMerchantId(), key);
        if (replay.isPresent()) {
            MerchantSettlementBillAdjustment existing = replay.get();
            assertSameRequest(existing, request);
            return toItem(existing);
        }
        long gross = request.grossDeltaCents();
        long platform = request.platformDeltaCents();
        long merchant = request.merchantDeltaCents();
        boolean balanced;
        try {
            balanced = Math.addExact(platform, merchant) == gross;
        } catch (ArithmeticException overflow) {
            balanced = false;
        }
        // merchant=Long.MIN_VALUE 时 Math.abs 仍为负，审批金额会登记成负数，必须拒。
        if ((gross == 0 && platform == 0 && merchant == 0) || !balanced
                || merchant == Long.MIN_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "调整金额必须非零，且毛额调整=平台调整+商户调整（分）");
        }
        String sourceType = request.sourceType().trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("MANUAL", "REFUND", "SUPPLEMENT").contains(sourceType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sourceType 仅支持 MANUAL/REFUND/SUPPLEMENT");
        }
        MerchantSettlementBillAdjustment row = new MerchantSettlementBillAdjustment();
        row.setBillNo(bill.getBillNo());
        row.setMerchantId(bill.getMerchantId());
        row.setPeriodMonth(bill.getPeriodMonth());
        row.setAdjustmentNo("SBA-" + UUID.randomUUID().toString().replace("-", ""));
        row.setIdempotencyKey(key);
        row.setSourceType(sourceType);
        row.setSourceId(request.sourceId().trim());
        row.setGrossDeltaCents(gross);
        row.setPlatformDeltaCents(platform);
        row.setMerchantDeltaCents(merchant);
        row.setReason(request.reason().trim());
        row.setRequestedBy(operatorId);
        row.setRequestRemark(trim(request.remark()));
        row.setStatus("PENDING");
        row.setCreatedAt(Instant.now());
        adjustmentRepository.insert(row);
        appendAudit(row, "CREATE", operatorId, "创建调整单，待审批");
        // 定义缺失/停用/无处理人必须显式失败，不能留下永无审批入口的假待办。
        // 业务内部发起走 startBusinessRequired，不能调后台手动入口 startManual
        // （SETTLEMENT_BILL_ADJUSTMENT 属 SYSTEM_BIZ_TYPES，手动入口必 400）。
        approvalWorkflowService.startBusinessRequired(APPROVAL_BIZ_TYPE,
                String.valueOf(row.getAdjustmentId()),
                operatorId == null ? SystemConfigService.SYSTEM_OPERATOR_ID : operatorId,
                "月结调整 " + row.getAdjustmentNo() + " 商户=" + row.getMerchantId()
                        + " 调整=" + BigDecimal.valueOf(merchant, 2).toPlainString() + "元",
                // 商户调整额带符号登记（负数=扣减）：分级按绝对值，方向落
                // signed_amount_cents 供待办展示，不再靠标题解析还原符号。
                merchant);
        adminAuditService.appendLog(operatorId, "SETTLEMENT_BILL_ADJUSTMENT_CREATE",
                "MERCHANT_SETTLEMENT_BILL", bill.getBillNo(),
                "adjustmentId=" + row.getAdjustmentId() + ";merchantDeltaCents=" + merchant
                        + ";source=" + sourceType + ":" + row.getSourceId());
        log.info("settlement bill adjustment created bill={} adjustmentId={} merchantDeltaCents={}",
                bill.getBillNo(), row.getAdjustmentId(), merchant);
        return toItem(row);
    }

    @Transactional
    public SettlementBillAdjustmentDtos.Item review(Long operatorId, Long adjustmentId, String billNo,
                                                     boolean approve, String remark) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:review");
        MerchantSettlementBillAdjustment row = adjustmentRepository.findByIdForUpdate(adjustmentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "调整单不存在"));
        if (!Objects.equals(row.getBillNo(), billNo)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "调整单不属于该月结单");
        }
        merchantScopeService.requireMerchantAccess(operatorId, row.getMerchantId());
        if (!"PENDING".equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "调整单已终结，不能重复审批");
        }
        if (Objects.equals(row.getRequestedBy(), operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "申请人不能审批自己的调整单");
        }
        // 审批备注后端必填（前端必填只是体验闸，直调接口不得绕过留痕）：
        // 通过/驳回都要写清依据，进审批流 + 双审计。trim 同时卡 500 字上限。
        String reviewRemark = trim(remark);
        if (reviewRemark == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批备注不能为空");
        }
        String bizId = String.valueOf(row.getAdjustmentId());
        String before = approvalWorkflowService.instanceStatus(APPROVAL_BIZ_TYPE, bizId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "审批流未发起"));
        if (!"PENDING".equals(before)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "审批流已终结");
        }
        if (approve) {
            approvalWorkflowService.completeApproved(operatorId, APPROVAL_BIZ_TYPE, bizId, reviewRemark);
        } else {
            approvalWorkflowService.completeRejected(operatorId, APPROVAL_BIZ_TYPE, bizId, reviewRemark);
        }
        // 多节点流程中本节点通过不代表终审通过；只有实例终态才影响汇总。
        // 返回的 Item.status 仍是 PENDING 时前端必须提示「本节点通过、未终审」。
        String after = approvalWorkflowService.instanceStatus(APPROVAL_BIZ_TYPE, bizId).orElseThrow();
        if ("APPROVED".equals(after) || "REJECTED".equals(after)) {
            row.setStatus(after);
            row.setReviewedBy(operatorId);
            row.setReviewRemark(reviewRemark);
            row.setReviewedAt(Instant.now());
            adjustmentRepository.updateById(row);
        }
        appendAudit(row, approve ? "APPROVE_NODE" : "REJECT", operatorId,
                "审批结果=" + after + "；备注=" + reviewRemark);
        adminAuditService.appendLog(operatorId, "SETTLEMENT_BILL_ADJUSTMENT_REVIEW",
                "MERCHANT_SETTLEMENT_BILL", row.getBillNo(), "adjustmentId=" + row.getAdjustmentId()
                        + ";result=" + after + ";remark=" + reviewRemark);
        return toItem(adjustmentRepository.selectById(adjustmentId));
    }

    /**
     * 取消待审批调整单（作废）：仅 MANUAL 来源可取消——REFUND/SUPPLEMENT 是
     * 退款/补差的真实资金冲正，取消会让已确认月结与订单净额永久对不上，409。
     * 已通过/已驳回为终态 409；已取消重复调用幂等返回、不重复审计。
     * 同步撤回待审批实例，理由必填进双审计（调整单审计 + admin 审计）。
     */
    @Transactional
    public SettlementBillAdjustmentDtos.Item cancel(Long operatorId, Long adjustmentId, String billNo,
                                                     String reason) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:review");
        if (reason != null && reason.trim().length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "取消理由不能超过 500 字");
        }
        String cancelReason = trim(reason);
        if (cancelReason == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "取消理由不能为空");
        }
        MerchantSettlementBillAdjustment row = adjustmentRepository.findByIdForUpdate(adjustmentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "调整单不存在"));
        if (!Objects.equals(row.getBillNo(), billNo)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "调整单不属于该月结单");
        }
        merchantScopeService.requireMerchantAccess(operatorId, row.getMerchantId());
        if ("CANCELLED".equals(row.getStatus())) {
            return toItem(row);
        }
        if (!"PENDING".equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "调整单状态为 " + row.getStatus() + "（非待审批），不能取消");
        }
        if (!"MANUAL".equals(row.getSourceType())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "退款/补差自动生成的调整单不能取消（资金冲正须保留）；如金额有误请另建人工调整单");
        }
        approvalWorkflowService.cancelPending(operatorId, APPROVAL_BIZ_TYPE,
                String.valueOf(row.getAdjustmentId()), cancelReason);
        row.setStatus("CANCELLED");
        row.setReviewedBy(operatorId);
        row.setReviewRemark(cancelReason);
        row.setReviewedAt(Instant.now());
        adjustmentRepository.updateById(row);
        appendAudit(row, "CANCEL", operatorId, "取消待审批调整单；理由=" + cancelReason);
        adminAuditService.appendLog(operatorId, "SETTLEMENT_BILL_ADJUSTMENT_CANCEL",
                "MERCHANT_SETTLEMENT_BILL", row.getBillNo(), "adjustmentId=" + row.getAdjustmentId()
                        + ";merchantDeltaCents=" + row.getMerchantDeltaCents()
                        + ";reason=" + cancelReason);
        return toItem(adjustmentRepository.selectById(adjustmentId));
    }

    @Transactional(readOnly = true)
    public SettlementBillAdjustmentDtos.Summary summary(Long operatorId, String billNo) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:list");
        MerchantSettlementBill bill = requireConfirmedBill(billNo);
        merchantScopeService.requireMerchantAccess(operatorId, bill.getMerchantId());
        List<SettlementBillAdjustmentDtos.Item> items = adjustmentRepository.listByBill(bill.getBillNo())
                .stream().map(this::toItem).toList();
        long gross = 0;
        long platform = 0;
        long merchant = 0;
        long pending = 0;
        try {
            for (var item : items) {
                if ("APPROVED".equals(item.status())) {
                    gross = Math.addExact(gross, item.grossDeltaCents());
                    platform = Math.addExact(platform, item.platformDeltaCents());
                    merchant = Math.addExact(merchant, item.merchantDeltaCents());
                } else if ("PENDING".equals(item.status())) {
                    pending++;
                }
            }
            return new SettlementBillAdjustmentDtos.Summary(bill.getBillNo(), bill.getMerchantId(),
                    bill.getPeriodMonth(), bill.getStatus(), bill.getGrossCents(), bill.getPlatformCents(),
                    bill.getMerchantCents(), gross, platform, merchant,
                    Math.addExact(bill.getGrossCents(), gross),
                    Math.addExact(bill.getPlatformCents(), platform),
                    Math.addExact(bill.getMerchantCents(), merchant), pending, items);
        } catch (ArithmeticException overflow) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "调整金额汇总溢出，请核查已审批调整单");
        }
    }

    private MerchantSettlementBill requireConfirmedBill(String billNo) {
        MerchantSettlementBill bill = billRepository.selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<MerchantSettlementBill>lambdaQuery().eq(MerchantSettlementBill::getBillNo, billNo))
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "月结单不存在"));
        if (!"CONFIRMED".equalsIgnoreCase(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅 CONFIRMED 月结单可创建调整");
        }
        return bill;
    }

    /**
     * 调整单查询下拉的 CONFIRMED 月结单候选：billNo/merchantId 模糊，账期倒序限 20 条。
     * scope：非全局账号按 allowedMerchantIds 下推过滤后再截断（铁律 85：能下推就下推）。
     */
    public List<SettlementBillAdjustmentDtos.Candidate> candidates(Long operatorId, String keyword) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:list");
        var wrapper = com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getStatus, "CONFIRMED")
                .orderByDesc(MerchantSettlementBill::getPeriodMonth)
                .orderByAsc(MerchantSettlementBill::getMerchantId)
                .last("LIMIT 20");
        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty()) {
            // billNo 格式 SB+yyyyMM-商户号：like 覆盖月份/商户号输入习惯；去除 like 通配符防注入
            String safe = kw.replace("%", "").replace("_", "");
            if (!safe.isEmpty()) {
                wrapper.and(w -> w.like(MerchantSettlementBill::getBillNo, safe)
                        .or().eq(MerchantSettlementBill::getMerchantId, kw));
            } else {
                wrapper.eq(MerchantSettlementBill::getMerchantId, kw);
            }
        }
        if (!merchantScopeService.isGlobalScope(operatorId)) {
            Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
            if (allowed.isEmpty()) {
                return List.of();
            }
            wrapper.in(MerchantSettlementBill::getMerchantId, allowed);
        }
        return billRepository.selectList(wrapper).stream()
                .map(b -> new SettlementBillAdjustmentDtos.Candidate(b.getBillNo(), b.getMerchantId(),
                        b.getPeriodMonth(), b.getStatus(), b.getGrossCents(), b.getConfirmedAt()))
                .toList();
    }

    private void assertSameRequest(MerchantSettlementBillAdjustment row, CreateRequest request) {
        // 2026-12-27 月结错单修复：幂等键唯一域是 (merchant_id, idempotency_key)，
        // 不含账期。原校验不比 billNo/sourceType——同一商户同键换一张月结单
        // （错月份）重放时静默返回旧账期的调整单，目标账期永不落调整（串单）。
        // 回放必须与原请求同单、同来源，否则 409 让调用方换键重提。
        if (!Objects.equals(row.getBillNo(), request.billNo().trim())
                || !Objects.equals(row.getSourceType(),
                        request.sourceType().trim().toUpperCase(java.util.Locale.ROOT))
                || !Objects.equals(row.getSourceId(), request.sourceId().trim())
                || !Objects.equals(row.getGrossDeltaCents(), request.grossDeltaCents())
                || !Objects.equals(row.getPlatformDeltaCents(), request.platformDeltaCents())
                || !Objects.equals(row.getMerchantDeltaCents(), request.merchantDeltaCents())
                || !Objects.equals(row.getReason(), request.reason().trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同一幂等键的调整内容不一致");
        }
    }

    private SettlementBillAdjustmentDtos.Item toItem(MerchantSettlementBillAdjustment row) {
        return SettlementBillAdjustmentDtos.toItem(row, auditRepository.listByAdjustment(row.getAdjustmentId())
                .stream().map(SettlementBillAdjustmentDtos::toAudit).toList());
    }

    private void appendAudit(MerchantSettlementBillAdjustment row, String action, Long operatorId, String detail) {
        // CONCURRENCY: 调用方持调整单/账期锁；审计为 append-only，重复审批由调整单行锁与状态校验拦截。
        MerchantSettlementBillAdjustmentAudit audit = new MerchantSettlementBillAdjustmentAudit();
        audit.setAdjustmentId(row.getAdjustmentId());
        audit.setAction(action);
        audit.setOperatorId(operatorId);
        audit.setDetail(detail);
        audit.setCreatedAt(Instant.now());
        auditRepository.insert(audit);
    }

    private <T> T withBillLock(String billNo, java.util.function.Supplier<T> action) {
        return withLock("settlement-bill-adjustment:" + billNo, 30, action);
    }

    private <T> T withLock(String lockKey, long leaseSeconds, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, leaseSeconds, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "月结调整处理中，请稍后重试");
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) { distributedLockService.unlock(lockKey); }
            });
            return action.get();
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private static String trim(String value) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "备注不能超过 500 字");
        }
        return trimmed;
    }
}
