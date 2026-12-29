package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@SuppressWarnings("java:S6539")
public class SettlementService {
    private static final String GRAVITY_MISMATCH = "gravity-mismatch";
    private static final String GRAVITY_FILL = "gravity-fill";

    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final SettlementWaiveRefundService settlementWaiveRefundService;
    private final SettlementConfirmDisputeService settlementConfirmDisputeService;
    private final SettlementOrderFinalizeService settlementOrderFinalizeService;
    private final SettlementPartialRefundService settlementPartialRefundService;
    private final SettlementSettleOrchestrator settleOrchestrator;
    private final SettlementOrderSupport orderSupport;
    private final DistributedLockService distributedLockService;
    /** F3b：结算持锁期间含 DB 行锁 + 渠道 HTTP，60s 固定租约会到期易主 ⇒ 按租约/3 续租。 */
    private final LockHeartbeat settleLockHeartbeat;

    public SettlementService(ShoppingSessionMapper sessionRepository,
                             CabinetOrderMapper orderRepository,
                             SettlementWaiveRefundService settlementWaiveRefundService,
                             SettlementConfirmDisputeService settlementConfirmDisputeService,
                             SettlementOrderFinalizeService settlementOrderFinalizeService,
                             SettlementPartialRefundService settlementPartialRefundService,
                             @Lazy SettlementSettleOrchestrator settleOrchestrator,
                             SettlementOrderSupport orderSupport,
                             DistributedLockService distributedLockService) {
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.settlementWaiveRefundService = settlementWaiveRefundService;
        this.settlementConfirmDisputeService = settlementConfirmDisputeService;
        this.settlementOrderFinalizeService = settlementOrderFinalizeService;
        this.settlementPartialRefundService = settlementPartialRefundService;
        this.settleOrchestrator = settleOrchestrator;
        this.orderSupport = orderSupport;
        this.distributedLockService = distributedLockService;
        this.settleLockHeartbeat = new LockHeartbeat(distributedLockService, 60, 20,
                "session-settle-lock-heartbeat");
    }

    /** 人工审核后确认清单：无订单则首次扣款；有订单则按差额退/补。 */
    public record ConfirmDisputeResult(
            OrderReadModel order,
            int originalAmountCents,
            int finalAmountCents,
            int adjustmentCents
    ) {}

    /**
     * 视觉识别 HTTP 在事务外；分布式锁内先识别再短事务落库/扣款，避免占用 DB 连接等待 vision。
     */
    public OrderReadModel settle(ShoppingSession session) {
        return settleOrchestrator.settle(session);
    }

    /** 识别已完成：短事务内 forUpdate + 落单/扣款。 */
    public OrderReadModel processRecognitionAfterVision(ShoppingSession session,
                                                        RecognitionOutcome recognition) {
        return settleOrchestrator.processRecognitionAfterVision(session, recognition);
    }

    public OrderReadModel processRecognitionResult(ShoppingSession session,
                                             RecognitionOutcome recognition) {
        return settleOrchestrator.processRecognitionResult(session, recognition);
    }

    /**
     * 主流开门柜：高置信度自动扣款；存疑或未识别到 SKU 一律进人工申诉，先不扣款。
     *
     * @param allowDevFallback 为 false 时不豁免 mock 环境的置信度闸（运营识别测试用）
     */
    public OrderReadModel processRecognitionResult(ShoppingSession session,
                                             RecognitionOutcome recognition,
                                             boolean allowDevFallback) {
        return settleOrchestrator.processRecognitionResult(session, recognition, allowDevFallback);
    }

    /**
     * mock / gravity-mismatch / gravity-fill 不得静默按「生产精度」扣款。
     * <p>⚠️ 重力标记仅查 {@code modelVersion} 子串：现行单门柜无重力秤，将邑链路从不写入
     * {@code gravity-mismatch}/{@code gravity-fill}，故无重力柜上重力熔断恒不触发，勿当作
     * 在线防护。真正生效的异常熔断是 {@link SettlementConfidenceService#anomalyReasonIfNeeded}
     * 的金额（默认 &gt;¥100）/件数（默认 &gt;10）/未命中商品目录三条；重力标记仅为自有柜预留。</p>
     */
    static boolean blocksSilentSettle(RecognitionOutcome recognition) {
        String version = recognition.modelVersion() != null ? recognition.modelVersion().toLowerCase() : "";
        return version.contains("mock")
                || version.contains("fallback")
                || version.contains(GRAVITY_MISMATCH)
                || version.contains(GRAVITY_FILL);
    }

    static String reviewReasonFor(RecognitionOutcome recognition) {
        String version = recognition.modelVersion() != null ? recognition.modelVersion().toLowerCase() : "";
        if (version.contains(GRAVITY_MISMATCH)) {
            return "视觉与重力数量不一致，需人工审核";
        }
        if (version.contains(GRAVITY_FILL)) {
            return "视觉为空，仅有重力信号（非生产识别精度），需人工审核";
        }
        if (version.contains("mock") || version.contains("fallback")) {
            return "模拟/兜底识别结果，非生产精度，需人工审核";
        }
        return "识别结果需人工审核";
    }

