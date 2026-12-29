package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.DeviceSlot;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.service.view.OrderViewAssembler;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 结算订单行 / DTO 共享能力（从 {@link SettlementService} 拆出，切断协作类与 Facade 的循环依赖）。
 */
@Service
public class SettlementOrderSupport {

    private final SkuCatalogMapper skuCatalogRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final DeviceSlotMapper slotRepository;
    private final MerchantSkuPricingService skuPricingService;
    private final MemberService memberService;
    private final CouponService couponService;
    private final RefundPolicyService refundPolicyService;
    private final RevenueSplitService revenueSplitService;
    private final OrderPaymentService orderPaymentService;
    private final SystemConfigService systemConfigService;
    private final OrderViewAssembler orderViewAssembler;
    /** v1 活动定价（CB-082）；单测里常为 null（不启用活动价） */
    private final PromotionPricingService promotionPricingService;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SettlementOrderSupport.class);
    /** 无快照回落现价计数（存量会话/快照抓取失败）；运营可观测，正常应趋零。 */
    static final java.util.concurrent.atomic.AtomicLong PRICE_SNAPSHOT_FALLBACK = new java.util.concurrent.atomic.AtomicLong();
    private com.aicabinet.trade.mapper.ShoppingSessionMapper sessionRepository;
    private PriceSnapshotService priceSnapshotService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPriceSnapshotDeps(com.aicabinet.trade.mapper.ShoppingSessionMapper sessionRepository,
                              PriceSnapshotService priceSnapshotService) {
        this.sessionRepository = sessionRepository;
        this.priceSnapshotService = priceSnapshotService;
    }

    public SettlementOrderSupport(SkuCatalogMapper skuCatalogRepository,
                                  CabinetOrderMapper orderRepository,
                                  CabinetOrderLineMapper orderLineRepository,
                                  DeviceSlotMapper slotRepository,
                                  MerchantSkuPricingService skuPricingService,
                                  MemberService memberService,
                                  CouponService couponService,
                                  RefundPolicyService refundPolicyService,
                                  RevenueSplitService revenueSplitService,
                                  OrderPaymentService orderPaymentService,
                                  SystemConfigService systemConfigService,
                                  OrderViewAssembler orderViewAssembler,
                                  PromotionPricingService promotionPricingService) {
        this.skuCatalogRepository = skuCatalogRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.slotRepository = slotRepository;
        this.skuPricingService = skuPricingService;
        this.memberService = memberService;
        this.couponService = couponService;
        this.refundPolicyService = refundPolicyService;
        this.revenueSplitService = revenueSplitService;
        this.orderPaymentService = orderPaymentService;
        this.systemConfigService = systemConfigService;
        this.orderViewAssembler = orderViewAssembler;
        this.promotionPricingService = promotionPricingService;
    }

    /**
     * 争议改单沿用原单活动决策时的「每单位活动减额」。
     *
     * <p>成交即定价：已下单的 SKU 不应因为后台此刻配了/撤了活动而改变结算价
     * （Shopify 草稿单的 price lock 同形态）。{@code null} 值 = 原单该 SKU **没参加活动**，
     * 改单时也不套用当前活动。</p>
     */
    record PreservedActivity(Long activityId, int discountPerUnitCents) {}

    /** 从原单明细提取「哪个 SKU 参加了哪个活动、每件减多少」，供改单重算沿用。 */
    static Map<String, PreservedActivity> preservedActivityFromLines(List<CabinetOrderLine> lines) {
        Map<String, PreservedActivity> preserved = new java.util.HashMap<>();
        if (lines == null) {
            return preserved;
        }
        for (CabinetOrderLine line : lines) {
            if (line.getSkuId() == null) {
                continue;
            }
            int qty = Math.max(1, line.getQuantity());
            if (line.getActivityId() != null && line.getActivityDiscountCents() > 0) {
                preserved.put(line.getSkuId(),
                        new PreservedActivity(line.getActivityId(), line.getActivityDiscountCents() / qty));
            } else {
                preserved.put(line.getSkuId(), null);
            }
        }
        return preserved;
    }

    void applyItemsToOrder(CabinetOrder order, List<RecognizedItem> items) {
        applyItemsToOrder(order, items, Map.of());
    }

    void applyItemsToOrder(CabinetOrder order, List<RecognizedItem> items,
                           Map<String, PreservedActivity> preservedActivityBySku) {
        // V662 品类快照：争议改单/重结算重建订单行时，原单已有快照的 SKU 沿用
        // 原归属（成交即锁定，同 preserved 活动口径），不因 SKU 中途改品类而
        // 把历史行改归新品类；新单/原快照为空时取下单时目录品类双写。
        Map<String, String> preservedCategoryBySku = new HashMap<>();
        if (order.getLines() != null) {
            for (CabinetOrderLine existing : order.getLines()) {
                if (existing.getSkuId() != null
                        && existing.getCategorySnapshot() != null
                        && !existing.getCategorySnapshot().isBlank()) {
                    preservedCategoryBySku.putIfAbsent(
                            existing.getSkuId(), existing.getCategorySnapshot());
                }
            }
        }
        order.getLines().clear();
        Map<String, String> slotBySku = inferSlotBySku(order.getDeviceId());
        // 价格快照：开门时锁定的目录价为结算基数（会员/活动取优在其上计算），
        // 商户购物中途改价不影响在途会话。无快照（存量会话）回落现价+告警计数。
        Map<String, Integer> priceSnapshot = loadPriceSnapshot(order);
        Map<String, Integer> nearExpirySnapshot = loadNearExpirySnapshot(order);
        long total = 0;
        long originalTotal = 0;
        long activityDiscountTotal = 0;
        long memberDiscountTotal = 0;
        long grossTotal = 0;
        for (RecognizedItem item : items) {
            SkuCatalog sku = skuCatalogRepository.findById(item.skuId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                            ApiMessages.SKU_NOT_FOUND + "：" + item.skuId()));
            // 这里刻意走 2 参重载（每条明细各自取一次策略快照）：本方法只在结算时对**一单的
            // 少量明细**调用，不是商品目录那种 O(N) 热路径；每单额外几次配置查询可忽略，
            // 而少一次重载改动能把改动面收敛在定价服务内部，不动结算链的既有测试桩。
            Integer snapshotPrice = priceSnapshot.get(sku.getSkuId());
            // C4 临期绝对价：快照带临期标记，或无快照时现价 Quote 命中临期。
            // 临期价不再叠会员/活动折扣（券在订单级仍可叠，见 recalculatePayableAfterLineChange）。
            boolean nearExpiryApplied;
            int nearExpiryDiscountPerUnit;
            int listUnitPrice;
            if (snapshotPrice != null && snapshotPrice > 0) {
                listUnitPrice = snapshotPrice;
                nearExpiryApplied = nearExpirySnapshot.containsKey(sku.getSkuId());
                nearExpiryDiscountPerUnit = nearExpiryApplied
                        ? Math.max(0, nearExpirySnapshot.getOrDefault(sku.getSkuId(), 0)) : 0;
            } else {
                MerchantSkuPricingService.PriceQuote quote =
                        skuPricingService.resolveUnitPriceQuote(order.getDeviceId(), sku);
                listUnitPrice = quote.unitPriceCents();
                nearExpiryApplied = quote.nearExpiryApplied();
                nearExpiryDiscountPerUnit = Math.max(0, quote.nearExpiryDiscountPerUnitCents());
            }
            int memberUnitPrice = nearExpiryApplied
                    ? listUnitPrice
                    : memberService.applyMemberPriceDiscount(order.getUserId(), listUnitPrice);
            int unitPrice = memberUnitPrice;
            // MA-029 方案 A（2026-11-02 拍板，①是权威口径）：会员折扣**只体现在单价里**，
            // `member_discount_cents` 落成 Σ(目录价 − 会员价) × 数量 的**留档值**，
            // 不参与应付（应付 = 行合计 − 券）。因此本列与 gross/activity/coupon 一起满足
            //     gross − member − activity − coupon = total
            // 历史上的 ②「把本列当订单级减项再扣一次」已在同批删除，否则等于重复扣减＝少收钱。
            memberDiscountTotal += (long) Math.max(0, listUnitPrice - memberUnitPrice) * item.quantity();
            requireCentsInColumnRange("会员优惠合计", memberDiscountTotal);
            grossTotal += (long) listUnitPrice * item.quantity();
            requireCentsInColumnRange("订单原价合计", grossTotal);
            // v1 活动价（CB-082）：命中则替换单价（只在不低于 1 分且**优于会员价**时生效）；
            // 订单头记 activity_discount_cents ⇒ 结算据此**禁用券**（活动优先）。
            // 改单传 preserved 时按原单决策定价，不再读当前活动（成交即锁定）。
            int baseUnitPrice = unitPrice;
            Long lineActivityId = null;
            long lineActivityDiscount = 0;
            if (preservedActivityBySku.containsKey(sku.getSkuId())) {
                PreservedActivity preserved = preservedActivityBySku.get(sku.getSkuId());
                if (preserved != null) {
                    lineActivityId = preserved.activityId();
                    unitPrice = Math.max(PromotionPricingService.minPriceCents(), baseUnitPrice - preserved.discountPerUnitCents());
                    lineActivityDiscount = (long) (baseUnitPrice - unitPrice) * item.quantity();
                }
            } else if (!nearExpiryApplied) {
                // C4：临期绝对价不叠活动（preserved 历史活动决策除外，成交锁定不追溯改价）。
                // 🔴 会员价与活动价**不叠加、取优**（2026-11-12 拍板，PROJECT_KNOWLEDGE §6.3）：
                // 活动价以**目录价** listUnitPrice 为基价计算，再与会员价取更低者；活动价不优于
                // 会员价时视作未命中（不写 activity_id/不留活动痕）。此前把会员价当活动基价
                // ⇒ 折扣型活动会在会员价上再打一次折，等于双重优惠。
                java.util.Optional<PromotionPricingService.Applied> activity =
                        promotionPricingService == null ? java.util.Optional.empty()
                                : promotionPricingService.resolveBestForOrder(
                                        order.getUserId(), order.getDeviceId(), order.getOrderId(),
                                        sku.getSkuId(), listUnitPrice, memberUnitPrice);
                if (activity.isPresent()) {
                    lineActivityId = activity.get().activityId();
                    unitPrice = activity.get().unitPriceCents();
                    // discountPerUnitCents 已是「相对会员价少收的钱」，与 member 留档一起满足恒等式
                    lineActivityDiscount = (long) activity.get().discountPerUnitCents() * item.quantity();
                }
            }
            // AU-038：金额一律按 long 算再夹进列域（int 分）。此前 unitPrice * quantity 是
            // int 乘法，上报侧 quantity 无上界 ⇒ 溢出为负的行金额/合计，而 chargeOrder 见负额
            // 直接跳过扣款并标 PAID（等于零元白拿），故必须在写入前拒绝。
            long lineAmount = (long) unitPrice * item.quantity();
            requireCentsInColumnRange("订单行金额（SKU " + item.skuId() + "）", lineAmount);
            total += lineAmount;
            requireCentsInColumnRange("订单合计", total);
            originalTotal += (long) baseUnitPrice * item.quantity();
            requireCentsInColumnRange("订单原价合计", originalTotal);
            activityDiscountTotal += lineActivityDiscount;

            CabinetOrderLine line = new CabinetOrderLine();
            line.setSkuId(sku.getSkuId());
            line.setSkuName(sku.getSkuName());
            // V662：品类快照双写（原单快照优先，见方法头 preservedCategoryBySku）
            line.setCategorySnapshot(preservedCategoryBySku.getOrDefault(
                    sku.getSkuId(), sku.getCategory()));
            line.setQuantity(item.quantity());
            line.setUnitPriceCents(unitPrice);
            line.setLineAmountCents((int) lineAmount);
            line.setActivityId(lineActivityId);
            line.setActivityDiscountCents((int) lineActivityDiscount);
            // C4 临期折扣落字段可追溯（留痕值，不参与应付：行单价已是临期绝对价）
            long nearExpiryDiscount = (long) nearExpiryDiscountPerUnit * item.quantity();
            requireCentsInColumnRange("临期折扣合计", nearExpiryDiscount);
            line.setNearExpiryDiscountCents((int) nearExpiryDiscount);
            // M-1：订单行数量按支，unit_cost_cents 是每支快照 ⇒ 目录每件价先折每支
            line.setUnitCostCents(sku.unitCostPerPieceCents());
            line.setConfidence(item.confidence());
            line.setSlotId(slotBySku.get(sku.getSkuId()));
            order.addLine(line);
        }
        order.setOriginalAmountCents((int) originalTotal);
        order.setTotalAmountCents((int) total);
        order.setActivityDiscountCents((int) activityDiscountTotal);
        // MA-029 方案 A：会员优惠留档入账（Σ 目录价 − 会员价 × 数量），配合 V424 的 gross
        // 让恒等式 gross − member − activity − coupon = total 成立；本列不参与任何应付计算。
        order.setMemberDiscountCents((int) memberDiscountTotal);
        order.setGrossAmountCents((int) grossTotal);
    }

    private Map<String, Integer> loadPriceSnapshot(CabinetOrder order) {
        if (sessionRepository == null || priceSnapshotService == null || order.getSessionId() == null) {
            return new HashMap<>();
        }
        try {
            String json = sessionRepository.findById(order.getSessionId())
                    .map(ShoppingSession::getPriceSnapshotJson).orElse(null);
            Map<String, Integer> snapshot = priceSnapshotService.parse(json);
            if (snapshot.isEmpty()) {
                PRICE_SNAPSHOT_FALLBACK.incrementAndGet();
                log.warn("PRICE_SNAPSHOT_MISSING order={} session={} fallback to current price",
                        order.getOrderId(), order.getSessionId());
            }
            return snapshot;
        } catch (Exception e) {
            PRICE_SNAPSHOT_FALLBACK.incrementAndGet();
            log.warn("PRICE_SNAPSHOT_LOAD_FAILED order={} session={}", order.getOrderId(), order.getSessionId(), e);
            return new HashMap<>();
        }
    }

    /** C4：快照临期标记（skuId→每件折扣额）；无快照/旧格式返回空，结算回落现价 Quote。 */
    private Map<String, Integer> loadNearExpirySnapshot(CabinetOrder order) {
        if (sessionRepository == null || priceSnapshotService == null || order.getSessionId() == null) {
            return new HashMap<>();
        }
        try {
            String json = sessionRepository.findById(order.getSessionId())
                    .map(ShoppingSession::getPriceSnapshotJson).orElse(null);
            return priceSnapshotService.parseNearExpiryDiscountPerUnitCents(json);
        } catch (Exception e) {
            log.warn("NEAR_EXPIRY_SNAPSHOT_LOAD_FAILED order={} session={}",
                    order.getOrderId(), order.getSessionId(), e);
            return new HashMap<>();
        }
    }

    /** 金额列域是 int（分）：越界即已溢出风险，显式 400 拒绝而不是写负额落库（AU-038）。 */
    private static void requireCentsInColumnRange(String what, long cents) {
        if (cents < 0 || cents > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    what + "超出可记账金额范围（0~" + Integer.MAX_VALUE + " 分），识别结果被拒：" + cents);
        }
    }

    /**
     * 争议改单后按新明细重算折后应付。
     *
     * <p>MA-029 方案 A（2026-11-02）：<b>应付 = 行合计 − 券</b>。行金额里的单价已是「会员折后 +
     * 活动折后」，会员/活动折扣都在行内生效过一次，因此 {@code member_discount_cents} 只作留档
     * （沿用旧口径夹取，防止脏数据把留档撑爆），<b>不再当订单级减项</b>——再减一次等于重复扣减＝少收钱。
     */
    void recalculatePayableAfterLineChange(CabinetOrder order) {
        // AU-038 同族：行数多时 mapToInt().sum() 同样会溢出为负，改用 long 累加后夹列域
        long subtotalLong = order.getLines().stream()
                .mapToLong(CabinetOrderLine::getLineAmountCents)
                .sum();
        requireCentsInColumnRange("订单小计", subtotalLong);
        int subtotal = (int) subtotalLong;
        order.setOriginalAmountCents(subtotal);
        int couponDisc = 0;
        // CB-082：活动价与券不叠加（活动优先）。争议改单会按当前活动重定价，
        // 券单若此时命中活动，必须和结算主链/补扣链一样跳过券，否则双折。
        if (order.getActivityDiscountCents() <= 0 && order.getCouponId() != null && subtotal > 0) {
            couponDisc = couponService.discountForOrderCoupon(order.getCouponId(), subtotal);
        }
        order.setCouponDiscountCents(couponDisc);
        // MA-029 后 member_discount_cents 只是留档，不参与应付。夹取到 subtotal−coupon
        // 会让高折扣单（member > subtotal）的留档变小，破坏
        // gross − member − activity − coupon = total 的拆解恒等式。
        order.setMemberDiscountCents(Math.max(0, order.getMemberDiscountCents()));
        order.setTotalAmountCents(Math.max(0, subtotal - couponDisc));
    }

    /**
     * CB-045 拍板（2026-10-15 政府消费券式 + 比例摊）：部分退应付 = 比例摊。
     * 券抵扣按 oldSubtotal→newSubtotal 比例缩减（每元固定摊销、不重算门槛），
     * 券是否返还由 {@link CouponService#settleAfterPartialRefund} 按全额/部分分流处理。
     * 与争议改单的 {@link #recalculatePayableAfterLineChange}（门槛重算式）刻意分开——两链路口径不同。
     *
     * <p>MA-029 方案 A（2026-11-02）：应付 = <b>剩余行合计 − 券</b>；会员/活动折扣都在行金额里
     * 已经生效，不再作为订单级减项。会员档仍按同一比例缩减<b>只为留档</b>，让「退款后优惠拆解」
     * 与剩余商品规模相称。
     */
    void applyProportionalRefundPayable(CabinetOrder order, int oldSubtotal, int newSubtotal) {
        int safeOld = Math.max(0, oldSubtotal);
        int safeNew = Math.max(0, newSubtotal);
        order.setOriginalAmountCents(safeNew);
        int couponDisc = couponService.settleAfterPartialRefund(order, safeOld, safeNew);
        // 券抵扣字段由本方法自持写入（与 settle 返回值恒等，settle 内部写同值冗余但无害）；
        // 不依赖 settle 的隐藏写侧契约（mock 掉 settle 时字段也必须正确）
        order.setCouponDiscountCents(couponDisc);
        int memberDisc = scaleDiscountForPartialRefund(Math.max(0, order.getMemberDiscountCents()),
                safeOld, safeNew);
        order.setMemberDiscountCents(memberDisc);
        // P3：活动留档与会员留档同口径等比缩，否则部分退后拆解展示对不平
        order.setActivityDiscountCents(scaleDiscountForPartialRefund(
                Math.max(0, order.getActivityDiscountCents()), safeOld, safeNew));
        order.setTotalAmountCents(Math.max(0, safeNew - couponDisc));
    }

    /**
     * 比例摊缩放（纯数学）：优惠 × (剩余原价/原价总额)，只减不增。
     * 整数 HALF_UP（不引入 double）：会员/活动留档原值本身按 HALF_UP 产生，与券抵扣的 floor 口径分开。
     */
    static int scaleDiscountForPartialRefund(int priorDiscount, int oldSubtotal, int newSubtotal) {
        if (priorDiscount <= 0 || oldSubtotal <= 0 || newSubtotal <= 0) {
            return 0;
        }
        long scaled = (long) priorDiscount * newSubtotal;
        long rounded = (scaled + oldSubtotal / 2) / oldSubtotal;
        return (int) Math.min(priorDiscount, rounded);
    }

    /** SKU 唯一绑定某货道时回填货道；同一 SKU 出现在多个货道则不推断。 */
    private Map<String, String> inferSlotBySku(String deviceId) {
        Map<String, String> map = new java.util.HashMap<>();
        if (deviceId == null) {
            return map;
        }
        for (DeviceSlot slot : slotRepository.findByIdDeviceId(deviceId)) {
            if (!slot.isEnabled() || slot.getAssignedSkuId() == null || slot.getAssignedSkuId().isBlank()) {
                continue;
            }
            String existing = map.putIfAbsent(slot.getAssignedSkuId(), slot.getSlotCode());
            if (existing != null) {
                map.put(slot.getAssignedSkuId(), null);
            }
        }
        map.values().removeIf(v -> v == null);
        return map;
    }

    static void applyBatchNos(CabinetOrder order, Map<String, String> batchBySku) {
        if (batchBySku == null || batchBySku.isEmpty()) {
            return;
        }
        for (CabinetOrderLine line : order.getLines()) {
            String batch = batchBySku.get(line.getSkuId());
            if (batch != null && !batch.isBlank()) {
                line.setBatchNo(batch);
            }
        }
    }

    /**
     * 仅同包服务在归属校验后调用；勿对 Controller / 跨模块公开，防 IDOR 绕过。
     */
    @Transactional(readOnly = true)
    OrderReadModel getOrderBySession(String sessionId) {
        return orderRepository.findBySessionId(sessionId)
                .map(this::toDto)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
    }

    void replaceOrderLines(CabinetOrder order) {
        orderLineRepository.deleteByOrderId(order.getOrderId());
        if (order.getLines() == null) {
            return;
        }
        for (CabinetOrderLine line : order.getLines()) {
            line.setId(null);
            line.setOrderId(order.getOrderId());
            orderLineRepository.save(line);
        }
    }

    void hydrateOrderLines(CabinetOrder order) {
        if (order == null || order.getOrderId() == null) {
            return;
        }
        if (order.getLines() != null && !order.getLines().isEmpty()) {
            return;
        }
        order.setLines(new java.util.ArrayList<>(orderLineRepository.findByOrderId(order.getOrderId())));
    }

    OrderReadModel toDto(CabinetOrder order) {
        hydrateOrderLines(order);
        String refundPolicy = refundPolicyService != null
                ? refundPolicyService.resolveForDevice(order.getDeviceId()).name()
                : null;
        String splitStatus = revenueSplitService.findStatusByOrderId(order.getOrderId()).orElse(null);
        return orderViewAssembler.applyPaymentLedger(
                orderViewAssembler.assembleDetail(
                        order,
                        order.getLines(),
                        splitStatus,
                        resolvePaidAt(order),
                        refundPolicy,
                        null),
                orderPaymentService.chargedCompletedCents(order.getOrderId()),
                orderPaymentService.refundedCompletedCents(order.getOrderId()));
    }

    private Instant resolvePaidAt(CabinetOrder order) {
        String status = order.getStatus();
        if (status == null
                || "PENDING".equals(status)
                || "CANCELLED".equals(status)
                || CabinetConstants.ORDER_STATUS_FAILED.equals(status)) {
            return null;
        }
        String opId = order.getPaymentOperationId();
        if (opId != null && !opId.isBlank()) {
            Instant at = orderPaymentService.findOperationCreatedAt(opId).orElse(null);
            if (at != null) {
                return at;
            }
        }
        return order.getCreatedAt();
    }
}
