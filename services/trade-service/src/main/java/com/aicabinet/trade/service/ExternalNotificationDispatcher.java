package com.aicabinet.trade.service;

import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.messaging.NotifyClaimBusyException;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.config.WeChatOfficialAccountProperties;
import com.aicabinet.trade.domain.NotificationLog;
import com.aicabinet.trade.domain.NotificationTemplate;
import com.aicabinet.trade.mapper.NotificationLogMapper;
import com.aicabinet.trade.mapper.NotificationTemplateMapper;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.WebhookSmsSender;
import com.aicabinet.trade.sms.AliyunSmsSender;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import com.aicabinet.trade.wechat.WeChatOfficialAccountClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;

/** 外部渠道通知分发：微信订阅消息 / 短信；同步与异步（Kafka 消费）共用。 */
@Component
public class ExternalNotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ExternalNotificationDispatcher.class);

    /** WA-024：外部渠道发送前 SETNX 声明锁前缀与 TTL（补 alreadySent 查后发竞态窗口）。 */
    static final String EXT_CLAIM_KEY_PREFIX = "aicabinet:notify:ext-claim:";
    static final java.time.Duration EXT_CLAIM_TTL = java.time.Duration.ofSeconds(600);

    private final NotificationLogMapper logRepository;
    private final UserInfoMapper userInfoRepository;
    private final NotificationTemplateMapper templateRepository;
    private final WeChatMiniAppClient weChatMiniAppClient;
    private final WeChatMiniAppProperties weChatMiniAppProperties;
    private final WeChatOfficialAccountClient weChatOfficialAccountClient;
    private final WeChatOfficialAccountProperties weChatOfficialAccountProperties;
    private final WebhookSmsSender smsSender;
    private final NotifyChannelSwitchService channelSwitch;
    private final AliyunSmsSender aliyunSmsSender;
    /** Redis 可选（trade-service 非强依赖）：null 时跳过声明锁，防重退回 alreadySent 查库层。 */
    private final StringRedisTemplate extClaimRedis;

    public ExternalNotificationDispatcher(NotificationLogMapper logRepository,
                                          UserInfoMapper userInfoRepository,
                                          NotificationTemplateMapper templateRepository,
                                          WeChatMiniAppClient weChatMiniAppClient,
                                          WeChatMiniAppProperties weChatMiniAppProperties,
                                          WeChatOfficialAccountClient weChatOfficialAccountClient,
                                          WeChatOfficialAccountProperties weChatOfficialAccountProperties,
                                          WebhookSmsSender smsSender,
                                          NotifyChannelSwitchService channelSwitch,
                                          AliyunSmsSender aliyunSmsSender,
                                          ObjectProvider<StringRedisTemplate> extClaimRedisProvider) {
        this.logRepository = logRepository;
        this.userInfoRepository = userInfoRepository;
        this.templateRepository = templateRepository;
        this.weChatMiniAppClient = weChatMiniAppClient;
        this.weChatMiniAppProperties = weChatMiniAppProperties;
        this.weChatOfficialAccountClient = weChatOfficialAccountClient;
        this.weChatOfficialAccountProperties = weChatOfficialAccountProperties;
        this.smsSender = smsSender;
        this.channelSwitch = channelSwitch;
        this.aliyunSmsSender = aliyunSmsSender;
        this.extClaimRedis = extClaimRedisProvider == null ? null : extClaimRedisProvider.getIfAvailable();
    }

    /** 按消息渠道配置分发微信订阅消息与短信；异步消费时渠道失败必须重抛以触发 Kafka 重试。 */
    public void dispatch(NotificationDispatchMessage msg) {
        dispatchSuccessful(msg);
    }

    /**
     * @return 所有已启用渠道均成功或无需发送时为 true；任一实际渠道失败为 false。
     * @throws NotifyClaimBusyException 声明锁被并发发送方持有（WA-024）：<b>原样上抛</b>——
     *         不包 IllegalStateException、不落 FAILED 日志（不是渠道失败）。两条上抛路径均有兜底：
     *         异步链路由 {@code NotificationDispatchListener} release 去重槽后交给 Kafka 重投补发；
     *         同步链路 outbox 行已在 enqueue 落库 ⇒ {@code dispatchRow} 记 FAILED 由 outbox
     *         重试接管（busy+holder 失败不丢）；唯一无兜底的是 {@code dispatchDirect}
     *         （enqueue 失败兜底，无行）——由 {@code NotificationDispatchOutboxService}
     *         对本异常特判等待重试（2026-11-30 残留收口）。
     */
    public boolean dispatchSuccessful(NotificationDispatchMessage msg) {
        if (msg.userId() == null) {
            return true;
        }
        // V607：营销类外部渠道免打扰复检——入队时是白天、outbox/Kafka 重试拖到
        // 22:00–08:00（Asia/Shanghai）时不再外发（站内信已落库，不受影响）；
        // 返回 true 终态化，避免重试到天亮再补发营销。事务/催缴类不查模板直接放行。
        if (isMarketingQuietNow(msg)) {
            log.info("marketing external dispatch suppressed in quiet hours template={} userId={}",
                    msg.templateCode(), msg.userId());
            return true;
        }
        boolean failed = false;
        Exception firstFailure = null;
        if (channelSwitch.wechatEnabled()) {
            try {
                failed |= wechatSendFailed(msg);
            } catch (NotifyClaimBusyException e) {
                // WA-024：声明锁忙不是渠道失败——不 saveFailedLog、不计 failed，直接原样上抛
                // 让 listener 走「release 去重槽 + Kafka 重投」补发链路（见方法 Javadoc）。
                log.info("wechat notify claim busy userId={} template={}: {}",
                        msg.userId(), msg.templateCode(), e.toString());
                throw e;
            } catch (Exception e) {
                log.warn("wechat notify failed userId={} template={}: {}",
                        msg.userId(), msg.templateCode(), e.toString());
                saveFailedLog(msg, "WECHAT_SUBSCRIBE", e.toString());
                failed = true;
                if (firstFailure == null) firstFailure = e;
            }
        }
        if (channelSwitch.smsEnabled()) {
            try {
                sendSms(msg);
            } catch (NotifyClaimBusyException e) {
                // WA-024：同上——原样上抛，让异步链路重投补发。
                log.info("sms notify claim busy userId={} template={}: {}",
                        msg.userId(), msg.templateCode(), e.toString());
                throw e;
            } catch (Exception e) {
                log.warn("sms notify failed userId={} template={}: {}",
                        msg.userId(), msg.templateCode(), e.toString());
                saveFailedLog(msg, "SMS", e.toString());
                failed = true;
                if (firstFailure == null) firstFailure = e;
            }
        }
        if (failed && channelSwitch.asyncEnabled()) {
            throw new IllegalStateException("notification dispatch failed", firstFailure);
        }
        return !failed;
    }

    /** @return 仅渠道实际发送返回 false 时为 true；未绑定/模板缺失是确定性跳过，重试也不会改变。 */
    private boolean wechatSendFailed(NotificationDispatchMessage msg) {
        UserInfo user = userInfoRepository.findById(msg.userId()).orElse(null);
        if (user != null
                && user.getWxOfficialOpenId() != null && !user.getWxOfficialOpenId().isBlank()
                && weChatOfficialAccountProperties.appId().equals(user.getWxOfficialAppId())) {
            OfficialSendSpec spec = resolveOfficialSpec(msg);
            if (spec != null && spec.configured()) {
                String clientMsgId = resolveClientMsgId(msg);
                if (alreadySent(msg, "WECHAT_OFFICIAL")) {
                    return false;
                }
                // WA-024：发送前 SETNX 声明锁；拿不到锁说明并发发送方仍持锁——此刻静默跳过会被
                // 上游当「成功」终态化，持锁方随后发送失败 ⇒ 通知被吞。抛专用异常走重投补发链路。
                if (!tryClaimExternalSend(msg, "WECHAT_OFFICIAL")) {
                    throw new NotifyClaimBusyException(
                            "external notification claim busy channel=WECHAT_OFFICIAL clientMsgId="
                                    + resolveClientMsgId(msg));
                }
                boolean ok;
                try {
                    ok = weChatOfficialAccountClient.sendTemplateMessage(
                            user.getWxOfficialOpenId(), spec.templateId(), spec.data(),
                            clientMsgId, spec.target(), spec.pagePath(), true);
                } catch (Exception e) {
                    releaseExternalSendClaim(msg, "WECHAT_OFFICIAL");
                    throw e;
                }
                if (ok) {
                    saveLog(msg, "WECHAT_OFFICIAL");
                    return false;
                }
                // 发送未成功：释放声明锁允许重试。
                releaseExternalSendClaim(msg, "WECHAT_OFFICIAL");
                saveFailedLog(msg, "WECHAT_OFFICIAL", "服务号模板消息发送失败");
                return true;
            }
            if (spec != null) {
                saveFailedLog(msg, "WECHAT_OFFICIAL", "该业务模板未配置");
                // 模板未配置是确定性跳过：消费者继续尝试原小程序订阅链；商户没有对应订阅模板，保留一条失败日志。
                if (isMerchantAudience(msg)) {
                    return false;
                }
            }
            // 服务号只覆盖 ORDER/RECHARGE/REFUND/WITHDRAW_SUCCESS/WITHDRAW_FAILED/DISPUTE；
            // 其它业务类型继续走下面的消费者小程序订阅链。
        }
        if (isMerchantAudience(msg)) {
            saveFailedLog(msg, "WECHAT_SUBSCRIBE", "商户操作员未绑定服务号");
            return false;
        }
        if (user == null || user.getWxOpenId() == null || user.getWxOpenId().isBlank()) {
            saveFailedLog(msg, "WECHAT_SUBSCRIBE", "用户未绑定微信 openid");
            return false;
        }
        // MA-384：消费者模板缺失时 fail-closed——旧实现回落商户模板，两个 appid 不通用必 400；
        // 现在明确跳过并发日志，让运营能从日志/审计看到「不是用户没订阅，是模板没配」。
        String templateId = weChatMiniAppProperties.resolveConsumerTemplateId();
        if (templateId == null || templateId.isBlank()) {
            log.warn("wechat notify skipped: consumer template not configured userId={} templateCode={}",
                    msg.userId(), msg.templateCode());
            saveFailedLog(msg, "WECHAT_SUBSCRIBE", "消费者订阅模板未配置");
            return false;
        }
        if (alreadySent(msg, "WECHAT_SUBSCRIBE")) {
            return false;
        }
        // WA-024：发送前 SETNX 声明锁；拿不到锁说明并发发送方仍持锁——此刻静默跳过会被
        // 上游当「成功」终态化，持锁方随后发送失败 ⇒ 通知被吞。抛专用异常走重投补发链路。
        if (!tryClaimExternalSend(msg, "WECHAT_SUBSCRIBE")) {
            throw new NotifyClaimBusyException(
                    "external notification claim busy channel=WECHAT_SUBSCRIBE clientMsgId="
                            + resolveClientMsgId(msg));
        }
        boolean ok;
        try {
            ok = weChatMiniAppClient.sendSubscribeMessage(
                    user.getWxOpenId(),
                    templateId,
                    weChatMiniAppProperties.resolveConsumerNotifyPage(),
                    Map.of("thing8", clipToThingLimit(msg.title()), "thing2", clipToThingLimit(msg.body())),
                    MiniAppTarget.CONSUMER);
        } catch (Exception e) {
            releaseExternalSendClaim(msg, "WECHAT_SUBSCRIBE");
            throw e;
        }
        if (ok) {
            saveLog(msg, "WECHAT_SUBSCRIBE");
            return false;
        }
        // 发送未成功：释放声明锁允许重试。
        releaseExternalSendClaim(msg, "WECHAT_SUBSCRIBE");
        saveFailedLog(msg, "WECHAT_SUBSCRIBE", "微信订阅消息发送失败");
        return true;
    }

    /** 服务号模板投递规格：模板 ID + 字段 + 可用性 + 目标端/落地页。返回 null = 该业务类型不投服务号。 */
    private record OfficialSendSpec(String templateId, Map<String, String> data, boolean configured,
                                    MiniAppTarget target, String pagePath) {}

    /**
     * 服务号模板选型（2026-11-26 与微信后台选定模板逐字对齐，键名经 get_all_private_template 核实）：
     *   ORDER/RECHARGE     → 「消费成功通知」：thing2=消费项目(标题)、amount3=消费金额、
     *                        time6=消费时间、thing20=商家名称
     *   REFUND             → 「退款成功通知」：amount3=退款金额、time5=退款时间、
     *                        character_string1=订单编号、thing16=商家名称
     *   WITHDRAW_SUCCESS   → 「提现成功通知」：amount2=提现金额、amount4=手续费、
     *                        amount5=到账金额、time3=提现时间、time9=到账时间
     *   WITHDRAW_FAILED    → 「提现失败提醒」：character_string5=用户账号、amount2=提现金额、
     *                        time3=提现时间、const4=失败原因（微信已过审枚举：账户信息有误/其他原因/提现次数超限）
     *   DISPUTE            → 「售后订单处理通知」：character_string1=订单编号、thing5=商品名称、
     *                        amount2=订单金额、const7=处理结果（微信已过审枚举：处理中/已退款/已关闭）
     * 金额取业务方渲染参数里的 {@code amount}；失败原因取 {@code failureReason}。
     */
    private OfficialSendSpec resolveOfficialSpec(NotificationDispatchMessage msg) {
        // 2026-12-07 实锤缺陷：催付(unpaid_order_dunning) 的 bizType 也是 ORDER ⇒ 曾落到下面的
        // 「ORDER/RECHARGE」分支，套用**支付成功**模板（服务号「消费成功通知」），把「待支付 3 元」
        // 发成了「消费成功 · 消费金额 3 元」——用户以为已扣款，实际订单仍是 PENDING（严重误导）。
        // 用户拍板：催付以**短信**为主（aliyun 模板 SMS_512512665 已配）+ 小程序订阅消息；
        // 服务号不发。若日后在公众号申请到专用「待支付提醒」模板，再在此处按 templateId 分支发送。
        if ("unpaid_order_dunning".equalsIgnoreCase(msg.templateCode())) {
            log.info("skip official account for dunning template={} bizId={}（催付走短信+订阅消息）",
                    msg.templateCode(), msg.bizId());
            return null;
        }
        String type = msg.bizType() == null ? "" : msg.bizType().trim().toUpperCase(Locale.ROOT);
        Map<String, String> params = msg.smsParams() == null ? Map.of() : msg.smsParams();
        String amount = withYuan(params.get("amount"));
        String now = nowForWechat();
        if ("ORDER".equals(type) || "RECHARGE".equals(type)) {
            Map<String, String> data = new java.util.LinkedHashMap<>();
            data.put("thing2", clipToThingLimit(msg.title()));
            if (amount != null && !amount.isBlank()) {
                data.put("amount3", amount);
            }
            data.put("time6", now);
            putBrand(data, "thing20");
            return new OfficialSendSpec(weChatOfficialAccountProperties.templateId(), data,
                    weChatOfficialAccountProperties.isConfigured(), MiniAppTarget.CONSUMER,
                    resolveConsumerPage(msg));
        }
        if ("REFUND".equals(type) || "BALANCE_REFUND".equals(type)) {
            Map<String, String> data = new java.util.LinkedHashMap<>();
            if (amount != null && !amount.isBlank()) {
                data.put("amount3", amount);
            }
            data.put("time5", now);
            if (msg.bizId() != null && !msg.bizId().isBlank()) {
                data.put("character_string1", msg.bizId().trim());
            }
            putBrand(data, "thing16");
            data.put("thing2", firstNonBlank(params.get("productName"), "订单商品"));
            return new OfficialSendSpec(weChatOfficialAccountProperties.resolveRefundTemplateId(), data,
                    weChatOfficialAccountProperties.isRefundConfigured(), MiniAppTarget.CONSUMER,
                    resolveConsumerPage(msg));
        }
        if ("WITHDRAW_SUCCESS".equals(type)) {
            Map<String, String> data = new java.util.LinkedHashMap<>();
            if (amount != null && !amount.isBlank()) {
                data.put("amount2", amount);
            }
            putNonBlank(data, "amount4", withYuan(params.get("fee")));
            putNonBlank(data, "amount5", withYuan(params.get("receivedAmount")));
            data.put("time3", firstNonBlank(params.get("requestTime"), now));
            data.put("time9", now);
            return new OfficialSendSpec(weChatOfficialAccountProperties.resolveWithdrawTemplateId(), data,
                    weChatOfficialAccountProperties.isWithdrawConfigured(), MiniAppTarget.MERCHANT,
                    "pages/wallet/wallet");
        }
        if ("WITHDRAW_FAILED".equals(type)) {
            Map<String, String> data = new java.util.LinkedHashMap<>();
            putNonBlank(data, "character_string5", params.get("account"));
            if (amount != null && !amount.isBlank()) {
                data.put("amount2", amount);
            }
            data.put("time3", firstNonBlank(params.get("requestTime"), now));
            data.put("const4", withdrawFailureEnum(params.get("failureReason")));
            return new OfficialSendSpec(weChatOfficialAccountProperties.resolveWithdrawFailedTemplateId(), data,
                    weChatOfficialAccountProperties.isWithdrawFailedConfigured(), MiniAppTarget.MERCHANT,
                    "pages/wallet/wallet");
        }
        if ("DISPUTE".equals(type)) {
            Map<String, String> data = new java.util.LinkedHashMap<>();
            String orderId = params.get("orderId");
            if (orderId == null || orderId.isBlank()) {
                orderId = msg.bizId();
            }
            if (orderId != null && !orderId.isBlank()) {
                data.put("character_string1", orderId.trim());
            }
            putNonBlank(data, "thing5", firstNonBlank(params.get("productName"), "待核实"));
            String orderAmount = params.get("orderAmount");
            if (orderAmount == null || orderAmount.isBlank()) {
                orderAmount = amount;
            }
            data.put("amount2", withYuan(firstNonBlank(orderAmount, "0.00")));
            data.put("const7", disputeResultEnum(params.get("resolutionType")));
            return new OfficialSendSpec(weChatOfficialAccountProperties.resolveDisputeTemplateId(), data,
                    weChatOfficialAccountProperties.isDisputeConfigured(), MiniAppTarget.CONSUMER,
                    resolveConsumerPage(msg));
        }
        return null;
    }

    private static String withdrawFailureEnum(String reason) {
        String value = reason == null ? "" : reason.trim();
        String upper = value.toUpperCase(Locale.ROOT);
        if (upper.contains("SENDNUM_LIMIT") || value.contains("次数")) {
            return "提现次数超限";
        }
        if (value.contains("账户") || value.contains("银行卡") || upper.contains("ACCOUNT")
                || upper.contains("BANK") || value.contains("拒收") || upper.contains("REJECT")) {
            return "账户信息有误";
        }
        return "其他原因";
    }

    private static String disputeResultEnum(String resolutionType) {
        String value = resolutionType == null ? "" : resolutionType.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "WAIVE", "REFUND" -> "已退款";
            case "KEEP", "ADJUST", "CONFIRM" -> "已关闭";
            default -> "处理中";
        };
    }

    private void putBrand(Map<String, String> data, String key) {
        String brand = weChatOfficialAccountProperties.resolveBrandName();
        if (!brand.isBlank()) {
            data.put(key, brand);
        }
    }

    private static void putNonBlank(Map<String, String> data, String key, String value) {
        if (value != null && !value.isBlank()) {
            data.put(key, value);
        }
    }

    /**
     * 服务号 amount 型字段补「元」单位（2026-12-07 消费者侧漏修，商户侧 2026-12-02 已修，同款依据）。
     *
     * <p>官方格式约束：{@code amount} 型 = 可带币种符号 + 10 位内数字 + 可选小数 + <b>结尾可带「元」</b>；
     * 而 {@code number} 型只收纯数字，带「元」会被 47003 整条拒发。本类投递的金额键统一为
     * {@code amount2/3/4/5}，故于此收口；非金额键不经本方法。
     */
    private static String withYuan(String amount) {
        if (amount == null || amount.isBlank()) {
            return amount;
        }
        String v = amount.trim();
        boolean hasUnit = v.endsWith("元");
        String core = hasUnit ? v.substring(0, v.length() - 1).trim() : v;
        String symbol = "";
        if (core.startsWith("¥")) {
            symbol = "¥";
            core = core.substring(1).trim();
        }
        if (core.matches("\\d+(\\.\\d+)?")) {
            core = new java.math.BigDecimal(core)
                    .setScale(2, java.math.RoundingMode.HALF_UP)
                    .toPlainString();
        }
        return symbol + core + "元";
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean isMerchantAudience(NotificationDispatchMessage msg) {
        return "MERCHANT".equalsIgnoreCase(msg.audience())
                || "WITHDRAW_SUCCESS".equalsIgnoreCase(msg.bizType())
                || "WITHDRAW_FAILED".equalsIgnoreCase(msg.bizType());
    }

    /** 微信 time/date 字段格式：如「2026年11月26日 10:53」。 */
    private static String nowForWechat() {
        return java.time.format.DateTimeFormatter
                .ofPattern("yyyy年M月d日 HH:mm")
                .withZone(com.aicabinet.trade.support.ScheduleZones.ZONE)
                .format(java.time.Instant.now());
    }

    private String resolveConsumerPage(NotificationDispatchMessage msg) {
        String fallback = weChatOfficialAccountProperties.resolveConsumerMiniPagePath();
        String bizId = msg.bizId() == null ? "" : msg.bizId().trim();
        if (bizId.isEmpty()) {
            return fallback;
        }
        String type = msg.bizType() == null ? "" : msg.bizType().trim().toUpperCase(Locale.ROOT);
        String value = URLEncoder.encode(bizId, StandardCharsets.UTF_8);
        if ("ORDER".equals(type) || "REFUND".equals(type)) {
            return "pages/order-detail/order-detail?orderId=" + value;
        }
        if ("RECHARGE".equals(type)) {
            return "pages/recharge/recharge?orderId=" + value;
        }
        if ("DISPUTE".equals(type)) {
            return "pages/dispute/detail?ticketId=" + value;
        }
        return fallback;
    }

    private static String resolveClientMsgId(NotificationDispatchMessage msg) {
        if (msg.clientMsgId() != null && !msg.clientMsgId().isBlank()) {
            return msg.clientMsgId().trim();
        }
        String raw = String.join("|", String.valueOf(msg.templateCode()), String.valueOf(msg.userId()),
                String.valueOf(msg.bizType()), String.valueOf(msg.bizId()),
                String.valueOf(msg.title()), String.valueOf(msg.body()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private boolean isMarketingQuietNow(NotificationDispatchMessage msg) {
        if (!NotificationService.isMarketingQuietHours(java.time.Instant.now())) {
            return false;
        }
        NotificationTemplate template = msg.templateCode() == null || msg.templateCode().isBlank()
                ? null
                : templateRepository.findByCode(msg.templateCode()).orElse(null);
        return template != null && NotificationService.isMarketingCategory(template.getCategory());
    }

    /** V607 营销短信退订文案：自由文本（webhook）通道发送前追加，已带退订说明不重复。 */
    static String appendSmsUnsubscribe(String text) {
        if (text == null || text.contains("退订")) {
            return text;
        }
        return text + " 回TD退订";
    }

    private void sendSms(NotificationDispatchMessage msg) {
        UserInfo user = userInfoRepository.findById(msg.userId()).orElse(null);
        if (user == null || user.getPhoneNumber() == null || user.getPhoneNumber().isBlank()) {
            return;
        }
        NotificationTemplate template = msg.templateCode() == null || msg.templateCode().isBlank()
                ? null
                : templateRepository.findByCode(msg.templateCode()).orElse(null);
        if (!smsChannelConfigured(template)) {
            // M09：模板未配置短信渠道（如微信-only）时不得因全局 sms-enabled 而双发
            log.info("sms skipped: template {} has no SMS channel, userId={}", msg.templateCode(), msg.userId());
            return;
        }
        if (alreadySent(msg, "SMS")) {
            return;
        }
        // WA-024：发送前 SETNX 声明锁（阿里云模板与 webhook 回退共用同一声明）；拿不到锁说明并发
        // 发送方仍持锁——静默 return 会被上游当「成功」终态化 ⇒ 通知被吞。抛专用异常走重投补发链路。
        if (!tryClaimExternalSend(msg, "SMS")) {
            throw new NotifyClaimBusyException(
                    "external notification claim busy channel=SMS clientMsgId="
                            + resolveClientMsgId(msg));
        }
        try {
            if (sendViaAliyunTemplate(msg, template, user.getPhoneNumber())) {
                saveLog(msg, "SMS");
                return;
            }
            String smsText = msg.title() + "：" + msg.body();
            if (NotificationService.isMarketingCategory(template.getCategory())) {
                // 阿里云模板短信走 sendViaAliyunTemplate，文案由已审模板固定、代码追加不了，
                // 营销类阿里云模板须在模板正文内自带退订说明（运营配置时核对）；自由文本在此追加
                smsText = appendSmsUnsubscribe(smsText);
            }
            smsSender.sendMessage(user.getPhoneNumber(), smsText);
            saveLog(msg, "SMS");
        } catch (Exception e) {
            // 发送未成功（结果未知）：释放声明锁允许重试。
            releaseExternalSendClaim(msg, "SMS");
            throw e;
        }
    }

    /**
     * 阿里云通知短信（模板渲染）：消息带结构化参数、且**该模板自己登记了**阿里云 CODE 时走模板发送。
     * <p>CODE 来自 {@code notification_template.aliyun_template_code}（V441）——一条模板对一个 CODE，
     * 不再有「全局催缴模板」兜底：没登记的模板绝不会被套成别的文案（此前 order_paid 会被套成催缴）。
     * 键名映射：催缴链路内部参数是 orderId/amount（V325 站内信模板 {orderId} 键名，固定迁移不可改），
     * 阿里云模板变量是 order_no/amount；发送前做纯键名归一化（orderId→order_no 且不保留原键），
     * 保证「参数个数 = 模板变量个数」（阿里云硬要求，多传/少传都会被拒）。
     * 阿里云未配齐/无参数/未登记 CODE ⇒ 返回 false 回退 webhook
     * 文本通道；仅明确拒收可回退，超时或响应不明确必须重试原渠道，避免双发。</p>
     */
    private boolean sendViaAliyunTemplate(
            NotificationDispatchMessage msg, NotificationTemplate template, String phoneNumber) {
        String aliyunTemplateCode = template == null ? null : blankToNull(template.getAliyunTemplateCode());
        if (aliyunTemplateCode == null
                || msg.smsParams() == null || msg.smsParams().isEmpty()
                || !aliyunSmsSender.isConfigured()) {
            return false;
        }
        Map<String, String> params = new java.util.LinkedHashMap<>();
        msg.smsParams().forEach((k, v) -> {
            if (!"orderId".equals(k)) {
                params.put(k, v);
            }
        });
        if (!params.containsKey("order_no") && msg.smsParams().get("orderId") != null) {
            params.put("order_no", msg.smsParams().get("orderId"));
        }
        try {
            aliyunSmsSender.sendMessage(phoneNumber, aliyunTemplateCode, params);
            log.info("sms sent via aliyun template={} userId={}", aliyunTemplateCode, msg.userId());
            return true;
        } catch (AliyunSmsSender.RejectedDispatchException e) {
            log.warn("aliyun template sms rejected userId={} template={}: {}",
                    msg.userId(), aliyunTemplateCode, e.toString());
            return false;
        } catch (Exception e) {
            log.warn("aliyun template sms outcome unknown userId={} template={}: {}",
                    msg.userId(), aliyunTemplateCode, e.toString());
            throw e;
        }
    }

    private boolean alreadySent(NotificationDispatchMessage msg, String channel) {
        Long count = logRepository.selectCount(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getClientMsgId, resolveClientMsgId(msg))
                .eq(NotificationLog::getChannel, channel)
                .eq(NotificationLog::getStatus, "SENT"));
        return count != null && count > 0;
    }

    /**
     * WA-024：外部渠道实际发送前用 Redis SETNX 声明锁原子防重，补 alreadySent「查后发」竞态窗口。
     * @return true=拿到锁可发送；false=并发同键发送方已持锁——调用方必须抛
     *         {@link NotifyClaimBusyException} 走重投补发（绝不能静默当「成功」终态化）。
     *         Redis 不可用 fail-open 直接放行（保持既有可用性，防重退回 alreadySent 查库层）。
     */
    private boolean tryClaimExternalSend(NotificationDispatchMessage msg, String channel) {
        if (extClaimRedis == null) {
            return true;
        }
        try {
            Boolean acquired = extClaimRedis.opsForValue()
                    .setIfAbsent(externalClaimKey(msg, channel), "SENDING", EXT_CLAIM_TTL);
            if (Boolean.TRUE.equals(acquired)) {
                return true;
            }
            log.info("external notification claim held by concurrent sender, skip channel={} clientMsgId={}",
                    channel, resolveClientMsgId(msg));
            return false;
        } catch (Exception e) {
            log.warn("external notification claim unavailable, fail-open channel={}: {}", channel, e.toString());
            return true;
        }
    }

    /** 发送未成功（抛异常或渠道拒绝）时释放声明锁，允许后续重试；释放失败只留 TTL 兜底。 */
    private void releaseExternalSendClaim(NotificationDispatchMessage msg, String channel) {
        if (extClaimRedis == null) {
            return;
        }
        try {
            extClaimRedis.delete(externalClaimKey(msg, channel));
        } catch (Exception e) {
            log.warn("external notification claim release failed channel={}: {}", channel, e.toString());
        }
    }

    private static String externalClaimKey(NotificationDispatchMessage msg, String channel) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((resolveClientMsgId(msg) + "|" + channel).getBytes(StandardCharsets.UTF_8));
            return EXT_CLAIM_KEY_PREFIX + HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }

    /**
     * M09：按模板 channels（逗号分隔 IN_APP/WECHAT_SUBSCRIBE/SMS）判断短信渠道是否启用。
     *
     * <p>CB-102（2026-12-11 用户拍板）：短信只用于**催缴**与**登录/换绑验证码** ⇒ 这里改成
     * <b>fail-closed</b>——模板查不到（被停用/缺失/未登记）就<b>不发</b>短信。
     * 原实现对 {@code template == null} 返回 {@code true}（fail-open，注释写「保持既有直发行为」），
     * 后果是模板一旦不在 {@code status='ACTIVE'} 里，<b>任何</b>通知类型都会去尝试发短信：
     * 2026-12-08 {@code order_paid} 那 4 条 SMS FAILED 就是这么来的（当时 webhook 未配才没真发出去）。
     * 不改这条，「短信只用于催缴」这个口径就守不住。</p>
     */
    private boolean smsChannelConfigured(NotificationTemplate template) {
        if (template == null) {
            return false;
        }
        String raw = template.getChannels() != null && !template.getChannels().isBlank()
                ? template.getChannels()
                : template.getChannel();
        if (raw == null || raw.isBlank()) {
            return false;
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .map(c -> c.toUpperCase(Locale.ROOT))
                .anyMatch("SMS"::equals);
    }

    /**
     * 微信订阅消息 thing 类型字段限 20 字符，超长整条被微信拒发（errcode 47003）；
     * 发送侧兜底截断，保证通知不会因文案过长而静默丢失。
     */
    private static String clipToThingLimit(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= WECHAT_THING_MAX_CHARS ? value : value.substring(0, WECHAT_THING_MAX_CHARS);
    }

    private static final int WECHAT_THING_MAX_CHARS = 20;

    private void saveLog(NotificationDispatchMessage msg, String channel) {
        saveLog(msg, channel, "SENT", msg.body());
    }

    private void saveFailedLog(NotificationDispatchMessage msg, String channel, String reason) {
        try {
            saveLog(msg, channel, "FAILED", msg.body() + "（投递失败：" + reason + "）");
        } catch (RuntimeException logFailure) {
            log.error("notification failure log persist failed channel={} template={} userId={}",
                    channel, msg.templateCode(), msg.userId(), logFailure);
        }
    }

    private void saveLog(NotificationDispatchMessage msg, String channel, String status, String body) {
        // 消息重复修复（lane D）：FAILED 行按「resolved clientMsgId + channel」只留一条——
        // outbox/Kafka 每重试一轮就落一条 FAILED，运营消息列表被同一失败刷屏、未读数虚高。
        // SENT 行不走此闸（alreadySent 是发送前防重，本行是其凭据，必须落）。
        if ("FAILED".equals(status)) {
            Long existing = logRepository.selectCount(Wrappers.<NotificationLog>lambdaQuery()
                    .eq(NotificationLog::getClientMsgId, resolveClientMsgId(msg))
                    .eq(NotificationLog::getChannel, channel)
                    .eq(NotificationLog::getStatus, "FAILED"));
            if (existing != null && existing > 0) {
                log.info("external notification FAILED log deduped channel={} template={} userId={}",
                        channel, msg.templateCode(), msg.userId());
                return;
            }
        }
        NotificationLog logEntry = new NotificationLog();
        logEntry.setTemplateCode(msg.templateCode());
        logEntry.setCategory(msg.templateCode() == null || msg.templateCode().isBlank() ? null
                : templateRepository.findByCode(msg.templateCode())
                        .map(NotificationTemplate::getCategory).orElse(null));
        logEntry.setChannel(channel);
        logEntry.setAudience(msg.audience() == null || msg.audience().isBlank()
                ? "CONSUMER" : msg.audience().toUpperCase(Locale.ROOT));
        logEntry.setUserId(msg.userId());
        logEntry.setMerchantId(msg.merchantId());
        logEntry.setTitle(msg.title());
        logEntry.setBody(body);
        logEntry.setBizType(msg.bizType());
        logEntry.setBizId(msg.bizId());
        // 消息重复修复（lane D）：所有渠道统一存 resolved clientMsgId。此前仅 WECHAT_OFFICIAL
        // 存 resolved、SMS/WECHAT_SUBSCRIBE 存原始 msg.clientMsgId()——直发生产者不带
        // clientMsgId 时落 NULL，而 alreadySent 按 resolved 哈希查 ⇒ 永不命中，outbox 重试 /
        // Kafka 重投 / DLT 回置每一轮都真重发短信与订阅消息。键只由不可变业务字段派生
        // （见 resolveClientMsgId），与 alreadySent / 声明锁同一口径。
        logEntry.setClientMsgId(resolveClientMsgId(msg));
        // SENT = 渠道已受理（阿里云 Code=OK / 微信 errcode=0），不代表用户已收到；
        // notification_log 没有投递回执字段，需要到达率时另接渠道回执查询。
        logEntry.setStatus(status);
        logEntry.setCreatedAt(Instant.now());
        logRepository.save(logEntry);
        log.info("external notification {} channel={} template={} userId={}",
                status, channel, msg.templateCode(), msg.userId());
    }
}
