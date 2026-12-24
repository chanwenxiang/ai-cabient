package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.util.BizIds;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 结算落单与扣款（从 {@link SettlementService} 拆出，降低上帝类体积）。
 * toDto / applyItems / applyBatchNos / gravity 等委托 {@link SettlementOrderSupport}。
 */
@Service
public class SettlementOrderFinalizeService {

    private static final Logger log = LoggerFactory.getLogger(SettlementOrderFinalizeService.class);

    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final DeviceValidationService deviceValidationService;
    private final InventoryService inventoryService;
    private final OrderPaymentService orderPaymentService;
    private final UserValidationService userValidationService;
    private final CouponService couponService;
    private final MemberService memberService;
    private final RevenueSplitService revenueSplitService;
    private final NotificationService notificationService;
    private final DisplaySnapshotHelper displaySnapshotHelper;
    private final OpsExceptionService opsExceptionService;
    /** 记欠款风控事件（让逃单在运营台可见）。 */
    private final RiskControlService riskControlService;
    /** hold 表权威读取（AP-02 修复：session 快照可能被同事务旧副本覆盖，读侧不信任它）。 */
    private final ConsumerPreauthService consumerPreauthService;
    private final SettlementOrderSupport orderSupport;
    /** N-002：平台券成本台账（自营柜机用券订单实收时入账，只记账不动分账）。 */
    private final PlatformCouponCostLedgerService platformCouponCostLedgerService;
    /** 经 Spring 代理调用本类的短事务方法，避免自调用失效。 */
    private final SettlementOrderFinalizeService self;
    /** V621：增长成本台账（可选 setter 注入，避免改构造器签名打挂测试桩）。 */
    private GrowthCostLedgerService growthCostLedgerService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGrowthCostLedgerService(GrowthCostLedgerService growthCostLedgerService) {
        this.growthCostLedgerService = growthCostLedgerService;
    }

    public SettlementOrderFinalizeService(ShoppingSessionMapper sessionRepository,
                                          CabinetOrderMapper orderRepository,
                                          CabinetOrderLineMapper orderLineRepository,
                                          DeviceValidationService deviceValidationService,
                                          InventoryService inventoryService,
                                          OrderPaymentService orderPaymentService,
                                          UserValidationService userValidationService,
                                          CouponService couponService,
                                          MemberService memberService,
                                          RevenueSplitService revenueSplitService,
                                          NotificationService notificationService,
                                          DisplaySnapshotHelper displaySnapshotHelper,
                                          SettlementOrderSupport orderSupport,
                                          OpsExceptionService opsExceptionService,
                                          RiskControlService riskControlService,
                                          ConsumerPreauthService consumerPreauthService,
                                          PlatformCouponCostLedgerService platformCouponCostLedgerService,
                                          @Lazy SettlementOrderFinalizeService self) {
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.deviceValidationService = deviceValidationService;
        this.inventoryService = inventoryService;
        this.orderPaymentService = orderPaymentService;
        this.userValidationService = userValidationService;
        this.couponService = couponService;
        this.memberService = memberService;
        this.revenueSplitService = revenueSplitService;
        this.notificationService = notificationService;
        this.displaySnapshotHelper = displaySnapshotHelper;
        this.orderSupport = orderSupport;
        this.opsExceptionService = opsExceptionService;
        this.riskControlService = riskControlService;
        this.consumerPreauthService = consumerPreauthService;
        this.platformCouponCostLedgerService = platformCouponCostLedgerService;
        this.self = self;
    }

