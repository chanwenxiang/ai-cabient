package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * 按行部分退款（从 {@link SettlementService} 拆出，降低上帝类体积）。
 * 行改/应付重算委托 {@link SettlementOrderSupport}；纯数学见 {@link SettlementPartialRefundMath}。
 */
@Service
public class SettlementPartialRefundService {

    private static final Logger log = LoggerFactory.getLogger(SettlementPartialRefundService.class);

    /**
     * B3：退款流水记录器（setter 注入，required=false）——兜底净增埋点用；测试不注入时 null-safe。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RefundFlowService refundFlowService;

    /** U-B2：服务商分账退款回退（setter 可选注入；开关关时 markRefundReturn 直接返回空）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProviderProfitSharingService providerProfitSharingService;

    /** 部分退款终态通知；正常落库与断点续跑共用同一幂等令牌。 */
    @org.springframework.beans.factory.annotation.Autowired
    private NotificationService notificationService;

    private final CabinetOrderMapper orderRepository;
    private final OrderPaymentService orderPaymentService;
    private final InventoryService inventoryService;
    private final RevenueSplitService revenueSplitService;
    private final CouponService couponService;
    private final SettlementOrderSupport orderSupport;
    /** N-002：部分退按比例摊缩减券抵扣后同步平台券成本台账。 */
    private final PlatformCouponCostLedgerService platformCouponCostLedgerService;
    private final SettlementPartialRefundService self;

    public SettlementPartialRefundService(CabinetOrderMapper orderRepository,
                                          OrderPaymentService orderPaymentService,
                                          InventoryService inventoryService,
                                          RevenueSplitService revenueSplitService,
                                          CouponService couponService,
                                          SettlementOrderSupport orderSupport,
                                          PlatformCouponCostLedgerService platformCouponCostLedgerService,
                                          @Lazy SettlementPartialRefundService self) {
        this.orderRepository = orderRepository;
        this.orderPaymentService = orderPaymentService;
        this.inventoryService = inventoryService;
        this.revenueSplitService = revenueSplitService;
        this.couponService = couponService;
        this.orderSupport = orderSupport;
        this.platformCouponCostLedgerService = platformCouponCostLedgerService;
        this.self = self;
    }

    /**
     * 按行部分退款（竞品口径）：指定 SKU/数量退款；行级或默认决定是否回库。
     * 退完全部行 → {@code REFUNDED}；否则 → {@code PARTIAL_REFUNDED}。
     * C04 顺序：纯读计算退款计划 → 渠道退款（幂等 idemKey=订单+金额+行集指纹，AU-175）
     * → prepare+finalize 落库。渠道失败时本地零改动；渠道成功但落库失败时，重试用相同
     * 金额/行集命中同一幂等键，安全重试。
     * <p>AU-174（2026-10-18 真库对账）：{@code priorRefunded} 必须在调支付层 {@code refundOrder}
     * <b>之前</b>捕获——refundOrder 正常路径会把本次退款累加进 {@code refundedCents} 并落库，
     * 若在之后读（旧实现 prepare 内重载读取），finalize 会以「已含本次」的值再累加一次 ⇒
     * 双倍记账（1000 分订单退 400 账面 800）。调用方持订单支付分布式锁，读值稳定。
     */
    public PartialRefundResult partialRefund(CabinetOrder order,
                                             List<OrderRefundRequest.PartialRefundLine> refundLines,
                                             boolean defaultRestore,
                                             String reason) {
        return partialRefund(order, refundLines, defaultRestore, reason, null);
    }

    public PartialRefundResult partialRefund(CabinetOrder order,
                                             List<OrderRefundRequest.PartialRefundLine> refundLines,
                                             boolean defaultRestore,
                                             String reason,
                                             String clientRefundId) {
        return partialRefund(order, refundLines, defaultRestore, reason, clientRefundId, null, null);
    }

