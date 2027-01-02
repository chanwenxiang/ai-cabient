package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.UnpaidDunningRecord;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.UnpaidDunningRecordMapper;
import com.aicabinet.trade.config.WeChatOfficialAccountProperties;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatOfficialAccountClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * 欠款催缴（CB-003 / CB-004 / CB-011）。
 *
 * <p>🔴 为什么必须有短信：现有 {@code UnpaidOrderService.remind()} 只走**微信订阅消息**，
 * 而订阅消息<b>需用户主动订阅</b> ⇒ <b>最该被催的逃单者恰恰收不到</b>（这正是
 * 「自动拉黑会误伤、必须有事后追缴」里追缴那一环缺失的原因）。
 *
 * <p>竞品依据：
 * <ul>
 *   <li>CB-003：微信支付分官方称扣款失败会按频次自动重试并发催收消息；
 *       支付宝芝麻先享定义了「2 小时转待守约 / 7 天转已逾期」状态机；
 *       服务商侧实操是「每天自动重扣 + 每天催款短信」。</li>
 *   <li>CB-004：升级路径 = 催短信 → 降信用分（交由支付平台）→ <b>平台内</b>黑名单。</li>
 *   <li>CB-011：抄共享充电宝阶梯（累计 3 次 → 谨慎名单 → 冻结该平台免密能力）；
 *       <b>我们不是持牌机构，不得自行上报征信</b>。</li>
 * </ul>
 *
 * <p>🔴 合规红线：本服务只做**平台内行为限制**（限制再次开柜/免密先享），
 * <b>绝不</b>对外宣称上报征信，也<b>绝不</b>做跨商户/全平台黑名单 ——
 * 无数据共享协议、无持牌资质，越界即「曝光隐私/跨平台惩戒」的法律风险。
 */
@Service
public class UnpaidDunningService {

    private static final Logger log = LoggerFactory.getLogger(UnpaidDunningService.class);
    private static final String ORDER = "ORDER";

    /** 催缴结果：本次是否真的发出了短信（模板缺失/无手机号 ⇒ false）。 */
    public record DunningResult(boolean smsSent, String channel, String message) {
    }

    /** 阶梯阈值：CB-011「累计 3 次未还进谨慎名单」。 */
    public static final int TIER_REMIND = 1;
    public static final int TIER_RESTRICT = 2;
    public static final int TIER_RESTRICT_PREAUTH = 3;
    /** 进入 TIER_RESTRICT 的累计次数。 */
    public static final int THRESHOLD_RESTRICT = 2;
    /** 进入 TIER_RESTRICT_PREAUTH 的累计次数。 */
    public static final int THRESHOLD_RESTRICT_PREAUTH = 3;
    /**
     * 催缴最小间隔（分钟）：2026-12-07 由写死 24h 改为系统配置 {@code unpaid.sms.throttle_minutes}
     * （默认 720=12h）——否则「12h 首条 + 24h 第二条」的第二条会被 24h 节流吃掉。
     */
    private static final int DEFAULT_REMIND_INTERVAL_MINUTES = 720;

    /** 公众号催付专用模板 ID 的配置键（微信后台模板消息详情字段：thing6/character_string1/amount2/time4）。 */
    public static final String OFFICIAL_UNPAID_TEMPLATE_KEY = "wechat.official.unpaid_template";

    private final UnpaidDunningRecordMapper dunningRepository;
    private final UserInfoMapper userInfoRepository;
    private final NotificationService notificationService;
    /** 2026-12-07：催缴短信间隔/节奏改为系统配置（原先写死 24h）。 */
    private final SystemConfigService systemConfigService;
    /** 2026-12-07：短信总闸（NOTIFY_SMS_ENABLED）关着时必须如实返回"没发"，不能报假成功。 */
    private final NotifyChannelSwitchService notifyChannelSwitch;
    /** 催付公众号模板消息（2026-12-07）：用专用模板而非"消费成功通知"。 */
    private final WeChatOfficialAccountClient officialClient;
    private final WeChatOfficialAccountProperties officialProperties;
    /** A3（2027-01-02 复审）：催缴金额走未收单一口径（有效实收单源），不得按应付全额算。 */
    private final OrderPaymentLedgerService ledgerService;

    public UnpaidDunningService(UnpaidDunningRecordMapper dunningRepository,
                                UserInfoMapper userInfoRepository,
                                NotificationService notificationService,
                                SystemConfigService systemConfigService,
                                NotifyChannelSwitchService notifyChannelSwitch,
                                WeChatOfficialAccountClient officialClient,
                                WeChatOfficialAccountProperties officialProperties,
                                OrderPaymentLedgerService ledgerService) {
        this.dunningRepository = dunningRepository;
        this.userInfoRepository = userInfoRepository;
        this.notificationService = notificationService;
        this.systemConfigService = systemConfigService;
        this.notifyChannelSwitch = notifyChannelSwitch;
        this.officialClient = officialClient;
        this.officialProperties = officialProperties;
        this.ledgerService = ledgerService;
    }