    /**
     * 人工补录结算。F3b：不再自带外层事务——重复判定与落单都收进
     * {@link SettlementOrderFinalizeService#prepareSettlement} 的短事务，渠道 HTTP 在事务外。
     */
    public OrderReadModel settleManual(ShoppingSession session,
                                 List<RecognizedItem> items) {
        return runWithSessionSettleLock(session.getSessionId(), () -> finalizeOrder(session, items));
    }

    /**
     * 争议确认清单。无外层长事务包裹支付渠道：
     * 首次落单仍同事务 {@code chargeOrder}；改单为库存短事务 → 支付差额 → 状态短事务。
     */
    public ConfirmDisputeResult confirmDisputedItems(ShoppingSession session,
                                                   List<RecognizedItem> items) {
        return settlementConfirmDisputeService.confirmDisputedItems(session, items);
    }

    /** 免单：退还该会话已扣款项（原路退回）；默认回库（兼容历史免单=误识别）。 */
    public int waiveAndRefund(ShoppingSession session) {
        return settlementWaiveRefundService.waiveAndRefund(session);
    }

    /**
     * 争议单/全额退款。无外层长事务：库存短事务 → 退款（可含渠道 HTTP）→ 状态短事务。
     *
     * @param restoreInventory true=退货退款回库；false=仅退款不回库（货已离柜）
     */
    public int waiveAndRefund(ShoppingSession session, boolean restoreInventory) {
        return settlementWaiveRefundService.waiveAndRefund(session, restoreInventory);
    }

    /**
     * 按行部分退款（竞品口径）：指定 SKU/数量退款；行级或默认决定是否回库。
     * 退完全部行 → {@code REFUNDED}；否则 → {@code PARTIAL_REFUNDED}。
     * 无外层长事务：库存/行改短事务 → 退款（可含渠道）→ 状态短事务。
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
        return PartialRefundResult.from(
                settlementPartialRefundService.partialRefund(order, refundLines, defaultRestore, reason, clientRefundId));
    }

    /** 带成本归属指纹的部分退款（责任方/reasonCode 异参重放校验，见结算层）。 */
    public PartialRefundResult partialRefund(CabinetOrder order,
                                             List<OrderRefundRequest.PartialRefundLine> refundLines,
                                             boolean defaultRestore,
                                             String reason,
                                             String clientRefundId,
                                             String responsibilityParty,
                                             String reasonCode) {
        return PartialRefundResult.from(settlementPartialRefundService.partialRefund(
                order, refundLines, defaultRestore, reason, clientRefundId,
                responsibilityParty, reasonCode));
    }

    /** @see SettlementPartialRefundService.PartialRefundPrep */
    // AU-174：preparePartialRefund 门面已删（全仓零消费者）——其「不传退款前已退值」的签名
    // 在 AU-174 修复后不再有正确语义（priorRefunded 必须在渠道退款前捕获），防止误用复活。

    /** @see SettlementPartialRefundService#finalizePartialRefund */
    public PartialRefundResult finalizePartialRefund(SettlementPartialRefundService.PartialRefundPrep prep) {
        return PartialRefundResult.from(settlementPartialRefundService.finalizePartialRefund(prep));
    }

    /** 兼容旧调用方：与 {@link SettlementPartialRefundService.PartialRefundResult} 同结构。 */
    public record PartialRefundResult(int refundedCents, String status, boolean anyInventoryRestored) {
        public static PartialRefundResult from(SettlementPartialRefundService.PartialRefundResult r) {
            return new PartialRefundResult(r.refundedCents(), r.status(), r.anyInventoryRestored());
        }
    }

    public int estimatePartialRefundCents(CabinetOrder order,
                                          List<OrderRefundRequest.PartialRefundLine> refundLines) {
        return settlementPartialRefundService.estimatePartialRefundCents(order, refundLines);
    }

    OrderReadModel finalizeOrder(ShoppingSession session,
                                   List<RecognizedItem> items) {
        return settlementOrderFinalizeService.finalizeOrder(session, items);
    }

    /**
     * 仅同包服务在归属校验后调用；勿对 Controller / 跨模块公开，防 IDOR 绕过。
     */
    @Transactional(readOnly = true)
    OrderReadModel getOrderBySession(String sessionId) {
        return orderSupport.getOrderBySession(sessionId);
    }

    static String sessionSettleLockKey(String sessionId) {
        return "session:settle:" + sessionId;
    }

    <T> T runWithSessionSettleLock(String sessionId, java.util.function.Supplier<T> action) {
        String lockKey = sessionSettleLockKey(sessionId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会话结算处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                settleLockHeartbeat.start(lockKey, Thread.currentThread().getId());
        try {
            return action.get();
        } catch (ResponseStatusException | DisputeRequiredException | BalanceInsufficientException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            settleLockHeartbeat.stop(heartbeat);
            distributedLockService.unlock(lockKey);
        }
    }
}
