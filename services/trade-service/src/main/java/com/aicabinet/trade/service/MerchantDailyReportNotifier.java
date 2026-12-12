package com.aicabinet.trade.service;

import com.aicabinet.trade.config.MerchantDailyReportProperties;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.config.WeChatOfficialAccountProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.NotificationLog;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.NotificationLogMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import com.aicabinet.trade.wechat.WeChatOfficialAccountClient;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商户「每日经营日报」微信投递（MA-377）：服务号模板优先，未绑定服务号的操作员回落原商户小程序订阅。
 *
 * <p>两套渠道按「操作员 × 日期」共同幂等；服务号已绑定但发送失败时不回退小程序，避免响应丢失造成双发。
 * 服务号模板使用独立模板 ID 与商户小程序跳转，消费者通知模板不会进入本投递链。
 *
 * <p><b>为什么不用 {@code NotificationService.notifyMerchant}</b>：那条链路签名只带
 * {@code merchantId}，内部 {@code userId=null}，而 {@code NotificationService#send} 对
 * 外部渠道的前提是 {@code userId != null}（站内信不需要人、微信/短信必须有收件人）——
 * 于是 {@code merchant_settlement} 在 V168 里配的 {@code WECHAT_SUBSCRIBE} 从来没发出过。
 * 直接改那条链路等于同时给**全部**商户通知（补货/争议/费用催缴）打开短信与微信，属于
 * 一次不可控的群发行为变更；这里按「日报」单点接通道，把爆炸半径限制在一条业务消息上。
 *
 * <p>收件人 = {@code ops_user_merchant} 里绑定该商户的账号（商户小程序的操作员），
 * 逐个判断：有 openid、当日该用户未发过 ⇒ 发一条。**不按 {@code merchant:alerts:view}
 * 过滤**：那是「柜机异常告警」的权限门，日报是商户自己店铺的销售额，能进这个商户的
 * 账号就该能看自己的钱（有意与 {@link MerchantNotifyService} 的告警口径不同）。
 *
 * <p><b>CB-102（2026-12-11 用户拍板）：日报只走服务号</b>——商户小程序订阅渠道（{@code miniReady}）
 * <b>暂不启用</b>：生产 {@code WECHAT_MERCHANT_DAILY_REPORT_TEMPLATE} 为空 ⇒ 未配模板即跳过。
 * 代价是「绑了商户小程序但没绑服务号」的操作员（如 100000008）微信上收不到日报、只落站内信。
 * 代码保留不删：将来若要启用，配上模板 ID + 操作员在小程序内点一次授权即可。</p>
 *
 * <p>🔴 失败不抛出：微信侧 {@code errcode != 0} 时客户端只记 WARN，本类再把「零成功」
 * 冒泡给调用方计数，由调度器写进运营台执行记录——日报发不出去必须有人看得见。
 * 单操作员的任何异常（含写日志落库失败）同样就地吞掉并计失败，**不再打断其余操作员与其余商户**
 * （2026-12-12 生产实锤：client_msg_id 超 varchar(64) 曾让整批日报只发到第一个商户）。
 */
@Component
public class MerchantDailyReportNotifier {
    private static final Logger log = LoggerFactory.getLogger(MerchantDailyReportNotifier.class);

    /** 原商户小程序订阅渠道；服务号渠道使用 OFFICIAL_CHANNEL，两者共同参与日报幂等。 */
    static final String TEMPLATE_CODE = "merchant_settlement";
    static final String CHANNEL = "WECHAT_SUBSCRIBE";
    static final String OFFICIAL_CHANNEL = "WECHAT_OFFICIAL";
    static final String BIZ_TYPE = "DAILY_INCOME";
    static final String AUDIENCE = "MERCHANT";

    /**
     * {@code notification_log.client_msg_id} 列宽（varchar(64)）。
     *
     * <p>🔴 2026-12-12 生产实锤：旧键 {@code "merchant-daily-report:" + 商户 + ":" + openid + ":" + 日期}
     * 在「12 位商户号 + 28 位服务号 openid」下是 74 字符 ⇒ 微信已发出后写日志整条 INSERT 失败
     * （{@code value too long for type character varying(64)}），且异常打断整个商户循环。
     * 键改「日期 + 稳定哈希」后恒 ≤64，仍满足微信侧「同一 openid + client_msg_id 只发一条」的防重入语义。
     */
    static final int CLIENT_MSG_ID_MAX = 64;

    /** 幂等键：{@code mdr:<日期>:<sha256(商户|渠道|openid|日期) 前 32 位>}，恒 47 字符。 */
    static String buildClientMsgId(String merchantId, String channel, String openId, String bizId) {
        String seed = String.join("|", String.valueOf(merchantId), String.valueOf(channel),
                String.valueOf(openId), String.valueOf(bizId));
        String id = "mdr:" + bizId + ":" + sha256Hex(seed).substring(0, 32);
        return id.length() <= CLIENT_MSG_ID_MAX ? id : id.substring(0, CLIENT_MSG_ID_MAX);
    }

    private static String sha256Hex(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private final OpsUserMerchantMapper userMerchantRepository;
    private final UserInfoMapper userInfoRepository;
    private final MerchantMapper merchantRepository;
    private final WeChatMiniAppClient weChatMiniAppClient;
    private final WeChatMiniAppProperties weChatMiniAppProperties;
    private final WeChatOfficialAccountClient weChatOfficialAccountClient;
    private final WeChatOfficialAccountProperties officialAccountProperties;
    private final MerchantDailyReportProperties reportProperties;
    private final NotifyChannelSwitchService channelSwitch;
    private final NotificationLogMapper notificationLogRepository;

    public MerchantDailyReportNotifier(OpsUserMerchantMapper userMerchantRepository,
                                       UserInfoMapper userInfoRepository,
                                       MerchantMapper merchantRepository,
                                       WeChatMiniAppClient weChatMiniAppClient,
                                       WeChatMiniAppProperties weChatMiniAppProperties,
                                       WeChatOfficialAccountClient weChatOfficialAccountClient,
                                       WeChatOfficialAccountProperties officialAccountProperties,
                                       MerchantDailyReportProperties reportProperties,
                                       NotifyChannelSwitchService channelSwitch,
                                       NotificationLogMapper notificationLogRepository) {
        this.userMerchantRepository = userMerchantRepository;
        this.userInfoRepository = userInfoRepository;
        this.merchantRepository = merchantRepository;
        this.weChatMiniAppClient = weChatMiniAppClient;
        this.weChatMiniAppProperties = weChatMiniAppProperties;
        this.weChatOfficialAccountClient = weChatOfficialAccountClient;
        this.officialAccountProperties = officialAccountProperties;
        this.reportProperties = reportProperties;
        this.channelSwitch = channelSwitch;
        this.notificationLogRepository = notificationLogRepository;
    }

    /**
     * 日报数据（金额单位：分）。
     *
     * @param orderCount 参与聚合的非冲正分账行数（= 当日该商户的成交笔数）
     */
    public record MerchantDailyReport(
            String merchantId,
            String bizId,
            String period,
            long salesCents,
            int orderCount
    ) {
        /** 客单价（分，四舍五入）；0 笔时回落 0，不产生除零。 */
        public long avgCents() {
            return orderCount <= 0
                    ? 0L
                    : BigDecimal.valueOf(salesCents)
                            .divide(BigDecimal.valueOf(orderCount), 0, RoundingMode.HALF_UP)
                            .longValueExact();
        }
    }

    public record DeliveryResult(int sent, int failed, int skipped) {
        public static final DeliveryResult EMPTY = new DeliveryResult(0, 0, 0);

        public DeliveryResult plus(DeliveryResult other) {
            return new DeliveryResult(sent + other.sent(), failed + other.failed(), skipped + other.skipped());
        }
    }

    /**
     * 给该商户的每个已绑定微信操作员发一条日报。
     *
     * @return 成功、失败与跳过人数；关闭/未配模板/无人绑定属于跳过，不计失败
     */
    public DeliveryResult send(MerchantDailyReport report) {
        if (report == null || report.merchantId() == null || report.merchantId().isBlank()) {
            return DeliveryResult.EMPTY;
        }
        if (!channelSwitch.wechatEnabled()) {
            log.debug("merchant daily report skipped: notify.wechat.enabled=false merchant={}", report.merchantId());
            return DeliveryResult.EMPTY;
        }
        boolean officialReady = reportProperties.enabled()
                && officialAccountProperties.isMerchantDailyReportConfigured();
        boolean miniReady = reportProperties.configured()
                && weChatMiniAppProperties.isConfigured(MiniAppTarget.MERCHANT);
        if (!officialReady && !miniReady) {
            log.debug("merchant daily report skipped: no usable template merchant={}", report.merchantId());
            return DeliveryResult.EMPTY;
        }
        List<OpsUserMerchant> binds = userMerchantRepository.findActiveByMerchantId(report.merchantId());
        if (binds.isEmpty()) {
            log.info("merchant daily report skipped: no bound operator merchant={}", report.merchantId());
            return DeliveryResult.EMPTY;
        }
        List<Long> userIds = binds.stream()
                .map(OpsUserMerchant::getUserId)
                .filter(java.util.Objects::nonNull)
                .toList();
        return deliver(report, userIds, officialReady, miniReady);
    }

    /**
     * WA-027b：补跑只发<b>指定操作员</b>一人的日报（其余操作员不受影响）。
     *
     * <p>与 {@link #send} 同一套开关/模板/幂等/失败可见性语义（共用 {@link #deliver}，
     * 不另起炉灶）；差别只在操作员集合收窄到一个人——补跑目标来自
     * {@link #operatorsWithFailedReports} 的 (商户,操作员) 对，商户级整轮重发会让
     * 「A 已收到」的商户把 B 的失败补发机会连带吞掉。</p>
     *
     * @return 成功、失败与跳过人数（本轮只有这一个操作员）
     */
    public DeliveryResult sendToOperator(MerchantDailyReport report, Long userId) {
        if (report == null || report.merchantId() == null || report.merchantId().isBlank()
                || userId == null) {
            return DeliveryResult.EMPTY;
        }
        if (!channelSwitch.wechatEnabled()) {
            log.debug("merchant daily report retry skipped: notify.wechat.enabled=false merchant={}",
                    report.merchantId());
            return DeliveryResult.EMPTY;
        }
        boolean officialReady = reportProperties.enabled()
                && officialAccountProperties.isMerchantDailyReportConfigured();
        boolean miniReady = reportProperties.configured()
                && weChatMiniAppProperties.isConfigured(MiniAppTarget.MERCHANT);
        if (!officialReady && !miniReady) {
            log.debug("merchant daily report retry skipped: no usable template merchant={}",
                    report.merchantId());
            return DeliveryResult.EMPTY;
        }
        return deliver(report, List.of(userId), officialReady, miniReady);
    }

    /** 渠道选择与幂等判定收口在这一个私有方法（send / sendToOperator 共用）。 */
    private DeliveryResult deliver(MerchantDailyReport report, List<Long> userIds,
                                   boolean officialReady, boolean miniReady) {
        Map<String, String> fields = buildFields(report);
        Map<String, String> officialFields = buildOfficialFields(report,
                resolveMerchantName(report.merchantId()));
        String templateId = reportProperties.resolveTemplateId();
        String page = reportProperties.resolvePage();
        // CB-100：按「渠道 × openid」去重——同一商户同一天同一自然人只发一条。
        // 两个操作员账号共用一个服务号 openid 时，sentToday（user_id × 商户 × 日期）拦不住，
        // 该微信会收到两条一模一样的「账单结算成功通知」（2026-12-11 生产实锤）。
        // 本轮绑定操作员与「当天已成功投递的收件人」都在循环外预载，循环内不再逐条查库。
        Map<Long, UserInfo> users = loadUsers(userIds);
        java.util.Set<String> delivered = deliveredRecipients(report);
        int sent = 0;
        int failed = 0;
        int skipped = 0;
        int noOpenId = 0;
        int alreadySent = 0;
        int deduped = 0;
        for (Long userId : userIds) {
            if (userId == null) {
                continue;
            }
            // 单操作员异常不阻断其余操作员/其余商户（2026-12-12 生产实锤：写日志失败曾把整批日报打断）。
            // 代价：微信已发出但日志没写成的这一条会被计为失败，补跑可能重发一次——比整批收不到可接受。
            try {
                if (sentToday(userId, report.merchantId(), report.bizId())) {
                    alreadySent++;
                    continue;
                }
                UserInfo user = users.get(userId);
                boolean officialOk = officialReady && user != null
                        && user.getWxOfficialOpenId() != null && !user.getWxOfficialOpenId().isBlank()
                        && officialAccountProperties.appId().equals(user.getWxOfficialAppId());
                boolean miniOk = miniReady && user != null
                        && user.getWxMerchantOpenId() != null && !user.getWxMerchantOpenId().isBlank();
                if (!officialOk && !miniOk) {
                    noOpenId++;
                    continue;
                }
                String channel = officialOk ? OFFICIAL_CHANNEL : CHANNEL;
                String openId = officialOk ? user.getWxOfficialOpenId() : user.getWxMerchantOpenId();
                if (delivered.contains(recipientKey(channel, openId))) {
                    deduped++;
                    continue;
                }
                // CB-100：幂等键带 openid、不带 user_id——让微信侧「同一个 openid + client_msg_id 只发一条、
                // 10 分钟有效」的防重入窗口也按自然人生效（官方口径见 docs/COMPETITOR_BENCHMARK.md CB-100）。
                // 长度收口见 CLIENT_MSG_ID_MAX：明文拼接会超 varchar(64)。
                String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());
                boolean ok;
                if (officialOk) {
                    ok = weChatOfficialAccountClient.sendTemplateMessage(
                            user.getWxOfficialOpenId(), officialFields, clientMsgId,
                            MiniAppTarget.MERCHANT, reportProperties.resolvePage());
                } else {
                    ok = weChatMiniAppClient.sendSubscribeMessage(
                            user.getWxMerchantOpenId(), templateId, page, fields, MiniAppTarget.MERCHANT);
                }
                if (!ok) {
                    saveLog(userId, report, channel, clientMsgId, "FAILED");
                    failed++;
                    continue;
                }
                saveLog(userId, report, channel, clientMsgId, "SENT");
                delivered.add(recipientKey(channel, openId));
                sent++;
            } catch (Exception ex) {
                log.error("merchant daily report operator failed merchant={} user={}", report.merchantId(), userId, ex);
                failed++;
            }
        }
        if (sent == 0 && noOpenId > 0) {
            log.info("merchant daily report not delivered: {} bound operator(s) without wx openid merchant={}",
                    noOpenId, report.merchantId());
        }
        if (alreadySent > 0) {
            log.debug("merchant daily report deduped: {} operator(s) already notified merchant={} bizId={}",
                    alreadySent, report.merchantId(), report.bizId());
        }
        if (deduped > 0) {
            log.info("merchant daily report deduped by openid: {} operator(s) share an already notified openid "
                            + "merchant={} bizId={}",
                    deduped, report.merchantId(), report.bizId());
        }
        if (failed > 0) {
            log.warn("merchant daily report delivery failed: {} operator(s) merchant={} bizId={}",
                    failed, report.merchantId(), report.bizId());
        }
        return new DeliveryResult(sent, failed, alreadySent + noOpenId + deduped);
    }

    /**
     * 组装订阅消息 data：键名全部来自配置（模板库决定的 keyword 名），不含任何业务字面量键。
     * 金额按「元」两位小数，笔数为整数——微信 amount/number 类型都按字符串收。
     */
    Map<String, String> buildFields(MerchantDailyReport report) {
        // 🔴 日报订阅消息金额不加「元」——PROJECT_KNOWLEDGE 2026-12-01 决策（勿再改）：
        // 经营日报模板文案本身含「元」，代码再补会显示「3.00元元」。2026-12-02 商户截图实证
        // 「账单结算成功通知」（服务号 amount9）模板文案不带元，才有了 buildOfficialFields 的补元，
        // 两条链路口径不同，勿合并。
        Map<String, String> data = new LinkedHashMap<>();
        data.put(reportProperties.resolveSalesKey(), yuan(report.salesCents()));
        data.put(reportProperties.resolveOrdersKey(), String.valueOf(report.orderCount()));
        data.put(reportProperties.resolveAvgKey(), yuan(report.avgCents()));
        return data;
    }

    /**
     * 服务号「账单结算成功通知」字段：amount9=结算金额、thing16=商户名称、time11=结算时间。
     * 模板没有订单数字段，微信卡片只发金额+商户名+时间；订单数与客单价仍在站内信文案里。
     */
    Map<String, String> buildOfficialFields(MerchantDailyReport report, String merchantName) {
        // 2026-12-02 商户截图实证：服务号「账单结算成功通知」模板文案不带「元」（生产 48d339db
        // 传纯数字仍显示 0.00），故本链路补元；与 buildFields（日报订阅，模板自带元勿加）口径不同。
        Map<String, String> data = new LinkedHashMap<>();
        data.put(reportProperties.resolveOfficialSalesKey(),
                wechatAmount(reportProperties.resolveOfficialSalesKey(), report.salesCents()));
        if (merchantName != null && !merchantName.isBlank()) {
            data.put(reportProperties.resolveOfficialMerchantNameKey(),
                    merchantName.length() <= 20 ? merchantName : merchantName.substring(0, 20));
        }
        data.put(reportProperties.resolveOfficialTimeKey(), formatPeriodForWechat(report.period()));
        return data;
    }

    private String resolveMerchantName(String merchantId) {
        try {
            Merchant merchant = merchantRepository.selectById(merchantId);
            return merchant == null ? null : merchant.getMerchantName();
        } catch (Exception e) {
            log.warn("merchant daily report merchant name lookup failed merchant={}", merchantId, e);
            return null;
        }
    }

    /** 微信 time/date 字段接受「2026年11月26日」形式；非法日期保底原值，避免丢字段。 */
    static String formatPeriodForWechat(String period) {
        if (period == null || period.isBlank()) {
            return "";
        }
        try {
            return java.time.LocalDate.parse(period.trim())
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日"));
        } catch (java.time.format.DateTimeParseException e) {
            return period;
        }
    }

    /**
     * 按「用户 × 商户 × 日期」幂等：同一操作员管理多个商户时，各商户日报互不抑制。
     * 站内信那条（channel=IN_APP）不参与本判断——两个渠道各自补发，互不阻塞。
     */
    private boolean sentToday(Long userId, String merchantId, String bizId) {
        Long c = notificationLogRepository.selectCount(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getTemplateCode, TEMPLATE_CODE)
                .in(NotificationLog::getChannel, List.of(CHANNEL, OFFICIAL_CHANNEL))
                .eq(NotificationLog::getAudience, AUDIENCE)
                .eq(NotificationLog::getUserId, userId)
                .eq(NotificationLog::getMerchantId, merchantId)
                .eq(NotificationLog::getBizType, BIZ_TYPE)
                .eq(NotificationLog::getBizId, bizId)
                .eq(NotificationLog::getStatus, "SENT"));
        return c != null && c > 0;
    }

    /**
     * WA-027b 当日补跑目标：找出当日主跑留下 FAILED 且该 (商户,操作员) 对无 SENT 行的配对。
     *
     * <p>操作员级粒度——旧商户级判据（该商户<b>任一</b>操作员已 SENT 就排除整个商户）的后果：
     * 同商户 A 操作员主跑已收到、B 操作员失败 ⇒ 商户被整体跳过，B 的失败日报永不补发。
     * 「无 SENT」判据按对复用 {@link #sentToday}（只认外部渠道 SENT 行，失败日志不挡重试）；
     * 同一对多行 FAILED 只出一个目标（去重）。</p>
     */
    public List<OperatorReportTarget> operatorsWithFailedReports(String bizId) {
        List<NotificationLog> failedRows = notificationLogRepository.selectList(
                Wrappers.<NotificationLog>lambdaQuery()
                        .eq(NotificationLog::getTemplateCode, TEMPLATE_CODE)
                        .in(NotificationLog::getChannel, List.of(CHANNEL, OFFICIAL_CHANNEL))
                        .eq(NotificationLog::getAudience, AUDIENCE)
                        .eq(NotificationLog::getBizType, BIZ_TYPE)
                        .eq(NotificationLog::getBizId, bizId)
                        .eq(NotificationLog::getStatus, "FAILED"));
        java.util.Set<String> seenPairs = new java.util.LinkedHashSet<>();
        List<OperatorReportTarget> retryTargets = new java.util.ArrayList<>();
        for (NotificationLog row : failedRows) {
            if (row.getMerchantId() == null || row.getMerchantId().isBlank() || row.getUserId() == null) {
                continue;
            }
            if (!seenPairs.add(row.getMerchantId() + "#" + row.getUserId())) {
                continue;
            }
            OperatorReportTarget target = new OperatorReportTarget(row.getMerchantId(), row.getUserId());
            if (!sentToday(target.userId(), target.merchantId(), bizId)) {
                retryTargets.add(target);
            }
        }
        return retryTargets;
    }

    /** WA-027b：补跑目标=当日该 (商户,操作员) 对的日报 FAILED 且该对无 SENT 行。 */
    public record OperatorReportTarget(String merchantId, Long userId) {
    }

    /**
     * 补跑目标（无日志行版）：这些商户下**当日没有任何 SENT 行**的绑定操作员。
     *
     * <p>🔴 为什么不能只靠 {@link #operatorsWithFailedReports}：它是「从 FAILED 日志行反查」的，
     * 而 2026-12-12 的故障恰恰是**写日志本身失败**——一行都没落库 ⇒ 反查结果为空 ⇒
     * 09:40 补跑报「送达 0 / 失败 0 / 跳过 0」，看起来像「没事可补」。凡是「主跑没跑到 /
     * 落库失败 / 异常中断」的漏发，补跑必须按「谁还没收到」判定，而不是按「谁留下了失败痕迹」。
     *
     * <p>口径与主跑同源：操作员集合走 {@code findActiveByMerchantId}（ACTIVE 且未删除），
     * 已送达判定走 {@code SENT} 行；幂等安全——主跑全员成功时本方法返回空，补跑不会重发。
     *
     * @param merchantIds 主跑本该覆盖的商户（与主跑同一份 salesByMerchant 键集）
     */
    public List<OperatorReportTarget> operatorsMissingReports(String bizId,
                                                              java.util.Collection<String> merchantIds) {
        if (bizId == null || merchantIds == null || merchantIds.isEmpty()) {
            return List.of();
        }
        java.util.Set<String> sentPairs = new java.util.HashSet<>();
        for (NotificationLog row : notificationLogRepository.selectList(
                Wrappers.<NotificationLog>lambdaQuery()
                        .eq(NotificationLog::getTemplateCode, TEMPLATE_CODE)
                        .in(NotificationLog::getChannel, List.of(CHANNEL, OFFICIAL_CHANNEL))
                        .eq(NotificationLog::getAudience, AUDIENCE)
                        .eq(NotificationLog::getBizType, BIZ_TYPE)
                        .eq(NotificationLog::getBizId, bizId)
                        .eq(NotificationLog::getStatus, "SENT"))) {
            if (row.getMerchantId() != null && row.getUserId() != null) {
                sentPairs.add(row.getMerchantId() + "#" + row.getUserId());
            }
        }
        List<OperatorReportTarget> targets = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String merchantId : merchantIds) {
            if (merchantId == null || merchantId.isBlank()) {
                continue;
            }
            for (OpsUserMerchant bind : userMerchantRepository.findActiveByMerchantId(merchantId)) {
                Long userId = bind == null ? null : bind.getUserId();
                if (userId == null) {
                    continue;
                }
                String pair = merchantId + "#" + userId;
                if (!seen.add(pair)) {
                    continue;
                }
                if (!sentPairs.contains(pair)) {
                    targets.add(new OperatorReportTarget(merchantId, userId));
                }
            }
        }
        return targets;
    }

    /**
     * CB-100：当天该商户已成功投递的收件人键（渠道 × openid）。
     *
     * <p>两个来源都要覆盖：① 07:30 主跑已发过的账号；② 09:40 补跑时「别的账号已发过、而当前补跑目标
     * 与它共用同一 openid」——补跑把操作员集合收窄到一个人，{@link #sentToday} 只看本账号，
     * 只有这里的库内种子能拦住同 openid 的另一个账号。</p>
     *
     * <p>键按渠道分开：服务号 openid 与商户小程序 openid 属于不同 id 空间，不能互相比较
     * （跨空间比对会把两个无关的人当成同一人）。</p>
     */
    private java.util.Set<String> deliveredRecipients(MerchantDailyReport report) {
        List<NotificationLog> sentRows = notificationLogRepository.selectList(
                Wrappers.<NotificationLog>lambdaQuery()
                        .eq(NotificationLog::getTemplateCode, TEMPLATE_CODE)
                        .in(NotificationLog::getChannel, List.of(CHANNEL, OFFICIAL_CHANNEL))
                        .eq(NotificationLog::getAudience, AUDIENCE)
                        .eq(NotificationLog::getMerchantId, report.merchantId())
                        .eq(NotificationLog::getBizType, BIZ_TYPE)
                        .eq(NotificationLog::getBizId, report.bizId())
                        .eq(NotificationLog::getStatus, "SENT"));
        java.util.List<Long> sentUserIds = sentRows.stream()
                .map(NotificationLog::getUserId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (UserInfo sent : loadUsers(sentUserIds).values()) {
            addRecipientKeys(keys, sent);
        }
        return keys;
    }

    /** 把一个账号两条渠道的 openid 都登记成收件人键（任一渠道当天发过即视为该自然人已收到）。 */
    private static void addRecipientKeys(java.util.Set<String> keys, UserInfo user) {
        if (user == null) {
            return;
        }
        if (user.getWxOfficialOpenId() != null && !user.getWxOfficialOpenId().isBlank()) {
            keys.add(recipientKey(OFFICIAL_CHANNEL, user.getWxOfficialOpenId()));
        }
        if (user.getWxMerchantOpenId() != null && !user.getWxMerchantOpenId().isBlank()) {
            keys.add(recipientKey(CHANNEL, user.getWxMerchantOpenId()));
        }
    }

    private static String recipientKey(String channel, String openId) {
        return channel + "#" + openId;
    }

    /**
     * CB-100：批量预载操作员，替代循环内逐条 {@code findById} 的 N+1。
     *
     * <p>空集合返回可变空 Map（不用 {@code Map.of()}），调用方 {@code get} 不会 NPE；
     * {@code toMap} 必须带合并函数与 {@code HashMap::new} 工厂（同 check:java-batch-query-safety 口径）。</p>
     */
    private Map<Long, UserInfo> loadUsers(java.util.Collection<Long> userIds) {
        java.util.List<Long> distinct = userIds.stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (distinct.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return userInfoRepository.findByUserIdIn(distinct).stream()
                .filter(u -> u != null && u.getUserId() != null)
                .collect(java.util.stream.Collectors.toMap(
                        UserInfo::getUserId, u -> u, (a, b) -> a, java.util.HashMap::new));
    }

    private void saveLog(Long userId, MerchantDailyReport report, String channel, String clientMsgId,
                         String status) {
        // CONCURRENCY: append-only 通知日志；调用方受日报任务锁与 user×date 查重保护。
        NotificationLog entry = new NotificationLog();
        entry.setTemplateCode(TEMPLATE_CODE);
        entry.setChannel(channel);
        entry.setAudience(AUDIENCE);
        entry.setUserId(userId);
        entry.setMerchantId(report.merchantId());
        entry.setTitle("经营日报");
        entry.setBody(report.period() + " 销售额 " + yuan(report.salesCents()) + " 元、"
                + report.orderCount() + " 笔订单、客单价 " + yuan(report.avgCents()) + " 元");
        entry.setBizType(BIZ_TYPE);
        entry.setBizId(report.bizId());
        entry.setClientMsgId(clientMsgId);
        entry.setStatus(status);
        entry.setCreatedAt(Instant.now());
        notificationLogRepository.insert(entry);
    }

    static String yuan(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    /**
     * 微信订阅消息金额字段格式化（2026-12-02 补单位：商户看到「0.00」不知道是元）。
     * 官方格式约束：amount 类型 = 1 个币种符号 + 10 位以内纯数字，可带小数，结尾可带「元」
     * ⇒ 纯数字后缀「元」合法；number 类型只收纯数字，带「元」会被 47003 整条拒发。
     * 键名可配置（运营换模板即换键名），故按键名前缀自适应：amount* 带元，其余保持纯数字。
     */
    static String wechatAmount(String key, long cents) {
        String v = yuan(cents);
        return key != null && key.startsWith("amount") ? v + "元" : v;
    }
}
