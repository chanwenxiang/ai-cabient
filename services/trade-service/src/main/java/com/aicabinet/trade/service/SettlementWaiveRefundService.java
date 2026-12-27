package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 争议免单 / 全额退款（从 {@link SettlementService} 拆出，降低上帝类体积）。
 */
@Service
public class SettlementWaiveRefundService {

    private static final Logger log = LoggerFactory.getLogger(SettlementWaiveRefundService.class);

    /**
     * B3：退款流水记录器（setter 注入，required=false）；测试不注入时 null-safe。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RefundFlowService refundFlowService;

    /** U-B2：服务商分账退款回退（setter 可选注入；开关关时 markRefundReturn 直接返回空）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProviderProfitSharingService providerProfitSharingService;

    /** 退款终态通知；同步、mock、争议免单与续跑统一在本 finalizer 收口。 */
    @org.springframework.beans.factory.annotation.Autowired
    private NotificationService notificationService;

    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final OrderPaymentService orderPaymentService;
    private final InventoryService inventoryService;
    private final RevenueSplitService revenueSplitService;
    private final DistributedLockService distributedLockService;
    /** F3b：本类持有同一把 session:settle:* 锁，必须与 SettlementService 一起续租。 */
    private final LockHeartbeat settleLockHeartbeat;

    private final CouponService couponService;
    /** N-002：全额退清券后同步平台券成本台账（无台账行的历史单自动跳过）。 */
    private final PlatformCouponCostLedgerService platformCouponCostLedgerService;
    private final SettlementWaiveRefundService self;

    public SettlementWaiveRefundService(ShoppingSessionMapper sessionRepository,
                                        CabinetOrderMapper orderRepository,
                                        CabinetOrderLineMapper orderLineRepository,
                                        OrderPaymentService orderPaymentService,
                                        InventoryService inventoryService,
                                        RevenueSplitService revenueSplitService,
                                        DistributedLockService distributedLockService,
                                        CouponService couponService,
                                        PlatformCouponCostLedgerService platformCouponCostLedgerService,
                                        @Lazy SettlementWaiveRefundService self) {
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.orderPaymentService = orderPaymentService;
        this.inventoryService = inventoryService;
        this.revenueSplitService = revenueSplitService;
        this.distributedLockService = distributedLockService;
        this.couponService = couponService;
        this.platformCouponCostLedgerService = platformCouponCostLedgerService;
        this.settleLockHeartbeat = new LockHeartbeat(distributedLockService, 60, 20,
                "session-settle-waive-lock-heartbeat");
        this.self = self;
    }

    public int waiveAndRefund(ShoppingSession session) {
        return waiveAndRefund(session, true);
    }

