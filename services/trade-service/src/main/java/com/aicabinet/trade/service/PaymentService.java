package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.common.dto.AlipayPayParams;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.RechargeOrderDto;
import com.aicabinet.common.dto.RechargePrepayResponse;
import com.aicabinet.common.dto.WxPayParams;
import com.aicabinet.trade.util.BizIds;
import com.aicabinet.trade.util.YuanFen;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.payment.AlipayNotifyService;
import com.aicabinet.trade.payment.AlipayPayClient;
import com.aicabinet.trade.payment.WeChatPayClient;
import com.aicabinet.trade.payment.WeChatPayNotifyService;
import com.aicabinet.trade.payment.WeChatPayV3Signer;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.TextTruncate;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentService {
    private static final String TRANSACTION_ID = "transaction_id";
    private static final String TRADE_FINISHED = "TRADE_FINISHED";
    private static final String TRADE_SUCCESS = "TRADE_SUCCESS";
    private static final String OUT_TRADE_NO = "out_trade_no";
    private static final String TRADE_STATUS = "trade_status";
    private static final String TRADE_STATE = "trade_state";
    private static final String PREPAY_ID = "prepay_id=";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String TRADE_NO = "trade_no";
    private static final String ORDERID = "orderId";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String STATUS_PENDING = "PENDING";
    private static final String AMOUNT = "amount";

    /**
     * 支付场景：支付宝小程序内支付。客户端（uni-app 编译到 mp-alipay）在
     * prepay 请求里显式声明；空值一律按 H5/浏览器口径处理（向后兼容）。
     */
    public static final String PAY_SCENE_MINI_APP = "MINI_APP";

    private static boolean isMiniAppPayScene(String payScene) {
        return payScene != null && PAY_SCENE_MINI_APP.equalsIgnoreCase(payScene.trim());
    }


    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final RechargeOrderMapper rechargeOrderRepository;
    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final WeChatPayProperties weChatPayProperties;
    private final SecurityProperties securityProperties;
    private final WeChatPayClient weChatPayClient;
    private final WeChatPayV3Signer v3Signer;
    private final WeChatPayNotifyService notifyService;
    private final AlipayPayClient alipayPayClient;
    private final AlipayNotifyService alipayNotifyService;
    private final BalanceLedgerService balanceLedgerService;
    private final SystemConfigService systemConfigService;
    private final NotificationService notificationService;
    private final PayScoreService payScoreService;
    private final DistributedLockService distributedLockService;
    private final PaymentOperationMapper paymentOperationRepository;
    private final OpsAlertDispatcher opsAlertDispatcher;
    private final MemberService memberService;
    private final PaymentService self;

    /** 充值入账后自动补扣欠款；setter 可选注入避免构造器膨胀与循环依赖，为 null 时跳过。 */
    private UnpaidAutoCollectService unpaidAutoCollectService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setUnpaidAutoCollectService(UnpaidAutoCollectService unpaidAutoCollectService) {
        this.unpaidAutoCollectService = unpaidAutoCollectService;
    }

    public PaymentService(RechargeOrderMapper rechargeOrderRepository,
                          UserInfoMapper userInfoRepository,
                          UserAccountMapper userAccountRepository,
                          WeChatPayProperties weChatPayProperties,
                          SecurityProperties securityProperties,
                          WeChatPayClient weChatPayClient,
                          WeChatPayV3Signer v3Signer,
                          WeChatPayNotifyService notifyService,
                          AlipayPayClient alipayPayClient,
                          AlipayNotifyService alipayNotifyService,
                          BalanceLedgerService balanceLedgerService,
                          SystemConfigService systemConfigService,
                          NotificationService notificationService,
                          PayScoreService payScoreService,
                          DistributedLockService distributedLockService,
                          PaymentOperationMapper paymentOperationRepository,
                          OpsAlertDispatcher opsAlertDispatcher,
                          MemberService memberService,
                          @Lazy PaymentService self) {
        this.rechargeOrderRepository = rechargeOrderRepository;
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.weChatPayProperties = weChatPayProperties;
        this.securityProperties = securityProperties;
        this.weChatPayClient = weChatPayClient;
        this.v3Signer = v3Signer;
        this.notifyService = notifyService;
        this.alipayPayClient = alipayPayClient;
        this.alipayNotifyService = alipayNotifyService;
        this.balanceLedgerService = balanceLedgerService;
        this.systemConfigService = systemConfigService;
        this.notificationService = notificationService;
        this.payScoreService = payScoreService;
        this.distributedLockService = distributedLockService;
        this.paymentOperationRepository = paymentOperationRepository;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.memberService = memberService;
        this.self = self;
    }

    /**
     * 幂等锁内：短事务落 PENDING 单，渠道预下单 HTTP 在事务外。
     */
    public RechargePrepayResponse createRechargePrepay(Long userId, String requestedChannel,
                                                       int amountCents, String requestedIdempotencyKey) {
        // 旧签名（无 payScene）：微信可用；支付宝无小程序场景会被前置校验拒绝（网页已下线）。
        return createRechargePrepay(userId, requestedChannel, amountCents, requestedIdempotencyKey, null);
    }

    /**
     * @param payScene 支付场景（{@code MINI_APP} = 支付宝小程序内支付）；null/其它 = H5 口径。
     *                 只影响支付宝渠道：小程序内只能 {@code trade.create + my.tradePay}，
     *                 不能提交 wap 表单。
     */
    public RechargePrepayResponse createRechargePrepay(Long userId, String requestedChannel,
                                                       int amountCents, String requestedIdempotencyKey,
                                                       String payScene) {
        if (userId == null || amountCents <= 0
                || requestedIdempotencyKey == null || requestedIdempotencyKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        String channel = PayChannels.normalize(requestedChannel);
        // 渠道/场景校验必须在落 PENDING 单之前：旧实现先 insert 再在 switch/
        // createAlipayPrepay 抛错，非法渠道与支付宝非小程序场景都会留一张
        // 占着幂等键的孤儿 PENDING 单，同 key 修正重试还撞渠道不一致冲突。
        if (!PayChannels.WECHAT.equals(channel) && !PayChannels.ALIPAY.equals(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.UNSUPPORTED_CHANNEL);
        }
        if (PayChannels.ALIPAY.equals(channel) && !isMiniAppPayScene(payScene)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "支付宝网页充值已下线，请在支付宝小程序内充值");
        }
        String idempotencyKey = requestedIdempotencyKey.trim();
        if (!distributedLockService.tryLock(rechargeIdempotencyLockKey(idempotencyKey), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "充值请求处理中，请稍后重试");
        }
        try {
            return doCreateRechargePrepay(userId, channel, amountCents, idempotencyKey, payScene);
        } finally {
            distributedLockService.unlock(rechargeIdempotencyLockKey(idempotencyKey));
        }
    }

    private RechargePrepayResponse doCreateRechargePrepay(Long userId, String channel,
                                                          int amountCents, String idempotencyKey,
                                                          String payScene) {
        // DC-6：上限型键 fail-safe——0/负数回落默认（不再有「不限制」形态）
        int maxCents = systemConfigService.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000);
        if (amountCents > maxCents) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单次充值不超过 ¥" + String.format("%.2f", maxCents / 100.0));
        }
        RechargeOrder existing = rechargeOrderRepository.findByIdempotencyKey(idempotencyKey).orElse(null);
        if (existing != null) {
            if (!existing.getUserId().equals(userId)
                    || existing.getAmountCents() != amountCents
                    || !existing.getChannel().equals(channel)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.INVALID_REQUEST);
            }
            return toPrepayResponse(existing, payScene);
        }
        RechargeOrder order = self.insertPendingRechargeOrder(userId, channel, amountCents, idempotencyKey);
        return switch (channel) {
            case PayChannels.WECHAT -> createWeChatPrepay(order, userId);
            case PayChannels.ALIPAY -> createAlipayPrepay(order, payScene);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.UNSUPPORTED_CHANNEL);
        };
    }

    @Transactional
    public RechargeOrder insertPendingRechargeOrder(Long userId, String channel,
                                                    int amountCents, String idempotencyKey) {
        RechargeOrder existing = rechargeOrderRepository.findByIdempotencyKey(idempotencyKey).orElse(null);
        if (existing != null) {
            // 与 doCreateRechargePrepay 同判据：锁租约过期等竞态下不得把他人/异额/异渠道的单
            // 当作本单返回（否则会按对方订单金额拉收银台、入账到对方）。
            if (!existing.getUserId().equals(userId)
                    || existing.getAmountCents() != amountCents
                    || !existing.getChannel().equals(channel)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.INVALID_REQUEST);
            }
            return existing;
        }
        RechargeOrder order = new RechargeOrder();
        order.setOrderId(BizIds.nextNumeric());
        order.setUserId(userId);
        order.setAmountCents(amountCents);
        order.setChannel(channel);
        order.setStatus(STATUS_PENDING);
        order.setIdempotencyKey(idempotencyKey);
        rechargeOrderRepository.save(order);
        return order;
    }

    @Transactional
    public void persistWxPrepayId(String orderId, String prepayId) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || !STATUS_PENDING.equals(order.getStatus())) {
            return;
        }
        order.setWxPrepayId(prepayId);
        rechargeOrderRepository.save(order);
    }

    @Transactional
    public void persistAlipayTradeNoForPending(String orderId, String tradeNo) {
        if (tradeNo == null || tradeNo.isBlank()) {
            return;
        }
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || !STATUS_PENDING.equals(order.getStatus())) {
            return;
        }
        order.setAlipayTradeNo(tradeNo.trim());
        rechargeOrderRepository.save(order);
    }

    private RechargePrepayResponse toPrepayResponse(RechargeOrder order, String payScene) {
        // 充值幂等（终态重放）：同 key 重试命中已 PAID 单时必须明确回「已到账」，
        // 不得再回 mock/收银台参数——旧实现支付宝终态一律回 mode=mock，前端随即调
        // confirmMockRecharge（生产 mock 关闭 ⇒ 404 假失败；CANCELLED 单则撞状态闸），
        // 微信 live 则抛 ORDER_NOT_PENDING 假失败。两者都会诱导用户换新 key 重复充值。
        // debugInfo.status=PAID 是给新前端的判据（先于 mode 判断，不拉收银台、不调 mock 确认）；
        // 旧前端拿到无签名 live 响应只会报错停下，不会重复扣款（滚动兼容 fail-closed）。
        if ("PAID".equals(order.getStatus())) {
            return new RechargePrepayResponse(order.getChannel(), order.getOrderId(), null, null,
                    Map.of(ORDERID, order.getOrderId(), "mode", "live", "status", "PAID"));
        }
        if (!STATUS_PENDING.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "充值订单已取消或关闭，请重新发起充值");
        }
        if (PayChannels.ALIPAY.equals(order.getChannel())) {
            boolean mini = isMiniAppPayScene(payScene);
            // 幂等重放：小程序场景下同 key 重试必须先还回**同一笔** trade_no
            // （my.tradePay 可对同一 tradeNo 重复拉起）。旧实现无条件重建 wap 单，
            // 小程序里拿到 HTML 表单 = 死路。
            String existingTradeNo = order.getAlipayTradeNo();
            if (mini
                    && STATUS_PENDING.equals(order.getStatus())
                    && existingTradeNo != null && !existingTradeNo.isBlank()
                    && !existingTradeNo.startsWith("mock_")) {
                return new RechargePrepayResponse(
                        order.getChannel(), order.getOrderId(), null,
                        new AlipayPayParams(order.getOrderId(), existingTradeNo, null, null),
                        Map.of(ORDERID, order.getOrderId(), "mode", "live", "payScene", PAY_SCENE_MINI_APP));
            }
            if ((mini ? alipayPayClient.isMiniConfigured() : alipayPayClient.isConfigured())
                    && STATUS_PENDING.equals(order.getStatus())) {
                return createAlipayPrepay(order, payScene);
            }
            // 与微信分支同口径：渠道未配置且 mock 关闭时 fail-closed，绝不回 mode=mock
            // 诱导前端调 confirmMockRecharge（生产 404 假失败 / 体验环境误入账）。
            if (!securityProperties.mockEnabled()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        ApiMessages.ALIPAY_MINI_NOT_CONFIGURED);
            }
            return new RechargePrepayResponse(order.getChannel(), order.getOrderId(), null,
                    new AlipayPayParams(order.getOrderId(), order.getAlipayTradeNo(), null, null),
                    Map.of(ORDERID, order.getOrderId(), "mode", "mock"));
        }
        // H10: live 已配置时不得返回 MOCK_SIGN 等模拟参数，复用真实预下单分支重签
        if (weChatPayProperties.isConfigured()) {
            if (!STATUS_PENDING.equals(order.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PENDING);
            }
            return createWeChatPrepay(order, order.getUserId());
        }
        if (!securityProperties.mockEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, ApiMessages.WECHAT_PAY_NOT_CONFIGURED);
        }
        Map<String, String> info = Map.of(ORDERID, order.getOrderId(), "mode", "mock");
        WxPayParams wxPay = new WxPayParams(String.valueOf(Instant.now().getEpochSecond()),
                UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                PREPAY_ID + order.getWxPrepayId(), "RSA", "MOCK_SIGN", null);
        return new RechargePrepayResponse(order.getChannel(), order.getOrderId(), wxPay, null, info);
    }

    private RechargePrepayResponse createWeChatPrepay(RechargeOrder order, Long userId) {
        if (weChatPayProperties.isConfigured()) {
            UserInfo user = userInfoRepository.findById(userId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
            if (user.getWxOpenId() == null || user.getWxOpenId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.WX_OPENID_NOT_BOUND);
            }
            String prepayId = weChatPayClient.unifiedOrderJsapi(
                    user.getWxOpenId(), order.getOrderId(), order.getAmountCents(),
                    "AI开门柜充值");
            self.persistWxPrepayId(order.getOrderId(), prepayId);
            order.setWxPrepayId(prepayId);

            String timeStamp = String.valueOf(Instant.now().getEpochSecond());
            String nonceStr = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            String packageValue = PREPAY_ID + prepayId;
            String paySign = v3Signer.signJsapi(
                    weChatPayProperties.appId(), timeStamp, nonceStr, packageValue,
                    weChatPayProperties.privateKey());
            WxPayParams wxPay = new WxPayParams(timeStamp, nonceStr, packageValue, "RSA", paySign, null);
            return new RechargePrepayResponse(
                    PayChannels.WECHAT,
                    order.getOrderId(),
                    wxPay,
                    null,
                    Map.of(ORDERID, order.getOrderId(), "mode", "live", "apiVersion", "v3"));
        }

        if (!securityProperties.mockEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, ApiMessages.WECHAT_PAY_NOT_CONFIGURED);
        }
        order.setWxPrepayId("mock_prepay_" + order.getOrderId());
        self.persistWxPrepayId(order.getOrderId(), order.getWxPrepayId());
        WxPayParams wxPay = new WxPayParams(
                String.valueOf(Instant.now().getEpochSecond()),
                UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                PREPAY_ID + order.getWxPrepayId(),
                "RSA",
                "MOCK_SIGN",
                null);
        return new RechargePrepayResponse(
                PayChannels.WECHAT,
                order.getOrderId(),
                wxPay,
                null,
                Map.of(ORDERID, order.getOrderId(), "mode", "mock", "apiVersion", "v3"));
    }

    private RechargePrepayResponse createAlipayPrepay(RechargeOrder order, String payScene) {
        boolean mini = isMiniAppPayScene(payScene);
        if (!mini) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "支付宝网页充值已下线，请在支付宝小程序内充值");
        }
        if (alipayPayClient.isMiniConfigured()) {
            UserInfo user = userInfoRepository.findById(order.getUserId()).orElse(null);
            String buyerId = user == null ? null : user.getAlipayUserId();
            if (buyerId == null || buyerId.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        ApiMessages.ALIPAY_BUYER_NOT_BOUND);
            }
            AlipayPayClient.AlipayPrepayResult prepay = alipayPayClient.createMiniPay(
                    order.getOrderId(), order.getAmountCents(), "AI开门柜充值", buyerId);
            self.persistAlipayTradeNoForPending(order.getOrderId(), prepay.tradeNo());
            order.setAlipayTradeNo(prepay.tradeNo());
            AlipayPayParams alipayPay = new AlipayPayParams(
                    order.getOrderId(), prepay.tradeNo(), null, null);
            return new RechargePrepayResponse(
                    PayChannels.ALIPAY,
                    order.getOrderId(),
                    null,
                    alipayPay,
                    Map.of(ORDERID, order.getOrderId(), "mode", "live", "payScene", PAY_SCENE_MINI_APP));
        }
        if (!securityProperties.mockEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    ApiMessages.ALIPAY_MINI_NOT_CONFIGURED);
        }
        order.setAlipayTradeNo("mock_alipay_" + order.getOrderId());
        self.persistAlipayTradeNoForPending(order.getOrderId(), order.getAlipayTradeNo());
        AlipayPayParams alipayPay = new AlipayPayParams(
                order.getOrderId(),
                order.getAlipayTradeNo(),
                null,
                null);
        return new RechargePrepayResponse(
                PayChannels.ALIPAY,
                order.getOrderId(),
                null,
                alipayPay,
                Map.of(ORDERID, order.getOrderId(), "mode", "mock"));
    }

    @Transactional
    public RechargeOrderDto confirmRechargeMock(Long userId, String orderId) {
        if (!securityProperties.mockEnabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
        }
        return runWithRechargeLock(orderId, 60, () -> {
            RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
            if (!order.getUserId().equals(userId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.ORDER_ACCESS_DENIED);
            }
            self.doCreditRecharge(orderId, order.getAmountCents(), null, null);
            return toDto(rechargeOrderRepository.findById(orderId).orElse(order));
        });
    }

    /**
     * 验签（含 Redisson nonce）在事务外；入账走独立短事务，避免远程占用 DB 连接。
     */
    public void handleWeChatNotify(String body,
                                   String timestamp,
                                   String nonce,
                                   String signature,
                                   String serial) {
        JsonNode transaction = notifyService.parseAndVerify(body, timestamp, nonce, signature, serial);
        try {
            if (!STATUS_SUCCESS.equals(transaction.path(TRADE_STATE).asText())) {
                String tradeState = transaction.path(TRADE_STATE).asText();
                log.info("wechat notify ignored trade_state={}", tradeState);
                return;
            }
            String outTradeNo = transaction.path(OUT_TRADE_NO).asText(null);
            if (outTradeNo == null) {
                throw new IllegalArgumentException(ApiMessages.MISSING_OUT_TRADE_NO);
            }
            // P3-4：无主回调＝渠道已收款但系统查无此单。旧写法 .ifPresent(...) 对 Optional.empty()
            // 完全静默，渠道拿到 200 后停止重投 ⇒ 钱到了没入账且无人知。改显式分支并留痕。
            RechargeOrder order = rechargeOrderRepository.findById(outTradeNo).orElse(null);
            if (order == null) {
                alertSilentCallback("WECHAT_RECHARGE_NOTIFY_ORDER_NOT_FOUND", "微信充值回调无主订单",
                        "outTradeNo=" + outTradeNo + " 渠道已收款但系统无此充值单，未入账，需人工核对");
                return;
            }
            if (!PayChannels.WECHAT.equalsIgnoreCase(order.getChannel())) {
                alertSilentCallback("WECHAT_RECHARGE_NOTIFY_CHANNEL_MISMATCH", "微信充值回调渠道不符",
                        "outTradeNo=" + outTradeNo + " channel=" + order.getChannel() + " 未入账，需人工核对");
                return;
            }
            int notifyCents = transaction.path(AMOUNT).path("total").asInt(0);
            if (notifyCents <= 0) {
                alertSilentCallback("WECHAT_RECHARGE_NOTIFY_AMOUNT_INVALID", "微信充值回调金额异常",
                        "outTradeNo=" + outTradeNo + " amount.total=" + notifyCents + " 未入账，需人工核对");
                return;
            }
            creditRechargeNotify(outTradeNo, notifyCents,
                    transaction.path(TRANSACTION_ID).asText(null), null);

        } catch (RuntimeException e) {
            // MA-314（R23X-03 收口）：验签过了但这一支没入账 ⇒ 归还 nonce 槽位，让渠道重投真正重试。
            // 不归还则 10 分钟 TTL 内每次重投都被判 WECHAT_NOTIFY_REPLAY，钱到没入账只能等查单兜底。
            // 入账本身幂等（recharge-credit 幂等键），归还后重投不会重复加余额。
            notifyService.releaseNonce(nonce);
            throw e;
        }
    }

        /**
     * 微信 V3 退款结果通知（2026-10-23）：商户平台手工退款此前是系统盲区
     * （refundWeChatPartial 只覆盖系统内发起的退款，无回调端点可配置入口），
     * 手工退款会绕过余额扣减形成幽灵余额（实证：0.10 元充值经商户平台退款后余额未减）。
     * 本方法识别「非系统内发起」的退款并同步扣余额、推进单据；
     * 系统内发起的退款（outRefundNo 已写 payment_operation.gateway_trade_no）只做确认不重复扣。
     * 验签/解密/防重放复用 {@link WeChatPayNotifyService#parseAndVerify}。
     */
    public void handleWeChatRefundNotify(String body,
                                         String timestamp,
                                         String nonce,
                                         String signature,
                                         String serial) {
        JsonNode refund = notifyService.parseAndVerify(body, timestamp, nonce, signature, serial);
        try {

            String outTradeNo = refund.path(OUT_TRADE_NO).asText(null);
            String refundId = refund.path("refund_id").asText(null);
            String refundStatus = refund.path("refund_status").asText("");
            if (outTradeNo == null || outTradeNo.isBlank()) {
                // P3-4：退款回调无单号＝无法定位订单，旧写法只 log.warn 后静默 200。
                alertSilentCallback("WECHAT_REFUND_NOTIFY_MISSING_OUT_TRADE_NO", "微信退款回调缺 out_trade_no",
                        "refundId=" + refundId + " refundStatus=" + refundStatus + " 未入账，需人工核对");
                return;
            }
            // MA-088：缺 refund_id 的回调原来照入账，幂等键退化成常量 "channel-refund-sync:null"——
            // 不同订单的第二笔命中同一键时 BalanceLedgerService 直接返回旧流水**不扣款**，单据却照涨 ⇒ 幽灵余额。
            // 只在缺关键字段时拒绝入账并转人工；键格式**刻意不动**——微信会重投通知，
            // 老库已存在旧键流水，改字面量会让部署后的重投被当成新键重复扣一次。
            if (refundId == null || refundId.isBlank()) {
                log.error("wechat refund notify missing refund_id orderId={} status={} —— 缺幂等键，拒绝入账",
                        outTradeNo, refundStatus);
                opsAlertDispatcher.sendAfterCommit("WECHAT_REFUND_SYNC_MISSING_REFUND_ID", "微信退款回调缺 refund_id",
                        "orderId=" + outTradeNo + " 需人工核对（缺幂等键，未入账）");
                return;
            }
            if (!STATUS_SUCCESS.equals(refundStatus)) {
                if ("ABNORMAL".equals(refundStatus)) {
                    log.error("wechat refund notify abnormal confirmed orderId={} refundId={}", outTradeNo, refundId);
                    opsAlertDispatcher.sendAfterCommit("WECHAT_REFUND_ABNORMAL", "微信退款异常（回调确认）",
                            "orderId=" + outTradeNo + " refundId=" + refundId + " 需人工介入");
                } else {
                    log.info("wechat refund notify ignored refund_status={} orderId={}", refundStatus, outTradeNo);
                }
                return;
            }
            int refundCents = refund.path("amount").path("refund").asInt(0);
            if (refundCents <= 0) {
                // P3-4：金额缺失的退款回调旧写法静默 200，渠道不再重投 ⇒ 手工退款永远不同步。
                alertSilentCallback("WECHAT_REFUND_NOTIFY_MISSING_REFUND_AMOUNT", "微信退款回调金额异常",
                        "orderId=" + outTradeNo + " refundId=" + refundId + " refund=" + refundCents
                                + " 未入账，需人工核对");
                return;
            }
            String outRefundNo = refund.path("out_refund_no").asText("").trim();
            if (!outRefundNo.isEmpty() && isKnownSystemRefundNo(outRefundNo)) {
                log.info("wechat refund notify skipped (system-initiated) orderId={} outRefundNo={}",
                        outTradeNo, outRefundNo);
                return;
            }
            syncChannelSideRefund(outTradeNo, refundCents, refundId);

        } catch (RuntimeException e) {
            // MA-314：与充值回调同族——退款同步抛异常＝这笔还没落账，归还 nonce 让微信重投进得来。
            // 同步本身有幂等键（channel-refund-sync:refundId + MA-269 的 applied 判定），重投不会双扣余额。
            notifyService.releaseNonce(nonce);
            throw e;
        }
    }

        /** 渠道退款单号是否出自系统内发起（商户平台手工退款单号在系统内无对应流水）。 */
    private boolean isKnownSystemRefundNo(String outRefundNo) {
        return paymentOperationRepository.selectCount(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getGatewayTradeNo, outRefundNo)
                .eq(PaymentOperation::getChannel, PayChannels.WECHAT)) > 0;
    }

    /**
     * 手工退款同步：扣余额 + 推进单据。事务边界照 {@link BalanceLedgerService} 的锁序约定
     * （Redis 用户锁外置、编程式短事务，外层禁 @Transactional 包裹）；
     * 幂等键 = 渠道退款单号（同一退款单重推不重复扣，findByIdempotencyKey 先查）；
     * 单据推进复用 {@link #finalizeChannelPartialRefund}（含满额置 REFUNDED）。
     * 余额不足（用户已消费部分资金）：不扣款、告警、返回 200 终止微信重试，人工处置——
     * 重试不可能自愈，与 WeChatRefundReconciler 的 ABNORMAL「需人工介入」同款处置。
     */
    private void syncChannelSideRefund(String orderId, int refundCents, String refundId) {
        RechargeOrder order = rechargeOrderRepository.findById(orderId).orElse(null);
        if (order == null) {
            // P3-4：渠道已退款但系统无此充值单 —— 与充值回调无主同族，必须留痕。
            alertSilentCallback("WECHAT_REFUND_SYNC_ORDER_NOT_FOUND", "微信手工退款同步无主订单",
                    "orderId=" + orderId + " refundId=" + refundId + " refundCents=" + refundCents
                            + " 未扣余额，需人工核对");
            return;
        }
        if (!PayChannels.WECHAT.equalsIgnoreCase(order.getChannel())) {
            alertSilentCallback("WECHAT_REFUND_SYNC_CHANNEL_MISMATCH", "微信手工退款同步渠道不符",
                    "orderId=" + orderId + " refundId=" + refundId + " channel=" + order.getChannel()
                            + " 未扣余额，需人工核对");
            return;
        }
        // P2-6（2026-11-12）：微信会**重投**退款通知。余额侧靠幂等键去重（账本 findByIdempotencyKey
        // 命中即原样返回），但**单据推进此前是无条件累加** ⇒ 同一条 refund_id 重投会把 refunded_cents
        // 记两次、订单提前置 REFUNDED（账面比渠道多退，分账/对账全跟着错）。
        // 判据就用账本流水本身：同幂等键的流水已存在＝这笔退款已入过账，整段跳过（流水是永久事实，
        // 存活期覆盖整个渠道重试窗口）。**这一条只是快速通道**——检查与写入不在同一临界区，
        // 并发投递时两边都能通过；权威判据是下面 changeTracked 返回的 applied（MA-269）。
        String idemKey = "channel-refund-sync:" + refundId;
        if (paymentOperationRepository.findByIdempotencyKey(idemKey).isPresent()) {
            log.info("wechat refund sync duplicate delivery ignored orderId={} refundId={}", orderId, refundId);
            return;
        }
        int already = Math.max(0, order.getRefundedCents());
        if (already + refundCents > order.getAmountCents()) {
            log.error("wechat refund sync over-refund orderId={} already={} refundCents={} amount={}",
                    orderId, already, refundCents, order.getAmountCents());
            sendOpsAlert("WECHAT_REFUND_SYNC_OVER_REFUND", "微信手工退款同步超退",
                    "orderId=" + orderId + " refundId=" + refundId + " 需人工核对", order);
            return;
        }
        BalanceLedgerService.AppliedChange applied;
        try {
            applied = balanceLedgerService.changeTracked(order.getUserId(), -refundCents, "RECHARGE_REFUND",
                    orderId, idemKey, "微信商户平台退款同步");
        } catch (ResponseStatusException e) {
            if (e.getStatusCode() == HttpStatus.PRECONDITION_FAILED) {
                log.error("wechat refund sync insufficient balance orderId={} userId={} refundCents={}",
                        orderId, order.getUserId(), refundCents);
                sendOpsAlert("WECHAT_REFUND_SYNC_INSUFFICIENT_BALANCE", "微信手工退款同步失败：余额不足",
                        "orderId=" + orderId + " refundId=" + refundId
                                + " 需人工扣减余额（用户已消费部分资金）", order);
                return;
            }
            throw e;
        }
        // 🔴 MA-269（2026-11-15）：只有**真的扣了款**的那一次才推进单据。上面第 45 行的
        // findByIdempotencyKey 只是快速通道——它与写流水不在同一个临界区，同一 refund_id 的
        // 两次并发投递都能通过检查；余额侧因为有幂等键只会扣一次，若不看 applied 就会
        // 「扣一次款、记两次已退额」，把后续合法退款挡在「可退金额不足」上。
        if (!applied.applied()) {
            log.info("wechat refund sync duplicate delivery (ledger already applied) orderId={} refundId={}",
                    orderId, refundId);
            return;
        }
        self.finalizeChannelPartialRefund(orderId, refundCents);
        log.info("wechat manual refund synced orderId={} refundId={} cents={}", orderId, refundId, refundCents);
    }

    /** 验签在事务外；入账走独立短事务。 */
    public void handleAlipayNotify(Map<String, String> params) {
        Map<String, String> verified = alipayNotifyService.parseAndVerify(params);
        if (isAlipayAgreementNotify(verified)) {
            String external = firstNonBlank(verified.get("external_agreement_no"), verified.get("external_sign_no"));
            String agreementNo = verified.get("agreement_no");
            String status = firstNonBlank(verified.get("status"), verified.get("agreement_status"));
            // H68(b) buyer 校验此前是死代码：3 参重载把 alipay_user_id 丢了。
            String alipayUserId = firstNonBlank(verified.get("alipay_user_id"),
                    firstNonBlank(verified.get("buyer_id"), verified.get("user_id")));
            boolean ok = payScoreService.bindAlipayAgreementFromNotify(external, agreementNo, status,
                    alipayUserId);
            log.info("alipay agreement notify handled ok={} external={} agreement={}", ok, external, agreementNo);
            if (!ok) {
                // 绑定失败仍回 success 止重投（重投同一报文结果不变），但必须留痕：
                // 用户已在支付宝签约、本地未激活，客服/运营要能定位 external 单号。
                alertSilentCallback("ALIPAY_AGREEMENT_NOTIFY_UNBOUND", "支付宝协议通知未绑定",
                        "external=" + external + " agreement=" + agreementNo + " status=" + status
                                + " 本地未激活免密，需人工核对");
            }
            return;
        }
        // 退款通知与支付通知共用 notify_url（trade.refund 显式带了同一地址）：
        // 带 refund_fee/gmt_refund 的报文绝不能走充值入账——部分退款后订单已
        // REFUNDED 结案时入账闸抛 409，渠道会按非 2xx 反复重投；商户后台手工
        // 退款更不会同步扣余额（幽灵余额），必须显形转人工。系统内发起的退款
        // 以 out_request_no 命中既有流水为准，确认即 ack，不重复处置。
        if (isAlipayRefundNotify(verified)) {
            handleAlipayRefundNotify(verified);
            return;
        }
        String tradeStatus = verified.get(TRADE_STATUS);
        if (!TRADE_SUCCESS.equals(tradeStatus) && !TRADE_FINISHED.equals(tradeStatus)) {
            log.info("alipay notify ignored trade_status={}", tradeStatus);
            return;
        }
        String outTradeNo = verified.get(OUT_TRADE_NO);
        if (outTradeNo == null || outTradeNo.isBlank()) {
            // 验签已过但无单号：重投同一报文永远无单号，抛错只换无限重投；告警后 ack。
            alertSilentCallback("ALIPAY_RECHARGE_NOTIFY_MISSING_OUT_TRADE_NO",
                    "支付宝充值回调缺 out_trade_no",
                    "tradeNo=" + verified.get(TRADE_NO) + " total_amount=" + verified.get("total_amount")
                            + " 未入账，需人工核对");
            return;
        }
        // P3-4：与微信回调同族——无主／渠道不符／金额异常一律留痕，响应仍为 200。
        RechargeOrder order = rechargeOrderRepository.findById(outTradeNo).orElse(null);
        if (order == null) {
            alertSilentCallback("ALIPAY_RECHARGE_NOTIFY_ORDER_NOT_FOUND", "支付宝充值回调无主订单",
                    "outTradeNo=" + outTradeNo + " 渠道已收款但系统无此充值单，未入账，需人工核对");
            return;
        }
        if (!PayChannels.ALIPAY.equalsIgnoreCase(order.getChannel())) {
            alertSilentCallback("ALIPAY_RECHARGE_NOTIFY_CHANNEL_MISMATCH", "支付宝充值回调渠道不符",
                    "outTradeNo=" + outTradeNo + " channel=" + order.getChannel() + " 未入账，需人工核对");
            return;
        }
        int notifyCents;
        try {
            notifyCents = parseAlipayAmountCents(verified.get("total_amount"));
        } catch (IllegalArgumentException e) {
            // 金额不可解析与金额为 0 同口径：告警后 ack。旧写法抛 500，渠道按失败
            // 重投同一报文一整天，且不走 alertSilentCallback 留痕。
            notifyCents = 0;
        }
        if (notifyCents <= 0) {
            alertSilentCallback("ALIPAY_RECHARGE_NOTIFY_AMOUNT_INVALID", "支付宝充值回调金额异常",
                    "outTradeNo=" + outTradeNo + " total_amount=" + verified.get("total_amount")
                            + " 未入账，需人工核对");
            return;
        }
        // H13: 金额与订单一致性校验前置到 notify_id 占位之前，占位成功后才入账。
        // 该分支本来就有 log.error + 409（渠道会重投且人工可见），不属于「静默」，不重复告警。
        if (notifyCents != order.getAmountCents()) {
            log.error("alipay notify amount mismatch orderId={} expected={} notify={}",
                    order.getOrderId(), order.getAmountCents(), notifyCents);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "充值金额与订单不一致");
        }
        String notifyTradeNo = verified.get(TRADE_NO);
        String persistedTradeNo = order.getAlipayTradeNo();
        if (persistedTradeNo != null && !persistedTradeNo.isBlank()
                && !persistedTradeNo.startsWith("mock_")
                && notifyTradeNo != null && !notifyTradeNo.isBlank()
                && !persistedTradeNo.trim().equals(notifyTradeNo.trim())) {
            alertSilentCallback("ALIPAY_RECHARGE_NOTIFY_TRADE_NO_MISMATCH",
                    "支付宝充值回调交易号不符",
                    "outTradeNo=" + outTradeNo + " persistedTradeNo=" + persistedTradeNo
                            + " notifyTradeNo=" + notifyTradeNo + " 未入账，需人工核对");
            return;
        }
        // buyer 校验按标识形态配对比较：已存 2088 user_id 比 buyer_id，已存 open_id
        // 比 buyer_open_id。旧写法只比 2088 形态，open_id 登录用户的付款人不符永不拦截；
        // 两种形态互比则会把同一人的 user_id/open_id 误判不符、误杀正常通知。
        UserInfo orderUser = userInfoRepository.findById(order.getUserId()).orElse(null);
        String savedBuyer = orderUser == null ? null : orderUser.getAlipayUserId();
        if (savedBuyer != null && !savedBuyer.isBlank()) {
            String notifyBuyer = savedBuyer.trim().matches("2088\\d+")
                    ? verified.get("buyer_id")
                    : verified.get("buyer_open_id");
            if (notifyBuyer != null && !notifyBuyer.isBlank()
                    && !savedBuyer.trim().equals(notifyBuyer.trim())) {
                alertSilentCallback("ALIPAY_RECHARGE_NOTIFY_BUYER_MISMATCH",
                        "支付宝充值回调付款人不符",
                        "outTradeNo=" + outTradeNo + " 未入账，需人工核对");
                return;
            }
        }
        if ("PAID".equals(order.getStatus())) {
            // 已入账单的重复通知（同 notify_id 重投/TRADE_FINISHED 后到）直接 ack：
            // 旧路径先占 notify_id 再入账，重投撞 REPLAY 抛 500，渠道按失败
            // 重试一整天。金额/交易号/付款人已在上方校验，ack 不掩盖异常单。
            log.info("alipay notify duplicate for paid recharge orderId={}", order.getOrderId());
            return;
        }
        if (!STATUS_PENDING.equals(order.getStatus()) && !STATUS_CANCELLED.equals(order.getStatus())) {
            // REFUNDED 等终态单收到迟到 TRADE_FINISHED：入账闸必抛 409，渠道重投
            // 一整天且无告警。终态不自动复活（是否重复支付需人工判断），告警后 ack。
            alertSilentCallback("ALIPAY_RECHARGE_NOTIFY_TERMINAL_ORDER",
                    "支付宝充值回调命中终态订单",
                    "outTradeNo=" + outTradeNo + " status=" + order.getStatus()
                            + " 未入账，需人工核对是否重复支付");
            return;
        }
        // 同一 notify_id 只入账一次（占位在金额校验之后、入账之前）
        String notifyId = verified.get("notify_id");
        alipayNotifyService.assertNotifyIdOnce(notifyId);
        String tradeNo = verified.get(TRADE_NO);
        try {
            creditRechargeNotify(order.getOrderId(), notifyCents, null, tradeNo);
        } catch (RuntimeException e) {
            // MA-314：这一族的占位 TTL 是 **24 小时**（微信 10 分钟）——入账失败不归还，
            // 当天所有重投都被判 ALIPAY_NOTIFY_REPLAY，只能人工加钱。入账幂等，归还后重投可自愈。
            alipayNotifyService.releaseNotifyId(notifyId);
            throw e;
        }
    }

    private static boolean isAlipayAgreementNotify(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return false;
        }
        String notifyType = params.get("notify_type");
        if (notifyType != null && notifyType.toLowerCase().contains("agreement")) {
            return true;
        }
        String agreementNo = params.get("agreement_no");
        if (agreementNo == null || agreementNo.isBlank()) {
            return false;
        }
        // 签约通知通常无 trade_status / out_trade_no，或带 external_agreement_no
        String tradeStatus = params.get(TRADE_STATUS);
        String outTradeNo = params.get(OUT_TRADE_NO);
        String external = params.get("external_agreement_no");
        if (external != null && !external.isBlank() && (tradeStatus == null || tradeStatus.isBlank())) {
            return true;
        }
        return (outTradeNo == null || outTradeNo.isBlank()) && (tradeStatus == null || tradeStatus.isBlank());
    }

    /** 退款通知判据：退款专属字段任一非空（支付成功通知不带这些字段）。 */
    private static boolean isAlipayRefundNotify(Map<String, String> params) {
        return firstNonBlank(params.get("refund_fee"),
                firstNonBlank(params.get("gmt_refund"), params.get("refund_status"))) != null;
    }

    private void handleAlipayRefundNotify(Map<String, String> verified) {
        String outTradeNo = verified.get(OUT_TRADE_NO);
        String outRequestNo = firstNonBlank(verified.get("out_request_no"),
                verified.get("out_refund_no"));
        String refundStatus = verified.get("refund_status");
        boolean refundFailed = refundStatus != null && !refundStatus.isBlank()
                && !"REFUND_SUCCESS".equalsIgnoreCase(refundStatus.trim())
                && !"SUCCESS".equalsIgnoreCase(refundStatus.trim());
        if (!refundFailed && outRequestNo != null && isKnownSystemAlipayRefundNo(outRequestNo.trim())) {
            log.info("alipay refund notify skipped (system-initiated) outTradeNo={} outRequestNo={}",
                    outTradeNo, outRequestNo);
            return;
        }
        if (refundFailed) {
            // 系统内退款已按成功记账（扣余额/记已退），渠道却通知退款未成功：
            // 静默跳过会让用户余额被扣、钱没退回且无人知。告警转人工并 ack。
            alertSilentCallback("ALIPAY_REFUND_NOTIFY_NOT_SUCCESS", "支付宝退款通知状态非成功",
                    "outTradeNo=" + outTradeNo + " outRequestNo=" + outRequestNo
                            + " refund_status=" + refundStatus + " refund_fee=" + verified.get("refund_fee")
                            + " 本地可能已按退款成功记账，需人工核对");
            return;
        }
        // 非系统内发起（商户后台手工退款等）：本地余额/已退额没有同步扣减，
        // 自动扣减涉及充值赠送/购物单两套口径，不在此猜测；告警转人工并 ack 止重投。
        alertSilentCallback("ALIPAY_REFUND_NOTIFY_MANUAL_REVIEW", "支付宝退款通知需人工核对",
                "outTradeNo=" + outTradeNo + " tradeNo=" + verified.get(TRADE_NO)
                        + " outRequestNo=" + outRequestNo + " refund_fee=" + verified.get("refund_fee")
                        + " trade_status=" + verified.get(TRADE_STATUS)
                        + " 本地未同步扣减余额/已退额，需人工核对");
    }

    /** 渠道退款单号是否出自系统内发起（充值退款流水 gateway_trade_no 存 out_request_no）。 */
    private boolean isKnownSystemAlipayRefundNo(String outRequestNo) {
        return paymentOperationRepository.selectCount(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getGatewayTradeNo, outRequestNo)
                .eq(PaymentOperation::getChannel, PayChannels.ALIPAY)) > 0;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        if (b != null && !b.isBlank()) {
            return b;
        }
        return null;
    }

    @Transactional(readOnly = true)
    public PageResult<RechargeOrderDto> listMyRecharges(Long userId, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50));
        Page<RechargeOrder> result = rechargeOrderRepository.search(null, userId, pageable);
        return new PageResult<>(
                result.getContent().stream().map(PaymentService::toDto).toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    public RechargeOrderDto getRechargeOrder(Long userId, String orderId) {
        RechargeOrder order = self.requireOwnedOrder(userId, orderId);
        syncPendingOrder(order);
        return toDto(rechargeOrderRepository.findById(orderId).orElse(order));
    }

    public RechargeOrderDto cancelRecharge(Long userId, String orderId) {
        return runWithRechargeLock(orderId, 60, () -> {
            RechargeOrder order = self.loadPendingOwnedForUpdate(userId, orderId);
            // R20 P2-4（2026-11-12）：**先查渠道实收，再关单**。
            // 旧顺序是「直接关单、关失败才回查」——关单接口对「刚付完还没回调」的单
            // 通常返回成功或未定义错误，我们据此把本地置 CANCELLED，随后渠道的成功回调
            // 撞上 doCreditRecharge 的状态闸（非 PENDING ⇒ 409），微信按非 2xx 无限重投：
            // 用户钱已扣、余额没到账，且日志里只有一串 409。
            // 现在查单确认已实收就先补入账（syncPendingOrder 成功即 PAID），再拒绝取消。
            if (channelAlreadyPaid(order)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_ALREADY_PAID);
            }
            if (PayChannels.ALIPAY.equalsIgnoreCase(order.getChannel())) {
                cancelPendingAlipay(order);
            } else {
                cancelPendingWeChat(order);
            }
            return self.markRechargeCancelled(orderId);
        });
    }

    /**
     * 渠道侧是否已实收（查单口径）。查单成功即顺带入账（{@code syncPendingOrder} 内部走
     * {@link #creditRecharge}），所以返回 true 时余额已经加上，不是「只是拒绝取消」。
     * 未配置支付渠道（Mock/本地）时查单是空操作，按未付处理——由关单结果兜底。
     */
    private boolean channelAlreadyPaid(RechargeOrder order) {
        syncPendingOrder(order);
        String status = rechargeOrderRepository.findById(order.getOrderId())
                .map(RechargeOrder::getStatus)
                .orElse(order.getStatus());
        return "PAID".equals(status);
    }

    /**
     * 超时未支付的充值单自动取消（先向渠道关单/同步，避免已支付漏入账）。
     * 无外层长事务：逐单远程 + 短事务落库。
     *
     * <p>2026-12-15 审查 P2：扫集改 order_id 轮转（原先固定取 created_at 最旧 500 条，
     * 取消失败的单永远占队头、尾部永远扫不到），并把逐单失败计数返回给调度器
     * —— 失败不再只留一行 warn、任务却记 SUCCESS。
     */
    public AutoCancelResult autoCancelExpiredPending() {
        int minutes = systemConfigService.getInt(SystemConfigService.RECHARGE_AUTO_CANCEL_MINUTES, 30);
        if (minutes <= 0) {
            return new AutoCancelResult(0, 0);
        }
        Instant cutoff = Instant.now().minus(minutes, ChronoUnit.MINUTES);
        List<RechargeOrder> expired = scanExpiredPendingRotating(cutoff);
        int n = 0;
        int failed = 0;
        for (RechargeOrder order : expired) {
            try {
                syncPendingOrder(order);
                if (STATUS_PENDING.equals(order.getStatus())) {
                    if (PayChannels.ALIPAY.equalsIgnoreCase(order.getChannel())) {
                        cancelPendingAlipay(order);
                    } else {
                        cancelPendingWeChat(order);
                    }
                    if (!"PAID".equals(order.getStatus()) && self.markRechargeCancelledIfPending(order.getOrderId())) {
                        n++;
                    }
                }
            } catch (Exception ex) {
                failed++;
                log.warn("auto cancel recharge failed orderId={}", order.getOrderId(), ex);
            }
        }
        if (n > 0) {
            log.info("auto cancelled pending recharge orders count={} minutes={}", n, minutes);
        }
        if (failed > 0) {
            log.warn("auto cancel recharge had failures count={} scanned={}", failed, expired.size());
        }
        return new AutoCancelResult(n, failed);
    }

    /** 本轮超时取消结果：cancelled=已取消；failed=处理失败仍 PENDING（下轮轮转重扫）。 */
    public record AutoCancelResult(int cancelled, int failed) {}

    /** 轮转游标（order_id 升序 + 队尾回绕），保证每张超期单都能被扫到。 */
    private final java.util.concurrent.atomic.AtomicReference<String> cancelRotationCursor =
            new java.util.concurrent.atomic.AtomicReference<>();

    private List<RechargeOrder> scanExpiredPendingRotating(Instant cutoff) {
        String cursor = cancelRotationCursor.get();
        List<RechargeOrder> rows = rechargeOrderRepository.findByStatusAndCreatedAtBeforeAfterOrderId(
                STATUS_PENDING, cutoff, cursor, 500);
        if (rows.isEmpty() && cursor != null) {
            // 游标已到队尾：回绕队首，前排失败单下轮才会再被扫到
            cancelRotationCursor.set(null);
            rows = rechargeOrderRepository.findByStatusAndCreatedAtBeforeAfterOrderId(
                    STATUS_PENDING, cutoff, null, 500);
        }
        if (!rows.isEmpty()) {
            cancelRotationCursor.set(rows.get(rows.size() - 1).getOrderId());
        }
        return rows;
    }

    /**
     * 先短事务扣余额，提交后再调渠道退款；渠道失败则补偿加回余额。
     * （渠道侧无法随 DB 事务回滚，不可把 HTTP 退款包进同一事务。）
     *
     * <p>R19-2：退款额不再恒等于订单金额——已消费的本金不退、赠送作废，
     * 渠道只退 {@link #debitForRechargeRefund} 算出的剩余本金。
     */
    public RechargeOrderDto refundRecharge(String orderId, String reason) {
        return runWithRechargeLock(orderId, 60, () -> {
            RechargeRefundDebit debit = self.debitForRechargeRefund(orderId, reason);
            RefundResumeService.RechargeRefundContext context = RefundResumeService.rechargeContext(
                    orderId, fullRefundNo(debit.order()), debit.refundCents(), debit.bonusRevokedCents(), true, reason);
            String status;
            try {
                status = PayChannels.ALIPAY.equalsIgnoreCase(debit.order().getChannel())
                        ? refundAlipay(debit.order(), debit.refundCents(), reason, context, debit.attempt())
                        : refundWeChat(debit.order(), debit.refundCents(), reason, context, debit.attempt());
            } catch (RuntimeException e) {
                if (PayChannels.WECHAT.equalsIgnoreCase(debit.order().getChannel())) {
                    SliceRefundProbe probe = probeChannelRefundAccepted(orderId, context.outRefundNo());
                    if (probe == SliceRefundProbe.ACCEPTED) {
                        self.finalizeChannelPartialRefund(orderId, debit.refundCents(), context.outRefundNo(), debit.attempt());
                        self.markRechargeRefundClosed(orderId);
                        return toDto(rechargeOrderRepository.findById(orderId).orElse(debit.order()));
                    }
                    if (probe == SliceRefundProbe.NOT_FOUND) {
                        PaymentOperation refundOp = recordRechargeRefundOperation(debit.order(), debit.refundCents(),
                                PayChannels.WECHAT,
                                rechargeRefundIdempotencyKey(orderId, debit.refundCents(), context.outRefundNo(),
                                        debit.attempt()),
                                context.outRefundNo(), reason, "REFUND_FAILED",
                                RefundResumeService.rechargeContextJson(context));
                        // 与查单器同一 opRef 口径：本 op 稍后被扫到再走一次 confirm 时键相同 ⇒ 不重复回补。
                        self.compensateRechargeRefundDebit(orderId, debit.refundCents(), debit.bonusRevokedCents(),
                                reason, "op:" + refundOp.getOperationId());
                        throw e;
                    }
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "充值退款渠道结果未确认，已保留扣款并等待查单，禁止自动回补 order=" + orderId, e);
                }
                // 🔴 P1-2（2026-12-05）：支付宝分支**不得无条件回补余额**。
                //
                // 微信分支会 probeChannelRefundAccepted 区分 ACCEPTED / NOT_FOUND / UNKNOWN，
                // UNKNOWN 时拒绝回补；而支付宝分支原来直接 compensateRechargeRefundDebit 后抛错。
                // 偏偏 probeChannelRefundAccepted 对支付宝**固定返回 UNKNOWN**（未接
                // alipay.trade.fastpay.refund.query）—— 于是「支付宝退款请求超时/连接中断但渠道已受理」时，
                // 用户同时拿到渠道退款与钱包余额回补，形成**双倍资金**，且 refunded_cents 不动。
                //
                // 修法（与微信 UNKNOWN 分支同款）：保留扣款、不记已退、转人工核对 + 告警。
                // 取舍：若渠道**确实没受理**，用户会短暂处于「钱扣着没退回」—— 这比双倍资金好：
                // 前者由运营核对后一键补回即可收敛，后者是真实资损且难追回。
                // 具备支付宝查单能力后，本分支应改为与微信三路探测同构。
                log.error("alipay recharge refund status uncertain, keep debit for manual review"
                        + " order={} amount={} cause={}", orderId, debit.refundCents(), e.toString());
                if (opsAlertDispatcher != null) {
                    try {
                        opsAlertDispatcher.sendAfterCommit("ALIPAY_RECHARGE_REFUND_UNCERTAIN",
                                "支付宝充值退款结果未确认（已保留扣款）",
                                "orderId=" + orderId + " amount=" + debit.refundCents() + " 分；渠道异常="
                                        + e.getMessage() + "。支付宝无查单能力（未接 "
                                        + "alipay.trade.fastpay.refund.query），本地**未回补余额、未记已退**；"
                                        + "请到支付宝商户后台核对后再处置，**勿重复发起退款**");
                    } catch (Exception alertEx) {
                        log.warn("ops alert failed alipay refund uncertain order={}", orderId, alertEx);
                    }
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "支付宝充值退款结果未确认，已保留扣款并转人工核对，禁止自动回补 order=" + orderId, e);
            }
            if ("PROCESSING".equalsIgnoreCase(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "微信充值退款处理中，确认成功后自动完成本地结案");
            }
            self.finalizeChannelPartialRefund(orderId, debit.refundCents(), context.outRefundNo());
            // R19-2：部分退款（已消费本金不退）也必须结案，否则订单留在 PAID、运营以为还能再退。
            // 这里刻意区分「refunded_cents < amount_cents 但 status=REFUNDED」：
            // 金额列记录真实退回额，状态表示该充值单的退款流程已终结。
            self.markRechargeRefundClosed(orderId);
            return toDto(rechargeOrderRepository.findById(orderId).orElse(debit.order()));
        });
    }

    private void cancelPendingWeChat(RechargeOrder order) {
        if (!weChatPayProperties.isConfigured()) {
            return;
        }
        try {
            weChatPayClient.closeOrder(order.getOrderId());
        } catch (Exception e) {
            log.warn("wechat close order failed orderId={}, trying query sync", order.getOrderId(), e);
            syncPendingFromWeChat(order);
            if ("PAID".equals(order.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_ALREADY_PAID);
            }
        }
    }

    private void cancelPendingAlipay(RechargeOrder order) {
        if (!alipayPayClient.isConfigured()) {
            return;
        }
        try {
            alipayPayClient.closeOrder(order.getOrderId(), alipayPayClient.isMiniConfigured());
        } catch (Exception e) {
            log.warn("alipay close order failed orderId={}, trying query sync", order.getOrderId(), e);
            syncPendingFromAlipay(order);
            if ("PAID".equals(order.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_ALREADY_PAID);
            }
        }
    }

    private String refundWeChat(RechargeOrder order, int refundCents, String reason,
                                RefundResumeService.RechargeRefundContext context, int attempt) {
        // 全文/部分共用稳定单号：重试同号，渠道按单号去重（R19-2 起可能只退剩余本金）
        return refundWeChatPartial(order, refundCents, reason, fullRefundNo(order), context, attempt);
    }

    private String refundAlipay(RechargeOrder order, int refundCents, String reason,
                                RefundResumeService.RechargeRefundContext context, int attempt) {
        return refundAlipayPartial(order, refundCents, reason, fullRefundNo(order), context, attempt);
    }

    /** 全额退款单号：由不可变订单号派生 ⇒ 重试同号、渠道可去重；局部退款必须传入按切片持久化的号。 */
    static String fullRefundNo(RechargeOrder order) {
        return "RF-FULL-" + order.getOrderId();
    }

    /**
     * 充值单部分/全额原路退款（仅渠道侧 + 更新 refunded_cents；余额扣减由调用方负责）。
     * 短事务校验 → 渠道 HTTP → 短事务落库；渠道失败不改 refunded_cents。
     * @return 微信/支付宝退款商户退款单号
     */
    public ChannelRefundResult refundRechargeChannelPartial(String orderId, int refundCents, String reason, String outRefundNo) {
        if (refundCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        if (!distributedLockService.tryLock(rechargeLockKey(orderId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "充值单处理中，请稍后重试");
        }
        try {
            ChannelPartialRefundPrep prep = self.prepareChannelPartialRefund(orderId, refundCents, outRefundNo);
            RefundResumeService.RechargeRefundContext context = RefundResumeService.rechargeContext(
                    orderId, outRefundNo, refundCents, 0, false, reason);
            String status = PayChannels.ALIPAY.equalsIgnoreCase(prep.channel())
                    ? refundAlipayPartial(prep.order(), refundCents, reason, prep.refundNo(), context, 1)
                    : refundWeChatPartial(prep.order(), refundCents, reason, prep.refundNo(), context, 1);
            if ("SUCCESS".equalsIgnoreCase(status)) {
                self.finalizeChannelPartialRefund(orderId, refundCents, prep.refundNo());
            }
            log.info("recharge channel partial refund orderId={} amount={} refundNo={} status={}",
                    orderId, refundCents, prep.refundNo(), status);
            return new ChannelRefundResult(prep.refundNo(), status);
        } finally {
            distributedLockService.unlock(rechargeLockKey(orderId));
        }
    }

    public record ChannelRefundResult(String refundNo, String status) {}

    public record ChannelPartialRefundPrep(RechargeOrder order, String channel, String refundNo, int alreadyRefunded) {}

    /** AU-140：余额退款切片渠道异常后的查单四态（见 {@link #probeChannelRefundAccepted}）。 */
    public enum SliceRefundProbe { ACCEPTED, PROCESSING, NOT_FOUND, UNKNOWN }

    /** 渠道已受理但仍 PROCESSING：本地不得累加已退，也不得把切片冲回后换号重退。 */
    public static class RefundProcessingException extends ResponseStatusException {
        public RefundProcessingException(String orderId, String refundNo) {
            super(HttpStatus.CONFLICT, "微信退款处理中，确认成功后再完成退款 order=" + orderId + " refundNo=" + refundNo);
        }
    }

    /**
     * AU-140（2026-10-18 批次 3）：余额退款切片抛异常 ≠ 渠道未受理——HTTP 超时/网络抖动下
     * 渠道可能已按稳定 outRefundNo 受理（钱已退或在途）。旧实现一律按失败冲回 + 续退换单重退
     * ⇒ 双退窗口，且 WeChatRefundReconciler 不覆盖余额切片号（无对账兜底）。
     * 本方法用与订单退款链同款的 queryRefund 查单确认：
     * SUCCESS ⇒ ACCEPTED；PROCESSING ⇒ PROCESSING（均不得冲回，但仅 SUCCESS 可本地入账）；
     * 404/ABNORMAL/CLOSED ⇒ NOT_FOUND（可安全冲回）；支付宝/未配置/查单异常 ⇒ UNKNOWN（不得冲回）。
     */
    public SliceRefundProbe probeChannelRefundAccepted(String rechargeOrderId, String outRefundNo) {
        RechargeOrder order = rechargeOrderRepository.findById(rechargeOrderId).orElse(null);
        if (order == null || outRefundNo == null || outRefundNo.isBlank()) {
            return SliceRefundProbe.UNKNOWN;
        }
        if (!PayChannels.WECHAT.equalsIgnoreCase(order.getChannel()) || !weChatPayProperties.isConfigured()) {
            return SliceRefundProbe.UNKNOWN;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode resp =
                    weChatPayClient.v3().queryRefund(order.getOrderId(), outRefundNo);
            String status = resp.path("status").asText("");
            if ("SUCCESS".equals(status)) {
                return SliceRefundProbe.ACCEPTED;
            }
            if ("PROCESSING".equals(status)) {
                return SliceRefundProbe.PROCESSING;
            }
            if ("ABNORMAL".equals(status) || "CLOSED".equals(status)) {
                return SliceRefundProbe.NOT_FOUND;
            }
            return SliceRefundProbe.UNKNOWN;
        } catch (ResponseStatusException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return SliceRefundProbe.NOT_FOUND;
            }
            return SliceRefundProbe.UNKNOWN;
        } catch (Exception e) {
            return SliceRefundProbe.UNKNOWN;
        }
    }

    /**
     * AU-140：查单确认已受理后补渠道侧 finalize（异常发生在 HTTP 成功与 finalize 之间的窗口），
     * 失败仅告警——渠道侧资金已动，本地差额由对账兜底。
     */
    public void finalizeChannelPartialRefundQuietly(String orderId, int refundCents, String outRefundNo) {
        try {
            self.finalizeChannelPartialRefund(orderId, refundCents, outRefundNo);
        } catch (Exception e) {
            log.warn("channel partial refund finalize-after-probe failed orderId={} amount={} refundNo={}",
                    orderId, refundCents, outRefundNo, e);
        }
    }

    @Transactional
    public ChannelPartialRefundPrep prepareChannelPartialRefund(String orderId, int refundCents, String outRefundNo) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!"PAID".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PAID);
        }
        int already = Math.max(0, order.getRefundedCents());
        int refundable = order.getAmountCents() - already;
        if (refundCents > refundable) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "充值单可退金额不足（剩余 ¥" + String.format("%.2f", refundable / 100.0) + "）");
        }
        String refundNo = requireStableRefundNo(outRefundNo);
        return new ChannelPartialRefundPrep(order, order.getChannel(), refundNo, already);
    }

    /**
     * 渠道退款单号必须由调用方给出并持久化（余额退款切片、全额退款均如此）。
     *
     * <p>缺失即拒绝，<b>不得</b>现场用 {@code BizIds.nextNumeric()} 生成（lessons #97/#225）：
     * 随机号在重试时会换号，渠道侧无法识别为同一笔退款 ⇒ 双退窗口。
     */
    static String requireStableRefundNo(String outRefundNo) {
        if (outRefundNo == null || outRefundNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "缺少稳定退款单号（outRefundNo），拒绝发起渠道退款");
        }
        return outRefundNo.trim();
    }

    @Transactional
    public void finalizeChannelPartialRefund(String orderId, int refundCents, String outRefundNo) {
        finalizeChannelPartialRefund(orderId, refundCents, outRefundNo, 1);
    }

    /** 2026-12-12：按退款轮次定位本轮渠道流水（轮次 ≥2 的 op 键带 {@code :A{n}}，见键构造注释）。 */
    @Transactional
    public void finalizeChannelPartialRefund(String orderId, int refundCents, String outRefundNo, int attempt) {
        String key = rechargeRefundIdempotencyKey(orderId, refundCents, requireStableRefundNo(outRefundNo), attempt);
        paymentOperationRepository.findByIdempotencyKeyForUpdate(key).ifPresent(op -> {
            String nextReason = op.getReason() == null ? "充值退款 [refund:SUCCESS]"
                    : op.getReason().replace("[refund:PENDING]", "[refund:SUCCESS]")
                            .replace("[refund:PROCESSING]", "[refund:SUCCESS]");
            confirmRechargeChannelRefund(orderId, op, "SUCCESS", nextReason);
        });
    }

    /** 充值退款流水 CAS、渠道已退额与本地结案在同一事务内完成；重复确认不再累加已退额。 */
    @Transactional
    public boolean confirmRechargeChannelRefund(String orderId, PaymentOperation operation,
                                                String channelStatus, String nextReason) {
        return confirmRechargeChannelRefund(orderId, operation, channelStatus, nextReason, true);
    }

    /** 余额切片由 BalanceRefundService 冲回，禁用整单回补，避免同一笔退款重复加余额。 */
    @Transactional
    public boolean confirmRechargeChannelRefundWithoutLocalCompensation(String orderId, PaymentOperation operation,
                                                                         String channelStatus, String nextReason) {
        return confirmRechargeChannelRefund(orderId, operation, channelStatus, nextReason, false);
    }

    private boolean confirmRechargeChannelRefund(String orderId, PaymentOperation operation,
                                                 String channelStatus, String nextReason,
                                                 boolean compensateLocalDebit) {
        if (operation == null || operation.getOrderId() != null) {
            return false;
        }
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        PaymentOperation current = paymentOperationRepository.findByIdempotencyKeyForUpdate(operation.getIdempotencyKey())
                .orElse(operation);
        boolean success = "SUCCESS".equalsIgnoreCase(channelStatus);
        String targetStatus = success ? "COMPLETED" : "REFUND_FAILED";
        if ("REFUND_PROCESSING".equals(current.getStatus())) {
            if (paymentOperationRepository.finishProcessingRefund(
                    current.getOperationId(), current.getReason(), nextReason, targetStatus) == 0) {
                return false;
            }
            current.setStatus(targetStatus);
            current.setReason(nextReason);
        }
        if (!targetStatus.equals(current.getStatus())) {
            return false;
        }
        Optional<RefundResumeService.RechargeRefundContext> parsed = RefundResumeService.parseRechargeContext(
                current.getRefundContextJson());
        if (parsed.isEmpty()) {
            if (success) {
                finalizeChannelPartialRefund(order.getOrderId(), current.getAmountCents());
            } else if (compensateLocalDebit) {
                // 老流水（无 refund_context_json）没有任何「已回补」标记，只能靠 opRef 保证重复推进幂等。
                compensateRechargeRefundDebit(order.getOrderId(), current.getAmountCents(), 0, nextReason,
                        "op:" + current.getOperationId());
            }
            return true;
        }
        RefundResumeService.RechargeRefundContext context = parsed.get();
        String localStatus = context.localStatus();
        String nextLocalStatus = success ? "CHANNEL_FINALIZED" : "CHANNEL_FAILED";
        if ("DONE".equals(localStatus) || nextLocalStatus.equals(localStatus)) {
            return true;
        }
        if (success) {
            finalizeChannelPartialRefund(order.getOrderId(), context.amountCents());
            if (context.closeAfterSuccess()) {
                markRechargeRefundClosed(order.getOrderId());
            }
        } else if (compensateLocalDebit) {
            applyRechargeRefundCompensation(order, context, current);
        }
        RefundResumeService.RechargeRefundContext updated = RefundResumeService.withRechargeLocalStatus(
                context, nextLocalStatus);
        if (paymentOperationRepository.updateRefundContextJson(current.getOperationId(), targetStatus,
                current.getRefundContextJson(), RefundResumeService.rechargeContextJson(updated)) == 0) {
            throw new IllegalStateException("充值退款上下文并发变更，已回滚本地入账 op=" + current.getOperationId());
        }
        return true;
    }

    private void applyRechargeRefundCompensation(RechargeOrder order,
                                                 RefundResumeService.RechargeRefundContext context,
                                                 PaymentOperation current) {
        // opRef 与「无 context 老流水」分支同一口径：绑定本 op，重复推进不再重复回补。
        // localStatus CAS 已能挡住本路径的重复，这里用 opRef 是双保险 —— 也覆盖
        // refundRecharge 已先补一次、随后查单器再走本路径的「跨入口重复」。
        compensateRechargeRefundDebit(order.getOrderId(), context.amountCents(),
                context.bonusRevokedCents(), context.reason(), "op:" + current.getOperationId());
    }

    /** 切片/整单下游收尾后标 DONE；CAS 失败保留 CHANNEL_* 供下一轮查单补跑。 */
    @Transactional
    public boolean markRechargeRefundContextDone(PaymentOperation operation) {
        PaymentOperation current = paymentOperationRepository.findByIdempotencyKeyForUpdate(operation.getIdempotencyKey())
                .orElse(operation);
        Optional<RefundResumeService.RechargeRefundContext> parsed = RefundResumeService.parseRechargeContext(
                current.getRefundContextJson());
        if (parsed.isEmpty()) {
            return false;
        }
        RefundResumeService.RechargeRefundContext context = parsed.get();
        if (!"CHANNEL_FINALIZED".equals(context.localStatus())
                && !"CHANNEL_FAILED".equals(context.localStatus())) {
            return false;
        }
        RefundResumeService.RechargeRefundContext done = RefundResumeService.withRechargeLocalStatus(context, "DONE");
        return paymentOperationRepository.updateRefundContextJson(current.getOperationId(), current.getStatus(),
                current.getRefundContextJson(), RefundResumeService.rechargeContextJson(done)) > 0;
    }

    @Transactional
    public void finalizeChannelPartialRefund(String orderId, int refundCents) {
        // CONCURRENCY: recharge_order FOR UPDATE 行锁内重读已退额，串行累加。
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!"PAID".equals(order.getStatus()) && !"REFUNDED".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PAID);
        }
        int already = Math.max(0, order.getRefundedCents());
        // 🔴 P1-4（2026-12-05）：**本方法必须自己带上限断言**。
        //
        // 原实现只做加法。「可退额 = 面额 − 已退」的校验在 prepareChannelPartialRefund 里，
        // 而那是在**渠道调用之前**的另一个事务：两笔退款并发（各 600 / 面额 1000）时各自
        // prepare 都看到 already=0、refundable=1000 ⇒ 都放行 ⇒ 渠道都退成功 ⇒ 本方法各 +600
        // ⇒ refunded_cents=1200 > 面额 1000，后续对账与「退款未推进」巡检全部失真。
        //
        // 修法：在 FOR UPDATE 内**封顶**。为什么封顶而不是抛异常：走到这里渠道**钱已经退出去了**，
        // 抛异常只会让本地记不上账 ⇒ 「渠道已退、本地未记」更糟。封顶保证账实不超面额，
        // 超额部分（overflow）靠告警交人工追。
        int cap = Math.max(0, order.getAmountCents());
        int next = already + refundCents;
        if (next > cap) {
            int overflow = next - cap;
            log.error("channel refund exceeds order amount, capping refunded_cents order={}"
                            + " already={} add={} cap={} overflow={}",
                    orderId, already, refundCents, cap, overflow);
            if (opsAlertDispatcher != null) {
                try {
                    opsAlertDispatcher.sendAfterCommit("CHANNEL_REFUND_EXCEEDS_ORDER_AMOUNT",
                            "渠道退款超订单面额（本地已封顶）",
                            "orderId=" + orderId + " 已退=" + already + " 本次=" + refundCents
                                    + " 面额=" + cap + " 超额=" + overflow
                                    + " 分。渠道已实际退款、本地 refunded_cents 已封顶到面额；"
                                    + "请核对渠道流水后人工处置超额部分（勿再发起退款）");
                } catch (Exception alertEx) {
                    log.warn("ops alert failed refund overflow order={}", orderId, alertEx);
                }
            }
            next = cap;
        }
        order.setRefundedCents(next);
        if (order.getRefundedCents() >= order.getAmountCents()) {
            order.setStatus("REFUNDED");
            order.setRefundedAt(Instant.now());
        }
        rechargeOrderRepository.save(order);
    }

    private String refundWeChatPartial(RechargeOrder order, int refundCents, String reason, String outRefundNo,
                                       RefundResumeService.RechargeRefundContext context, int attempt) {
        String refundNo = requireStableRefundNo(outRefundNo);
        String idemKey = rechargeRefundIdempotencyKey(order.getOrderId(), refundCents, refundNo, attempt);
        if (weChatPayProperties.isConfigured()) {
            ensureRechargeGatewayTradeNo(order);
            if (order.getWxTransactionId() == null || order.getWxTransactionId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "缺少微信支付交易号，无法原路退款");
            }
            recordRechargeRefundOperation(order, refundCents, PayChannels.WECHAT, idemKey, refundNo,
                    reasonOrDefault(reason) + " [refund:PENDING]", "REFUND_PROCESSING",
                    RefundResumeService.rechargeContextJson(context));
            com.fasterxml.jackson.databind.JsonNode resp = weChatPayClient.createRefund(
                    order.getOrderId(), refundNo, refundCents, order.getAmountCents(), reason);
            String refundStatus = OrderPaymentService.weChatRefundStatus(resp);
            String operationStatus = "SUCCESS".equalsIgnoreCase(refundStatus) ? "COMPLETED"
                    : ("PROCESSING".equalsIgnoreCase(refundStatus) ? "REFUND_PROCESSING" : "REFUND_FAILED");
            recordRechargeRefundOperation(order, refundCents, PayChannels.WECHAT, idemKey, refundNo,
                    reasonOrDefault(reason) + " [refund:" + refundStatus + "]", operationStatus,
                    RefundResumeService.rechargeContextJson(context));
            if ("ABNORMAL".equalsIgnoreCase(refundStatus)) {
                sendOpsAlert("WECHAT_REFUND_ABNORMAL", "微信充值退款异常",
                        "orderId=" + order.getOrderId() + " outRefundNo=" + refundNo + " 需人工介入", order);
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "微信充值退款异常（ABNORMAL），未确认到账");
            }
            return refundStatus;
        }
        if (securityProperties.mockEnabled()) {
            recordRechargeRefundOperation(order, refundCents, PayChannels.WECHAT, idemKey, null,
                    reasonOrDefault(reason) + "（模拟通道退款）", "COMPLETED",
                    RefundResumeService.rechargeContextJson(context));
            return "SUCCESS";
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, ApiMessages.WECHAT_PAY_NOT_CONFIGURED);
    }

    private String refundAlipayPartial(RechargeOrder order, int refundCents, String reason, String outRefundNo,
                                       RefundResumeService.RechargeRefundContext context, int attempt) {
        String refundNo = requireStableRefundNo(outRefundNo);
        String idemKey = rechargeRefundIdempotencyKey(order.getOrderId(), refundCents, refundNo, attempt);
        if (alipayPayClient.isConfigured()) {
            ensureRechargeGatewayTradeNo(order);
            if (order.getAlipayTradeNo() == null || order.getAlipayTradeNo().isBlank()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "缺少支付宝交易号，无法原路退款");
            }
            // 与微信同口径：渠道调用前先落 PROCESSING 痕迹。旧实现渠道成功后才记
            // COMPLETED，超时/崩溃窗口内渠道已退而本地无流水、无已退额，退款通知
            // 也认不出是系统内发起。重试同 out_request_no 渠道幂等，痕迹可续推。
            recordRechargeRefundOperation(order, refundCents, PayChannels.ALIPAY, idemKey, refundNo,
                    reasonOrDefault(reason) + " [refund:PENDING]", "REFUND_PROCESSING",
                    RefundResumeService.rechargeContextJson(context));
            alipayPayClient.refund(order.getOrderId(), refundNo, refundCents, reason,
                    alipayPayClient.isMiniConfigured());
            recordRechargeRefundOperation(order, refundCents, PayChannels.ALIPAY, idemKey, refundNo,
                    reasonOrDefault(reason) + " [refund:SUCCESS]",
                    "COMPLETED", RefundResumeService.rechargeContextJson(context));
            return "SUCCESS";
        } else if (securityProperties.mockEnabled()) {
            recordRechargeRefundOperation(order, refundCents, PayChannels.ALIPAY, idemKey, null,
                    reasonOrDefault(reason) + "（模拟通道退款）", "COMPLETED",
                    RefundResumeService.rechargeContextJson(context));
            return "SUCCESS";
        } else {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, ApiMessages.ALIPAY_PAY_NOT_CONFIGURED);
        }
    }

    static String rechargeRefundIdempotencyKey(String orderId, int refundCents, String refundNo) {
        return rechargeRefundIdempotencyKey(orderId, refundCents, refundNo, 1);
    }

    /**
     * 2026-12-12：渠道退款流水键**带退款轮次**（attempt &gt; 1 时追加 {@code :A{n}}）。
     *
     * <p>起因：回补键绑定 op（见 {@link #compensateRechargeRefundDebit}），而同一单第二轮退款
     * 复用首轮 op（键不含轮次）⇒ 第二轮扣款（A2）渠道再次未受理时，回补键与首轮逐字相同
     * ⇒ 幂等命中、不回补 ⇒ 用户被扣两笔只补一笔（真实资损）。
     *
     * <p>轮次 1 保持旧键形（存量流水、{@code MockPlatformBillProvider.rechargeOrderIdFromIdempotency}
     * 解析都不受影响）；轮次 ≥2 每轮一条独立 op ⇒ 各自的 context 与回补身份独立，
     * 查单器重复推进**同一 op** 仍然幂等（这正是回补键绑 op 的前提）。
     */
    static String rechargeRefundIdempotencyKey(String orderId, int refundCents, String refundNo,
                                               int attempt) {
        String base = "RECHARGE-REFUND:" + orderId + ":" + refundCents + ":" + refundNo;
        return attempt <= 1 ? base : base + ":A" + attempt;
    }

    /**
     * 余额侧扣款幂等键（P0-3）：与渠道侧同骨架，尾部 {@code :DEBIT} 区分两行事实。
     *
     * <p><b>为什么不复用 {@link #rechargeRefundIdempotencyKey}</b>：那一行的用途是「渠道退款单」，
     * 会被 {@code recordRechargeRefundOperation} 按幂等键查回来更新 status/gateway_trade_no；
     * 若余额扣款用同一个键，渠道行会被并进余额行、{@code gateway_trade_no} 永不落库，
     * 查单器（{@code WeChatRefundReconciler.resolveOutTradeNo}）就找不到这笔退款。
     *
     * <p><b>为什么不是固定键</b>：固定键使「同一单的第二次部分退款」命中幂等去重而不扣余额
     * （见 {@link #debitForRechargeRefund} 注释）。本键由「订单号 + 本次退款额 + 稳定退款单号」
     * 组成，重试同一笔退款时三段全同（幂等成立），不同金额必然不同键（缺陷消除）。
     *
     * <p><b>已知残留</b>：同一单两次退款额完全相同时仍会撞键。本路径（整单/剩余额直退）每次都会把
     * 剩余可退本金退完，因此实际不可达；真要消除需让退款意图先持久化再派生单号（slice 路径已是此形）。
     *
     * <p>键形保持 {@code recharge-refund:} 前缀可被
     * {@code MockPlatformBillProvider.rechargeOrderIdFromIdempotency} 解析回订单号（对账不断链）。
     */
    static String rechargeRefundDebitIdempotencyKey(String orderId, int refundCents, String refundNo) {
        return rechargeRefundDebitIdempotencyKey(orderId, refundCents, refundNo, 1);
    }

    /**
     * #5（2026-12-10）：退款轮次化 —— 键里带 {@code A{attempt}}。
     *
     * <p>原实现「同单 + 同额 + 同单号」在反复退款时逐字撞键：首次扣款 → 渠道未受理
     * （{@code NOT_FOUND} 分支）→ 回补余额但**不动 refunded_cents** → 运营再点退款，键与首次相同 ⇒
     * {@code BalanceLedgerService.doChangeTracked} 幂等命中、**不再扣款**。若渠道此次受理
     * （首次未受理时渠道侧没有该退款单号，同号重提会被正常受理）则钱退给用户而钱包未扣，真实资损。
     *
     * <p>轮次由「已落库的**扣款**键」推导（{@link #nextRechargeRefundAttempt}）：扣款是轮次消费的
     * 真实记录，且一定发生在渠道调用之前；回补键不承担推导职责（见
     * {@link #compensateRechargeRefundDebit(String, int, int, String, String)} 的幂等说明）。
     * 一次「扣款 → 失败 → 回补」消耗一个轮次，下一次退款自然换新键。</p>
     */
    static String rechargeRefundDebitIdempotencyKey(String orderId, int refundCents, String refundNo, int attempt) {
        return "RECHARGE-REFUND:" + orderId + ":" + refundCents + ":" + refundNo
                + ":A" + Math.max(1, attempt) + ":DEBIT";
    }

    /**
     * 回补键：绑定触发它的那次退款操作（{@code opRef}），而不是「已回补计数」。
     * {@code opRef} 为空时退化为每单一次（兼容无操作标识的调用方，等价 #5 之前的固定键）。
     */
    static String rechargeRefundCompensateKey(String orderId, String opRef) {
        String suffix = opRef == null || opRef.isBlank() ? "" : ":" + opRef;
        return "recharge-refund-compensate:" + orderId + suffix;
    }

    /** 单笔充值单退款次数上限（与渠道「同一订单最多 50 次退款」一致）。 */
    private static final int MAX_RECHARGE_REFUND_ATTEMPTS = 50;

    /**
     * 该单下一次退款轮次：第一个「尚无扣款记录」的轮次。
     *
     * <p>查**扣款**键而不是回补键 —— 回补键改为绑定 op 后不再带 {@code A{n}}，继续用它推导会让每轮
     * 都返回 1、扣款键逐字撞车，#5 原本修掉的「渠道退了钱、钱包没扣」立刻回归。扣款键含本次退款额与
     * 退款单号，同额多轮与不同额多轮都能正确推进。同一单退款已由 recharge 锁串行。</p>
     */
    int nextRechargeRefundAttempt(String orderId, int refundCents, String refundNo) {
        for (int attempt = 1; attempt <= MAX_RECHARGE_REFUND_ATTEMPTS; attempt++) {
            if (paymentOperationRepository.findByIdempotencyKey(
                    rechargeRefundDebitIdempotencyKey(orderId, refundCents, refundNo, attempt)).isEmpty()) {
                return attempt;
            }
        }
        return MAX_RECHARGE_REFUND_ATTEMPTS;
    }

    /**
     * Legacy 充值单可能未写入 wx_transaction_id / alipay_trade_no：
     * 先查 recharge-credit 流水 gateway，再向微信/支付宝查单回填。
     */
    private void ensureRechargeGatewayTradeNo(RechargeOrder order) {
        if (PayChannels.WECHAT.equalsIgnoreCase(order.getChannel())) {
            ensureWechatRechargeTradeNo(order);
            return;
        }
        if (PayChannels.ALIPAY.equalsIgnoreCase(order.getChannel())) {
            ensureAlipayRechargeTradeNo(order);
        }
    }

    private void ensureWechatRechargeTradeNo(RechargeOrder order) {
        if (order.getWxTransactionId() != null && !order.getWxTransactionId().isBlank()) {
            return;
        }
        paymentOperationRepository.findRechargeCreditGatewayTradeNo(order.getOrderId())
                .ifPresent(txn -> persistWxTransactionId(order, txn));
        if (order.getWxTransactionId() != null && !order.getWxTransactionId().isBlank()) {
            return;
        }
        if (!weChatPayProperties.isConfigured()) {
            return;
        }
        try {
            JsonNode remote = weChatPayClient.queryByOutTradeNo(order.getOrderId());
            if (STATUS_SUCCESS.equals(remote.path(TRADE_STATE).asText(""))) {
                persistWxTransactionId(order, remote.path(TRANSACTION_ID).asText(null));
            }
        } catch (Exception e) {
            log.debug("recharge wx txn backfill skipped orderId={}: {}", order.getOrderId(), e.getMessage());
        }
    }

    private void ensureAlipayRechargeTradeNo(RechargeOrder order) {
        if (order.getAlipayTradeNo() != null && !order.getAlipayTradeNo().isBlank()) {
            return;
        }
        paymentOperationRepository.findRechargeCreditGatewayTradeNo(order.getOrderId())
                .ifPresent(tradeNo -> persistAlipayTradeNo(order, tradeNo));
        if (order.getAlipayTradeNo() != null && !order.getAlipayTradeNo().isBlank()) {
            return;
        }
        if (!alipayPayClient.isConfigured()) {
            return;
        }
        try {
            JsonNode remote = alipayPayClient.queryByOutTradeNo(order.getOrderId(),
                    alipayPayClient.isMiniConfigured());
            String tradeStatus = remote.path(TRADE_STATUS).asText("");
            if (TRADE_SUCCESS.equals(tradeStatus) || TRADE_FINISHED.equals(tradeStatus)) {
                persistAlipayTradeNo(order, remote.path(TRADE_NO).asText(null));
            }
        } catch (Exception e) {
            log.debug("recharge alipay txn backfill skipped orderId={}: {}", order.getOrderId(), e.getMessage());
        }
    }

    private void persistWxTransactionId(RechargeOrder order, String txnId) {
        if (txnId == null || txnId.isBlank()) {
            return;
        }
        if (order.getWxTransactionId() != null && !order.getWxTransactionId().isBlank()) {
            return;
        }
        order.setWxTransactionId(txnId.trim());
        rechargeOrderRepository.save(order);
        log.info("backfilled wxTransactionId rechargeOrder={} txn={}", order.getOrderId(), order.getWxTransactionId());
    }

    private void persistAlipayTradeNo(RechargeOrder order, String tradeNo) {
        if (tradeNo == null || tradeNo.isBlank()) {
            return;
        }
        if (order.getAlipayTradeNo() != null && !order.getAlipayTradeNo().isBlank()) {
            return;
        }
        order.setAlipayTradeNo(tradeNo.trim());
        rechargeOrderRepository.save(order);
        log.info("backfilled alipayTradeNo rechargeOrder={} tradeNo={}", order.getOrderId(), order.getAlipayTradeNo());
    }

    /** 入账时把网关交易号写入 recharge-credit 流水，供后续退款回填。 */
    private void patchRechargeCreditGatewayTradeNo(RechargeOrder order,
                                                   String wxTransactionId,
                                                   String alipayTradeNo) {
        String gateway = PayChannels.ALIPAY.equalsIgnoreCase(order.getChannel())
                ? alipayTradeNo
                : wxTransactionId;
        if (gateway == null || gateway.isBlank()) {
            return;
        }
        paymentOperationRepository.findByIdempotencyKey("recharge-credit:" + order.getOrderId())
                .ifPresent(op -> {
                    if (op.getGatewayTradeNo() == null || op.getGatewayTradeNo().isBlank()) {
                        op.setGatewayTradeNo(gateway.trim());
                        paymentOperationRepository.updateById(op);
                    }
                });
    }

    private static String reasonOrDefault(String reason) {
        return reason != null && !reason.isBlank() ? reason : "充值退款";
    }

    /** @return 本条充值退款流水（新建或按幂等键复用），供调用方用 op 身份保证回补幂等。 */
    private PaymentOperation recordRechargeRefundOperation(RechargeOrder order, int refundCents, String channel,
                                             String idempotencyKey, String gatewayTradeNo, String reason,
                                             String status, String refundContextJson) {
        // CONCURRENCY: 充值单分布式锁串行；既有 PROCESSING 走条件 UPDATE，新增按幂等键唯一约束。
        Optional<PaymentOperation> existing = paymentOperationRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            PaymentOperation op = existing.get();
            if ("REFUND_PROCESSING".equals(op.getStatus())
                    && ("COMPLETED".equals(status) || "REFUND_FAILED".equals(status))) {
                String nextReason = rechargeRefundReasonWithOrderId(reasonOrDefault(reason), order.getOrderId(), 128);
                paymentOperationRepository.finishProcessingRefund(
                        op.getOperationId(), op.getReason(), nextReason, status);
            }
            return op;
        }
        PaymentOperation op = new PaymentOperation();
        op.setOperationId(BizIds.nextNumeric());
        // 充值单号不属于 cabinet_order；order_id 置空避免 FK payment_operation_order_id_fkey 失败（见 V98）
        op.setOrderId(null);
        op.setUserId(order.getUserId());
        op.setOperationType("RECHARGE_REFUND");
        op.setAmountCents(refundCents);
        op.setChannel(channel);
        op.setStatus(status);
        op.setIdempotencyKey(idempotencyKey);
        op.setGatewayTradeNo(gatewayTradeNo);
        op.setRefundContextJson(refundContextJson);
        String base = reasonOrDefault(reason);
        // R22-1（四端审计 2026-11-12）：对账查单器（WeChatRefundReconciler.resolveOutTradeNo）
        // 的既定契约是「reason 尾部 #orderId」（其类注释自证），写入侧却拼空格 ⇒ 充值退款
        // PROCESSING 行永不能被查单推进（幽灵扣款无兜底）。写入改拼 # 对齐契约；
        // 读取侧另行兼容存量空格行。
        // MA-397：先给「 #orderId」尾缀留位再截 base —— 拼完再截会把尾缀切掉，
        // 该行永远 JOIN 不上，退款同步告警对本单静默失明。
        op.setReason(rechargeRefundReasonWithOrderId(base, order.getOrderId(), 128));
        paymentOperationRepository.save(op);
        return op;
    }

    /**
     * MA-397：充值退款 reason 的既定契约是「尾部 #orderId」（对账查单器反解用）。
     * 先截 base 再拼尾缀，保证长 reason 也不会把尾缀截掉；按 code point 边界截断。
     */
    static String rechargeRefundReasonWithOrderId(String base, String orderId, int maxCodeUnits) {
        String safeBase = base == null ? "" : base;
        if (orderId == null || orderId.isBlank()) {
            return TextTruncate.safeTruncate(safeBase, maxCodeUnits);
        }
        String suffix = " #" + orderId;
        // 契约是「截断结果必须能让 WeChatRefundReconciler 反解出单号」。用户 reason 恰含完整单号时，
        // 旧实现直接返回截断结果——若单号落在截断窗口尾部被截掉，反解得 null ⇒ 该 PROCESSING 行
        // 查单静默跳过需人工。改为：截断结果里单号完整保留才算数，否则兜底补尾缀（先给尾缀留位）。
        String truncated = TextTruncate.safeTruncate(safeBase, maxCodeUnits);
        if (isRechargeRefundOrderIdParseable(truncated, orderId)) {
            return truncated;
        }
        int room = Math.max(1, maxCodeUnits - suffix.length());
        return TextTruncate.safeTruncate(
                TextTruncate.safeTruncate(safeBase, room) + suffix, maxCodeUnits);
    }

    private static boolean isRechargeRefundOrderIdParseable(String reason, String orderId) {
        String trimmed = reason.trim();
        int hash = trimmed.lastIndexOf('#');
        if (hash >= 0 && hash + 1 < trimmed.length()) {
            String candidate = trimmed.substring(hash + 1).trim();
            int space = candidate.indexOf(' ');
            String id = space > 0 ? candidate.substring(0, space) : candidate;
            if (orderId.equals(id)) {
                return true;
            }
        }
        int space = trimmed.lastIndexOf(' ');
        if (space >= 0 && space + 1 < trimmed.length()) {
            String tail = trimmed.substring(space + 1).trim();
            return orderId.equals(tail) && tail.chars().allMatch(Character::isDigit);
        }
        return false;
    }

    @Transactional(readOnly = true)
    public RechargeOrder requireOwnedOrder(Long userId, String orderId) {
        RechargeOrder order = rechargeOrderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!order.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.ORDER_ACCESS_DENIED);
        }
        return order;
    }

    @Transactional
    public RechargeOrder loadPendingOwnedForUpdate(Long userId, String orderId) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!order.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.ORDER_ACCESS_DENIED);
        }
        if (!STATUS_PENDING.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PENDING);
        }
        return order;
    }

    @Transactional
    public RechargeOrderDto markRechargeCancelled(String orderId) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if ("PAID".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_ALREADY_PAID);
        }
        if (!STATUS_CANCELLED.equals(order.getStatus())) {
            order.setStatus(STATUS_CANCELLED);
            rechargeOrderRepository.save(order);
        }
        log.info("recharge cancelled orderId={}", orderId);
        return toDto(order);
    }

    @Transactional
    public boolean markRechargeCancelledIfPending(String orderId) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || !STATUS_PENDING.equals(order.getStatus())) {
            return false;
        }
        order.setStatus(STATUS_CANCELLED);
        rechargeOrderRepository.save(order);
        return true;
    }

    /** 退款扣款准备：渠道应退本金、本次作废的赠送额（两者都已从余额扣掉）。 */
    /** 2026-12-12：带本轮退款轮次，供渠道流水键与回补身份按轮隔离（见 {@code rechargeRefundIdempotencyKey}）。 */
    public record RechargeRefundDebit(RechargeOrder order, int refundCents, int bonusRevokedCents, int attempt) {}

    /**
     * 短事务：校验余额并扣款，状态仍为 PAID（渠道退款成功后再标 REFUNDED）。
     *
     * <p>R19-2（2026-11-12）：**赠送随充值撤销一并作废，且赠送不得折现**。
     * 旧实现只扣订单本金，赠送（{@code RECHARGE_BONUS}）留在余额里 ⇒「充 100 送 20、全额退款」
     * 净得 20 元余额，可无限循环铸币。
     *
     * <p>口径（与业务确认：充 100 送 20、已花 30 ⇒ 只退 70）：
     * 赠送视为**最后消耗**，先算「余额里还剩多少赠送」，扣掉后才是可退本金；
     * 可退本金 {@code min(订单金额, 余额 - 剩余赠送)}。已消费部分不退（钱已换货），
     * 剩余赠送同时作废 ⇒ 退完余额归零，用户既不亏也不赚，赠送无法变现。
     */
    @Transactional
    public RechargeRefundDebit debitForRechargeRefund(String orderId, String reason) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!"PAID".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PAID);
        }
        UserAccount account = userAccountRepository.findByIdForUpdate(order.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ACCOUNT_NOT_FOUND));
        // R20-P2-8（2026-11-12）：可退上限必须扣掉**已退**部分。部分退款成功后单据仍可能是 PAID
        // （finalizeChannelPartialRefund 只在退满时置 REFUNDED，`markRechargeRefundClosed` 只在
        // refundRecharge 成功路径调用）⇒ 旧实现用 min(面额, 余额−赠送) 会按完整面额再退一次，
        // 与 prepareChannelPartialRefund 的「可退 = 面额 − 已退」两套口径不一致 ⇒ 渠道超退。
        int alreadyRefunded = Math.max(0, order.getRefundedCents());
        int refundableAmount = order.getAmountCents() - alreadyRefunded;
        if (refundableAmount <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该充值单已退满（面额 " + yuan(order.getAmountCents())
                            + "，已退 " + yuan(alreadyRefunded) + "）");
        }
        int balance = Math.max(0, account.getBalanceCents());
        int bonusRemaining = Math.min(grantedRechargeBonus(order.getOrderId()), balance);
        int refundablePrincipal = balance - bonusRemaining;
        int refundCents = Math.min(refundableAmount, refundablePrincipal);
        if (refundCents <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "本金已消费完毕，无可退金额（充值 " + yuan(order.getAmountCents())
                            + "，当前余额 " + yuan(balance) + "，其中赠送 " + yuan(bonusRemaining) + "）");
        }
        // P0-3（2026-12-04）：幂等键必须含退款额与稳定退款单号。固定键 "recharge-refund:{orderId}"
        // 在同一单发生第二次部分退款时会命中已有流水（change 幂等返回旧流水，调用方不校验 applied）
        // ⇒ 余额不再扣、渠道却照退，即「渠道多退、账面少扣」。
        // 单号取 fullRefundNo(order)（由不可变订单号派生，重试同号、渠道可去重）。
        // 余额侧与渠道侧是**两行不同事实**（余额扣减 / 渠道退款单），故尾部加 :DEBIT 区分——
        // 否则 recordRechargeRefundOperation 会按幂等键复用余额行，丢掉 gateway_trade_no
        // 与「reason 尾部 #orderId」的查单契约（R22-1），退款单将无法被查单器推进。
        // #5：扣款 / 赠送冲销 / 失败回补三处共用同一轮次 —— 只给主扣款键加轮次而赠送键固定的话，