    /**
     * 记录一次欠款关单并推进阶梯。
     *
     * <p>🔴 绝不抛异常：它跑在欠款处理链路里，抛异常会把「欠款」升级成「关单失败」。
     * 欠款是**可继续追缴的正常状态**（与 {@code RiskControlService.onUnpaidOrderCreated} 同纪律）。
     *
     * @return 推进后的阶梯等级；未发生异常
     */
    @Transactional
    public int recordUnpaidAndEscalate(Long userId) {
        if (userId == null) {
            return 0;
        }
        try {
            UnpaidDunningRecord record = dunningRepository.findByIdForUpdate(userId)
                    .orElseGet(UnpaidDunningRecord::new);
            if (record.getUserId() == null) {
                record.setUserId(userId);
            }
            int count = (record.getUnpaidCount() == null ? 0 : record.getUnpaidCount()) + 1;
            record.setUnpaidCount(count);
            // 历史累计只增不减：还清衰减的是当前阶梯计数，运营画像看 lifetime。
            record.setLifetimeUnpaidCount(
                    (record.getLifetimeUnpaidCount() == null ? 0 : record.getLifetimeUnpaidCount()) + 1);
            record.setTier(tierFor(count));
            record.setLastDunningAt(Instant.now());
            record.setUpdatedAt(Instant.now());
            dunningRepository.save(record);
            log.info("unpaid escalated userId={} count={} tier={}", userId, count, record.getTier());
            notifyRestrictionIfNeeded(userId, count, record.getTier());
            return record.getTier();
        } catch (Exception ex) {
            // 阶梯是「加强管控」的辅助信号，记不上不该阻断欠款处理本身
            log.warn("unpaid dunning escalate failed userId={}", userId, ex);
            return 0;
        }
    }

    /**
     * 阶梯判据（纯函数，便于测试与口径复核）。
     *
     * <p>🔴 {@code count <= 0} 必须返回 <b>0（无）</b>，不是 1（提醒）：
     * 0 次欠款的用户就是正常用户，标成「提醒」会让「有多少用户处于催缴态」这个
     * 运营问题得到错误答案（同 铁律 31 的种子数据判据：零行 vs 有行，答案完全不同）。
     */
    public static int tierFor(int unpaidCount) {
        if (unpaidCount <= 0) {
            return 0;
        }
        if (unpaidCount >= THRESHOLD_RESTRICT_PREAUTH) {
            return TIER_RESTRICT_PREAUTH;
        }
        if (unpaidCount >= THRESHOLD_RESTRICT) {
            return TIER_RESTRICT;
        }
        return TIER_REMIND;
    }

