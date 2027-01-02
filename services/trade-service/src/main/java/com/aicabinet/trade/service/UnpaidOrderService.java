package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CancelUnpaidOrderRequest;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.UnpaidOrderActionResultDto;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.AdminAuditLog;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import com.aicabinet.trade.wechat.MiniAppTarget;

@Service
public class UnpaidOrderService {
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_PENDING = "PENDING";
    /** 催缴窄带分页大小 / 单轮上限（活动日一小时订单量突增时的内存与查询护栏）。 */
    private static final int BAND_PAGE_SIZE = 200;
    private static final int BAND_MAX_ROWS = 2000;
    private static final String ORDER = "ORDER";


    private static final Logger log = LoggerFactory.getLogger(UnpaidOrderService.class);
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"));
    private static final long REMIND_COOLDOWN_MINUTES = 30;

    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final UserInfoMapper userInfoRepository;
    private final AdminAuditLogMapper auditLogRepository;
    private final InventoryService inventoryService;
    private final OrderPaymentService orderPaymentService;
    private final RevenueSplitService revenueSplitService;
    private final MemberService memberService;
    private final CouponService couponService;
    private final MerchantScopeService merchantScopeService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final RiskControlService riskControlService;
    private final SystemConfigService systemConfigService;
    private final WeChatMiniAppClient weChatMiniAppClient;
    private final WeChatMiniAppProperties weChatMiniAppProperties;
    private final SettlementService settlementService;
    private final ConsumerPreauthService consumerPreauthService;
    private final NotificationService notificationService;
    private final DistributedLockService distributedLockService;
    private final ApiRateLimitService apiRateLimitService;
    private final OpsExceptionService opsExceptionService;
    /** V496 后允许开门期支付分单无 orderId；这里盯长期未关联的孤儿单。 */
    private final com.aicabinet.trade.mapper.PayScoreOrderMapper payScoreOrderMapper;
    private final UnpaidDunningService unpaidDunningService;
    private final TransactionTemplate requiresNewTx;
    /** N-002：补缴/净额覆盖实收确认后落平台券成本台账。 */
    private final PlatformCouponCostLedgerService platformCouponCostLedgerService;

    public UnpaidOrderService(CabinetOrderMapper orderRepository,
                              CabinetOrderLineMapper orderLineRepository,
                              UserInfoMapper userInfoRepository,
                              AdminAuditLogMapper auditLogRepository,
                              InventoryService inventoryService,
                              OrderPaymentService orderPaymentService,
                              RevenueSplitService revenueSplitService,
                              MemberService memberService,
                              CouponService couponService,
                              MerchantScopeService merchantScopeService,
                              PermissionService permissionService,
                              AdminAuditService auditService,
                              RiskControlService riskControlService,
                              SystemConfigService systemConfigService,
                              WeChatMiniAppClient weChatMiniAppClient,
                              WeChatMiniAppProperties weChatMiniAppProperties,
                              @Lazy SettlementService settlementService,
                              ConsumerPreauthService consumerPreauthService,
                              NotificationService notificationService,
                              DistributedLockService distributedLockService,
                              ApiRateLimitService apiRateLimitService,
                              OpsExceptionService opsExceptionService,
                              UnpaidDunningService unpaidDunningService,
                              PlatformTransactionManager transactionManager,
                              com.aicabinet.trade.mapper.PayScoreOrderMapper payScoreOrderMapper,
                              PlatformCouponCostLedgerService platformCouponCostLedgerService) {
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.userInfoRepository = userInfoRepository;
        this.auditLogRepository = auditLogRepository;
        this.inventoryService = inventoryService;
        this.orderPaymentService = orderPaymentService;
        this.revenueSplitService = revenueSplitService;
        this.memberService = memberService;
        this.couponService = couponService;
        this.merchantScopeService = merchantScopeService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.riskControlService = riskControlService;
        this.systemConfigService = systemConfigService;
        this.weChatMiniAppClient = weChatMiniAppClient;
        this.weChatMiniAppProperties = weChatMiniAppProperties;
        this.settlementService = settlementService;
        this.consumerPreauthService = consumerPreauthService;
        this.notificationService = notificationService;
        this.distributedLockService = distributedLockService;
        this.apiRateLimitService = apiRateLimitService;
        this.opsExceptionService = opsExceptionService;
        this.payScoreOrderMapper = payScoreOrderMapper;
        this.unpaidDunningService = unpaidDunningService;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.platformCouponCostLedgerService = platformCouponCostLedgerService;
    }

    /**
     * 催付：微信订阅消息在事务外发送，避免占用 DB 连接等待渠道。
     *
     * <p>V325：<b>新增短信通道</b>（{@link UnpaidDunningService#remindBySms}）。
     * 原因（CB-003）：微信订阅消息<b>需用户主动订阅</b> ⇒ 最该被催的逃单者恰恰收不到；
     * {@code user_info} 必有手机号（登录要短信验证码），短信是唯一无条件可达通道。
     *
     * <p>微信与短信都尝试：微信已订阅时命中率高，短信是无条件兜底。
     */
    public UnpaidOrderActionResultDto remind(Long operatorId, String orderId) {
        permissionService.requirePermission(operatorId, "ops:order:remind");
        CabinetOrder order = requirePendingScoped(operatorId, orderId);
        if (recentlyReminded(orderId)) {
            return new UnpaidOrderActionResultDto(orderId, order.getStatus(),
                    "30 分钟内已催付，请稍后再试", false, false);
        }
        UserInfo user = userInfoRepository.findById(order.getUserId()).orElse(null);
        boolean sent = false;
        String message;
        // 2026-12-07 用户拍板：优先走**公众号专用模板**（字段 thing6 商品/character_string1 订单号/
        // amount2 金额/time4 时间），发不出去（未关注/未配模板）才回退小程序订阅消息。
        // P1-2（2026-12-31）：催缴金额走有效实收单源（历史已付/部分已付单不再按全额误催）
        // A3（2027-01-02 复审）：统一走 OrderPaymentService.unpaidCents 单一口径（与自动短信/电话档一致）
        long unpaidForNotify = orderPaymentService.unpaidCents(order);
        if (unpaidForNotify <= 0) {
            // 未付为 0（已付足）：不发催缴（旧实现按应付全额催，已付足的 PENDING 单被误催）
            return new UnpaidOrderActionResultDto(orderId, order.getStatus(),
                    "订单已付足（未收 0 分），无需催缴", false, false);
        }
        CabinetOrderLine firstGoods = orderLineRepository.findByOrderId(orderId)
                .stream().findFirst().orElse(null);
        UnpaidDunningService.DunningResult official =
                unpaidDunningService.remindByOfficial(order, firstGoods == null ? null : firstGoods.getSkuName(),
                        unpaidForNotify);
        if (official != null && official.smsSent()) {
            sent = true;
            message = official.message();
        } else if (user == null || user.getWxOpenId() == null || user.getWxOpenId().isBlank()) {
            message = "用户未绑定微信，已记催付审计（请线下触达）";
        } else {
            // 🔴 MA-375/MA-384：消费者催付必须用**消费者**模板，且两端 appid 不同、模板不通用。
            // 旧实现两处坑：① 用商户模板 subscribeTemplateId() ⇒ 微信 400；② 空模板时塞
            // "mock-unpaid-template" 假 id ⇒ 照样 400 却记成「已发送」。现统一 fail-closed：
            // 消费者模板未配置就不发微信（明确写入审计与返回消息），由下方短信兜底触达。
            // 2026-12-07 用户拍板：催付改用**专用**订阅模板（微信类目「生活服务>百货/超市/便利店」
            // 下的「支付失败通知」，字段：商品名称/订单号/支付金额/支付时间）。
            // 旧实现借用通用「订单状态变更提醒」(thing8/thing2)，出现「订单信息=待支付订单提醒」这种
            // 字段错位（用户实测截图质疑）。专用模板未配置时回退旧模板，保证不至于发不出。
            String unpaidTemplateId = systemConfigService.getValue(UNPAID_TEMPLATE_CONFIG_KEY, "");
            String templateId = unpaidTemplateId != null && !unpaidTemplateId.isBlank()
                    ? unpaidTemplateId
                    : weChatMiniAppProperties.resolveConsumerTemplateId();
            if (templateId == null || templateId.isBlank()) {
                message = "消费者订阅模板未配置（WECHAT_CONSUMER_SUBSCRIBE_TEMPLATE），微信催付已跳过，改用短信兜底";
                log.warn("jiangyi/unpaid remind skipped wechat: consumer template missing orderId={}", orderId);
            } else {
                long unpaidCents = orderPaymentService.unpaidCents(order);
                Map<String, String> data;
                if (templateId.equals(unpaidTemplateId)) {
                    // 专用模板字段：thing1 商品名称 / character_string2 订单号 / amount3 金额 / time4 时间
                    CabinetOrderLine firstLine = orderLineRepository.findByOrderId(order.getOrderId())
                            .stream().findFirst().orElse(null);
                    String goods = firstLine == null || firstLine.getSkuName() == null
                            ? "待补缴商品" : clip(firstLine.getSkuName(), 20);
                    // 🔴 字段 key 以微信后台模板详情为准（2026-12-07 截图核对）：
                    // 商品名称={{thing6.DATA}} 订单号={{character_string1.DATA}}
                    // 支付金额={{amount2.DATA}} 支付时间={{time4.DATA}}
                    // 之前按类型序号猜的 thing1/character_string2/amount3 全是错的（微信会 47003）。
                    data = new java.util.LinkedHashMap<>();
                    data.put("thing6", goods);
                    data.put("character_string1", clip(order.getOrderId(), 32));
                    data.put("amount2", String.format("%.2f元", unpaidCents / 100.0));
                    data.put("time4", CALL_TIME_FMT.format(order.getCreatedAt() == null
                            ? Instant.now() : order.getCreatedAt()));
                } else {
                    // A3（2027-01-02 复审）：回退模板金额同样走未收单一口径（不得按应付全额报高）
                    String amount = String.format("¥%.2f", unpaidForNotify / 100.0);
                    data = Map.of(
                            "thing8", "待支付订单提醒",
                            "thing2", amount + " " + TIME_FMT.format(Instant.now()));
                }
                sent = weChatMiniAppClient.sendSubscribeMessage(
                        user.getWxOpenId(), templateId, "pages/orders/orders", data, MiniAppTarget.CONSUMER);
                message = sent ? "催付订阅消息已发送" : "催付发送失败（请检查小程序订阅配置），已记审计";
            }
        }
        // 2026-12-07 用户拍板：**当场不发短信**。欠款当场只发小程序订阅消息（免费、不打扰），
        // 仍未支付则由自动任务在未付满 N 小时（unpaid.sms.delay_hours，默认 12）后发催缴短信。
        // 旧行为是当场「订阅消息 + 短信」双发（V325 兜底），短信成本与骚扰都偏高。
        int delayMinutes = Math.max(1, Math.min(43_200,
                systemConfigService.getInt(SystemConfigService.UNPAID_SMS_DELAY_MINUTES, 720)));
        message = message + "；若 " + formatDelay(delayMinutes) + "后仍未支付，将自动发送催缴短信";
        auditService.appendLog(operatorId, "ORDER_REMIND", ORDER, orderId, message);
        return new UnpaidOrderActionResultDto(orderId, order.getStatus(), message, sent, false);
    }