    /**
     * 落单编排（F3b 拆段）：prepare（短事务落单/扣库存）→ charge（事务外渠道 HTTP）
     * → finalize（短事务收口分账/券/会话）。
     *
     * <p>为什么必须拆：旧实现整段在一个 {@code @Transactional} 里，渠道 HTTP 期间一直持有
     * {@code shopping_session}/订单行锁；弱网时锁被钉住，重试还会换 orderId 再扣。
     * 拆段后「渠道已扣、本地后续失败」由 CHARGE_PENDING 痕迹 + 对账兜底，订单落 PENDING 走补缴
     * （2026-11-18 用户拍板语义）；重试的幂等由 `CHARGE:S:<sessionId>` 键保证。</p>
     */
    OrderReadModel finalizeOrder(ShoppingSession session,
                                 List<RecognizedItem> items) {
        SettlementPrep prep = self.prepareSettlement(session, items);
        if (prep.earlyDto() != null) {
            return prep.earlyDto();
        }
        CabinetOrder order = prep.order();
        try {
            orderPaymentService.chargeOrder(order);
        } catch (BalanceInsufficientException e) {
            // 信号化不足：扣款已发出但没收到回执，欠款原因与普通失败不同
            return self.settleAsPending(session, order, e.getMessage(), "CHARGE_UNCONFIRMED");
        } catch (ResponseStatusException e) {
            if (!isInsufficientBalance(e)) {
                // 🔴 P1-22（2026-12-05）：渠道**硬失败**时订单不能停在「PAID 但无流水」。
                //
                // 根因链：prepareSettlement 在**扣款之前**就把 status 置为 PAID 并 save（REQUIRES_NEW
                // 已提交）—— 这是并发幂等所需（先落单，后到者按 sessionId 命中 existing）。
                // 但 chargeOrder 抛非余额不足异常时，原实现直接 throw，订单留在 PAID 且一条
                // payment_operation 都没有；重试时 prepareSettlement 的 existing 分支会直接返回
                // 这个 PAID 订单的 DTO ⇒ 「钱没扣、单已付」被永久固化，再也走不到扣款。
                //
                // 修法：硬失败即把 PAID 回退成 PENDING 并记风控事件，再抛出。
                // **刻意不动金额与券**（不复用 settleAsPending 的 clearCouponSelection）——
                // 订单金额是按券算好的，清券会让「订单总额」与「优惠券明细」对不上；
                // 用户看到的仍是同一笔商品与同一金额，只是状态回到未付。
                self.downgradePaidAfterChargeFailure(order, e);
                throw e;
            }
            return self.settleAsPending(session, order, e.getMessage(), "CHARGE_FAILED");
        }
        OrderReadModel dto = self.finalizePaidSettlement(session, order, prep.coupon());
        // 🔴 券核销移到 finalize 事务提交之后（自等待死锁根治，见 markUsedAfterFinalize）：
        // finalizePaidSettlement 是 REQUIRES_NEW，返回即已提交、cabinet_order 锁已释放，
        // 此时再核销券不会因 user_coupon.order_id 的 FK 校验去等 cabinet_order 锁。
        markUsedAfterFinalize(order, prep.coupon());
        // 痕迹收口放在 finalize 事务提交之后：finalize 失败则保持 PENDING 供对账捞取，
        // 绝不出现「痕迹 FINALIZED、本地却没记账」的不可见缺口。
        try {
            orderPaymentService.finalizeChargePending(order.getOrderId(), order.getPayTradeNo());
        } catch (Exception e) {
            log.warn("finalize charge trace failed after settle order={}", order.getOrderId(), e);
        }
        return dto;
    }