    /**
     * 欠款还清后阶梯<b>衰减 1 档</b>（2026-12-24 用户拍板，推翻原清零）：
     * 原实现直接清零与「留着计数让反复逃单可被识别」的注释自相矛盾——每次欠 2 笔、
     * 还清、再欠 2 笔永远到不了冻结档。衰减后：还清可恢复使用（3→2 即解除免密冻结），
     * 但反复逃单会逐步爬回高档；历史累计 {@code lifetimeUnpaidCount} 永不清零供运营画像。
     */
    @Transactional
    public void onUnpaidCleared(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            dunningRepository.findByIdForUpdate(userId).ifPresent(record -> {
                int decayed = decayedCount(record.getUnpaidCount());
                record.setUnpaidCount(decayed);
                record.setTier(tierFor(decayed));
                record.setUpdatedAt(Instant.now());
                dunningRepository.save(record);
                log.info("unpaid dunning decayed userId={} count={} tier={} lifetime={}",
                        userId, decayed, record.getTier(), record.getLifetimeUnpaidCount());
            });
        } catch (Exception ex) {
            log.warn("unpaid dunning clear failed userId={}", userId, ex);
        }
    }

    /** 还清衰减纯函数：当前计数降 1，下限 0。 */
    public static int decayedCount(Integer unpaidCount) {
        int count = unpaidCount == null ? 0 : unpaidCount;
        return Math.max(0, count - 1);
    }

    /** 历史累计欠款次数（只增不减）；无记录视为 0。 */
    public int lifetimeUnpaidCount(Long userId) {
        if (userId == null) {
            return 0;
        }
        return dunningRepository.findByUserId(userId)
                .map(r -> r.getLifetimeUnpaidCount() == null ? 0 : r.getLifetimeUnpaidCount())
                .orElse(0);
    }

    /** 当前阶梯等级；无记录视为 0。 */
    public int currentTier(Long userId) {
        if (userId == null) {
            return 0;
        }
        return dunningRepository.findByUserId(userId)
                .map(r -> r.getTier() == null ? 0 : r.getTier())
                .orElse(0);
    }

    /** 该用户是否已达「限制免密先享」阶梯（供开门/下单前置校验调用）。 */
    public boolean isPreauthRestricted(Long userId) {
        return currentTier(userId) >= TIER_RESTRICT_PREAUTH;
    }

    /**
     * 发催缴短信（走既有通知链路：模板 channels 含 SMS 才会真发）。
     *
     * <p>🔴 成功判定以**真实投递结果**为准（notification_log 的 SMS/SENT 行），不再只看总闸
     * {@code notify.sms.enabled}：真实投递在 outbox（异步/同步都经外部渠道落 SENT/FAILED 日志），
     * 失败 / 无手机号 / 总闸关闭 / 模板未配 SMS 通道 / 偏好关闭均返回未成功且**不写节流时刻**，
     * 由调用方不打标、下一轮重试（V572 至少一次）。总闸关闭时不调用通知链路，避免 outbox 幂等键
     * 被「无 SMS 的空投递」占成 SENT 导致总闸恢复后永远发不出去。
     *
     * @param force 运营手动催缴时为 true，跳过「24h 内已催过」节流（人工催缴应即时生效）
     */
    public DunningResult remindBySms(CabinetOrder order, boolean force) {
        if (order == null || order.getUserId() == null) {
            return new DunningResult(false, "NONE", "订单无用户，无法催缴");
        }
        // A3（2027-01-02 复审）：金额走未收单一口径（有效实收单源）；未付为 0 不发催缴
        // （旧实现按应付全额催：已付足的 PENDING 单被短信误催、部分已付金额报高）。
        int unpaidCents = ledgerService.unpaidCents(order);
        if (unpaidCents <= 0) {
            return new DunningResult(false, "NONE", "订单已付足（未收 0 分），无需催缴");
        }
        Long userId = order.getUserId();
        UserInfo user = userInfoRepository.findById(userId).orElse(null);
        if (user == null || user.getPhoneNumber() == null || user.getPhoneNumber().isBlank()) {
            // 登录要短信验证码 ⇒ user_info 必有手机号；走到这里说明数据异常，值得运营知道
            log.warn("dunning skipped: no phone userId={} orderId={}", userId, order.getOrderId());
            return new DunningResult(false, "NONE", "用户无手机号（异常：登录需短信验证码），请线下触达");
        }
        if (!force && recentlyReminded(userId)) {
            return new DunningResult(false, "NONE",
                    "催缴间隔未到（" + throttleMinutes() + " 分钟），请稍后再试");
        }
        if (!notifyChannelSwitch.smsEnabled()) {
            // 总闸关闭：不投递、不打标、不写节流时刻 ⇒ 下一轮重试（总闸恢复后仍能真发）
            log.info("dunning skipped: sms channel disabled userId={} orderId={}",
                    userId, order.getOrderId());
            return new DunningResult(false, "NONE",
                    "催缴短信通道未开启（NOTIFY_SMS_ENABLED=false），本轮不发短信，下轮重试");
        }
        // A3：金额走未收口径（unpaidCents），不是应付全额
        String amount = BigDecimal.valueOf(unpaidCents, 2).stripTrailingZeros().toPlainString();
        try {
            notificationService.notifyConsumer(
                    userId,
                    "unpaid_order_dunning",
                    Map.of("orderId", order.getOrderId(), "amount", amount),
                    ORDER,
                    order.getOrderId());
            // 以真实投递结果为准：只有 SMS 渠道真的投递成功（notification_log 落 SMS/SENT）才算成功；
            // 渠道失败 / outbox 重试中 / 无手机号 / 模板未配 SMS 通道都不会有 SENT 行 ⇒ 不写节流时刻，
            // 返回 FAILED 让调用方不打标、下一轮重试（并计入失败运营卡）。
            boolean delivered = notificationService.isSmsDelivered(
                    userId, "unpaid_order_dunning", ORDER, order.getOrderId());
            if (!delivered) {
                log.warn("dunning sms not delivered userId={} orderId={}", userId, order.getOrderId());
                return new DunningResult(false, "FAILED", "催缴短信未送达，已记日志");
            }
            markReminded(userId);
            log.info("dunning sms delivered userId={} orderId={} tier={}",
                    userId, order.getOrderId(), currentTier(userId));
            return new DunningResult(true, "SMS", "催缴短信已发送");
        } catch (Exception ex) {
            log.warn("dunning notify failed userId={} orderId={}", userId, order.getOrderId(), ex);
            // 🔴 通道失败必须与「无手机号 / 24h 节流」区分开（V572）：调用方据此决定
            // 「不打标 ⇒ 下一轮重试」并升级运营卡；原先都回 NONE，失败会被当成正常跳过而永久漏催。
            return new DunningResult(false, "FAILED", "催缴发送失败，已记日志");
        }
    }

    private void notifyRestrictionIfNeeded(Long userId, int count, int tier) {
        if (tier < TIER_RESTRICT_PREAUTH) {
            return;
        }
        try {
            notificationService.notifyConsumer(
                    userId,
                    "unpaid_order_blacklisted",
                    Map.of("unpaidCount", String.valueOf(count)),
                    ORDER,
                    null);
        } catch (Exception ex) {
            log.warn("restriction notify failed userId={}", userId, ex);
        }
    }

    /**
     * 公众号模板消息催付（2026-12-07 用户拍板）：用**专用**模板，绝不套「消费成功通知」。
     *
     * <p>模板字段以微信后台详情为准：`thing6` 商品名称 / `character_string1` 订单号 /
     * `amount2` 支付金额 / `time4` 支付时间。模板ID 存系统配置 {@code wechat.official.unpaid_template}，
     * 运营可在后台换模板而无需重新部署。
     *
     * @return 未绑定公众号/未配模板/发送失败 均返回 {@code notified=false}，由调用方决定是否回退订阅消息
     */
    public DunningResult remindByOfficial(CabinetOrder order, String goodsName, long unpaidCents) {
        // A3（2027-01-02 复审）：未付为 0（已付足）不发催缴
        if (unpaidCents <= 0) {
            return new DunningResult(false, "NONE", "订单已付足（未收 0 分），无需催缴");
        }
        String templateId = systemConfigService.getValue(OFFICIAL_UNPAID_TEMPLATE_KEY, "");
        if (templateId == null || templateId.isBlank()) {
            return new DunningResult(false, "NONE", "未配置公众号催付模板（wechat.official.unpaid_template）");
        }
        UserInfo user = order == null || order.getUserId() == null
                ? null : userInfoRepository.findById(order.getUserId()).orElse(null);
        if (user == null || user.getWxOfficialOpenId() == null || user.getWxOfficialOpenId().isBlank()
                || !officialProperties.appId().equals(user.getWxOfficialAppId())) {
            return new DunningResult(false, "NONE", "用户未绑定本公众号，无法走公众号催付");
        }
        java.util.Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("thing6", clipText(goodsName == null || goodsName.isBlank() ? "开门柜商品" : goodsName, 20));
        data.put("character_string1", clipText(order.getOrderId(), 32));
        data.put("amount2", String.format("%.2f元", unpaidCents / 100.0));
        data.put("time4", timeFmt(order.getCreatedAt()));
        boolean ok = officialClient.sendTemplateMessage(
                user.getWxOfficialOpenId(), templateId, data, "unpaid:" + order.getOrderId(),
                MiniAppTarget.CONSUMER, "pages/orders/orders", officialProperties.isConfigured());
        log.info("official dunning send orderId={} ok={} template={}", order.getOrderId(), ok, templateId);
        return new DunningResult(ok, "WECHAT_OFFICIAL",
                ok ? "催付公众号模板消息已发送" : "催付公众号模板消息发送失败（检查模板ID/字段名/是否已关注公众号）");
    }

    /** 公众号模板 thing 限 20 字、character_string 限 32 字符。 */
    private static String clipText(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static String timeFmt(java.time.Instant at) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")
                .withZone(java.time.ZoneId.of("Asia/Shanghai"))
                .format(at == null ? java.time.Instant.now() : at);
    }

    private int throttleMinutes() {
        int v = systemConfigService.getInt(SystemConfigService.UNPAID_SMS_THROTTLE_MINUTES,
                DEFAULT_REMIND_INTERVAL_MINUTES);
        return Math.max(1, Math.min(43_200, v));
    }

    private boolean recentlyReminded(Long userId) {
        return dunningRepository.findByUserId(userId)
                .map(r -> r.getLastRemindedAt() != null
                        && r.getLastRemindedAt().isAfter(Instant.now().minus(throttleMinutes(), ChronoUnit.MINUTES)))
                .orElse(false);
    }

    private void markReminded(Long userId) {
        try {
            UnpaidDunningRecord record = dunningRepository.findByUserId(userId)
                    .orElseGet(UnpaidDunningRecord::new);
            if (record.getUserId() == null) {
                record.setUserId(userId);
            }
            record.setLastRemindedAt(Instant.now());
            record.setUpdatedAt(Instant.now());
            dunningRepository.save(record);
        } catch (Exception ex) {
            log.warn("mark reminded failed userId={}", userId, ex);
        }
    }
}