    /**
     * @param restoreInventory true=退货退款回库；false=仅退款不回库（货已离柜）
     */
    public int waiveAndRefund(ShoppingSession session, boolean restoreInventory) {
        return runWithSessionSettleLock(session.getSessionId(), () -> {
            WaiveRefundPrep prep = self.prepareWaiveRefund(session.getSessionId(), restoreInventory);
            if (prep == null) {
                return 0;
            }
            RefundResumeService.OrderRefundContext context = RefundResumeService.fullContext(
                    prep.order().getOrderId(), restoreInventory, prep.refundCents(), prep.reason());
            if (prep.refundCents() > 0
                    && !orderPaymentService.refundOrder(prep.order(), prep.refundCents(), prep.reason(),
                    null, context)) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT, "退款尚未确认，请稍后重试");
            }
            int refunded = self.finalizeWaiveRefund(prep);
            orderPaymentService.markRefundContextDone(prep.order().getOrderId(), context.resumeToken());
            return refunded;
        });
    }

    public record WaiveRefundPrep(CabinetOrder order, int refundCents, String reason, boolean restoreInventory) {}

    @Transactional
    public WaiveRefundPrep prepareWaiveRefund(String sessionId, boolean restoreInventory) {
        sessionRepository.findByIdForUpdate(sessionId);
        ShoppingSession session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return null;
        }
        return orderRepository.findBySessionId(sessionId)
                .map(order -> buildWaiveRefundPrep(session, order, restoreInventory))
                .orElse(null);
    }

    private WaiveRefundPrep buildWaiveRefundPrep(ShoppingSession session, CabinetOrder order,
                                                 boolean restoreInventory) {
        hydrateOrderLines(order);
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
            return null;
        }
        int amount = Math.max(0, orderPaymentService.netCompletedCents(order.getOrderId()));
        String reason = restoreInventory ? "争议免单退款(回库)" : "争议免单退款(不回库)";
        log.info("waive prepare session={} order={} refund={} restoreInventory={}",
                session.getSessionId(), order.getOrderId(), amount, restoreInventory);
        return new WaiveRefundPrep(order, amount, reason, restoreInventory);
    }

    @Transactional
    public int finalizeWaiveRefund(WaiveRefundPrep prep) {
        CabinetOrder order = orderRepository.findByIdForUpdate(prep.order().getOrderId())
                .orElse(prep.order());
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
            // U-B2 自愈：续跑/历史单 finalize 已提交但分账回退未落时，同一事件键
            // 补落（幂等台账防重复累加）；正常路径与下方同事务落账，此处为重放。
            markProviderRefundReturn(order.getOrderId(), prep.refundCents());
            notifyRefundFinalized(order, prep.refundCents());
            return prep.refundCents();
        }
        if (order.getRefundedAt() == null) {
            order.setRefundedAt(java.time.Instant.now());
        }
        if (prep.refundCents() > 0 && order.getRefundedCents() < prep.refundCents()) {
            int flowDelta = prep.refundCents() - Math.max(0, order.getRefundedCents());
            order.setRefundedCents(prep.refundCents());
            // B3：只对净增记流水（同 SettlementPartial 逻辑——正常路径支付层已记）
            if (refundFlowService != null && order.getRefundedAt() != null) {
                refundFlowService.record(order, flowDelta, RefundFlowService.METHOD_SETTLEMENT_WAIVE,
                        null, order.getRefundedAt(), prep.reason());
            }
        }
        // 🔴 F3-FIND-1 修法 B：退货退款的「回库 + inventory_deducted=false」与 status=REFUNDED 同事务原子落。
        // 提交时守卫见 status=REFUNDED（非 PAID/PARTIAL_REFUNDED）即豁免，不再因中间态 un-deduct 而 500；
        // 且回库与终态绑定，重试命中上方 REFUNDED 早退 ⇒ 天然不重复回库（替代旧 C03「prepare 落 flag」的去重）。
        if (prep.restoreInventory() && order.isInventoryDeducted()) {
            hydrateOrderLines(order);
            performWaiveRestore(order);
        } else if (!prep.restoreInventory()) {
            hydrateOrderLines(order);
            applyWaiveInventoryPolicy(order, false);
        }
        order.setStatus(CabinetConstants.ORDER_STATUS_REFUNDED);
        // MA-147：全额退（争议免单/运营全额退款）此前全文零券处理——已核销券不返还、
        // 活动预算永久占用。结清单源在 CouponService，且必须在 save 之前调：
        // 它清 couponId / 把抵扣归零，save 之后只改内存不会落库。
        couponService.settleAfterFullRefund(order);
        orderRepository.save(order);
        // N-002：全额退已清券并归零抵扣，同步平台券成本台账（剩余成本归零、已冲回=原始）。
        platformCouponCostLedgerService.syncCostForOrder(order);
        // V605：责任方读订单行戳记（运营入口渠道退款前落库；续跑 finalize 同路重读）。
        revenueSplitService.voidSplitOnFullRefund(order.getOrderId(), order.getRefundResponsibilityParty());
        // U-B2：服务商模式平台抽成按退款比例回退。与 finalize 同事务落事件台账+
        // RETURN_PENDING，渠道回退由 markRefundReturn 注册 afterCommit（出事务）。
        // prep.refundCents 为本轮净退额（此前部分退已各自回退），不重复计。
        markProviderRefundReturn(order.getOrderId(), prep.refundCents());
        log.info("争议免单退款完成 order={} refund={} channel={} restoreInventory={}",
                order.getOrderId(), prep.refundCents(), order.getPayChannel(), prep.restoreInventory());
        notifyRefundFinalized(order, prep.refundCents());
        return prep.refundCents();
    }

    /** U-B2：全额退事件键与续跑 token 同源（FULL:orderId），重放只累加一次。 */
    private void markProviderRefundReturn(String orderId, int refundCents) {
        if (providerProfitSharingService != null && refundCents > 0) {
            providerProfitSharingService.markRefundReturn(
                    orderId, RefundResumeService.fullToken(orderId), refundCents);
        }
    }

    private void notifyRefundFinalized(CabinetOrder order, int refundCents) {
        if (notificationService == null || refundCents <= 0 || order.getUserId() == null) {
            return;
        }
        notificationService.notifyRefundAfterCommit(order.getUserId(), order.getOrderId(), refundCents,
                true, RefundResumeService.fullToken(order.getOrderId()));
    }

    private void performWaiveRestore(CabinetOrder order) {
        List<RecognizedItem> items = order.getLines().stream()
                .map(l -> new RecognizedItem(l.getSkuId(), l.getQuantity(), 1f))
                .toList();
        var batchBySku = order.getLines().stream()
                .filter(l -> l.getBatchNo() != null && !l.getBatchNo().isBlank())
                .collect(Collectors.toMap(CabinetOrderLine::getSkuId, CabinetOrderLine::getBatchNo, (a, b) -> a, java.util.HashMap::new));
        inventoryService.restoreForOrder(order.getDeviceId(), items, batchBySku, order.getOrderId());
        order.setInventoryDeducted(false);
    }

    private boolean applyWaiveInventoryPolicy(CabinetOrder order, boolean restoreInventory) {
        if (!order.isInventoryDeducted()) {
            return false;
        }
        if (restoreInventory) {
            // 🔴 F3-FIND-1：不在 prepare 落 un-deduct。三段式刻意不开外层事务 ⇒ prepare 独立提交，
            // 此时 status 仍是 PAID，V271 钱货关联 DEFERRED 守卫见「PAID+有行+inventory_deducted=false」即 RAISE ⇒ 500。
            // 回库 + inventory_deducted=false 改由 finalize 与 status=REFUNDED 同事务原子落（见 finalizeWaiveRefund）。
            return false;
        }
        // 仅退款（货已离柜）：只记 kept goods，不动 inventory_deducted ⇒ 与守卫无冲突。
        List<RecognizedItem> items = order.getLines().stream()
                .map(l -> new RecognizedItem(l.getSkuId(), l.getQuantity(), 1f))
                .toList();
        var batchBySku = order.getLines().stream()
                .filter(l -> l.getBatchNo() != null && !l.getBatchNo().isBlank())
                .collect(Collectors.toMap(CabinetOrderLine::getSkuId, CabinetOrderLine::getBatchNo, (a, b) -> a, java.util.HashMap::new));
        inventoryService.recordRefundKeptGoods(
                order.getDeviceId(), items, batchBySku, order.getOrderId());
        return false;
    }

    private void hydrateOrderLines(CabinetOrder order) {
        if (order == null || order.getOrderId() == null) {
            return;
        }
        if (order.getLines() != null && !order.getLines().isEmpty()) {
            return;
        }
        order.setLines(new ArrayList<>(orderLineRepository.findByOrderId(order.getOrderId())));
    }

    private <T> T runWithSessionSettleLock(String sessionId, java.util.function.Supplier<T> action) {
        String lockKey = SettlementService.sessionSettleLockKey(sessionId);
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