    /**
     * 结算收口后的券核销，独立于 {@link #finalizePaidSettlement} 的 REQUIRES_NEW 事务执行。
     *
     * <p>为什么拆出来（自等待死锁根治，2026-12-03）：{@code markUsed} 是 REQUIRES_NEW，
     * 且 {@code user_coupon.order_id} 有 FK 到 {@code cabinet_order.order_id}
     * （{@code pg_constraint.user_coupon_order_id_fkey}）。若在 finalizePaidSettlement 事务内同步
     * 调用，本事务已 {@code UPDATE cabinet_order} 持行锁，markUsed 挂起本事务另开事务去
     * {@code UPDATE user_coupon}，其 FK 校验要读 cabinet_order 行 ⇒ 等本事务释放 ⇒ 自等待死锁。
     * 移到收口事务提交后执行，父事务锁已释放，不再交叉。
     *
     * <p>语义对齐审计批次4（P0-5 降级后的健壮性建议）：券核销失败不回滚已成功扣款——券未核销
     * 的后果是「券可再次使用」，比整笔结算失败（货款两空需人工）轻；留 HIGH 痕迹交运营处理。
     */
    private void markUsedAfterFinalize(CabinetOrder order, CouponService.BestCoupon appliedCoupon) {
        if (appliedCoupon == null) {
            return;
        }
        try {
            couponService.markUsed(
                    order.getUserId(),
                    appliedCoupon.couponId(),
                    order.getOrderId(),
                    order.getDeviceId(),
                    order.getCouponDiscountCents()
            );
        } catch (Exception e) {
            log.error("coupon markUsed failed after charge orderId={} couponId={}",
                    order.getOrderId(), appliedCoupon.couponId(), e);
            opsExceptionService.report("COUPON_MARKUSED_FAILED", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            order.getDeviceId(), order.getSessionId(), order.getOrderId(), order.getUserId()),
                    "券核销失败（扣款已完成）", "orderId=" + order.getOrderId()
                            + " couponId=" + appliedCoupon.couponId() + " err=" + e.getMessage());
        }
    }

    /** prepare 结果：未支付时直接带回可返回的 DTO。 */
    record SettlementPrep(CabinetOrder order, CouponService.BestCoupon coupon, OrderReadModel earlyDto) {}

    /** 短事务①：落单 + 扣库存 + 绑券（不接触渠道）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SettlementPrep prepareSettlement(ShoppingSession session, List<RecognizedItem> items) {
        // CONCURRENCY: findBySessionId 幂等判重 + deductForOrder 原子扣库存（条件 UPDATE）。
        // 并发/重投同一 sessionId 时，先到者落单、后到者命中 existing 直接返回，不会重复扣库存。
        // 幂等：并发/重投时已有订单直接返回（旧 settleManual 的重复判定移到这里，
        // 因为它现在不在事务里，读-判-写必须收进 prepare 的短事务）。
        var existing = orderRepository.findBySessionId(session.getSessionId());
        if (existing.isPresent()) {
            return new SettlementPrep(existing.get(), null, orderSupport.toDto(existing.get()));
        }
        deviceValidationService.ensureSettlementAllowed(session.getDeviceId());
        CabinetOrder order = buildOrder(session, items);
        // v1 活动（CB-082）：命中活动价的订单**禁用券**（用户 2026-11-01 拍板：活动优先）
        CouponService.BestCoupon appliedCoupon = order.getActivityDiscountCents() > 0
                ? null
                : selectBestCouponForOrder(order);
        boolean unpaid = detectUnpaidBeforeCharge(session, order);
        if (unpaid) {
            appliedCoupon = null;
            clearCouponSelection(order);
        }
        var batchBySku = inventoryService.deductForOrder(
                session.getDeviceId(), items, order.getOrderId());
        SettlementOrderSupport.applyBatchNos(order, batchBySku);
        order.setInventoryDeducted(true);
        order.setStatus(unpaid ? "PENDING" : "PAID");
        // Persist order before charge/coupon mark — payment_operation & user_coupon FK to cabinet_order
        orderRepository.save(order);
        persistOrderLines(order);

        if (unpaid) {
            // 🔴 记风控事件：欠款在风控台必须可见（此前完全隐形，运营既没法催缴也没法统计）
            riskControlService.onUnpaidOrderCreated(order.getUserId(), order.getDeviceId(),
                    order.getOrderId(), "PRE_CHARGE", order.getTotalAmountCents());
            return new SettlementPrep(order, null, finishUnpaidOrder(session, order));
        }
        return new SettlementPrep(order, appliedCoupon, null);
    }

    /**
     * 短事务③：钱已到账后的收口（冻结毛额 / 券核销 / 分账 / 会话绑定 / 会员与通知）。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OrderReadModel finalizePaidSettlement(ShoppingSession session, CabinetOrder order,
                                          CouponService.BestCoupon appliedCoupon) {
        // CONCURRENCY: REQUIRES_NEW 短事务 + 幂等。prepareSettlement 已落单（按 sessionId 幂等
        // 判重），本收口事务只做「已收款后果」的增量写，无跨请求共享可变的读-判-写竞争；券核销
        // 的并发由 CouponService.markUsed 内部 runWithCouponUseLock（Redis 锁）+ findByIdForUpdate
        // （行锁）保证，且已移出本事务（见 markUsedAfterFinalize）。
        // F-9（CB-057）：钱已收到 ⇒ 立刻冻结毛额。此后 total 会被部分退款摊薄、
        // 被争议改单回写，佣金基数只认这一列，不再跟着 total 漂。
        orderPaymentService.freezePaidAmount(order);
        orderRepository.save(order);
        // 🔴 券核销已移出本事务（见 finalizeOrder 的 markUsedAfterFinalize）：markUsed 是
        //   REQUIRES_NEW，而 user_coupon.order_id 有 FK 到 cabinet_order.order_id
        //   （pg_constraint.user_coupon_order_id_fkey）——若在本 REQUIRES_NEW 事务内同步调，
        //   本事务已 UPDATE cabinet_order 持行锁，markUsed 挂起本事务另开事务去 UPDATE
        //   user_coupon，FK 校验要读 cabinet_order 行 ⇒ 等本事务释放 ⇒ 自等待死锁
        //   （SettlementComboMatrixE2ETest 组合链 2026-12-03 复现，pg_locks 实证 PID68
        //   UPDATE cabinet_order idle-in-transaction、PID69 UPDATE user_coupon 等 transactionid）。
        //   移到 finalize 事务提交后执行：cabinet_order 锁已释放，FK 校验通过。
        // recordSplit 刻意**不**包 try：分账/钱包入账是资金动作，失败必须随本事务整体
        // 回滚（订单已落库、扣款已完成，由对账/补记收敛，不能静默无分账）。
        revenueSplitService.recordSplit(order);
        // N-002：已实收单（非 PENDING 支付分/欠款）在实收确认点落平台券成本台账；
        // 只记账，不改分账基数/月结口径；非自营/无券在服务内自行跳过。
        platformCouponCostLedgerService.recordOnCollected(order);
        // V621：增长成本台账同点入账（活动/会员折扣/券来源拆分，只记账不改分账月结）
        if (growthCostLedgerService != null) {
            growthCostLedgerService.recordOrderDiscounts(order);
        }
        session.setOrderId(order.getOrderId());
        sessionRepository.save(session);
        // R20-2（2026-11-13）：会员消费统计/返积分与 order_paid 通知都属「已收款」的后果，
        // 与商户入账同源（OrderCollectionGate）。支付分腿此刻是 PENDING——微信还没扣到钱，
        // 若照常发放，用户 EXPIRED/REVOKED 之后手里还留着积分与「已支付」通知，而取消路径
        // 全仓没有任何追回动作。善后改由实收确认点执行：DONE 回调
        // （PayScoreOrderNotifyService.handlePaid）或补缴成功（UnpaidOrderService.collect）。
        // onOrderPaid 自身以 ORDER 流水的 orderId 做幂等（MemberService:218），重进不会双发。
        if (OrderCollectionGate.collected(order)) {
            try {
                memberService.onOrderPaid(session.getUserId(), order.getTotalAmountCents(), order.getOrderId());
            } catch (Exception e) {
                log.warn("member stats update failed order={}", order.getOrderId(), e);
            }
            // 2026-12-07 用户拍板：0 元零结单不发「消费成功通知」——用户看到「消费成功 0 元」易误解为已扣款。
            // 会员统计仍照发（0 元对累计消费无影响，且保持既有口径）；只抑制通知本身。
            if (order.getTotalAmountCents() > 0) {
                try {
                    notificationService.notifyConsumer(
                            session.getUserId(),
                            "order_paid",
                            Map.of("orderId", order.getOrderId(), "amount", yuan(order.getTotalAmountCents())),
                            "ORDER",
                            order.getOrderId());
                } catch (Exception e) {
                    log.warn("order paid notification failed order={}", order.getOrderId(), e);
                }
            } else {
                log.info("skip order_paid notification for zero-amount order={}", order.getOrderId());
            }
        } else {
            log.info("deferred member-stats and order_paid notify (uncollected order) "
                            + "order={} status={} channel={}",
                    order.getOrderId(), order.getStatus(), order.getPayChannel());
        }
        log.info("settled session={} order={} amount={} couponDiscount={} channel={}",
                session.getSessionId(), order.getOrderId(), order.getTotalAmountCents(),
                order.getCouponDiscountCents(), order.getPayChannel());
        return orderSupport.toDto(order);
    }

    /**
     * P1-22：渠道硬失败后把订单从 PAID 回退成 PENDING。
     *
     * <p>为什么必须回退：PAID 在系统里等于「钱已到账」。扣款根本失败却留 PAID ⇒ 用户看到已付、
     * 运营看报表也已付，而 payment_operation 里没有任何流水；重试又因 sessionId 幂等直接返回
     * 这个 PAID 单，永远不会重新扣款。
     *
     * <p>为什么 {@code REQUIRES_NEW}：调用它的外层（finalizeOrder）无事务，但回退必须**独立提交** ——
     * 否则紧随其后抛出的异常会把回退一起回滚。
     *
     * <p>为什么先重读再判 {@code PAID}：并发补缴可能已把这单推进成 COMPLETED，
     * 此时**绝不能**把它打回 PENDING。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void downgradePaidAfterChargeFailure(CabinetOrder order, ResponseStatusException cause) {
        CabinetOrder fresh = orderRepository.findById(order.getOrderId()).orElse(null);
        if (fresh == null) {
            return;
        }
        if (!"PAID".equals(fresh.getStatus())) {
            log.info("charge hard failed but order no longer PAID, keep as-is order={} status={}",
                    fresh.getOrderId(), fresh.getStatus());
            return;
        }
        // 🔴 终态降级必须 CAS（纪律 6）：上面的读-判-写挡不住「读完 PAID、写入前并发补缴已把单
        // 推进成 COMPLETED」的 TOCTOU 窗口，裸 updateById 会把已收口的单覆盖回 PENDING。
        // 只在仍是 PAID 时改，0 行 = 已被并发推进，本方法放弃（不重试、不覆盖）。
        // 用 UpdateWrapper（列名字符串）而非 LambdaUpdateWrapper：后者要 MyBatis-Plus 的 lambda
        // 缓存，纯单测（mapper 被 mock、实体未注册）会抛「can not find lambda cache」。
        int rows = orderRepository.update(null, new UpdateWrapper<CabinetOrder>()
                .set("status", "PENDING")
                .set("updated_at", Instant.now())
                .eq("order_id", fresh.getOrderId())
                .eq("status", "PAID"));
        if (rows == 0) {
            log.info("charge hard failed but order left PAID concurrently, keep as-is order={}",
                    fresh.getOrderId());
            return;
        }
        // 内存对象同步（调用方可能继续用 order 组装响应）
        order.setStatus("PENDING");
        riskControlService.onUnpaidOrderCreated(fresh.getUserId(), fresh.getDeviceId(),
                fresh.getOrderId(), "CHARGE_HARD_FAILED", fresh.getTotalAmountCents());
        log.error("charge HARD FAILED, order downgraded PAID→PENDING order={} amount={} cause={}",
                fresh.getOrderId(), fresh.getTotalAmountCents(),
                cause == null ? "(null)" : cause.getReason());
    }

    /** 短事务③'：扣款失败/结果不明 → 落 PENDING，交补缴或对账，不把整笔结算判死。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OrderReadModel settleAsPending(ShoppingSession session, CabinetOrder order,
                                   String reason, String phase) {
        clearCouponSelection(order);
        markPendingAndDropCoupon(order);
        riskControlService.onUnpaidOrderCreated(order.getUserId(), order.getDeviceId(),
                order.getOrderId(), phase, order.getTotalAmountCents());
        session.setOrderId(order.getOrderId());
        sessionRepository.save(session);
        log.info("unpaid order after charge fail session={} order={} amount={} reason={} phase={}",
                session.getSessionId(), order.getOrderId(), order.getTotalAmountCents(), reason, phase);
        return orderSupport.toDto(order);
    }

    /** 余额不足时预判为待支付（优惠券延后核销）。 */
    private boolean detectUnpaidBeforeCharge(ShoppingSession session, CabinetOrder order) {
        if (userValidationService.canChargeViaPasswordFree(session.getUserId(), session.getEntryChannel())) {
            return false;
        }
        try {
            // 🔴 AP-02 修复（2026-12-08）：hold 以 consumer_preauth_hold 表为准，不再读 session 快照。
            // 实锤链：开门事务里 doFreezeForOpen 在 reload 副本上写快照并 save，调用方随后用旧副本
            // transition 整行覆盖回 0/NONE（冻结行/账户 frozen 幸存）⇒ 此处读快照得 hold=0 ⇒
            // validate 的 spendable=balance-frozen+hold 少算冻结额度 ⇒ 「可用+冻结恰好够」被误落
            // PENDING 欠款（user 20 ¥3 买 ¥3 被自家 ¥0.10 冻结挤成欠款）。hold 表行在同事务必然
            // 已提交（detect 运行时冻结早已落库），以它为准与 validate 语义（F1-B capture 保留）同源。
            int hold = consumerPreauthService.frozenHoldCents(session.getSessionId());
            userValidationService.validateSufficientBalanceForCharge(
                    session.getUserId(), order.getTotalAmountCents(), hold);
            return false;
        } catch (BalanceInsufficientException e) {
            return true;
        }
    }

    private OrderReadModel finishUnpaidOrder(ShoppingSession session, CabinetOrder order) {
        session.setOrderId(order.getOrderId());
        sessionRepository.save(session);
        log.info("unpaid order created session={} order={} amount={}",
                session.getSessionId(), order.getOrderId(), order.getTotalAmountCents());
        return orderSupport.toDto(order);
    }

    /**
     * 尝试扣款；余额不足时转 PENDING 并返回 false（订单已落库）。
     * 其他支付异常继续抛出。
     */
    private boolean tryChargeSettledOrder(ShoppingSession session, CabinetOrder order) {
        try {
            orderPaymentService.chargeOrder(order);
            return true;
        } catch (BalanceInsufficientException e) {
            // F1-B：预授权冲抵已保留、差额转待支付——事务未被毒化（chargeOrder noRollbackFor），
            // 「capture 保留 + PENDING」按设计意图达成（不再 500+假争议）
            return finishUnpaidOrderAfterCharge(session, order, e.getMessage());
        } catch (ResponseStatusException e) {
            if (!isInsufficientBalance(e)) {
                throw e;
            }
            // 扣款失败转待支付：同样不占券，补扣时再选
            clearCouponSelection(order);
            markPendingAndDropCoupon(order);
            // 🔴 记风控事件（阶段=CHARGE_FAILED：已尝试扣款但失败，与 PRE_CHARGE 语义不同）
            riskControlService.onUnpaidOrderCreated(order.getUserId(), order.getDeviceId(),
                    order.getOrderId(), "CHARGE_FAILED", order.getTotalAmountCents());
            session.setOrderId(order.getOrderId());
            sessionRepository.save(session);
            log.info("unpaid order after charge fail session={} order={} amount={}",
                    session.getSessionId(), order.getOrderId(), order.getTotalAmountCents());
            return false;
        }
    }

    /** F1-B：chargeOrder 信号化不足后的 PENDING 收尾（与 catch 路径共用）。 */
    private boolean finishUnpaidOrderAfterCharge(ShoppingSession session, CabinetOrder order, String reason) {
        clearCouponSelection(order);
        markPendingAndDropCoupon(order);
        // 🔴 记风控事件（信号化不足：扣款已发出但没收到回执，欠款原因与前两者都不同）
        riskControlService.onUnpaidOrderCreated(order.getUserId(), order.getDeviceId(),
                order.getOrderId(), "CHARGE_UNCONFIRMED", order.getTotalAmountCents());
        session.setOrderId(order.getOrderId());
        sessionRepository.save(session);
        log.info("unpaid order after charge fail session={} order={} amount={} reason={}",
                session.getSessionId(), order.getOrderId(), order.getTotalAmountCents(), reason);
        return false;
    }

    private static String yuan(int cents) {
        return java.math.BigDecimal.valueOf(cents, 2).toPlainString();
    }

    private static boolean isInsufficientBalance(ResponseStatusException e) {
        if (e.getStatusCode() != HttpStatus.PRECONDITION_FAILED) {
            return false;
        }
        String reason = e.getReason();
        return reason != null && (reason.contains("余额") || reason.toLowerCase().contains("insufficient"));
    }

    /** Pick preferred or best coupon and rewrite payable; caller must markUsed after order is persisted (FK). */
    private CouponService.BestCoupon selectBestCouponForOrder(CabinetOrder order) {
        int subtotal = order.getTotalAmountCents();
        order.setOriginalAmountCents(subtotal);
        if (subtotal <= 0 || order.getUserId() == null) {
            return null;
        }
        Long preferred = null;
        if (order.getSessionId() != null) {
            preferred = sessionRepository.findById(order.getSessionId())
                    .map(ShoppingSession::getPreferredCouponId)
                    .orElse(null);
        }
        // 🔴 V319：必须传 deviceId —— 不传则范围判定会被跳过（deviceId=null ⇒ 不限制），
        //    「券限某商户/某柜机」就永远不会生效。
        var best = couponService.selectPreferredOrBest(
                order.getUserId(), preferred, subtotal, order.getDeviceId());
        if (best.isEmpty()) {
            return null;
        }
        var pick = best.get();
        int discount = Math.min(pick.discountCents(), subtotal);
        order.setCouponId(pick.couponId());
        order.setCouponDiscountCents(discount);
        order.setTotalAmountCents(Math.max(0, subtotal - discount));
        log.info("applied coupon order={} couponId={} preferred={} discount={} payable={}",
                order.getOrderId(), pick.couponId(), preferred, discount, order.getTotalAmountCents());
        return pick;
    }

    /**
     * 转待支付的落库（MA-067）：{@code save} 走 MP 的 {@code updateById}，**null 字段被跳过** ⇒
     * 只把实体上的 couponId 置空根本落不到库，必须再发一条显式 UPDATE。否则留下
     * 「券已绑单但未核销」的悬空态（user_coupon 仍 UNUSED，而订单带着 coupon_id），
     * 后续按 {@code order.getCouponId()} 重算折扣的链路会对一张没收的券再折一次。
     */
    private void markPendingAndDropCoupon(CabinetOrder order) {
        order.setStatus("PENDING");
        orderRepository.save(order);
        orderRepository.clearOrderCouponSelection(order.getOrderId(), order.getTotalAmountCents(), Instant.now());
    }

    /**
     * 待支付不占券：还原应付为**折前**金额并清空券字段。
     *
     * <p>折前金额必须按 {@code total + couponDiscount} 取：活动单在选券前就跳过
     * {@link #selectBestCouponForOrder}，其 {@code originalAmountCents} 仍是活动前合计
     * （会员价合计）。若直接用它还原，PENDING 会把活动优惠也一起还原掉，导致待支付金额、
     * 风控事件和催缴短信都虚高一个活动优惠额。</p>
     *
     * <p>🔴 本方法只改内存对象：订单**已 insert 过**时调用方必须再走
     * {@link #markPendingAndDropCoupon}（MA-067），否则 {@code updateById} 跳过 null，
     * 库里的 coupon_id 清不掉。</p>
     */
    static void clearCouponSelection(CabinetOrder order) {
        int original = order.getTotalAmountCents() + Math.max(0, order.getCouponDiscountCents());
        if (original <= 0) {
            original = Math.max(0, order.getOriginalAmountCents());
        }
        order.setCouponId(null);
        order.setCouponDiscountCents(0);
        order.setTotalAmountCents(Math.max(0, original));
        order.setOriginalAmountCents(Math.max(0, original));
    }

    private CabinetOrder buildOrder(ShoppingSession session,
                                    List<RecognizedItem> items) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId(BizIds.nextNumeric());
        order.setSessionId(session.getSessionId());
        order.setUserId(session.getUserId());
        order.setDeviceId(session.getDeviceId());
        displaySnapshotHelper.stampOrderSnapshot(order);
        order.setStatus("PAID");
        orderSupport.applyItemsToOrder(order, items);
        return order;
    }

    private void persistOrderLines(CabinetOrder order) {
        if (order.getLines() == null || order.getLines().isEmpty()) {
            return;
        }
        for (CabinetOrderLine line : order.getLines()) {
            line.setOrderId(order.getOrderId());
            orderLineRepository.save(line);
        }
    }
}