// 第二次退款的赠送冲销会命中首轮键不生效 ⇒ 赠送留在余额里，R19-2 的「赠送不得折现」被绕过。
        int refundAttempt = nextRechargeRefundAttempt(order.getOrderId(), refundCents, fullRefundNo(order));
        balanceLedgerService.change(order.getUserId(), -refundCents,
                "RECHARGE_REFUND", order.getOrderId(),
                rechargeRefundDebitIdempotencyKey(order.getOrderId(), refundCents, fullRefundNo(order),
                        refundAttempt),
                reason == null || reason.isBlank() ? "充值退款" : reason);
        if (bonusRemaining > 0) {
            // 独立流水 + 独立幂等键：赠送冲销与退款扣款可分别审计，也避免与主退款幂等键串味
            balanceLedgerService.change(order.getUserId(), -bonusRemaining,
                    "RECHARGE_BONUS_REVOKE", order.getOrderId(),
                    "recharge-bonus-revoke:" + order.getOrderId() + ":A" + refundAttempt,
                    "退款作废充值赠送");
        }
        return new RechargeRefundDebit(order, refundCents, bonusRemaining, refundAttempt);
    }

    /** 该充值单已发放的赠送额（分）：查 {@code RECHARGE_BONUS} 流水的幂等键；未发放为 0。 */
    private int grantedRechargeBonus(String orderId) {
        return paymentOperationRepository.findByIdempotencyKey("recharge-bonus:" + orderId)
                .map(PaymentOperation::getAmountCents)
                .orElse(0);
    }

    /** R19-2：把充值单标为 REFUNDED 结案（部分退款也走这里；幂等）。 */
    @Transactional
    public void markRechargeRefundClosed(String orderId) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || "REFUNDED".equals(order.getStatus())) {
            return;
        }
        order.setStatus("REFUNDED");
        order.setRefundedAt(Instant.now());
        rechargeOrderRepository.save(order);
    }

    /** 兼容入口：无操作标识时退化为「每单一次」（等价 #5 之前的固定键语义，天然幂等）。 */
    @Transactional
    public void compensateRechargeRefundDebit(String orderId, int refundCents, int bonusRevokedCents, String reason) {
        compensateRechargeRefundDebit(orderId, refundCents, bonusRevokedCents, reason, null);
    }

    /**
     * 回补余额（渠道未受理 / 渠道失败）。
     *
     * <p><b>幂等键必须绑定触发它的那次退款操作（{@code opRef}），不能绑定「已回补计数」。</b>
     * 原 #5 用 {@code A{attempt}}（attempt = 第一个尚无回补记录的轮次）看似成对，实则**不幂等**：
     * 同一笔退款操作被重复推进时（{@code [refund:NOT_FOUND]} / {@code REFUND_FAILED} 都留在
     * 微信查单扫描集内，每轮对账都会再进 {@code confirmRechargeChannelRefund}），
     * attempt 会跳到下一个空位 ⇒ 新键 ⇒ {@code doChangeTracked} 幂等不命中 ⇒
     * <b>余额被重复补一次</b>。改前固定键靠「同键即空操作」挡住这类重复调用，这层保护被拿掉了。</p>
     *
     * <p>现在：同一 op 无论被推进多少轮，键恒定；不同 op（真正的新一轮退款）键不同，
     * 仍然各自回补 —— 既保住 #5 的「多轮退款都要回补」，又恢复重复调用的幂等。</p>
     */
    @Transactional
    public void compensateRechargeRefundDebit(String orderId, int refundCents, int bonusRevokedCents,
                                              String reason, String opRef) {
        RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || !"PAID".equals(order.getStatus())) {
            return;
        }
        String suffix = opRef == null || opRef.isBlank() ? "" : ":" + opRef;
        balanceLedgerService.change(order.getUserId(), refundCents,
                "RECHARGE_REFUND_COMPENSATE", order.getOrderId(),
                rechargeRefundCompensateKey(order.getOrderId(), opRef),
                reason == null || reason.isBlank() ? "充值退款渠道失败回补" : ("回补:" + reason));
        if (bonusRevokedCents > 0) {
            // 赠送也一并回补：否则渠道失败后用户白丢赠送，与「退款未发生」不一致。
            // 键与主回补共用同一 opRef：一个 op 只返还一次赠送，不同 op 不会串味。
            balanceLedgerService.change(order.getUserId(), bonusRevokedCents,
                    "RECHARGE_BONUS_RESTORE", order.getOrderId(),
                    "recharge-bonus-restore:" + order.getOrderId() + suffix,
                    "退款渠道失败回补赠送");
        }
        log.warn("recharge refund compensated after channel failure orderId={} refund={} bonus={} opRef={}",
                orderId, refundCents, bonusRevokedCents, opRef);
    }

    /** 复用既有运营告警分发（钉钉/企微/Webhook）；失败仅记日志不影响主流程。 */
    private void sendOpsAlert(String type, String title, String message, RechargeOrder order) {
        try {
            opsAlertDispatcher.sendAfterCommit(type, title, message,
                    Map.of(ORDERID, order.getOrderId(), AMOUNT, yuan(order.getAmountCents())));
        } catch (Exception e) {
            log.warn("ops alert failed type={} orderId={}", type, order.getOrderId(), e);
        }
    }

    /**
     * R20 P3-4：支付回调被「静默 200」吞掉时唯一的痕迹收口点。
     *
     * <p>三类约束刻意固定，改一处就等于把资损重新变回盲区：</p>
     * <ol>
     *   <li><b>本地 log.error 不可省</b>：{@link OpsAlertDispatcher#send} 的 fanout 在
     *       「一个渠道都没配」时 {@code anyConfigured=false} 直接静默返回，只发告警等于仍然零痕迹；</li>
     *   <li><b>响应语义刻意不变</b>：调用方继续返回 200 让渠道停止重投 —— 无主订单／渠道不符
     *       重试不可能自愈，改 4xx 只会换来无限重投；痕迹走告警与日志，不靠重投；</li>
     *   <li><b>fail-open</b>：告警链路自身异常不得把回调变成 5xx，否则同上。</li>
     * </ol>
     * <p>告警类型不在 OpsAlertDispatcher 的 P0 升级白名单内（逐字相等匹配），
     * 不会因此触发短信/电话升级；重投造成的重复告警刻意不去重 —— 重复告警远优于静默。</p>
     */
    private void alertSilentCallback(String type, String title, String detail) {
        log.error("payment callback silently ignored type={} detail={}", type, detail);
        try {
            opsAlertDispatcher.sendAfterCommit(type, title, detail, Map.of("detail", detail));
        } catch (Exception e) {
            log.warn("ops alert failed type={} detail={}", type, detail, e);
        }
    }

    private void syncPendingOrder(RechargeOrder order) {
        if (!STATUS_PENDING.equals(order.getStatus())) {
            return;
        }
        if (PayChannels.ALIPAY.equalsIgnoreCase(order.getChannel())) {
            syncPendingFromAlipay(order);
        } else {
            syncPendingFromWeChat(order);
        }
    }

    private void syncPendingFromWeChat(RechargeOrder order) {
        if (!weChatPayProperties.isConfigured()) {
            return;
        }
        try {
            JsonNode remote = weChatPayClient.queryByOutTradeNo(order.getOrderId());
            String tradeState = remote.path(TRADE_STATE).asText("");
            if (STATUS_SUCCESS.equals(tradeState)) {
                String txnId = remote.path(TRANSACTION_ID).asText(null);
                if (txnId != null && !txnId.isBlank()) {
                    order.setWxTransactionId(txnId);
                }
                // H11: 查单成功但金额解析为 0 时不得按订单原额入账，保持 PENDING 等人工处理
                int cents = weChatQueryAmountCents(remote);
                if (cents <= 0) {
                    log.error("wechat query success but amount zero/missing, skip credit orderId={}",
                            order.getOrderId());
                    sendOpsAlert("RECHARGE_QUERY_AMOUNT_ZERO", "充值查单金额异常",
                            "微信查单成功但金额为 0，已跳过入账（订单保持 PENDING）", order);
                    return;
                }
                creditRecharge(order.getOrderId(), cents, txnId, null);
            } else if ("CLOSED".equals(tradeState) || "REVOKED".equals(tradeState) || "PAYERROR".equals(tradeState)) {
                if (self.markRechargeCancelledIfPending(order.getOrderId())) {
                    order.setStatus(STATUS_CANCELLED);
                }
            }
        } catch (Exception e) {
            log.debug("wechat query sync skipped orderId={}: {}", order.getOrderId(), e.getMessage());
        }
    }

    private void syncPendingFromAlipay(RechargeOrder order) {
        if (!alipayPayClient.isConfigured()) {
            return;
        }
        try {
            // Alipay query shape varies by SDK wrapper; reuse existing client
            var remote = alipayPayClient.queryByOutTradeNo(order.getOrderId(),
                    alipayPayClient.isMiniConfigured());
            String tradeStatus = remote.path(TRADE_STATUS).asText("");
            if (TRADE_SUCCESS.equals(tradeStatus) || TRADE_FINISHED.equals(tradeStatus)) {
                String tradeNo = remote.path(TRADE_NO).asText(null);
                if (tradeNo != null && !tradeNo.isBlank()) {
                    order.setAlipayTradeNo(tradeNo);
                }
                // H11: 查单成功但金额解析为 0 时不得按订单原额入账，保持 PENDING 等人工处理
                int cents = alipayQueryAmountCents(remote);
                if (cents <= 0) {
                    log.error("alipay query success but amount zero/missing, skip credit orderId={}",
                            order.getOrderId());
                    sendOpsAlert("RECHARGE_QUERY_AMOUNT_ZERO", "充值查单金额异常",
                            "支付宝查单成功但金额为 0，已跳过入账（订单保持 PENDING）", order);
                    return;
                }
                if (cents != order.getAmountCents()) {
                    // 查单已实收但金额与订单不符：不入账且必须显形，旧实现靠
                    // doCredit 抛冲突被外层 catch 记 debug，钱到账无人知。
                    log.error("alipay query amount mismatch orderId={} expected={} actual={}",
                            order.getOrderId(), order.getAmountCents(), cents);
                    sendOpsAlert("ALIPAY_RECHARGE_QUERY_AMOUNT_MISMATCH", "支付宝充值查单金额不符",
                            "渠道已实收 " + cents + " 分，订单金额 " + order.getAmountCents()
                                    + " 分，未入账，需人工核对", order);
                    return;
                }
                creditRecharge(order.getOrderId(), cents, null, tradeNo);
            } else if ("TRADE_CLOSED".equals(tradeStatus)) {
                if (self.markRechargeCancelledIfPending(order.getOrderId())) {
                    order.setStatus(STATUS_CANCELLED);
                }
            }
        } catch (Exception e) {
            log.debug("alipay query sync skipped orderId={}: {}", order.getOrderId(), e.getMessage());
        }
    }

    private static RechargeOrderDto toDto(RechargeOrder order) {
        return new RechargeOrderDto(
                order.getOrderId(),
                order.getUserId(),
                order.getAmountCents(),
                order.getChannel(),
                order.getStatus(),
                order.getWxPrepayId(),
                order.getWxTransactionId(),
                order.getAlipayTradeNo(),
                order.getCreatedAt(),
                order.getPaidAt(),
                order.getRefundedAt(),
                Math.max(0, order.getRefundedCents())
        );
    }

    private void creditRecharge(String orderId, Integer notifyAmountCents,
                              String wxTransactionId, String alipayTradeNo) {
        creditRecharge(orderId, notifyAmountCents, wxTransactionId, alipayTradeNo, false);
    }

    /**
     * C12: notify 回调入账路径抢锁失败必须抛可重试异常（503），让控制器返回非 2xx，
     * 微信/支付宝会重试通知；不得静默 return 造成「渠道已扣款但本单未入账」。
     */
    private void creditRechargeNotify(String orderId, Integer notifyAmountCents,
                                      String wxTransactionId, String alipayTradeNo) {
        creditRecharge(orderId, notifyAmountCents, wxTransactionId, alipayTradeNo, true);
    }

    private void creditRecharge(String orderId, Integer notifyAmountCents,
                              String wxTransactionId, String alipayTradeNo, boolean failClosed) {
        if (!distributedLockService.tryLock(rechargeLockKey(orderId), 30, 5)) {
            log.warn("recharge credit lock busy orderId={}", orderId);
            if (failClosed) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "充值入账处理中，请稍后重试");
            }
            return;
        }
        try {
            // R20 P2-4：两条入口都是「渠道已实收」——本地查单查到 SUCCESS，或验签通过的成功通知。
            // 因此允许把已被自动取消/被用户取消的充值单救回来补入账（否则回调会一直 409 重投）。
            self.doCreditRechargeAfterChannelPaid(orderId, notifyAmountCents, wxTransactionId, alipayTradeNo);
        } finally {
            distributedLockService.unlock(rechargeLockKey(orderId));
        }
    }

    @Transactional
    public void doCreditRecharge(String orderId, Integer notifyAmountCents,
                                  String wxTransactionId, String alipayTradeNo) {
        doCreditRecharge(orderId, notifyAmountCents, wxTransactionId, alipayTradeNo, false);
    }

    /**
     * 渠道已实收后的补入账（R20 P2-4）：允许把本地已 {@code CANCELLED} 的充值单救回来。
     *
     * <p>语义是「钱在渠道侧被扣走了」——不论是超时自动取消后用户又付了，还是关单与支付
     * 擦肩而过。旧实现遇到非 PENDING 直接 409，微信按非 2xx 重投到天荒地老：用户扣了钱、
     * 余额永远不到账，人工对账才发现。判据是**渠道签名验过的成功通知**或**查单成功**，
     * 两者都只由 {@link #creditRechargeNotify}/{@link #syncPendingFromWeChat} 传入。</p>
     *
     * <p>只救 CANCELLED：REFUNDED（已退款结案）等状态重投仍按冲突拒绝，那需要人工判断
     * 是不是重复支付，不能由一条迟到的通知自动决定。</p>
     */
    @Transactional
    public void doCreditRechargeAfterChannelPaid(String orderId, Integer notifyAmountCents,
                                                 String wxTransactionId, String alipayTradeNo) {
        doCreditRecharge(orderId, notifyAmountCents, wxTransactionId, alipayTradeNo, true);
    }

    @Transactional
    public void doCreditRecharge(String orderId, Integer notifyAmountCents,
                                  String wxTransactionId, String alipayTradeNo,
                                  boolean reviveCancelled) {
            RechargeOrder order = rechargeOrderRepository.findByIdForUpdate(orderId)
                    .orElse(null);
            if (order == null) {
                return;
            }
            if ("PAID".equals(order.getStatus())) {
                return;
            }
            boolean revived = reviveCancelled && STATUS_CANCELLED.equals(order.getStatus());
            if (!STATUS_PENDING.equals(order.getStatus()) && !revived) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_NOT_PENDING);
            }
            if (notifyAmountCents != null && notifyAmountCents > 0
                    && notifyAmountCents != order.getAmountCents()) {
                log.error("recharge amount mismatch orderId={} expected={} notify={}",
                        orderId, order.getAmountCents(), notifyAmountCents);
                throw new ResponseStatusException(HttpStatus.CONFLICT, "充值金额与订单不一致");
            }
            if (wxTransactionId != null && !wxTransactionId.isBlank()) {
                order.setWxTransactionId(wxTransactionId);
            }
            if (alipayTradeNo != null && !alipayTradeNo.isBlank()) {
                order.setAlipayTradeNo(alipayTradeNo);
            }
            var operation = balanceLedgerService.change(order.getUserId(), order.getAmountCents(),
                    "RECHARGE", order.getOrderId(), "recharge-credit:" + order.getOrderId(),
                    "充值到账（灰度环境测试余额）");
            applyRechargeBonus(order);
            order.setStatus("PAID");
            order.setPaidAt(Instant.now());
            order.setPaymentOperationId(operation.getOperationId());
            patchRechargeCreditGatewayTradeNo(order, wxTransactionId, alipayTradeNo);
            rechargeOrderRepository.save(order);
            try {
                notificationService.notifyConsumer(
                        order.getUserId(),
                        "recharge_success",
                        Map.of(AMOUNT, yuan(order.getAmountCents())),
                        "RECHARGE",
                        order.getOrderId());
            } catch (Exception e) {
                log.warn("recharge notification failed orderId={}", order.getOrderId(), e);
            }
            log.info("recharge credited user={} amount={} channel={}",
                    order.getUserId(), order.getAmountCents(), order.getChannel());
            if (revived) {
                // 钱确实到了：余额已补上，但「取消后被支付」本身说明关单与支付擦肩而过，
                // 运营要能看到这类单（对账口径、客服口径都以这条为准）。
                log.error("recharge credited after local cancel orderId={} channel={} amount={} —— 已补入账，请核对渠道关单时序",
                        orderId, order.getChannel(), order.getAmountCents());
                sendOpsAlert("RECHARGE_PAID_AFTER_CANCEL", "充值单已取消但渠道已扣款",
                        "orderId=" + orderId + " 已自动补入账（余额 +" + order.getAmountCents()
                                + " 分），请核对关单与支付时序", order);
            }
            refreshMemberLevelAfterRecharge(order.getUserId());
            scheduleAutoCollectAfterCredit(order.getUserId());
    }

    /**
     * 充值入账后自动补扣 PENDING 欠款（2026-12-24 拍板）：必须等本事务提交后执行——
     * 补缴链路自带锁与独立事务，在入账事务内调用会读不到未提交余额且可能死锁。
     * 无事务同步时（单测直调）直接执行；补扣失败不影响已入账充值。
     */
    private void scheduleAutoCollectAfterCredit(Long userId) {
        if (unpaidAutoCollectService == null || userId == null) {
            return;
        }
        Runnable task = () -> {
            try {
                unpaidAutoCollectService.collectPendingAfterCredit(userId);
            } catch (Exception e) {
                log.warn("auto collect after recharge failed userId={}", userId, e);
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            task.run();
                        }
                    });
        } else {
            task.run();
        }
    }

    /**
     * D1 储值等级：充值入账后刷新会员等级（「储值即升级」）。
     *
     * <p>等级是**派生数据**，刷新失败绝不能让「钱已入账」回滚，故此处吞掉异常只记 warn。
     * MemberService 侧另有 {@code REQUIRES_NEW} 保证内部异常不会把本事务标记成
     * rollback-only。兜底路径：下一次下单（{@code MemberService.onOrderPaid}）会按同一
     * 口径重算，因此即使这里失败也不会永久漏升级。
     */
    private void refreshMemberLevelAfterRecharge(Long userId) {
        try {
            memberService.refreshLevelOnRecharge(userId);
        } catch (Exception e) {
            log.warn("member level refresh after recharge failed userId={}, will be retried on next order",
                    userId, e);
        }
    }

    /**
     * F5 储值营销：充值赠送。按 {@code recharge.bonus.percent} 计算赠送额，并落一条
     * {@code RECHARGE_BONUS} 账本流水（幂等键 recharge-bonus:{orderId}）。
     *
     * <p>关闭（比例 0）或赠送额按分向下取整为 0 时不落任何流水，行为与接入前逐字节一致。
     *
     * <p>赠送放在主充值入账之后、订单置 PAID 之前：万一赠送失败会连带本方法抛出，
     * 订单保持 PENDING，回调重试时主充值凭幂等键不重复入账、赠送亦凭幂等键补记，
     * 不会出现「订单已 PAID 却没赠送」或「赠送重复」。
     */
    private void applyRechargeBonus(RechargeOrder order) {
        int percent = systemConfigService.getInt(SystemConfigService.RECHARGE_BONUS_PERCENT, 0);
        int bonusCents = rechargeBonusCents(order.getAmountCents(), percent);
        if (bonusCents <= 0) {
            return;
        }
        balanceLedgerService.change(order.getUserId(), bonusCents, "RECHARGE_BONUS",
                order.getOrderId(), "recharge-bonus:" + order.getOrderId(), "充值赠送");
        log.info("recharge bonus granted user={} amount={} bonus={} percent={}",
                order.getUserId(), order.getAmountCents(), bonusCents, percent);
    }

    /** 充值赠送额（分）= 金额 × 比例 / 100 向下取整；金额/比例非正一律 0（即关闭）。 */
    static int rechargeBonusCents(int amountCents, int percent) {
        if (amountCents <= 0 || percent <= 0) {
            return 0;
        }
        return (int) ((long) amountCents * percent / 100);
    }

    static String rechargeLockKey(String orderId) {
        return "recharge:" + orderId;
    }

    static String rechargeIdempotencyLockKey(String idempotencyKey) {
        return "recharge:idem:" + idempotencyKey;
    }

    /** 按支付操作号查网关流水号（微信 transaction_id / 支付宝 trade_no）。 */
    @Transactional(readOnly = true)
    public java.util.Optional<String> findGatewayTradeNo(String paymentOperationId) {
        if (paymentOperationId == null || paymentOperationId.isBlank()) {
            return java.util.Optional.empty();
        }
        return paymentOperationRepository.findById(paymentOperationId.trim())
                .map(PaymentOperation::getGatewayTradeNo)
                .filter(no -> no != null && !no.isBlank());
    }

    /** 支付操作创建时间，用作订单 paidAt 近似值。 */
    @Transactional(readOnly = true)
    public java.util.Optional<java.time.Instant> findOperationCreatedAt(String paymentOperationId) {
        if (paymentOperationId == null || paymentOperationId.isBlank()) {
            return java.util.Optional.empty();
        }
        return paymentOperationRepository.findById(paymentOperationId.trim())
                .map(PaymentOperation::getCreatedAt)
                .filter(at -> at != null);
    }

    private <T> T runWithRechargeLock(String orderId, long leaseSeconds, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(rechargeLockKey(orderId), leaseSeconds, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "充值单处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(rechargeLockKey(orderId));
        }
    }

    private static int weChatQueryAmountCents(JsonNode remote) {
        int cents = remote.path(AMOUNT).path("total").asInt(0);
        return cents > 0 ? cents : 0;
    }

    private static int alipayQueryAmountCents(JsonNode remote) {
        return parseAlipayAmountCents(remote.path("total_amount").asText(null));
    }

    private static int parseAlipayAmountCents(String yuanText) {
        if (yuanText == null || yuanText.isBlank()) {
            return 0;
        }
        try {
            long cents = YuanFen.toCents(new java.math.BigDecimal(yuanText.trim()));
            // 超 int 范围直接按金额异常处理（调用方告警不入账），禁止强转回绕成小额。
            return cents < 0 || cents > Integer.MAX_VALUE ? 0 : (int) cents;
        } catch (Exception e) {
            throw new IllegalArgumentException("非法支付宝金额: " + yuanText, e);
        }
    }

    private static String yuan(int cents) {
        return java.math.BigDecimal.valueOf(cents, 2).toPlainString();
    }
}