    /**
     * 带成本归属指纹的部分退款：responsibilityParty/reasonCode 不进幂等键（改键会孤儿化
     * 在途上下文），改走「首次落库上下文 + 重放异参校验」——同键重放改责任方/reasonCode/
     * 回库口径一律 409，防重放把商户成本改写成平台成本（或反之）。
     */
    public PartialRefundResult partialRefund(CabinetOrder order,
                                             List<OrderRefundRequest.PartialRefundLine> refundLines,
                                             boolean defaultRestore,
                                             String reason,
                                             String clientRefundId,
                                             String responsibilityParty,
                                             String reasonCode) {
        if (order == null || refundLines == null || refundLines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定要退款的商品行");
        }
        if (clientRefundId != null && !clientRefundId.isBlank()
                && !clientRefundId.trim().matches("[A-Za-z0-9_-]+")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退款请求号只能包含字母、数字、下划线和连字符");
        }
        String fingerprint = refundLinesFingerprint(refundLines);
        String notificationKey = partialNotificationKey(order.getOrderId(), refundLines, clientRefundId);
        // 异参重放校验必须在恢复/渠道动作之前：已有完成流水的上下文即首次意图，
        // 本次责任方/reasonCode/回库口径与之不一致 ⇒ 409，绝不按新参数收尾改写成本归属。
        java.util.Optional.ofNullable(orderPaymentService.findPartialRefundContext(
                        order.getOrderId(), fingerprint, clientRefundId))
                .flatMap(ctx -> ctx)
                .ifPresent(ctx -> assertSameRefundIntent(ctx, refundLines, defaultRestore,
                        responsibilityParty, reasonCode));
        int refundCents;
        try {
            refundCents = self.planPartialRefundCents(order.getOrderId(), refundLines);
        } catch (ResponseStatusException e) {
            // prepare 已把行扣减掉时，重试规划会 400/409；若渠道退款已完成，走本地恢复路径
            int completedCents = orderPaymentService.findCompletedRefundCentsByOperation(
                    order.getOrderId(), fingerprint, clientRefundId);
            if (completedCents > 0) {
                return resumeLocalPartialRefund(order.getOrderId(), refundLines, defaultRestore,
                        completedCents, notificationKey);
            }
            throw e;
        }
        // 渠道已退的同参重试：先恢复本地收尾，不再调用渠道、也不 409
        int completedBeforeChannel = orderPaymentService.findCompletedRefundCentsByOperation(
                order.getOrderId(), fingerprint, clientRefundId);
        if (completedBeforeChannel == refundCents) {
            return resumeLocalPartialRefund(order.getOrderId(), refundLines, defaultRestore, refundCents,
                    notificationKey);
        }
        // AU-174：支付层动账前捕获真实「已退累计」，杜绝 finalize 二次累加
        int priorRefundedBeforeChannel = Math.max(0, order.getRefundedCents());
        // AU-175：幂等键带行集指纹——同单同额、不同商品行的两笔退款是合法业务，
        // 不得被 M02 的「订单+金额」键误判为重放而静默跳过渠道退款
        String idemKeyOverride = "REFUND:" + order.getOrderId() + ":" + refundCents
                + ":L:" + fingerprint
                + (clientRefundId == null || clientRefundId.isBlank()
                        ? "" : RefundIdempotencyKeys.clientSuffix(clientRefundId));
        String refundReason = reason == null ? "按行部分退款" : reason;
        RefundResumeService.OrderRefundContext context = RefundResumeService.partialContext(
                order.getOrderId(), refundLines, defaultRestore, refundCents, refundReason, clientRefundId,
                responsibilityParty, reasonCode);
        boolean channelExecuted = orderPaymentService.refundOrder(order, refundCents,
                refundReason, idemKeyOverride, context);
        if (!channelExecuted) {
            // 渠道退款已完成（幂等命中）不能直接 409：第一次可能只完成了渠道/支付流水，
            // 本地行、应付、状态还没收尾。这里按同一指纹恢复本地 prepare/finalize。
            int completedCents = orderPaymentService.findCompletedRefundCentsByOperation(
                    order.getOrderId(), fingerprint, clientRefundId);
            if (completedCents == refundCents) {
                return resumeLocalPartialRefund(order.getOrderId(), refundLines, defaultRestore, refundCents,
                        notificationKey);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该订单已存在相同金额与商品行的退款记录，请勿重复提交；如需继续请调整退款行或金额");
        }
        PartialRefundPrep prep = self.preparePartialRefund(order.getOrderId(), refundLines,
                defaultRestore, priorRefundedBeforeChannel, notificationKey);
        PartialRefundResult result = self.finalizePartialRefund(prep);
        orderPaymentService.markRefundContextDone(order.getOrderId(), context.resumeToken());
        return result;
    }

    /**
     * 重放异参校验：首次上下文的责任方/reasonCode/回库口径是成本归属指纹。
     * 入参为 null 表示旧调用方未传该字段，不据此误判（回库口径仍比对）；
     * 双方都传且不一致 ⇒ 409。行级比对有效回库值（行级覆盖 ?? 请求级默认）。
     */
    static void assertSameRefundIntent(RefundResumeService.OrderRefundContext ctx,
                                       List<OrderRefundRequest.PartialRefundLine> refundLines,
                                       boolean defaultRestore,
                                       String responsibilityParty,
                                       String reasonCode) {
        if (ctx == null) {
            return;
        }
        if (responsibilityParty != null && ctx.responsibilityParty() != null
                && !responsibilityParty.trim().equalsIgnoreCase(ctx.responsibilityParty().trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该退款已按责任方 " + ctx.responsibilityParty() + " 发起，重放不得改写成本归属");
        }
        if (reasonCode != null && ctx.reasonCode() != null
                && !reasonCode.trim().equalsIgnoreCase(ctx.reasonCode().trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该退款已按原因代码 " + ctx.reasonCode() + " 发起，重放不得改写回库/成本口径");
        }
        if (ctx.restoreInventory() != defaultRestore) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该退款已按回库口径 restoreInventory=" + ctx.restoreInventory()
                            + " 发起，重放不得改写");
        }
        java.util.function.Function<List<String>, List<String>> sorted = list -> list.stream().sorted().toList();
        List<String> incoming = sorted.apply(refundLines.stream()
                .map(l -> l.skuId() + ":" + l.quantity() + ":"
                        + (l.restoreInventory() != null ? l.restoreInventory() : defaultRestore)
                        + ":" + (l.reasonCode() == null ? "" : l.reasonCode().trim().toUpperCase()))
                .toList());
        List<String> original = sorted.apply(ctx.refundLines() == null ? List.of()
                : ctx.refundLines().stream()
                        .map(l -> l.skuId() + ":" + l.quantity() + ":"
                                + (l.restoreInventory() != null ? l.restoreInventory()
                                        : ctx.restoreInventory())
                                + ":" + (l.reasonCode() == null ? ""
                                        : l.reasonCode().trim().toUpperCase()))
                        .toList());
        // 存量上下文行无 reasonCode（空串）时只比对 sku/qty/回库，避免升级后同参重放误拒；
        // 新上下文带行级 reasonCode 时全量比对。
        boolean legacyLines = original.stream().allMatch(s -> s.endsWith(":"));
        List<String> incomingComparable = legacyLines
                ? incoming.stream().map(s -> s.substring(0, s.lastIndexOf(':') + 1)).toList()
                : incoming;
        if (!incomingComparable.equals(original)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该退款已按原行集/回库/原因代码发起，重放参数不一致，拒绝改写");
        }
    }

    /** AU-175：退款行集指纹（排序后 sku:qty 拼接的 SHA-256 前 16 位），同行集同额才视为重放。 */
    static String refundLinesFingerprint(List<OrderRefundRequest.PartialRefundLine> refundLines) {
        String canonical = refundLines.stream()
                .map(l -> l.skuId() + ":" + l.quantity())
                .sorted()
                .collect(java.util.stream.Collectors.joining("|"));
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * 渠道已退、本地未收尾时的恢复：同一幂等键重试不再 409，而是把本地 prepare/finalize 补完。
     *
     * <p>三种落点：①已 finalize ⇒ 幂等成功；②prepare 未跑（行还在）⇒ 重跑 prepare+finalize；
     * ③prepare 已跑（请求行已被扣到不足）⇒ 只补 finalize。若行仍足够而无法判断是否已 prepare，
     * 保持原 409（宁可让人工核，也不重复退款）。</p>
     */
    public PartialRefundResult resumeLocalPartialRefund(String orderId,
                                                         List<OrderRefundRequest.PartialRefundLine> refundLines,
                                                         boolean defaultRestore,
                                                         int refundCents) {
        return resumeLocalPartialRefund(orderId, refundLines, defaultRestore, refundCents,
                partialNotificationKey(orderId, refundLines, null));
    }

    public PartialRefundResult resumeLocalPartialRefund(String orderId,
                                                         List<OrderRefundRequest.PartialRefundLine> refundLines,
                                                         boolean defaultRestore,
                                                         int refundCents,
                                                         String notificationKey) {
        CabinetOrder fresh = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        String clientRefundId = clientRefundIdFromNotificationKey(orderId, notificationKey);
        String fingerprint = refundLinesFingerprint(refundLines);
        int priorRefunded = Math.max(0, fresh.getRefundedCents() - refundCents);
        // 2026-12-03：禁止拿「PARTIAL_REFUNDED + refundedCents >= priorRefunded + refundCents」早退——
        // OrderPaymentService 早已把本次退款累加进 refundedCents，故 priorRefunded + refundCents 恒等于
        // refundedCents；第 2 笔及以上部分退款走异步确认/故障续跑时订单本来就是 PARTIAL_REFUNDED，
        // 旧条件恒真导致永久跳过扣行/回库/冲分账。改为认「本笔退款上下文已 DONE」或「整单已退净 REFUNDED」。
        if (orderPaymentService.isPartialRefundFinalized(orderId, fingerprint, clientRefundId)
                || (CabinetConstants.ORDER_STATUS_REFUNDED.equals(fresh.getStatus())
                        && fresh.getTotalAmountCents() <= 0)) {
            log.info("partial refund retry already finalized order={} refundCents={} status={}",
                    orderId, refundCents, fresh.getStatus());
            notifyRefundFinalized(fresh, refundCents, notificationKey);
            return new PartialRefundResult(refundCents, fresh.getStatus(), false);
        }
        // prepare 与「本地已扣行」标记同事务提交；有标记就只补 finalize，绝不重复扣行
        if (orderPaymentService.isPartialRefundPrepared(orderId, fingerprint, clientRefundId)) {
            return finalizeOnly(fresh, refundLines, refundCents, priorRefunded, notificationKey);
        }
        try {
            PartialRefundPrep prep = self.preparePartialRefund(
                    orderId, refundLines, defaultRestore, priorRefunded, notificationKey);
            return self.finalizePartialRefund(prep);
        } catch (ResponseStatusException e) {
            orderSupport.hydrateOrderLines(fresh);
            if (!refundLinesAlreadyRemoved(fresh, refundLines)) {
                throw e;
            }
            return finalizeOnly(fresh, refundLines, refundCents, priorRefunded, notificationKey);
        }
    }

    private PartialRefundResult finalizeOnly(CabinetOrder fresh,
                                              List<OrderRefundRequest.PartialRefundLine> refundLines,
                                              int refundCents, int priorRefunded,
                                              String notificationKey) {
        orderSupport.hydrateOrderLines(fresh);
        boolean remainingEmpty = fresh.getLines() == null || fresh.getLines().isEmpty();
        log.info("partial refund retry resumes at finalize order={} refundCents={} remainingEmpty={}",
                fresh.getOrderId(), refundCents, remainingEmpty);
        return self.finalizePartialRefund(new PartialRefundPrep(
                fresh, refundCents, priorRefunded, remainingEmpty, false, notificationKey));
    }

    /** 请求的每一行都已扣到不足 ⇒ prepare 已提交过；只要有一行还够，就不能判定为重试。 */
    private static boolean refundLinesAlreadyRemoved(CabinetOrder order,
                                                     List<OrderRefundRequest.PartialRefundLine> refundLines) {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(order.getLines());
        for (OrderRefundRequest.PartialRefundLine req : refundLines) {
            if (req == null || req.skuId() == null || req.skuId().isBlank()) {
                continue;
            }
            CabinetOrderLine line = bySku.get(req.skuId().trim());
            int available = line == null ? 0 : line.getQuantity();
            if (available >= req.quantity()) {
                return false;
            }
        }
        return true;
    }

    /**
     * C04：只读规划——校验退款行并计算退款金额，不写订单/库存/券。
     * 与 {@link #estimatePartialRefundCents} 同一套口径；调用方持有订单支付分布式锁期间数据稳定。
     */
    @Transactional(readOnly = true)
    public int planPartialRefundCents(String orderId,
                                      List<OrderRefundRequest.PartialRefundLine> refundLines) {
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单已全额退款");
        }
        int refundCents = estimatePartialRefundCents(order, refundLines);
        if (refundCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退款金额为 0");
        }
        return refundCents;
    }

    public record PartialRefundPrep(
            CabinetOrder order,
            int refundCents,
            int priorRefunded,
            boolean remainingEmpty,
            boolean anyRestored,
            String notificationKey) {}

    @Transactional
    public PartialRefundPrep preparePartialRefund(String orderId,
                                                  List<OrderRefundRequest.PartialRefundLine> refundLines,
                                                  boolean defaultRestore,
                                                  int priorRefundedBeforeChannel,
                                                  String notificationKey) {
        // CONCURRENCY: 订单 FOR UPDATE 覆盖行集校验、扣行与 prepare 标记，重放不能并发重复扣行。
        CabinetOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        orderSupport.hydrateOrderLines(order);
        if (order.getLines() == null || order.getLines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单无商品行，无法按行退款");
        }
        int priorPayable = Math.max(0, order.getTotalAmountCents());
        PartialRefundPartition partition = validateAndPartitionRefundLines(order, refundLines, defaultRestore);

        // CB-045 拍板：比例摊口径——oldSubtotal=当次退款前商品原价合计（递推式比例摊下
        // originalAmountCents 已是上次剩余值，直接取行合计自洽，不依赖该字段历史正确性）
// 🔴 2026-12-10 #10：基数统一取**去重合并后**的行集合（与预估侧 `:479` 同源，铁律 51）。
        // merge 返回副本、不再污染 order.getLines()；未去重求和与合并求和数值相同（合并本身不丢金额），
        // 但只有校验/建剩余行/求和共用同一个集合，口径才真正自洽。
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(order.getLines());
        int oldSubtotal = bySku.values().stream().mapToInt(CabinetOrderLine::getLineAmountCents).sum();
        List<CabinetOrderLine> remaining =
                SettlementPartialRefundMath.buildRemainingLines(bySku, partition.refundQtyBySku());
        order.setLines(remaining);
        int newSubtotal = remaining.stream().mapToInt(CabinetOrderLine::getLineAmountCents).sum();
        orderSupport.applyProportionalRefundPayable(order, oldSubtotal, newSubtotal);
        int refundCents = Math.max(0, priorPayable - order.getTotalAmountCents());
        if (refundCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退款金额为 0");
        }

        applyPartialRefundInventory(order, partition, remaining.isEmpty());
        // AU-174：priorRefunded 由 partialRefund 在调支付层之前捕获传入——此处 order 已被
        // refundOrder 累加过本次退款，再读会双倍。finalizer 的单调兜底语义不变。
        int priorRefunded = Math.max(0, priorRefundedBeforeChannel);
        orderRepository.save(order);
        // N-002：券抵扣已按比例摊缩减（或全额退归零），同步平台券成本台账剩余成本；历史单无行跳过。
        platformCouponCostLedgerService.syncCostForOrder(order);
        orderSupport.replaceOrderLines(order);
        // 与 prepare 同事务打标：重试时据此判定「行已扣过」，避免同参数重复退款
        orderPaymentService.markPartialRefundPrepared(
                order.getOrderId(), refundLinesFingerprint(refundLines),
                clientRefundIdFromNotificationKey(orderId, notificationKey));
        return new PartialRefundPrep(order, refundCents, priorRefunded, remaining.isEmpty(), partition.anyRestored(),
                notificationKey);
    }

    @Transactional
    public PartialRefundResult finalizePartialRefund(PartialRefundPrep prep) {
        // CONCURRENCY: 订单 FOR UPDATE 锁内重读可退行与已退金额，防止并发 finalize 重复累加。
        CabinetOrder order = orderRepository.findByIdForUpdate(prep.order().getOrderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        orderSupport.hydrateOrderLines(order);
        int refundCents = prep.refundCents();
        int nextRefunded = prep.priorRefunded() + refundCents;
        int charged = orderPaymentService.chargedCompletedCents(order.getOrderId());
        if (charged > 0) {
            nextRefunded = Math.min(nextRefunded, charged);
        }
        // 兜底路径可能连 refunded_at 都是 null（历史行漏写）——先归时间再记流水，
        // 否则最需要记录的场景反而被 null 判据挡掉（B3 首版顺序 bug，自查修正）
        if (order.getRefundedAt() == null) {
            order.setRefundedAt(java.time.Instant.now());
        }
        // 支付层正常会累加 refundedCents；演示账号早退 / 历史路径漏写时在此兜底
        if (order.getRefundedCents() < nextRefunded) {
            // B3：只对「净增」记流水——正常路径支付层已记（finalizeLiveOrderRefund /
            // completeLocalRefund），此处 delta=0 不双记；兜底路径 delta>0 补一笔。
            int flowDelta = nextRefunded - Math.max(0, order.getRefundedCents());
            order.setRefundedCents(nextRefunded);
            if (refundFlowService != null) {
                refundFlowService.record(order, flowDelta, RefundFlowService.METHOD_SETTLEMENT_PARTIAL,
                        null, order.getRefundedAt(), "结算部分退款兜底对齐（delta=" + flowDelta + "）");
            }
        }
        boolean full = prep.remainingEmpty() || order.getTotalAmountCents() <= 0;
        order.setStatus(full ? CabinetConstants.ORDER_STATUS_REFUNDED : "PARTIAL_REFUNDED");
        if (full) {
            order.setRefundedAt(java.time.Instant.now());
        }
        // V605：责任方以首次落库续跑上下文为准（订单行戳记可被异参重放覆写，
        // 只作存量上下文无责任方时的兜底）。
        String responsibilityParty = java.util.Optional.ofNullable(orderPaymentService
                        .findRefundContextByToken(order.getOrderId(), prep.notificationKey()))
                .flatMap(ctx -> ctx)
                .map(RefundResumeService.OrderRefundContext::responsibilityParty)
                .filter(p -> p != null && !p.isBlank())
                .orElse(order.getRefundResponsibilityParty());
        revenueSplitService.adjustSplitAfterPartialRefund(order, full, responsibilityParty);
        // U-B2：服务商模式平台抽成按本笔退款比例回退。与 finalize 同事务落事件
        // 台账+RETURN_PENDING，渠道回退 afterCommit 出事务；事件键见下方派生。
        if (providerProfitSharingService != null && refundCents > 0) {
            providerProfitSharingService.markRefundReturn(order.getOrderId(),
                    providerRefundEventId(order.getOrderId(), prep), refundCents);
        }
        orderRepository.save(order);
        orderSupport.replaceOrderLines(order);
        // 与 finalize 同事务落本笔 DONE 标记（CAS 幂等），杜绝「finalize 已提交但外层未标 DONE」时重复冲分账
        if (prep.notificationKey() != null && !prep.notificationKey().isBlank()) {
            orderPaymentService.markRefundContextDone(order.getOrderId(), prep.notificationKey());
        }
        log.info("partial refund order={} refundCents={} status={} anyRestored={}",
                order.getOrderId(), refundCents, order.getStatus(), prep.anyRestored());
        notifyRefundFinalized(order, refundCents, prep.notificationKey());
        return new PartialRefundResult(refundCents, order.getStatus(), prep.anyRestored());
    }

    private static String partialNotificationKey(String orderId,
                                                  List<OrderRefundRequest.PartialRefundLine> refundLines) {
        return partialNotificationKey(orderId, refundLines, null);
    }

    private static String partialNotificationKey(String orderId,
                                                  List<OrderRefundRequest.PartialRefundLine> refundLines,
                                                  String clientRefundId) {
        return RefundResumeService.partialToken(orderId, refundLines, clientRefundId);
    }

    private static String clientRefundIdFromNotificationKey(String orderId, String notificationKey) {
        String prefix = "PARTIAL:" + orderId + ":C:";
        return notificationKey != null && notificationKey.startsWith(prefix)
                ? notificationKey.substring(prefix.length())
                : null;
    }

    /**
     * U-B2 分账回退事件键（列宽 VARCHAR(128)，主键含 instruction_id 故单内唯一即可）：
     * 有 clientRefundId 时直接用它（入口校验 8–128 位、字符集无冒号，与指纹键不撞）；
     * 无则用 notificationKey（PARTIAL:orderId:16位指纹）；两者皆缺时以
     * priorRefunded+refundCents 派生（同额第二笔 prior 不同，不误判重放）。
     */
    static String providerRefundEventId(String orderId, PartialRefundPrep prep) {
        String clientRefundId = clientRefundIdFromNotificationKey(orderId, prep.notificationKey());
        if (clientRefundId != null && !clientRefundId.isBlank()) {
            return clientRefundId;
        }
        if (prep.notificationKey() != null && !prep.notificationKey().isBlank()) {
            return prep.notificationKey();
        }
        return "PARTIAL:" + orderId + ":" + prep.priorRefunded() + "+" + prep.refundCents();
    }

    private void notifyRefundFinalized(CabinetOrder order, int refundCents, String notificationKey) {
        if (notificationService == null || refundCents <= 0 || order.getUserId() == null
                || notificationKey == null || notificationKey.isBlank()) {
            return;
        }
        notificationService.notifyRefundAfterCommit(order.getUserId(), order.getOrderId(), refundCents,
                true, notificationKey);
    }

    private record PartialRefundPartition(
            List<RecognizedItem> restoreItems,
            List<RecognizedItem> keptItems,
            Map<String, String> batchBySku,
            Map<String, Integer> refundQtyBySku,
            boolean anyRestored) {
    }

    private PartialRefundPartition validateAndPartitionRefundLines(
            CabinetOrder order,
            List<OrderRefundRequest.PartialRefundLine> refundLines,
            boolean defaultRestore) {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(order.getLines());
        Map<String, Integer> refundQtyBySku =
                SettlementPartialRefundMath.validatePartialRefundQuantities(bySku, refundLines);
        return buildPartialRefundPartition(bySku, refundLines, defaultRestore, refundQtyBySku);
    }

    private static PartialRefundPartition buildPartialRefundPartition(
            Map<String, CabinetOrderLine> bySku,
            List<OrderRefundRequest.PartialRefundLine> refundLines,
            boolean defaultRestore,
            Map<String, Integer> refundQtyBySku) {
        List<RecognizedItem> restoreItems = new java.util.ArrayList<>();
        List<RecognizedItem> keptItems = new java.util.ArrayList<>();
        Map<String, String> batchBySku = new java.util.HashMap<>();
        boolean anyRestored = false;
        for (OrderRefundRequest.PartialRefundLine req : refundLines) {
            if (req == null || req.skuId() == null || req.skuId().isBlank()) {
                continue;
            }
            String sku = req.skuId().trim();
            CabinetOrderLine line = bySku.get(sku);
            boolean restore = req.restoreInventory() != null ? req.restoreInventory() : defaultRestore;
            if (line.getBatchNo() != null && !line.getBatchNo().isBlank()) {
                batchBySku.putIfAbsent(sku, line.getBatchNo());
            }
            var item = new RecognizedItem(sku, req.quantity(), 1f);
            if (restore) {
                restoreItems.add(item);
                anyRestored = true;
            } else {
                keptItems.add(item);
            }
        }
        return new PartialRefundPartition(restoreItems, keptItems, batchBySku, refundQtyBySku, anyRestored);
    }

    private void applyPartialRefundInventory(CabinetOrder order, PartialRefundPartition partition,
                                             boolean remainingEmpty) {
        if (!order.isInventoryDeducted()) {
            return;
        }
        if (!partition.restoreItems().isEmpty()) {
            inventoryService.restoreForOrder(
                    order.getDeviceId(), partition.restoreItems(), partition.batchBySku(), order.getOrderId());
        }
        if (!partition.keptItems().isEmpty()) {
            inventoryService.recordRefundKeptGoods(
                    order.getDeviceId(), partition.keptItems(), partition.batchBySku(), order.getOrderId());
        }
        if (remainingEmpty) {
            order.setInventoryDeducted(false);
        }
    }

    public record PartialRefundResult(int refundedCents, String status, boolean anyInventoryRestored) {}

    @Transactional(readOnly = true)
    public int estimatePartialRefundCents(CabinetOrder order,
                                          List<OrderRefundRequest.PartialRefundLine> refundLines) {
        if (order == null || refundLines == null || refundLines.isEmpty()) {
            return 0;
        }
        CabinetOrder scratch = SettlementPartialRefundMath.copyOrderForPartialRefundEstimate(order);
        orderSupport.hydrateOrderLines(scratch);
        if (scratch.getLines() == null || scratch.getLines().isEmpty()) {
            return 0;
        }
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(scratch.getLines());
        Map<String, Integer> refundQtyBySku =
                SettlementPartialRefundMath.validatePartialRefundQuantities(bySku, refundLines);
        int priorPayable = Math.max(0, scratch.getTotalAmountCents());
        // 🔴 oldSubtotal 必须在 setLines(remaining) 之前取（=退款前商品原价合计），
        // 否则比例失真 → 预估 ≠ 写侧（2026-10-15 测试拦下的资损点）
        int oldSubtotal = bySku.values().stream().mapToInt(CabinetOrderLine::getLineAmountCents).sum();
        List<CabinetOrderLine> remaining =
                SettlementPartialRefundMath.buildRemainingLines(bySku, refundQtyBySku);
        scratch.setLines(remaining);
        int newSubtotal = remaining.stream().mapToInt(CabinetOrderLine::getLineAmountCents).sum();
        applyPartialRefundPayablePreview(scratch, oldSubtotal, newSubtotal);
        return Math.max(0, priorPayable - scratch.getTotalAmountCents());
    }

    /**
     * 只读预估：与写侧 {@code applyProportionalRefundPayable} 同一比例摊口径（铁律 51：预估与写侧一致），
     * 但不写券状态——纯计算版（{@code CouponService.proportionalCouponDiscount}）。
     *
     * <p>MA-029 方案 A：应付 = 剩余行合计 − 券；会员档按比例缩减只作留档，不再进应付。
     * 写侧去掉会员减项时这里必须同步去掉，否则「预估退款额 ≠ 实际退款额」＝资损（同 2026-10-15 教训）。
     */
    private void applyPartialRefundPayablePreview(CabinetOrder order, int oldSubtotal, int newSubtotal) {
        int safeOld = Math.max(0, oldSubtotal);
        int safeNew = Math.max(0, newSubtotal);
        order.setOriginalAmountCents(safeNew);
        int couponDisc = order.getCouponId() == null ? 0
                : CouponService.proportionalCouponDiscount(
                        Math.max(0, order.getCouponDiscountCents()), safeOld, safeNew);
        order.setCouponDiscountCents(couponDisc);
        int memberDisc = SettlementOrderSupport.scaleDiscountForPartialRefund(
                Math.max(0, order.getMemberDiscountCents()), safeOld, safeNew);
        order.setMemberDiscountCents(memberDisc);
        // 与写侧 applyProportionalRefundPayable 同步：活动留档也等比缩
        order.setActivityDiscountCents(SettlementOrderSupport.scaleDiscountForPartialRefund(
                Math.max(0, order.getActivityDiscountCents()), safeOld, safeNew));
        order.setTotalAmountCents(Math.max(0, safeNew - couponDisc));
    }
}