    @Transactional
    public UnpaidOrderActionResultDto cancel(Long operatorId, String orderId, CancelUnpaidOrderRequest request) {
        // CONCURRENCY: runWithOrderPaymentLock 显式锁 key（下单/关单/补缴同锁，防并发关单与扣款交错）
        permissionService.requirePermission(operatorId, "ops:order:cancel");
        return runWithOrderPaymentLock(orderId, () -> {
            CabinetOrder order = requirePendingScoped(operatorId, orderId);
            String reason = request.reason().trim();
            // R21-3a（同族入口对齐）：自动关单 cancelSingleExpiredOrder 已对「净实收 > 0」设
            // HIGH 拦截，但手动关单漏了这道守卫——带预授权冲抵实收的 PENDING 单被关掉会「货回库
            // 但钱已扣」，用户白付且不退款。此处与自动关单同源：净实收>0 或在途渠道扣款未回执
            // 一律禁止关单，转运营走退款处置（预授权冲抵钱已到账，不能当普通欠款单关掉）。
            // P1-2（2026-12-31）：守卫走有效实收单源——历史无流水已付单（只有冻结实收）关单同样要拦。
            if (orderPaymentService.effectivePaidNetCents(order) > 0
                    || orderPaymentService.hasChargePending(orderId)) {
                // P1-1（复审）：旧代码先 report 再 throw，HIGH 卡随主事务回滚丢失。
                opsExceptionService.reportHighIndependent("UNPAID_CANCEL_NET_BLOCKED",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                null, null, order.getOrderId(), order.getUserId()),
                        null,
                        "待支付单存在净入账，禁止直接关单",
                        "订单 " + order.getOrderId() + " 有效实收 "
                                + orderPaymentService.effectivePaidNetCents(order)
                                + " 分 > 0 或在途扣款未回执，手动关单已拦截；请人工核对后退款处置");
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该单已有扣款/在途扣款记录，禁止直接关单，请走退款处置");
            }
            restoreInventory(order);
            // R21-3b（对称释放）：消费者可在 PENDING 单上 useCoupon 立即把券置 USED 并占活动预算，
            // 未支付即关单必须对称返还（USED→UNUSED + 释放预算），否则券永久卡 USED 无法再用。
            couponService.releaseStaleUsedCouponsForOrder(orderId);
            order.setStatus(STATUS_CANCELLED);
            orderRepository.save(order);
            consumerPreauthService.releaseBySessionId(order.getSessionId());

            boolean blacklist = Boolean.TRUE.equals(request.blacklist());
            // 🔴 复审⑤附带：拉黑以实际执行为准——订单缺用户信息时请求了拉黑也不执行，
            //    消息与 DTO.blacklisted 必须如实（不得报「已拉黑」假成功）。
            boolean blacklistExecuted = false;
            if (blacklist && order.getUserId() != null) {
                Instant expires = Instant.now().plus(30, ChronoUnit.DAYS);
                riskControlService.addBlacklist(operatorId, order.getUserId(),
                        "待支付关单：" + reason, expires);
                blacklistExecuted = true;
            }
            auditService.appendLog(operatorId, "ORDER_CANCEL_UNPAID", ORDER, orderId,
                    reason + (blacklistExecuted
                            ? "；已拉黑用户 30 天"
                            : (blacklist ? "；请求附带拉黑但订单缺少用户信息，未执行拉黑" : "")));
            log.info("unpaid order cancelled order={} by={} blacklist={}", orderId, operatorId, blacklistExecuted);
            // V325（CB-011）：关单是「欠款成立」的判定点 ⇒ 阶梯在此推进，而非下单时。
            // 放在事务内是有意的：阶梯与关单要么都成、要么都回滚，避免「关了单但阶梯没涨」。
            unpaidDunningService.recordUnpaidAndEscalate(order.getUserId());
            return new UnpaidOrderActionResultDto(orderId, STATUS_CANCELLED,
                    blacklistExecuted ? "已关单并拉黑用户 30 天"
                            : (blacklist
                                    ? "待支付订单已关闭，库存已回滚（订单缺少用户信息，未执行附带拉黑）"
                                    : "待支付订单已关闭，库存已回滚"),
                    false, blacklistExecuted);
        });
    }

    public OrderReadModel collect(Long operatorId, String orderId) {
        permissionService.requireAnyPermission(operatorId, "ops:order:remind", "ops:order:cancel", "ops:order:refund");
        return runWithOrderPaymentLock(orderId, () -> {
            PreparedCollect prepared = requiresNewTx.execute(status -> prepareForOps(operatorId, orderId));
            if (!prepared.netCovered()) {
                chargeAndFinalize(prepared, null);
            }
            OrderReadModel result = settlementService.getOrderBySession(prepared.order().getSessionId());
            // W-1：ASYNC 腿返回时仍 PENDING，审计必须写真实状态，不能记成已代收。
            auditService.appendLog(operatorId, "ORDER_COLLECT_UNPAID", ORDER, orderId,
                    "运营代收，订单状态=" + (result == null ? "未知" : result.status()));
            return result;
        });
    }

    /**
     * 消费者补缴待支付订单。
     *
     * @param channel F6：消费者在结算页**显式选择**的支付方式（BALANCE / WECHAT / ALIPAY）；
     *                {@code null}/空白 ⇒ 沿用服务端自动决策，行为与接入前一致。
     *                非空时只按该渠道扣款、**不降级** —— 未就绪返回 412。
     */
    public OrderReadModel collectByUser(Long userId, String orderId, String channel) {
        apiRateLimitService.assertOrderPayAllowed(userId);
        return runWithOrderPaymentLock(orderId, () -> {
            PreparedCollect prepared = requiresNewTx.execute(status -> prepareForUser(userId, orderId, channel));
            if (!prepared.netCovered()) {
                chargeAndFinalize(prepared, channel);
            }
            return settlementService.getOrderBySession(prepared.order().getSessionId());
        });
    }

    @Transactional
    public int autoCancelExpired() {
        // R22-6（四端审计 2026-11-12）：巡检先于关单开关短路执行——字典把
        // order.unpaid.auto_cancel_hours=0 定义为「0=关闭」的受支持配置，运营调 0 只应
        // 关掉自动关单；alertStaleChargePendingOps 是 CHARGE_PENDING（渠道扣款结果未知）
        // 的唯一自动出口，不能搭关单腿的车一起被关（同族对照：催缴腿遇 hours<=0 有 72h 兜底）。
        try {
            alertStaleChargePendingOps();
        } catch (Exception ex) {
            log.warn("stale CHARGE_PENDING alert sweep failed", ex);
        }
        // MA-284：退款同步（微信手工退款，账本 RECHARGE_REFUND）与充值占位同频兜底——
        // 扣账成功但 finalizeChannelPartialRefund 半段丢失的单（§11 残留边界）在这里可见，
        // 不再「静默等下一次对账」。
        try {
            alertRefundSyncNotAdvancedOps();
        } catch (Exception ex) {
            log.warn("refund-sync not-advanced alert sweep failed", ex);
        }
        // F3（2026-11-17）：渠道已扣、本地无账——旧代码在渠道成功后立刻把痕迹标 FINALIZED，
        // 外层结算事务随后回滚就只剩这一种「已收口」形态 ⇒ PENDING 巡检扫不到。
        try {
            alertChargeSettledButUnbookedOps();
        } catch (Exception ex) {
            log.warn("settled-but-unbooked charge alert sweep failed", ex);
        }
        // V496：开门期支付分单允许 order_id 为空，但超过 2 小时仍未关联说明取消链断了。
        try {
            alertStaleUnlinkedPayscoreOrders();
        } catch (Exception ex) {
            log.warn("stale unlinked payscore order alert sweep failed", ex);
        }
        int hours = systemConfigService.getInt(SystemConfigService.UNPAID_AUTO_CANCEL_HOURS, 48);
        if (hours <= 0) {
            return 0;
        }
        Instant cutoff = Instant.now().minus(hours, ChronoUnit.HOURS);
        List<CabinetOrder> expired = scanCancelCandidates(cutoff);
        boolean autoBlacklist = systemConfigService.getBoolean(SystemConfigService.UNPAID_AUTO_BLACKLIST, false);
        int n = 0;
        for (CabinetOrder order : expired) {
            try {
                if (cancelSingleExpiredOrder(order, hours, autoBlacklist)) {
                    n++;
                }
            } catch (Exception ex) {
                log.warn("auto cancel unpaid failed order={}", order.getOrderId(), ex);
            }
        }
        if (n > 0) {
            log.info("auto cancelled unpaid orders count={} hours={}", n, hours);
        }
        return n;
    }

    /**
     * 🔴 V325 自动短信催缴（CB-003）：扫 PENDING 欠款单，逐笔发催缴短信。
     *
     * <p>竞品依据：服务商侧实操是「每天自动重扣 + 每天催款短信」；支付宝芝麻先享
     * 是「首次发起 7 天内未扣成即转已逾期」⇒ 催缴窗口应在超时关单（默认 48h）**之前**，
     * 否则单子已被关掉、用户也没东西可缴了。
     *
     * <p>所以这里的取单窗口 = {@code [now - 关单阈值, now)} 之前**已存在**的 PENDING 单，
     * 且逐笔由 {@code UnpaidDunningService} 做 24h 节流。
     *
     * <p>🔴 V572 起「是否处理过」由**落库标记**决定（不再靠进程内游标）：扫集条件带
     * {@code dun_sms_at / call_todo_at IS NULL}，动作成功才 CAS 打标，失败不打标 ⇒
     * 下一轮随窗口重扫重试（至少一次）；重启、多实例、窗口被重扫都不会重复处理。
     *
     * @return 本次实际发出短信的笔数
     */
    public int autoRemindUnpaidOrders() {
        // 2026-12-07 用户拍板：短信窗口不再取「关单阈值的一半」（48h⇒24h、72h⇒36h 都太晚），
        // 改为独立配置 unpaid.sms.delay_hours（默认 12h）：当场只有订阅消息，12h 未付才发短信。
        int windowMinutes = Math.max(1, Math.min(43_200,
                systemConfigService.getInt(SystemConfigService.UNPAID_SMS_DELAY_MINUTES, 720)));
        Instant since = Instant.now().minus(windowMinutes, ChronoUnit.MINUTES);
        // 2026-12-15 审查清理：unpaid.sms.throttle 的本地读取已随「窗口下推 + order_id 轮转」失效，
        // 死变量一并删除（配置项本身保留，UnpaidDunningService 仍有自己的节流判据）。
        // 用户拍板（2026-12-07）：短信只发**一条**（12h 窗口内），24h 起转「人工电话催收待办」
        // （电话由运营打，系统不自动拨号；且设金额门槛，避免 ¥3 欠款倒贴电话成本）。
        int callAfterMinutes = Math.max(60, Math.min(43_200,
                systemConfigService.getInt(SystemConfigService.UNPAID_CALL_AFTER_MINUTES, 1440)));
        // 🔴 2026-12-15 第二轮审查修复：两档动作窗口各自**下推到 SQL**，不再用「13 小时大窗口 +
        // order_id 轮转」。上一版每 15 分钟轮 200 条 = 800 条/小时扫描能力，而两条判据都只认
        // 1 小时窄带（短信 [12h,13h)、电话 (24h,25h]）：窗口内 PENDING 一旦超过 800 张，某张单
        // 可能在它整段可动作时间里都没被翻到 ⇒ 永久漏催，任务仍记 SUCCESS（比原来的「尾部饿死」
        // 更糟：变成随机漏）。窄带自身体量就是「一小时的量」，不需要轮转也不会饿死。
        Instant smsDeadline = Instant.now().minus(windowMinutes + 60, ChronoUnit.MINUTES);
        Instant callWindowStart = Instant.now().minus(callAfterMinutes, ChronoUnit.MINUTES);
        Instant callWindowEnd = Instant.now().minus(callAfterMinutes + 60L, ChronoUnit.MINUTES);
        long callMinCents = Math.max(0,
                systemConfigService.getInt(SystemConfigService.UNPAID_CALL_MIN_CENTS, 2000));
        int sent = 0;
        int callFailures = 0;
        // 电话档先跑（更老的欠款先出待办）：(now-(callAfter+60m), now-callAfter]
        for (CabinetOrder order : scanUnmarkedBand(callWindowEnd, callWindowStart, "电话催收", false)) {
            // 免密（微信支付分）订单：渠道会自行重试扣款并催收 ⇒ 我方不再催，避免重复骚扰
            if (!payScoreOrderMapper.findByOrderId(order.getOrderId()).isEmpty()) {
                continue;
            }
            long unpaidCents = orderPaymentService.unpaidCents(order);
            // 2026-12-07 用户拍板：不设金额门槛——只要有欠款就出待办，打不打电话由客服判断。
            // 仍保留 unpaidCents > 0 的前置：0 元单没有可催的钱，不该占用客服队列。
            if (unpaidCents <= 0 || unpaidCents < callMinCents) {
                continue;
            }
            try {
                opsExceptionService.report(
                        "UNPAID_CALL_REQUIRED",
                        "MEDIUM",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                null, null, order.getOrderId(), order.getUserId()),
                        "欠款超 " + (callAfterMinutes / 60) + " 小时，转人工电话催收",
                        "订单 " + order.getOrderId() + " 未收 " + unpaidCents + " 分（阈值 "
                                + callMinCents + "），短信已发过；请运营电话联系用户，"
                                + "已付款后限制自动解除，长期不付按挂账核销处理");
                // 🔴 建卡成功才打标（V572）：失败不打标 ⇒ 下一轮随窗口重扫重试（至少一次）
                orderRepository.markCallTodoCreated(order.getOrderId(), Instant.now());
            } catch (Exception ex) {
                callFailures++;
                log.warn("unpaid call task failed order={}", order.getOrderId(), ex);
            }
        }
        reportDunningFailures("CALL", callFailures);
        // 短信档：[now-(delay+60m), now-delay) 内只发一条
        int smsFailures = 0;
        for (CabinetOrder order : scanUnmarkedBand(smsDeadline, since, "短信催缴", true)) {
            if (!payScoreOrderMapper.findByOrderId(order.getOrderId()).isEmpty()) {
                continue;
            }
            // A3（2027-01-02 复审）：未付为 0（已付足）不发催缴，避免已付足的 PENDING 单被短信误催
            if (orderPaymentService.unpaidCents(order) <= 0) {
                continue;
            }
            try {
                // force=false：走 24h 节流，避免同一用户被反复短信轰炸（CB-004 法律红线）
                UnpaidDunningService.DunningResult result = unpaidDunningService.remindBySms(order, false);
                if (result != null && result.smsSent()) {
                    sent++;
                }
                // 🔴 只有短信真的投递成功（channel=SMS）才打标（V572）；失败 / 无手机号 / 总闸关闭 /
                // 24h 节流一律不打标 ⇒ 下一轮随窗口重扫重试（至少一次）。旧实现把 IN_APP（总闸关闭）
                // 也算已处理，导致短信档被跳过且不再重扫。
                if (dunningHandled(result)) {
                    orderRepository.markSmsDunned(order.getOrderId(), Instant.now());
                } else if (result != null && "FAILED".equals(result.channel())) {
                    smsFailures++;
                }
            } catch (Exception ex) {
                // 单笔失败不能中断整批：其余用户仍需被催到；失败单不打标，下一轮重试
                smsFailures++;
                log.warn("auto dunning failed order={}", order.getOrderId(), ex);
            }
        }
        reportDunningFailures("SMS", smsFailures);
        if (sent > 0) {
            log.info("auto dunning sent count={} windowMinutes={}", sent, windowMinutes);
        }
        return sent;
    }

    /** 延时文案：<60 分钟按分钟、整小时按小时、其余按「x 小时 y 分」。 */
    private static String formatDelay(int minutes) {
        if (minutes < 60) {
            return minutes + " 分钟";
        }
        if (minutes % 60 == 0) {
            return (minutes / 60) + " 小时";
        }
        return (minutes / 60) + " 小时 " + (minutes % 60) + " 分钟";
    }

    /** CHARGE_PENDING 超过该分钟数仍未收口即告警转人工（正常回执为秒级）。 */
    /** 催付专用订阅模板 id 的配置键（微信后台「待支付/支付失败」类模板）。 */
    static final String UNPAID_TEMPLATE_CONFIG_KEY = "wechat.consumer.unpaid_template";

    /** 订阅消息 time 类型要求的格式（微信文档：yyyy年M月d日 HH:mm）。 */
    private static final java.time.format.DateTimeFormatter CALL_TIME_FMT =
            java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")
                    .withZone(java.time.ZoneId.of("Asia/Shanghai"));

    /** 订阅消息 thing 类型限 20 字、character_string 限 32 字符，超长截断而不是让微信报 47003。 */
    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    static final int CHARGE_PENDING_ALERT_MINUTES = 60;

    /**
     * 渠道扣款痕迹超时巡检：CHARGE_PENDING 长期不收口 = 渠道回执丢失或进程中断，
     * 订单卡在无主状态。发 HIGH 告警转人工核对，不自动改单（金额未知，禁止程序臆断）。
     *
     * @return 本次告警单数
     */
    public int alertStaleChargePendingOps() {
        Instant cutoff = Instant.now().minus(CHARGE_PENDING_ALERT_MINUTES, ChronoUnit.MINUTES);
        List<com.aicabinet.trade.domain.PaymentOperation> stale =
                orderPaymentService.findStaleChargePending(cutoff, 20);
        for (com.aicabinet.trade.domain.PaymentOperation op : stale) {
            opsExceptionService.report(
                    "CHARGE_PENDING_STALE",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, op.getOrderId(), op.getUserId()),
                    "渠道扣款回执超时",
                    "订单 " + op.getOrderId() + " 的 CHARGE_PENDING 已超过 "
                            + CHARGE_PENDING_ALERT_MINUTES + " 分钟未收口（渠道="
                            + op.getChannel() + "，金额(分)=" + op.getAmountCents()
                            + "），请人工核对渠道订单状态后处置");
            log.warn("stale CHARGE_PENDING op orderId={} channel={} amount={}",
                    op.getOrderId(), op.getChannel(), op.getAmountCents());
        }
        return stale.size();
    }

    /**
     * MA-284：退款同步「扣账成功、单据未推进」的告警巡检（与 CHARGE_PENDING 同频）。
     * 判据见 {@code PaymentOperationMapper#findRefundSyncNotAdvanced}；只告警不自动修。
     */
    public int alertRefundSyncNotAdvancedOps() {
        java.util.List<java.util.Map<String, Object>> gaps =
                orderPaymentService.findRefundSyncNotAdvanced(20);
        for (java.util.Map<String, Object> gap : gaps) {
            String orderId = String.valueOf(gap.get("orderId"));
            Object userId = gap.get("userId");
            long debited = ((Number) gap.get("debitedCents")).longValue();
            long refunded = ((Number) gap.get("refundedCents")).longValue();
            opsExceptionService.report(
                    "REFUND_SYNC_NOT_ADVANCED",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, orderId, userId instanceof Number n ? n.longValue() : null),
                    "退款同步未推进单据",
                    "订单 " + orderId + " 的退款流水合计 " + debited + " 分大于订单 refunded_cents "
                            + refunded + " 分：扣账已入账本但单据推进半段丢失（MA-269 残留边界），"
                            + "请人工核对渠道退款结果后补推进");
            log.warn("refund sync not advanced orderId={} debited={} refunded={}", orderId, debited, refunded);
        }
        return gaps.size();
    }

    /**
     * F3（2026-11-17）：**渠道已扣、本地无账**的告警巡检（与 CHARGE_PENDING 同频）。
     *
     * <p>命中形态：痕迹 FINALIZED 且带渠道单号（渠道侧钱真的扣了），而订单侧没有任何
     * COMPLETED 的 CHARGE 流水（本地记账没落）。历史成因是「渠道成功后立刻收口痕迹 +
     * 外层结算事务整体回滚」；收口改成 afterCommit 之后新单不再产生，但**存量单**必须能
     * 被这条巡检捞出来——否则它既不在 PENDING 视图、也不在任何告警里，只能等用户来投诉。
     * 只告警不自动修：可能已人工补记，程序擅自改单会二次记账。</p>
     */
    public int alertChargeSettledButUnbookedOps() {
        List<com.aicabinet.trade.domain.PaymentOperation> settled =
                orderPaymentService.findSettledButUnbooked(20);
        for (com.aicabinet.trade.domain.PaymentOperation op : settled) {
            opsExceptionService.report(
                    "CHARGE_SETTLED_NOT_BOOKED",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, op.getOrderId(), op.getUserId()),
                    "渠道已扣款但本地未记账",
                    "订单 " + op.getOrderId() + " 的扣款痕迹已收口（渠道单号=" + op.getGatewayTradeNo()
                            + "，实扣(分)=" + op.getChargeCents() + "），但订单侧没有任何已完成的扣款流水："
                            + "本地记账随事务回滚了。请核对渠道账单后决定补记或退款，勿直接重试扣款");
            log.warn("charge settled but unbooked orderId={} tradeNo={} chargeCents={}",
                    op.getOrderId(), op.getGatewayTradeNo(), op.getChargeCents());
        }
        return settled.size();
    }

    /** V496 配套：长期未关联的支付分单只告警，不自动取消（渠道状态机由微信侧掌管）。 */
    public int alertStaleUnlinkedPayscoreOrders() {
        Instant cutoff = Instant.now().minus(2, java.time.temporal.ChronoUnit.HOURS);
        java.util.List<com.aicabinet.trade.domain.PayScoreOrder> stale =
                payScoreOrderMapper.findUnlinkedBefore(cutoff, 20);
        for (com.aicabinet.trade.domain.PayScoreOrder po : stale) {
            opsExceptionService.report(
                    "PAYSCORE_ORDER_UNLINKED",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, po.getOutOrderNo(), null, po.getUserId()),
                    "支付分单长期未关联柜机订单",
                    "开门期支付分单 " + po.getOutOrderNo() + " 创建于 " + po.getCreatedAt()
                            + "，至今 order_id 为空：会话取消时未取消支付分单，或结算回填链断了。"
                            + "请核对微信侧订单状态后人工取消/补关联，勿直接改本地单");
        }
        return stale.size();
    }

    /**
     * 窄带扫集（V572 标记列版）：按 order_id 分页把 {@code [from, to)} 内**尚未处理**的单取回。
     *
     * <p>为什么不跨轮轮转：这一档就是「一小时的量」，本身有限；分页循环保证不会因为单点上限
     * 把尾部单漏掉（那正是上一版轮转 + 大窗口的失败模式）。order_id 作游标只是为了翻页稳定。
     *
     * <p>🔴 「是否处理过」不再由进程内游标承担（第四/五轮复核的两次返工都是它）：
     * 查询条件带 {@code dun_sms_at / call_todo_at IS NULL}，动作成功才由
     * {@code markSmsDunned / markCallTodoCreated} CAS 打标 ⇒ 重启、多实例、窗口被重扫都不会重复；
     * 动作失败不打标 ⇒ 下一轮随窗口重扫重试（至少一次）。单轮上限只用来控内存：未处理的单
     * 下一轮仍排在前面（已打标的已被查询排除），**不会饿死**。
     */
    private List<CabinetOrder> scanUnmarkedBand(
            Instant from, Instant to, String bandLabel, boolean smsBand) {
        List<CabinetOrder> out = new ArrayList<>();
        String cursor = null;
        while (true) {
            List<CabinetOrder> page = smsBand
                    ? orderRepository.findPendingForSmsDunning(from, to, cursor, BAND_PAGE_SIZE)
                    : orderRepository.findPendingForCallTodo(from, to, cursor, BAND_PAGE_SIZE);
            if (page.isEmpty()) {
                break;
            }
            out.addAll(page);
            cursor = page.get(page.size() - 1).getOrderId();
            if (page.size() < BAND_PAGE_SIZE) {
                break;
            }
            if (out.size() >= BAND_MAX_ROWS) {
                // 这一轮没取完，但已打标的单下一轮会被查询排除，剩余单自然排到前面
                log.warn("催缴窄带 {} 本轮取满上限 {} 张，未处理的剩余单下一轮继续（已打标的不会再出现）",
                        bandLabel, BAND_MAX_ROWS);
                break;
            }
        }
        if (!out.isEmpty()) {
            log.info("催缴窄带 {} 取单 {} 张", bandLabel, out.size());
        }
        return out;
    }

    /**
     * 催缴动作是否真的走通（决定能否打标）。
     *
     * <p>{@code remindBySms} 不抛异常：只有 {@code SMS}（真实投递成功，notification_log 有 SMS/SENT）
     * 算已处理；{@code NONE}（无手机号 / 24h 节流 / 总闸关闭）与 {@code FAILED}（通道失败 / 未送达）
     * 一律**不打标** ⇒ 下一轮随窗口重试。{@code IN_APP} 不再算已处理（短信档被跳过）。
     */
    private static boolean dunningHandled(UnpaidDunningService.DunningResult result) {
        if (result == null) {
            return false;
        }
        return result.smsSent() && "SMS".equals(result.channel());
    }

    /**
     * 催缴动作失败升级成运营卡（第六轮复核）：失败单靠「不打标」会在带内自动重试，但动作带只有
     * 1 小时——短信通道整体故障一小时，这些单滑出窗口后就永久漏催。日志没人看，必须有卡。
     *
     * <p>走 {@code dedupScope} 重载（无订单外键，避免借位触发 FK 违例）；同档 OPEN 期间不刷屏。
     */
    private void reportDunningFailures(String bandScope, int failures) {
        if (failures <= 0) {
            return;
        }
        try {
            opsExceptionService.report(
                    "UNPAID_DUNNING_ACTION_FAILED",
                    "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    bandScope,
                    "催缴动作失败 " + failures + " 单（" + bandScope + " 档）",
                    "本轮 " + bandScope + " 档有 " + failures + " 单催缴动作失败（短信通道异常 / 建待办失败）。"
                            + "失败单未打标、带内会自动重试；但动作带只有 1 小时，通道持续故障时这些单滑出窗口"
                            + "即永久漏催。请先排查通知渠道，再对漏催用户人工补触达。");
        } catch (Exception ex) {
            // 兜底卡本身失败不能反过来打断催缴主流程
            log.warn("report dunning failure card failed band={}", bandScope, ex);
        }
    }

    /**
     * 超时关单候选（V574）：持久化轮转，不再用进程内游标。
     *
     * <p>为什么不能固定取「最旧 500 条」：欠款单（已取货且未收款）自 2026-12-07 起转挂账、
     * 不自动关单，永久保持 PENDING；它们会一直占住结果集前部，累计到 500 条后
     * 更新的超期单每轮都扫不到，而任务仍记 SUCCESS（与催缴扫集同一根因）。
     * 为什么不用进程内 {@code AtomicReference} 游标：重启后回到队首，队头仍被占满时要重扫很久
     * 才轮到。现由落库的 {@code cancel_attempt_at} 承载轮转进度：扫集按
     * {@code COALESCE(cancel_attempt_at, created_at)} 升序，取批后立刻把本批写成本次尝试时刻
     * （失败/挂账单因此排到队尾，下一轮轮转回来；成功单状态变 CANCELLED 自然退出）。
     */
    private List<CabinetOrder> scanCancelCandidates(Instant cutoff) {
        List<CabinetOrder> rows = orderRepository.findExpiredPendingForCancel(cutoff, 500);
        if (!rows.isEmpty()) {
            orderRepository.markCancelAttemptBatch(
                    rows.stream().map(CabinetOrder::getOrderId).toList(), Instant.now());
        }
        return rows;
    }

    private boolean cancelSingleExpiredOrder(CabinetOrder order, int hours, boolean autoBlacklist) {
        // CONCURRENCY: runWithOrderPaymentLock 显式锁 + findByIdForUpdate 行锁（锁内复查净实收/在途扣款）
        // F1-C：净额>0 的 PENDING 单禁止自动取消——取消=货回库但冲抵款已扣（用户白付），
        // 必须人工退款处置。转 HIGH 异常，单保持 PENDING。
        // R21-3a：这道守卫此前只在锁外做一次快照检查，锁内未复查——抢到锁的窗口里可能已发生
        // 扣款（预授权冲抵/在途渠道回执），锁外查 0、锁内已 >0，仍会误关单。现在下移进锁内，
        // 在 findByIdForUpdate 拿到行后、restoreInventory 之前复查净实收与在途扣款。
        // P1-2（2026-12-31）：有效实收单源（流水净额 与 冻结实收−已退 取 max），
        // 历史无流水已付单不再因为「流水净额=0」被当欠款单误关。
        int effectivePaidCents = orderPaymentService.effectivePaidNetCents(order);
        if (effectivePaidCents > 0) {
            opsExceptionService.reportHighIndependent(
                    "UNPAID_CANCEL_NET_BLOCKED",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, order.getOrderId(), order.getUserId()),
                    null,
                    "待支付单存在净入账，禁止自动取消",
                    "订单 " + order.getOrderId() + " 净额 "
                            + effectivePaidCents
                            + " 分 > 0（预授权冲抵保留），自动取消会造成已扣款+已回库；请人工核对后退款处置");
            return false;
        }
        // 🔴 2026-12-07 用户拍板：**纯欠款单不自动关单，转挂账**。
        // 原因（实测）：消费者补缴要求订单仍是 PENDING（prepareForUser 里 STATUS_PENDING 校验，
        // 非 PENDING 直接 409 ORDER_NOT_PENDING）⇒ 48h 一关单，欠款就再也收不回来，只能记进风控。
        // 判据：订单有商品行（识别到取货）且未收金额 > 0 ⇒ 欠款单，保持 PENDING 以保留补缴入口，
        // 同时「有未付订单 ⇒ 禁开门」这条限制自然一直生效（不需要额外拉黑）。
        // 0 元零结单（无商品行）没有钱可收，仍按原逻辑关单。
        long unpaidCents = orderPaymentService.unpaidCents(order);
        boolean hasGoods = !orderLineRepository.findByOrderId(order.getOrderId()).isEmpty();
        if (hasGoods && unpaidCents > 0) {
            opsExceptionService.report(
                    "UNPAID_DEBT_HOLD",
                    "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, order.getOrderId(), order.getUserId()),
                    "欠款单转挂账（不自动关单）",
                    "订单 " + order.getOrderId() + " 已取货且未收 " + unpaidCents + " 分，"
                            + "超时后保持 PENDING 以保留补缴入口（关单会导致补缴 409 ⇒ 坏账）；"
                            + "请按催收节奏处置，确需核销请人工关单并拉黑");
            return false;
        }
        CabinetOrder cancelled = runWithOrderPaymentLock(order.getOrderId(), () -> {
            CabinetOrder locked = orderRepository.findByIdForUpdate(order.getOrderId()).orElse(null);
            if (locked == null || !STATUS_PENDING.equals(locked.getStatus())) {
                return null;
            }
            // 锁内复查：快照检查（锁外）之后、抢到锁之前的窗口里可能已发生扣款或在途回执。
            if (orderPaymentService.effectivePaidNetCents(locked) > 0
                    || orderPaymentService.hasChargePending(order.getOrderId())) {
                opsExceptionService.reportHighIndependent(
                        "UNPAID_CANCEL_NET_BLOCKED",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                null, null, order.getOrderId(), order.getUserId()),
                        null,
                        "待支付单存在净入账或在途扣款，禁止自动取消",
                        "订单 " + order.getOrderId() + " 锁内复查发现扣款记录，自动取消已拦截；请人工核对后退款处置");
                return null;
            }
            restoreInventory(locked);
            // R21-3b：与手动关单同源——对称释放已核销优惠券，券永久卡 USED 无法再用。
            couponService.releaseStaleUsedCouponsForOrder(order.getOrderId());
            locked.setStatus(STATUS_CANCELLED);
            orderRepository.save(locked);
            consumerPreauthService.releaseBySessionId(locked.getSessionId());
            if (autoBlacklist && locked.getUserId() != null) {
                riskControlService.addBlacklist(0L, locked.getUserId(),
                        "待支付超时自动关单", Instant.now().plus(7, ChronoUnit.DAYS));
            }
            auditService.appendLog(0L, "ORDER_AUTO_CANCEL_UNPAID", ORDER, locked.getOrderId(),
                    "超时 " + hours + " 小时自动关单；是否拉黑=" + (autoBlacklist ? "是" : "否"));
            return locked;
        });
        return cancelled != null;
    }

    private PreparedCollect prepareForOps(Long operatorId, String orderId) {
        return prepareOrder(requirePendingScoped(operatorId, orderId), null);
    }

    private PreparedCollect prepareForUser(Long userId, String orderId, String requestedChannel) {
        CabinetOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!order.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
        }
        if (!STATUS_PENDING.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PENDING);
        }
        return prepareOrder(order, requestedChannel);
    }

    /** B1-B 段1：短事务内校验 + 选券落单 + 定腿；不发起渠道 HTTP。 */
    private PreparedCollect prepareOrder(CabinetOrder order, String requestedChannel) {
        hydrate(order);
        // P1-2（2026-12-31）：有效实收单源（max(流水净额, 冻结实收−已退)）——历史已付单
        // （无 payment_operation、只有 paid_amount_cents）已付足直接收口，绝不再发起扣款。
        int alreadyPaidCents = orderPaymentService.effectivePaidNetCents(order);
        if (alreadyPaidCents >= order.getTotalAmountCents()) {
            closeNetCovered(order, alreadyPaidCents);
            return new PreparedCollect(order, null, true);
        }
        // A1（2027-01-02 复审）：混合未物化基数单在**扣款前**拦截（一分未扣 + HIGH 卡转人工）——
        // 旧实现放行扣款、finalize 再 409，用户付满仍被催、幂等键短路永远收不了口。
        orderPaymentService.guardUnmaterializedBaseBeforeCharge(order);
        OrderPaymentService.ChargePlan plan = orderPaymentService.resolveChargePlan(order, requestedChannel);
        if (plan == null || plan.leg() != OrderPaymentService.ChargeLeg.COMPLETED) {
            // 创建 PENDING 时未占券；补扣时再选最优券后扣款并核销
            applyBestCouponForCollect(order);
            plan = orderPaymentService.resolveChargePlan(order, requestedChannel);
            orderRepository.save(order);
        }
        return new PreparedCollect(order, plan, false);
    }

    /** 净额已覆盖全额：同事务直接收口（无渠道 HTTP），保持原语义。 */
    private void closeNetCovered(CabinetOrder order, int alreadyPaidCents) {
        order.setStatus("PAID");
        // F-9（CB-057）：这一支没有新扣款，但冲抵流水就是实收 ⇒ 同样要冻结毛额
        orderPaymentService.freezePaidAmount(order);
        orderRepository.save(order);
        if (order.getCouponId() == null) {
            orderRepository.clearOrderCouponSelection(
                    order.getOrderId(), order.getTotalAmountCents(), Instant.now());
        }
        revenueSplitService.recordSplit(order);
        // N-002：净额覆盖 = 已实收，落平台券成本台账（幂等）。
        // CONCURRENCY: 结单与分账均在订单锁/条件更新内串行；台账 order_id 唯一 ON CONFLICT DO NOTHING。
        platformCouponCostLedgerService.recordOnCollected(order);
        unpaidDunningService.onUnpaidCleared(order.getUserId());
        auditService.appendLog(0L, "ORDER_COLLECT_NET_COVERED", ORDER, order.getOrderId(),
                "净额 " + alreadyPaidCents + " 分已覆盖应付，直接结单");
    }

    /**
     * B1-B 段2/3：余额腿与 PAID 同事务（不足整段回滚，保持既有语义）；
     * 渠道腿 HTTP 在事务外，成功后再开短事务收口。
     */
    private void chargeAndFinalize(PreparedCollect prepared, String requestedChannel) {
        CabinetOrder order = prepared.order();
        OrderPaymentService.ChargePlan plan = prepared.plan();
        boolean balanceLeg = plan != null && plan.leg() == OrderPaymentService.ChargeLeg.BALANCE;
        boolean channelLeg = plan != null && plan.leg() == OrderPaymentService.ChargeLeg.CHANNEL;
        CabinetOrder finalized;
        if (balanceLeg) {
            finalized = requiresNewTx.execute(status -> {
                orderPaymentService.chargeOrderWithPlan(order, requestedChannel, plan);
                return finalizeCollected(order.getOrderId());
            });
        } else if (channelLeg) {
            orderPaymentService.chargeOrderWithPlan(order, requestedChannel, plan);
            finalized = requiresNewTx.execute(status -> finalizeCollected(order.getOrderId()));
        } else if (plan != null && plan.leg() == OrderPaymentService.ChargeLeg.ASYNC) {
            // W-1（外部82条，fail-closed）：支付分 ASYNC 腿只是「完结支付分单、等微信
            // 异步扣款回调」，此刻一分钱未实收。旧代码落 else 无条件 finalizeCollected
            // 置 PAID+冻结实收+记分账，迟到的 USER_PAYING/EXPIRED/REVOKED 回调又因
            // 「订单已 PAID」被当已收证据忽略 ⇒ 欠款既不催缴也不拦开门。现只发起完结、
            // 订单保持 PENDING（chargeOrder 内已置），不置 PAID/不分账/不核销券/
            // 不发已支付通知；DONE 回调走既有收口改 PAID，失败回调订单仍 PENDING，
            // 催缴与欠款闸继续生效。不猜渠道语义：未确认实收前一律不按已收处理。
            orderPaymentService.chargeOrder(order, requestedChannel);
            // W-1 补强：prepare 与 charge 之间支付分单状态可能已变（完结失败/已取消），
            // chargeOrder 会回落同步扣款（余额/渠道）并真实落账——此时钱已到账却留
            // PENDING 会让欠款闸误拦、催缴误发。只认实收证据：净实收覆盖应付才收口；
            // 证据不足（真 ASYNC 等回调）保持 PENDING 返回，绝不 finalize 置 PAID。
            // P1-2/P1-4（2026-12-31）：复检同样走有效实收单源（冻结实收也是钱）。
            int netCents = orderPaymentService.effectivePaidNetCents(order);
            if (order.getTotalAmountCents() > 0 && netCents < order.getTotalAmountCents()) {
                log.info("collect async payscore leg kept PENDING order={} net={} total={}",
                        order.getOrderId(), netCents, order.getTotalAmountCents());
                return;
            }
            CabinetOrder current = orderRepository.findById(order.getOrderId()).orElse(order);
            if ("PAID".equals(current.getStatus())) {
                // DONE 回调已抢先落账+善后（分账/通知），本次不重复收口。
                log.info("collect async leg already PAID by callback order={}", order.getOrderId());
                return;
            }
            log.info("collect async leg fell back to synchronous charge, finalizing order={} net={}",
                    order.getOrderId(), netCents);
            finalized = requiresNewTx.execute(status -> finalizeCollected(order.getOrderId()));
        } else {
            orderPaymentService.chargeOrder(order, requestedChannel);
            finalized = requiresNewTx.execute(status -> finalizeCollected(order.getOrderId()));
        }
        markUsedAfterCollect(finalized);
        afterCollected(finalized);
    }

    /**
     * 补扣收口后的券核销，独立于 {@link #finalizeCollected} 的 REQUIRES_NEW 事务执行。
     *
     * <p>为什么拆出来（死锁根治，2026-12-03）：{@code markUsed} 是 REQUIRES_NEW，若在
     * {@code finalizeCollected} 事务内同步调用，父事务仍持 {@code cabinet_order} 行锁时另开
     * 事务去 {@code SELECT user_coupon ... FOR UPDATE}，两条链对 {@code cabinet_order} /
     * {@code user_coupon} 的锁序交叉 ⇒ 互相等待死锁（ConsumerE2ETest.f6 补扣链 20:30 复现，
     * pg_locks 实证）。移到收口事务提交后执行，父事务锁已释放，不再交叉。
     *
     * <p>语义对齐 {@code SettlementOrderFinalizeService#finalizePaidSettlement}（R21-1/P0-5）：
     * 券核销失败不回滚已成功扣款——券残留 UNUSED 的代价轻于整笔结算失败（货款两空需人工），
     * 留 HIGH 痕迹交运营处理。此处补齐 {@code finalizeCollected} 原本缺失的 try/catch 保护。
     */
    private void markUsedAfterCollect(CabinetOrder order) {
        if (order.getCouponId() == null || order.getCouponDiscountCents() <= 0) {
            return;
        }
        try {
            couponService.markUsed(
                    order.getUserId(),
                    order.getCouponId(),
                    order.getOrderId(),
                    order.getDeviceId(),
                    order.getCouponDiscountCents());
        } catch (Exception e) {
            log.error("coupon markUsed failed after collect orderId={} couponId={}",
                    order.getOrderId(), order.getCouponId(), e);
            opsExceptionService.report("COUPON_MARKUSED_FAILED", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            order.getDeviceId(), order.getSessionId(), order.getOrderId(), order.getUserId()),
                    "券核销失败（补扣已完成）", "orderId=" + order.getOrderId()
                            + " couponId=" + order.getCouponId() + " err=" + e.getMessage());
        }
    }

    private CabinetOrder finalizeCollected(String orderId) {
        // CONCURRENCY: findByIdForUpdate 行锁 + REQUIRES_NEW 短事务。并发补扣/对账同一 orderId
        // 时以 cabinet_order 行锁串行化，后到者读到已 PAID 状态即幂等跳过；券核销的并发由
        // CouponService.markUsed 内部 runWithCouponUseLock（Redis 锁）+ findByIdForUpdate 保证，
        // 且已移出本事务（见 markUsedAfterCollect）。
        CabinetOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        // W-1 补强（fail-closed）：finalize 是置 PAID 的唯一收口，必须自带证据断言，
        // 不能只靠调用方腿判定——prepare 与 charge 之间状态会变（COMPLETED 腿的流水
        // 被冲正、渠道回落 ASYNC 等），旧实现无条件置 PAID+冻结+分账，迟到失败回调
        // 再被「已 PAID」当已收证据忽略，欠款既不催缴也不拦开门。
        // 证据口径（整数分）：净实收（COMPLETED 扣款−退款）覆盖应付，或支付分单
        // 状态=DONE 且实收金额覆盖应付（二者任一）；零元单无需证据。
        // 状态机：只允许 PENDING→PAID（已 PAID 幂等重入收口痕迹），终态不得复活。
        if (!STATUS_PENDING.equals(order.getStatus()) && !"PAID".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "订单状态 " + order.getStatus() + " 不可收口为已支付");
        }
        if (order.getTotalAmountCents() > 0) {
            // P1-2（2026-12-31 复审）：足额证据**只认独立来源**——已完成扣款流水毛额 + 显式历史基数
            // 标记行（HISTORICAL_BASE），或支付分单 DONE 实收；不拿「本事务刚写进 paid_amount_cents
            // 的数」自证。旧写法先 freezePaidAmount(order) 再读 effectivePaidNetCents：同一计算结果
            // 自己证明自己足额，少收（或来源不明的冻结基数）也能被置成 PAID。
            // A2 残留3（2027-01-02 复审）：同 session 换 orderId 重试时旧单流水也算实收证据
            //（sessionIndependent* = 本单 + 同 session 旧单；常规单等价于 independent*）。
            int grossReceived = orderPaymentService.sessionIndependentGrossReceivedCents(order);
            int netReceived = orderPaymentService.sessionIndependentNetReceivedCents(order);
            // 已 PAID 重入（对账补痕迹）用毛额证据：部分退款后净额 < 应付不否定到账事实，
            // 否则对账每轮抛错、痕迹永不收口；PENDING 首次置 PAID 必须净额覆盖。
            boolean grossEvidence = "PAID".equals(order.getStatus())
                    && grossReceived >= order.getTotalAmountCents();
            if (netReceived < order.getTotalAmountCents() && !grossEvidence
                    && !hasPayScoreDoneEvidence(order)) {
                reportFinalizeInsufficient(order, netReceived, grossReceived);
                log.warn("finalizeCollected refused without independent paid evidence order={} net={} gross={} total={}",
                        orderId, netReceived, grossReceived, order.getTotalAmountCents());
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "实收证据不足（独立来源净实收 " + netReceived + " 分 < 应付 "
                                + order.getTotalAmountCents() + " 分），订单保持待支付");
            }
        }
        order.setStatus("PAID");
        // F-9（CB-057）：补扣成功 ⇒ 冻结实收毛额（只由显式来源推进：流水毛额 + 显式历史基数）。
        orderPaymentService.freezePaidAmount(order);
        orderRepository.save(order);
        // R2-D1：save=updateById 跳过 null ⇒ 清券列必须走显式 UPDATE
        if (order.getCouponId() == null) {
            orderRepository.clearOrderCouponSelection(
                    order.getOrderId(), order.getTotalAmountCents(), Instant.now());
        }
        // 🔴 券核销已移出本事务（见 chargeAndFinalize / reconcileChargePending 的
        //   markUsedAfterCollect）：markUsed 是 REQUIRES_NEW，若留在本 REQUIRES_NEW 事务内，
        //   父事务仍持 cabinet_order 行锁时另开事务锁 user_coupon ⇒ 两表锁序交叉死锁
        //   （ConsumerE2ETest.f6 补扣链 20:30 复现，pg_locks 实证 PID61 UPDATE cabinet_order
        //   持 user_coupon RowExclusiveLock，PID62 SELECT user_coupon FOR UPDATE 等事务 ID）。
        revenueSplitService.recordSplit(order);
        // N-002：补缴/对账收口 = 已实收，落平台券成本台账（幂等）。
        platformCouponCostLedgerService.recordOnCollected(order);
        unpaidDunningService.onUnpaidCleared(order.getUserId());
        // 渠道成功/自动对账都要释放开门预授权；capture/已释放场景幂等 no-op
        if (order.getSessionId() != null) {
            consumerPreauthService.releaseBySessionId(order.getSessionId());
        }
        // 最后才终结痕迹：前面任一步失败 ⇒ 痕迹保留，reconciler 可重试
        orderPaymentService.finalizeChargePending(orderId, order.getPayTradeNo());
        return order;
    }

    /**
     * P1-2：收口证据不足（少收 / 来源不明的冻结基数）——保持 PENDING 之外必须留痕可追踪：
     * HIGH 卡走独立事务（REQUIRES_NEW），不会随本事务回滚丢失。
     */
    private void reportFinalizeInsufficient(CabinetOrder order, int netReceived, int grossReceived) {
        int unmaterialized = orderPaymentService.unmaterializedBaseCents(order);
        String type = unmaterialized > 0 ? "FINALIZE_PAID_BASE_UNVERIFIED" : "FINALIZE_UNDERPAID";
        String title = unmaterialized > 0
                ? "收口证据不足：冻结实收含未物化基数，需人工核验"
                : "收口证据不足：独立来源实收少于应付";
        String detail = "orderId=" + order.getOrderId() + " 独立来源毛额实收=" + grossReceived
                + " 分、净实收=" + netReceived + " 分、应付=" + order.getTotalAmountCents()
                + " 分、paid_amount_cents=" + order.getPaidAmountCents()
                + " 分（其中未物化基数=" + unmaterialized + " 分）"
                + "；未置 PAID，请核对渠道流水/人工核验后补记 HISTORICAL_BASE 或按差额补收";
        try {
            opsExceptionService.reportHighIndependent(type,
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            order.getDeviceId(), order.getSessionId(), order.getOrderId(), order.getUserId()),
                    null, title, detail);
        } catch (RuntimeException e) {
            log.error("finalize insufficient report failed order={}", order.getOrderId(), e);
        }
    }

    /** W-1：支付分终态证据——状态 DONE 且渠道实收金额（整数分）覆盖应付。 */
    private boolean hasPayScoreDoneEvidence(CabinetOrder order) {
        var rows = payScoreOrderMapper.findByOrderId(order.getOrderId());
        if (rows == null || rows.isEmpty()) {
            return false;
        }
        return rows.stream().anyMatch(po -> "DONE".equals(po.getOrderState())
                && po.getActualAmountCents() != null
                && po.getActualAmountCents() >= order.getTotalAmountCents());
    }

    /**
     * B1-B2：reconciler 确认渠道 SUCCESS 后补收口。渠道流水先落（幂等键同主链），
     * 再短事务置 PAID/freeze/split/markUsed；订单状态或金额异常只记录+告警，不擅自改单。
     */
    public boolean reconcileChargePending(String orderId, int traceTotalCents, String channel,
                                          int chargeCents, String tradeNo) {
        return runWithOrderPaymentLock(orderId, () -> {
            if (!orderPaymentService.hasChargePending(orderId)) {
                return false;
            }
            CabinetOrder order = orderRepository.findById(orderId).orElse(null);
            if (order == null) {
                return false;
            }
            boolean stateAbnormal = !STATUS_PENDING.equals(order.getStatus())
                    && !"PAID".equals(order.getStatus());
            boolean amountMismatch = order.getTotalAmountCents() != traceTotalCents;
            orderPaymentService.recordReconciledCharge(order, traceTotalCents, channel, chargeCents, tradeNo);
            if (stateAbnormal) {
                orderPaymentService.finalizeChargePending(orderId, tradeNo);
                reportChargePendingAbnormal(order, chargeCents, "订单状态 " + order.getStatus());
                return false;
            }
            if (amountMismatch) {
                orderPaymentService.finalizeChargePending(orderId, tradeNo);
                reportChargePendingAbnormal(order, chargeCents,
                        "订单总额 " + order.getTotalAmountCents() + " 分 ≠ 痕迹总额 " + traceTotalCents + " 分");
                return false;
            }
            CabinetOrder finalized = requiresNewTx.execute(status -> finalizeCollected(orderId));
            markUsedAfterCollect(finalized);
            afterCollected(finalized);
            return true;
        });
    }

    private void reportChargePendingAbnormal(CabinetOrder order, int chargeCents, String detail) {
        opsExceptionService.reportHighIndependent(
                "CHARGE_PENDING_RECONCILE_MANUAL",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(
                        null, null, order.getOrderId(), order.getUserId()),
                null,
                "渠道扣款成功但无法自动收口",
                "订单 " + order.getOrderId() + " 渠道已确认扣款 " + chargeCents + " 分（" + detail
                        + "），未自动改单，请人工核对");
    }

    private void afterCollected(CabinetOrder order) {
        try {
            memberService.onOrderPaid(order.getUserId(), order.getTotalAmountCents(), order.getOrderId());
        } catch (Exception ex) {
            log.warn("member stats on collect failed order={}", order.getOrderId(), ex);
        }
        try {
            notificationService.notifyConsumer(
                    order.getUserId(),
                    "order_paid",
                    Map.of("orderId", order.getOrderId(), "amount", yuan(order.getTotalAmountCents())),
                    ORDER,
                    order.getOrderId());
        } catch (Exception ex) {
            log.warn("order paid notification on collect failed order={}", order.getOrderId(), ex);
        }
    }

    private record PreparedCollect(CabinetOrder order, OrderPaymentService.ChargePlan plan, boolean netCovered) {}

    private static String yuan(int cents) {
        return java.math.BigDecimal.valueOf(cents, 2).toPlainString();
    }

    private CouponService.BestCoupon applyBestCouponForCollect(CabinetOrder order) {
        if (order.getUserId() == null || order.getTotalAmountCents() <= 0) {
            return null;
        }
        hydrate(order);
        int subtotal = order.getLines().stream()
                .mapToInt(CabinetOrderLine::getLineAmountCents)
                .sum();
        if (subtotal <= 0) {
            subtotal = order.getOriginalAmountCents() > 0
                    ? order.getOriginalAmountCents()
                    : order.getTotalAmountCents();
        }
        order.setOriginalAmountCents(subtotal);
        // CB-082（用户 2026-11-01 拍板「活动优先」）：活动价订单禁用券。
        // 结算主链在 SettlementOrderFinalizeService 已有同一道闸；补扣/代收链此前漏抄，
        // 会在活动价上再叠一张券（少收一张券面额）。
        if (order.getActivityDiscountCents() > 0) {
            order.setCouponId(null);
            order.setCouponDiscountCents(0);
            order.setTotalAmountCents(subtotal);
            return null;
        }
        if (order.getCouponId() != null) {
            int discount = couponService.discountForOrderCoupon(order.getCouponId(), subtotal);
            if (discount <= 0) {
                order.setCouponId(null);
                order.setCouponDiscountCents(0);
                order.setTotalAmountCents(subtotal);
                return null;
            }
            order.setCouponDiscountCents(discount);
            order.setTotalAmountCents(Math.max(0, subtotal - discount));
            return new CouponService.BestCoupon(order.getCouponId(), discount, null);
        }
        order.setTotalAmountCents(subtotal);
        // 🔴 V319：传 deviceId，否则范围判定被跳过（同 SettlementOrderFinalizeService）
        var best = couponService.selectBestCoupon(order.getUserId(), subtotal, order.getDeviceId());
        if (best.isEmpty()) {
            return null;
        }
        var pick = best.get();
        int discount = Math.min(pick.discountCents(), subtotal);
        order.setCouponId(pick.couponId());
        order.setCouponDiscountCents(discount);
        order.setTotalAmountCents(Math.max(0, subtotal - discount));
        return pick;
    }

    private void restoreInventory(CabinetOrder order) {
        hydrate(order);
        if (!order.isInventoryDeducted() || order.getLines() == null || order.getLines().isEmpty()) {
            return;
        }
        List<RecognizedItem> items = order.getLines().stream()
                .map(l -> new RecognizedItem(l.getSkuId(), l.getQuantity(), 1f))
                .toList();
        Map<String, String> batchBySku = order.getLines().stream()
                .filter(l -> l.getBatchNo() != null && !l.getBatchNo().isBlank())
                .collect(Collectors.toMap(CabinetOrderLine::getSkuId, CabinetOrderLine::getBatchNo, (a, b) -> a, java.util.HashMap::new));
        inventoryService.restoreForOrder(order.getDeviceId(), items, batchBySku, order.getOrderId());
        order.setInventoryDeducted(false);
    }

    private CabinetOrder requirePendingScoped(Long operatorId, String orderId) {
        CabinetOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, order.getDeviceId());
        if (!STATUS_PENDING.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PENDING);
        }
        return order;
    }

    private void hydrate(CabinetOrder order) {
        if (order.getLines() == null || order.getLines().isEmpty()) {
            order.setLines(new ArrayList<>(orderLineRepository.findByOrderId(order.getOrderId())));
        }
    }

    private boolean recentlyReminded(String orderId) {
        Instant since = Instant.now().minus(REMIND_COOLDOWN_MINUTES, ChronoUnit.MINUTES);
        List<AdminAuditLog> logs = auditLogRepository
                .findByTargetTypeAndTargetIdOrderByCreatedAtAsc(ORDER, orderId);
        for (int i = logs.size() - 1; i >= 0; i--) {
            AdminAuditLog row = logs.get(i);
            if ("ORDER_REMIND".equals(row.getAction())
                    && row.getCreatedAt() != null
                    && row.getCreatedAt().isAfter(since)) {
                return true;
            }
        }
        return false;
    }

    private <T> T runWithOrderPaymentLock(String orderId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(OrderPaymentService.orderPaymentLockKey(orderId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单支付处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException | BalanceInsufficientException e) {
            // 原样穿透：同 OrderPaymentService（审计 P1-1），包成 500 会毒化事务并打断 F1-B 信号链
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(OrderPaymentService.orderPaymentLockKey(orderId));
        }
    }
}
