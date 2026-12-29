package com.aicabinet.trade.service;

import com.aicabinet.common.constants.RefundReasonCode;
import com.aicabinet.common.dto.BatchRefundRequest;
import com.aicabinet.common.dto.BatchRefundResultDto;
import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.common.dto.OrderRefundResultDto;
import com.aicabinet.trade.domain.BatchRefund;
import com.aicabinet.trade.domain.BatchRefundItem;
import com.aicabinet.trade.mapper.BatchRefundItemMapper;
import com.aicabinet.trade.mapper.BatchRefundMapper;
import com.aicabinet.trade.mapper.DriftMonitorMapper;
import com.aicabinet.trade.support.RefundResponsibility;
import com.aicabinet.trade.util.BizIds;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 运营批量退款通道（V611）：按柜 + 时段筛选已付订单，逐单复用单笔运营退款
 * {@link DisputeService#refundByOperator}（库存回滚口径、责任方戳记、渠道幂等
 * 全部与单笔一致，批量层不另写钱货逻辑、不绕过 responsibilityParty）。
 *
 * <p><b>门禁</b>：ops:order:refund 权限 + 设备范围 + 创建二次确认（confirm=true）
 * + 单批金额/单数上限（配置，超限拒绝拆批）；若已配置启用 BATCH_ORDER_REFUND
 * 审批流定义，则创建后进 PENDING_APPROVAL，审批通过前执行 409（复用既有审批流，
 * 未配置时以上述权限+确认+上限为门禁，不静默假装已审批）。</p>
 *
 * <p><b>幂等</b>：clientBatchId 唯一键防重复建批；执行以批次状态 CAS 防并发双跑；
 * 逐单 clientRefundId 由 batchId+orderId 确定性派生，失败单同批重试时单笔退款
 * 自身状态/渠道幂等防双退。执行不开外层事务（同单笔 P2-2 理由），逐单落明细，
 * 失败清单随批次返回。</p>
 */
@Service
public class BatchRefundService {

    private static final Logger log = LoggerFactory.getLogger(BatchRefundService.class);
    static final String APPROVAL_BIZ_TYPE = "BATCH_ORDER_REFUND";
    static final String PERMISSION = "ops:order:refund";

    private final DriftMonitorMapper driftMonitorMapper;
    private final BatchRefundMapper batchMapper;
    private final BatchRefundItemMapper itemMapper;
    private final DisputeService disputeService;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final long maxTotalCents;
    private final int maxOrders;

    @Autowired
    public BatchRefundService(DriftMonitorMapper driftMonitorMapper,
                              BatchRefundMapper batchMapper,
                              BatchRefundItemMapper itemMapper,
                              DisputeService disputeService,
                              PermissionService permissionService,
                              MerchantScopeService merchantScopeService,
                              ApprovalWorkflowService approvalWorkflowService,
                              @Value("${aicabinet.batch-refund.max-total-cents:500000}")
                              long maxTotalCents,
                              @Value("${aicabinet.batch-refund.max-orders:200}") int maxOrders) {
        this.driftMonitorMapper = driftMonitorMapper;
        this.batchMapper = batchMapper;
        this.itemMapper = itemMapper;
        this.disputeService = disputeService;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.maxTotalCents = Math.max(1, maxTotalCents);
        this.maxOrders = Math.max(1, Math.min(maxOrders, 1000));
    }

    /** 兼容单测构造：默认上限 500000 分 / 200 单。 */
    BatchRefundService(DriftMonitorMapper driftMonitorMapper, BatchRefundMapper batchMapper,
                       BatchRefundItemMapper itemMapper, DisputeService disputeService,
                       PermissionService permissionService,
                       MerchantScopeService merchantScopeService,
                       ApprovalWorkflowService approvalWorkflowService) {
        this(driftMonitorMapper, batchMapper, itemMapper, disputeService, permissionService,
                merchantScopeService, approvalWorkflowService, 500_000L, 200);
    }

    @Transactional(readOnly = true)
    public BatchRefundResultDto preview(Long operatorId, BatchRefundRequest request) {
        Validated validated = validate(operatorId, request, false);
        List<Candidate> candidates = candidates(validated);
        return toPreview(validated, candidates);
    }

    @Transactional
    public BatchRefundResultDto create(Long operatorId, BatchRefundRequest request) {
        // CONCURRENCY: clientBatchId 全局幂等键（唯一索引挡并发双写）+ 事务内幂等指纹复检；
        // 逐单退款另带 clientRefundId 幂等键透传单笔，重放不重复冲账。
        Validated validated = validate(operatorId, request, true);
        if (!Boolean.TRUE.equals(request.confirm())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "批量退款须二次确认（confirm=true），请先预览核对单数与总金额");
        }
        var existing = batchMapper.findByClientBatchId(validated.clientBatchId());
        if (existing.isPresent()) {
            BatchRefund hit = existing.get();
            // 接缝审查：clientBatchId 全局唯一，命中必须校验归属参数——此前同号
            // 不同柜/时段/责任方直接回放他人批次（跨柜信息泄露且本请求被静默吞）。
            // V661：reasonCode/责任方进幂等指纹，同键异参 409（成本归属/回库口径不得重放改写）。
            // 回库比对：带 reasonCode 时比映射后的有效结论（存量批次 reason_code=NULL
            // 且本次未传时比原始显式值，避免升级后同参重放存量批次被误拒）。
            boolean restoreMismatch = validated.reasonCode() != null
                    ? !java.util.Objects.equals(validated.restoreInventory(),
                            hit.getRestoreInventory())
                    : !java.util.Objects.equals(request.restoreInventory(),
                            hit.getRestoreInventory());
            if (!validated.deviceId().equals(hit.getDeviceId())
                    || !validated.from().equals(hit.getWindowFrom())
                    || !validated.to().equals(hit.getWindowTo())
                    || !validated.reason().equals(hit.getReason())
                    || !java.util.Objects.equals(validated.responsibilityParty(),
                            hit.getResponsibilityParty())
                    || !java.util.Objects.equals(validated.reasonCode(), hit.getReasonCode())
                    || restoreMismatch) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "clientBatchId 已被其它批量退款请求占用，请更换后重新提交");
            }
            merchantScopeService.requireDeviceAccess(operatorId, hit.getDeviceId());
            return toResult(hit);
        }
        List<Candidate> candidates = candidates(validated);
        if (candidates.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该柜该时段无可退的已付订单");
        }
        long totalCents = candidates.stream().mapToLong(Candidate::amountCents).sum();
        if (candidates.size() > maxOrders || totalCents > maxTotalCents) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "批量退款超上限：单数 " + candidates.size() + "/" + maxOrders
                            + "，总金额 " + totalCents + " 分/" + maxTotalCents
                            + " 分，请缩小时间窗拆批");
        }
        Instant now = Instant.now();
        BatchRefund batch = new BatchRefund();
        batch.setBatchId(BizIds.nextNumeric());
        batch.setClientBatchId(validated.clientBatchId());
        batch.setDeviceId(validated.deviceId());
        batch.setWindowFrom(validated.from());
        batch.setWindowTo(validated.to());
        batch.setReason(validated.reason());
        // 落有效回库结论（reasonCode 映射后）：DAMAGED/EXPIRED 等恒 false，
        // 批次记录/审计/结果与逐单实际执行口径一致，不留「记录回库、执行不回库」双口径。
        batch.setRestoreInventory(validated.restoreInventory());
        batch.setResponsibilityParty(validated.responsibilityParty());
        batch.setReasonCode(validated.reasonCode());
        boolean approvalRequired = approvalWorkflowService.isDefinitionEnabled(APPROVAL_BIZ_TYPE);
        batch.setStatus(approvalRequired ? "PENDING_APPROVAL" : "APPROVED");
        batch.setTotalOrders(candidates.size());
        batch.setTotalAmountCents(totalCents);
        batch.setOperatorId(operatorId);
        batch.setCreatedAt(now);
        batch.setUpdatedAt(now);
        batchMapper.insert(batch);
        for (Candidate candidate : candidates) {
            BatchRefundItem item = new BatchRefundItem();
            item.setBatchId(batch.getBatchId());
            item.setOrderId(candidate.orderId());
            item.setAmountCents(candidate.amountCents());
            item.setStatus("PENDING");
            item.setCreatedAt(now);
            item.setUpdatedAt(now);
            itemMapper.insert(item);
        }
        if (approvalRequired) {
            // 带整批金额（分）发起：节点分级/日累计防拆批/单人自批上限均按此判定，
            // 此前不传金额恒按最严节点且自批上限无从校验。
            approvalWorkflowService.startRequired(APPROVAL_BIZ_TYPE, batch.getBatchId(), operatorId,
                    "批量退款 " + batch.getBatchId() + " 柜 " + validated.deviceId()
                            + " 共 " + candidates.size() + " 单 " + totalCents + " 分"
                            + " 责任方 " + validated.responsibilityParty()
                            + " 原因代码 " + (validated.reasonCode() == null
                                    ? "未传" : validated.reasonCode())
                            + " 回库 " + validated.restoreInventory(),
                    totalCents);
        }
        return toResult(batch);
    }

    /** 执行（或重试失败单）。不开外层事务：逐单走单笔三段式，逐单落明细。 */
    public BatchRefundResultDto execute(Long operatorId, String batchId) {
        permissionService.requirePermission(operatorId, PERMISSION);
        BatchRefund batch = requireBatch(batchId);
        merchantScopeService.requireDeviceAccess(operatorId, batch.getDeviceId());
        if ("PENDING_APPROVAL".equals(batch.getStatus())) {
            if (!approvalWorkflowService.isInstanceApproved(APPROVAL_BIZ_TYPE, batch.getBatchId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "批量退款待审批通过后才能执行");
            }
            // H-01：审批通过必须先 CAS 落库再认领执行。只改内存状态时库里仍是
            // PENDING_APPROVAL，下方认领 CAS（APPROVED/PARTIAL_FAILED/FAILED）永不匹配，
            // 需审批的批次将永久 409。
            int approvedRows = batchMapper.update(null, Wrappers.<BatchRefund>lambdaUpdate()
                    .eq(BatchRefund::getBatchId, batch.getBatchId())
                    .eq(BatchRefund::getStatus, "PENDING_APPROVAL")
                    .set(BatchRefund::getStatus, "APPROVED")
                    .set(BatchRefund::getUpdatedAt, Instant.now()));
            if (approvedRows == 1) {
                batch.setStatus("APPROVED");
            } else {
                // 并发执行者可能已落 APPROVED 甚至认领 EXECUTING：重读后交认领 CAS 仲裁，
                // 仍停在 PENDING_APPROVAL 说明状态被并发改走，按冲突返回而非误执行。
                batch = requireBatch(batch.getBatchId());
                if ("PENDING_APPROVAL".equals(batch.getStatus())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "批量退款审批状态已变化，请刷新后重试");
                }
            }
        }
        if ("COMPLETED".equals(batch.getStatus())) {
            return toResult(batch);
        }
        // 接缝审查：EXECUTING 无租约回收时进程在逐单执行中途崩溃，批次永久
        // 卡死不可重试（已成功单靠 SUCCESS 明细跳过、单笔幂等防双退，重跑安全）。
        // 执行中逐单刷新 updatedAt 作心跳；超过租约未心跳的 EXECUTING 可被 CAS 接管。
        Instant staleBefore = Instant.now().minus(Duration.ofMinutes(10));
        int claimed = batchMapper.update(null, Wrappers.<BatchRefund>lambdaUpdate()
                .eq(BatchRefund::getBatchId, batch.getBatchId())
                .and(w -> w.in(BatchRefund::getStatus,
                                List.of("APPROVED", "PARTIAL_FAILED", "FAILED"))
                        .or(stale -> stale.eq(BatchRefund::getStatus, "EXECUTING")
                                .lt(BatchRefund::getUpdatedAt, staleBefore)))
                .set(BatchRefund::getStatus, "EXECUTING")
                .set(BatchRefund::getUpdatedAt, Instant.now()));
        if (claimed == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "批量退款当前状态不可执行或正在执行：" + batch.getStatus());
        }
        batch.setStatus("EXECUTING");
        for (BatchRefundItem item : itemMapper.findByBatchId(batch.getBatchId())) {
            if ("SUCCESS".equals(item.getStatus())) {
                continue;
            }
            executeItem(operatorId, batch, item);
            // 执行心跳：长批逐单刷新租约，防被误判僵死接管双跑
            batchMapper.update(null, Wrappers.<BatchRefund>lambdaUpdate()
                    .eq(BatchRefund::getBatchId, batch.getBatchId())
                    .eq(BatchRefund::getStatus, "EXECUTING")
                    .set(BatchRefund::getUpdatedAt, Instant.now()));
        }
        List<BatchRefundItem> items = itemMapper.findByBatchId(batch.getBatchId());
        long refunded = items.stream().mapToLong(BatchRefundItem::getRefundedCents).sum();
        int success = (int) items.stream().filter(i -> "SUCCESS".equals(i.getStatus())).count();
        int failure = items.size() - success;
        batch.setRefundedCents(refunded);
        batch.setSuccessCount(success);
        batch.setFailureCount(failure);
        batch.setStatus(failure == 0 ? "COMPLETED" : (success == 0 ? "FAILED" : "PARTIAL_FAILED"));
        batch.setExecutedAt(Instant.now());
        batch.setUpdatedAt(Instant.now());
        // 终态 CAS：仅仍 EXECUTING 才落终态，防僵死接管后旧执行者覆盖新结果
        int finished = batchMapper.update(null, Wrappers.<BatchRefund>lambdaUpdate()
                .eq(BatchRefund::getBatchId, batch.getBatchId())
                .eq(BatchRefund::getStatus, "EXECUTING")
                .set(BatchRefund::getStatus, batch.getStatus())
                .set(BatchRefund::getRefundedCents, batch.getRefundedCents())
                .set(BatchRefund::getSuccessCount, batch.getSuccessCount())
                .set(BatchRefund::getFailureCount, batch.getFailureCount())
                .set(BatchRefund::getExecutedAt, batch.getExecutedAt())
                .set(BatchRefund::getUpdatedAt, batch.getUpdatedAt()));
        if (finished == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "批量退款执行权已转移，请刷新后查看最新状态");
        }
        log.info("batch refund executed batch={} success={} failure={} refundedCents={}",
                batch.getBatchId(), success, failure, refunded);
        return toResult(batch, items);
    }

    @Transactional(readOnly = true)
    public BatchRefundResultDto get(Long operatorId, String batchId) {
        permissionService.requirePermission(operatorId, PERMISSION);
        BatchRefund batch = requireBatch(batchId);
        merchantScopeService.requireDeviceAccess(operatorId, batch.getDeviceId());
        return toResult(batch);
    }

    private void executeItem(Long operatorId, BatchRefund batch, BatchRefundItem item) {
        // CONCURRENCY: 逐单 clientRefundId 幂等键透传 disputeService.refundByOperator，
        // 单笔事务内按幂等键/订单状态条件 UPDATE 防重复退款；本方法仅落逐单结果行。
        try {
            // V661：reasonCode 逐单透传单笔——单笔 RefundInventoryPolicy 再判一次，
            // 破损/过期/变质/异物强制不回库（批次 restore_inventory 即使被手工改 true
            // 也压不过），责任方同批一致下发。
            OrderRefundResultDto result = disputeService.refundByOperator(operatorId, item.getOrderId(),
                    new OrderRefundRequest(batch.getReason(), null, batch.getRestoreInventory(),
                            null, clientRefundId(batch.getBatchId(), item.getOrderId()),
                            batch.getResponsibilityParty(), batch.getReasonCode()));
            item.setStatus("SUCCESS");
            item.setRefundedCents(result.refundedCents());
            item.setErrorMessage(null);
        } catch (RuntimeException e) {
            item.setStatus("FAILED");
            item.setErrorMessage(truncate(e.getMessage()));
            log.warn("batch refund item failed batch={} order={}: {}",
                    batch.getBatchId(), item.getOrderId(), e.toString());
        }
        item.setUpdatedAt(Instant.now());
        // updateById 忽略 null：成功清错误信息需显式 set null
        itemMapper.update(null, Wrappers.<BatchRefundItem>lambdaUpdate()
                .eq(BatchRefundItem::getItemId, item.getItemId())
                .set(BatchRefundItem::getStatus, item.getStatus())
                .set(BatchRefundItem::getRefundedCents, item.getRefundedCents())
                .set(BatchRefundItem::getErrorMessage, item.getErrorMessage())
                .set(BatchRefundItem::getUpdatedAt, item.getUpdatedAt()));
    }

    static String clientRefundId(String batchId, String orderId) {
        String raw = "batch-" + batchId + "-" + orderId;
        return raw.length() <= 128 ? raw : raw.substring(0, 128);
    }

    private record Candidate(String orderId, long amountCents) {}

    private record Validated(String deviceId, Instant from, Instant to, String reason,
                             Boolean restoreInventory, String responsibilityParty,
                             String clientBatchId, String reasonCode) {}

    private Validated validate(Long operatorId, BatchRefundRequest request, boolean forCreate) {
        permissionService.requirePermission(operatorId, PERMISSION);
        if (request == null || request.deviceId() == null || request.deviceId().isBlank()
                || request.fromInclusive() == null || request.toExclusive() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId 与时间窗必填");
        }
        // toDays() 截断会放行 31 天 23 小时，与前端 31*24h 上限分叉；按 Duration 精确比较
        if (!request.toExclusive().isAfter(request.fromInclusive())
                || Duration.between(request.fromInclusive(), request.toExclusive())
                        .compareTo(Duration.ofDays(31)) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "时间窗须为正且不超过 31 天");
        }
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.length() < 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写至少 4 字退款原因");
        }
        String clientBatchId = request.clientBatchId() == null ? "" : request.clientBatchId().trim();
        if (forCreate && !clientBatchId.matches("[A-Za-z0-9_-]{8,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "创建批量退款缺少有效 clientBatchId 幂等键，请刷新后重试");
        }
        merchantScopeService.requireDeviceAccess(operatorId, request.deviceId().trim());
        String reasonCode = normalizeReasonCode(request.reasonCode());
        // 有效回库结论与单笔运营退款同口径：reasonCode 映射胜出（破损/过期等强制
        // 不回库），无代码/OTHER 用显式参数，再无用运营默认不回库。
        boolean effectiveRestore = RefundInventoryPolicy.resolve(
                request.restoreInventory(), reasonCode, false);
        return new Validated(request.deviceId().trim(), request.fromInclusive(),
                request.toExclusive(), reason, effectiveRestore,
                RefundResponsibility.normalize(request.responsibilityParty()), clientBatchId,
                reasonCode);
    }

    /** 空值=null（存量兼容，不猜文案）；未知代码 400 fail-closed，文案与单笔策略一致。 */
    private static String normalizeReasonCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return RefundReasonCode.parse(raw)
                .map(RefundReasonCode::name)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "未知退款原因代码 reasonCode=" + raw.trim()
                                + "（可选 NOT_TAKEN/MISRECOGNITION/OVERCHARGE/KEPT_GOODS/"
                                + "DAMAGED/EXPIRED/SPOILED/FOREIGN_OBJECT/OTHER）"));
    }

    private List<Candidate> candidates(Validated validated) {
        List<Candidate> out = new ArrayList<>();
        // 多取 1 行判断是否超单数上限（预览展示 exceedsCap，创建直接拒绝）
        List<LinkedHashMap<String, Object>> rows = driftMonitorMapper.selectBatchRefundCandidates(
                validated.deviceId(), validated.from(), validated.to(), maxOrders + 1);
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                Object amount = row.get("amount_cents");
                Object orderId = row.get("order_id");
                // 脏行跳过：此前金额假 0、单号变字符串 null 入批，预览正常执行才逐单失败
                if (orderId == null || !(amount instanceof Number) || ((Number) amount).longValue() <= 0) {
                    continue;
                }
                out.add(new Candidate(String.valueOf(orderId), ((Number) amount).longValue()));
            }
        }
        return out;
    }

    private BatchRefundResultDto toPreview(Validated validated, List<Candidate> candidates) {
        long total = candidates.stream().mapToLong(Candidate::amountCents).sum();
        List<BatchRefundResultDto.Item> items = candidates.stream()
                .map(c -> new BatchRefundResultDto.Item(c.orderId(), c.amountCents(), 0, "PENDING", null))
                .toList();
        return new BatchRefundResultDto(null, "PREVIEW", validated.deviceId(), validated.from(),
                validated.to(), validated.reason(), validated.restoreInventory(),
                validated.responsibilityParty(), validated.reasonCode(),
                candidates.size(), total, 0, 0, 0,
                candidates.size() > maxOrders || total > maxTotalCents,
                maxTotalCents, maxOrders, items);
    }

    private BatchRefund requireBatch(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "batchId 必填");
        }
        return batchMapper.findById(batchId.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "批量退款批次不存在"));
    }

    private BatchRefundResultDto toResult(BatchRefund batch) {
        return toResult(batch, itemMapper.findByBatchId(batch.getBatchId()));
    }

    private BatchRefundResultDto toResult(BatchRefund batch, List<BatchRefundItem> items) {
        List<BatchRefundResultDto.Item> dtoItems = items.stream()
                .map(i -> new BatchRefundResultDto.Item(i.getOrderId(), i.getAmountCents(),
                        i.getRefundedCents(), i.getStatus(), i.getErrorMessage()))
                .toList();
        return new BatchRefundResultDto(batch.getBatchId(), batch.getStatus(), batch.getDeviceId(),
                batch.getWindowFrom(), batch.getWindowTo(), batch.getReason(),
                batch.getRestoreInventory(), batch.getResponsibilityParty(), batch.getReasonCode(),
                batch.getTotalOrders(), batch.getTotalAmountCents(), batch.getRefundedCents(),
                batch.getSuccessCount(), batch.getFailureCount(), false,
                maxTotalCents, maxOrders, dtoItems);
    }

    private static String truncate(String s) {
        if (s == null || s.isBlank()) {
            return "退款失败（无错误信息）";
        }
        return s.length() <= 500 ? s : s.substring(0, 500);
    }
}
