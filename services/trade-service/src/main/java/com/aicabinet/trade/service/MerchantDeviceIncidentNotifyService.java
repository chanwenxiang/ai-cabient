package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantIncidentAlertDto;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.MerchantIncidentAlert;
import com.aicabinet.trade.domain.MerchantNotifyLog;
import com.aicabinet.trade.domain.MerchantSubscribePref;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MerchantIncidentAlertMapper;
import com.aicabinet.trade.mapper.MerchantNotifyLogMapper;
import com.aicabinet.trade.mapper.MerchantSubscribePrefMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.AliyunSmsSender;
import com.aicabinet.trade.sms.SmsQuotaService;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 柜机意外事件即时通知：离线 / 停售（P0 必达，第六轮路A 重构）。
 *
 * <p><b>旧缺陷</b>：Redis「已告警」边沿标记在发送<b>前</b>落、TTL 30 天——微信推送
 * 失败、无订阅者、或抖动防抖压掉时，本次事件在设备恢复前永远不再报，商户无从知晓
 * 柜机已停售。</p>
 *
 * <p><b>新口径</b>：事件先落 {@link MerchantIncidentAlert} 台账（PENDING），商户腿
 * 真的送达才转 SENT 并落边沿标记 + 抖动防抖标记；失败保留 PENDING，由
 * {@link MerchantIncidentAlertScheduler} 巡检补报（尝试节流 5 分钟、CAS 防多实例
 * 重复推）。未确认（无 ack 回执）达到兜底延迟（默认 45 分钟，配置钳制 30..60）
 * 走短信兜底：复用阿里云通知模板 + {@link SmsQuotaService} 全局日配额，每事件
 * 默认上限 2 轮、间隔默认 120 分钟、每轮收件人上限 5，商户确认（ACKED）后立即停。
 * 设备恢复 / 解锁结案（RESOLVED）并清边沿标记，下次同类事件重新计时；抖动窗口内
 * 再发生的事件先挂 PENDING、防抖到期后仍未恢复则补报（不再静默丢失）。</p>
 */
@Service
public class MerchantDeviceIncidentNotifyService {

    public static final String ALERT_DEVICE_OFFLINE = "DEVICE_OFFLINE";
    public static final String ALERT_SALES_LOCKED = "SALES_LOCKED";

    private static final Logger log = LoggerFactory.getLogger(MerchantDeviceIncidentNotifyService.class);
    private static final Set<String> INCIDENT_TYPES = Set.of(ALERT_DEVICE_OFFLINE, ALERT_SALES_LOCKED);
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"));
    private static final String COOLDOWN_KEY_PREFIX = "aicabinet:notify:incident:";
    private static final String FLAP_GUARD_KEY_PREFIX = "aicabinet:notify:incident-flap-guard:";
    /** 边沿标记兜底 TTL：正常由恢复/解锁清除；仅防恢复信号缺失时 key 永久残留。 */
    private static final Duration INCIDENT_ALERT_TTL = Duration.ofDays(30);
    /** PENDING 补报尝试节流：同一事件两次发送尝试至少间隔 5 分钟。 */
    static final Duration RETRY_THROTTLE = Duration.ofMinutes(5);
    /** 每轮短信兜底收件人上限（成本闸：同柜多商户账号不逐个发）。 */
    static final int SMS_MAX_RECIPIENTS = 5;
    static final int DEFAULT_SMS_FALLBACK_MINUTES = 45;
    static final int DEFAULT_SMS_INTERVAL_MINUTES = 120;
    static final int DEFAULT_SMS_MAX_PER_INCIDENT = 2;

    private final MerchantSubscribePrefMapper subscribePrefRepository;
    private final MerchantNotifyLogMapper notifyLogRepository;
    private final UserInfoMapper userInfoRepository;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final PermissionService permissionService;
    private final WeChatMiniAppClient weChatMiniAppClient;
    private final WeChatMiniAppProperties weChatMiniAppProperties;
    private final OpsAlertDispatcher opsAlertDispatcher;
    private final SystemConfigService systemConfigService;
    private final RedissonClient redissonClient;
    private final MerchantIncidentAlertMapper incidentRepository;
    private final AliyunSmsSender aliyunSmsSender;
    private final SmsQuotaService smsQuotaService;

    public MerchantDeviceIncidentNotifyService(MerchantSubscribePrefMapper subscribePrefRepository,
                                               MerchantNotifyLogMapper notifyLogRepository,
                                               UserInfoMapper userInfoRepository,
                                               MerchantFeaturePackService merchantFeaturePackService,
                                               PermissionService permissionService,
                                               WeChatMiniAppClient weChatMiniAppClient,
                                               WeChatMiniAppProperties weChatMiniAppProperties,
                                               OpsAlertDispatcher opsAlertDispatcher,
                                               SystemConfigService systemConfigService,
                                               RedissonClient redissonClient,
                                               MerchantIncidentAlertMapper incidentRepository,
                                               AliyunSmsSender aliyunSmsSender,
                                               SmsQuotaService smsQuotaService) {
        this.subscribePrefRepository = subscribePrefRepository;
        this.notifyLogRepository = notifyLogRepository;
        this.userInfoRepository = userInfoRepository;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.permissionService = permissionService;
        this.weChatMiniAppClient = weChatMiniAppClient;
        this.weChatMiniAppProperties = weChatMiniAppProperties;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.systemConfigService = systemConfigService;
        this.redissonClient = redissonClient;
        this.incidentRepository = incidentRepository;
        this.aliyunSmsSender = aliyunSmsSender;
        this.smsQuotaService = smsQuotaService;
    }

    /** 柜机离线即时通知（失败只打日志，不抛；未送达留 PENDING 补报）。 */
    public int notifyDeviceOffline(String deviceId, String detail) {
        return notifyIncident(deviceId, ALERT_DEVICE_OFFLINE, "柜机离线", detail);
    }

    /** 柜机停售（营业锁机）即时通知（失败只打日志，不抛；未送达留 PENDING 补报）。 */
    public int notifySalesLocked(String deviceId, String reason) {
        String detail = reason == null || reason.isBlank() ? "营业锁机停售" : reason.trim();
        return notifyIncident(deviceId, ALERT_SALES_LOCKED, "柜机停售", detail);
    }

    /**
     * @return 本次成功推送的商户用户数（不含运营 Webhook）；0 可能是已送达/已确认/
     *         防抖挂起/发送失败待补报，区分看台账状态。
     */
    public int notifyIncident(String deviceId, String alertType, String title, String detail) {
        if (deviceId == null || deviceId.isBlank()) {
            return 0;
        }
        String type = alertType == null ? "" : alertType.trim().toUpperCase();
        if (!INCIDENT_TYPES.contains(type)) {
            log.warn("ignore unknown incident type={} device={}", type, deviceId);
            return 0;
        }
        String id = deviceId.trim();
        String body = (detail == null || detail.isBlank()) ? title : detail.trim();
        try {
            MerchantIncidentAlert incident = ensureActiveIncident(id, type, title, body);
            if (incident == null) {
                // 台账不可用（迁移未跑/DB 异常）：不丢告警，直发且边沿标记仍只在送达后落。
                return dispatchWithoutLedger(id, type, title, body);
            }
            if (MerchantIncidentAlert.STATUS_ACKED.equals(incident.getStatus())) {
                return 0;
            }
            if (incident.getMerchantSentAt() != null
                    || MerchantIncidentAlert.STATUS_SENT.equals(incident.getStatus())) {
                markEdgeAfterDelivered(type, id);
                return 0;
            }
            if (flapGuardPresent(type, id)) {
                // 抖动窗口内同类事件刚送达过：本次先挂 PENDING，防抖到期仍未恢复由巡检补报。
                log.info("incident notify deferred by flap guard type={} device={}", type, id);
                return 0;
            }
            Instant now = Instant.now();
            if (incidentRepository.claimAttempt(incident.getId(), now, now.minus(RETRY_THROTTLE)) == 0) {
                return 0;
            }
            if (incident.getOpsSentAt() == null && dispatchOpsAlert(type, title, id, body)) {
                incidentRepository.markOpsSent(incident.getId(), Instant.now());
            }
            PushResult push = pushToSubscribedMerchants(id, type, title, body);
            if (push.sent() > 0) {
                incidentRepository.markMerchantSent(incident.getId(), Instant.now());
                markEdgeAfterDelivered(type, id);
                setFlapGuard(type, id);
            } else {
                log.warn("incident merchant push not delivered, keep PENDING for retry "
                        + "type={} device={} eligible={}", type, id, push.eligible());
            }
            return push.sent();
        } catch (Exception ex) {
            log.warn("incident notify failed type={} device={}", type, id, ex);
            return 0;
        }
    }

    /**
     * 巡检补报 + 短信兜底（调度器每 5 分钟）：PENDING 重试发送；
     * 未确认且达到兜底延迟的发短信（限频/配额/上限见类注释）。
     *
     * @return 本轮实际动作数（补报送达 + 短信轮次）
     */
    public int retryUnackedIncidents() {
        int actions = 0;
        List<MerchantIncidentAlert> rows;
        try {
            rows = incidentRepository.selectUnacked(100);
        } catch (Exception ex) {
            log.warn("incident retry scan failed", ex);
            return 0;
        }
        if (rows == null) {
            return 0;
        }
        for (MerchantIncidentAlert row : rows) {
            try {
                if (MerchantIncidentAlert.STATUS_PENDING.equals(row.getStatus())) {
                    if (notifyIncident(row.getDeviceId(), row.getAlertType(),
                            row.getTitle(), row.getDetail()) > 0) {
                        actions++;
                    }
                }
                MerchantIncidentAlert fresh = incidentRepository.selectActive(
                        row.getDeviceId(), row.getAlertType());
                if (fresh != null && maybeSmsFallback(fresh)) {
                    actions++;
                }
            } catch (Exception ex) {
                log.warn("incident retry failed device={} type={}",
                        row.getDeviceId(), row.getAlertType(), ex);
            }
        }
        return actions;
    }

    /**
     * 商户确认回执：确认后停补报与短信兜底。须有告警权限且柜机在商户范围内；
     * 已确认重复调用幂等返回 true，无活跃事件返回 false。
     */
    public boolean ackIncident(Long userId, String deviceId, String alertType) {
        permissionService.requirePermission(userId, "merchant:alerts:view");
        String type = alertType == null ? "" : alertType.trim().toUpperCase();
        if (deviceId == null || deviceId.isBlank() || !INCIDENT_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "告警类型不合法");
        }
        String id = deviceId.trim();
        if (!userCanAccessDevice(userId, id)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "柜机不在商户范围内");
        }
        int updated = incidentRepository.ack(id, type, userId, Instant.now());
        if (updated > 0) {
            log.info("incident acked device={} type={} user={}", id, type, userId);
            return true;
        }
        MerchantIncidentAlert active = incidentRepository.selectActive(id, type);
        return active != null && MerchantIncidentAlert.STATUS_ACKED.equals(active.getStatus());
    }

    /** 商户范围内的活跃 P0 告警（待办/确认入口数据源）。 */
    public List<MerchantIncidentAlertDto> listActiveForUser(Long userId) {
        permissionService.requirePermission(userId, "merchant:alerts:view");
        Set<String> deviceIds = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.FIELD);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        // deviceIds == null 仅当全局范围（显式 admin，见 MerchantScopeService 契约）：
        // 走显式全量入口；mapper 的 selectActiveByDevices 对 null/空集 fail-closed 返回 0 行。
        List<MerchantIncidentAlert> rows = deviceIds == null
                ? incidentRepository.selectActiveAll()
                : incidentRepository.selectActiveByDevices(deviceIds);
        if (rows == null) {
            return List.of();
        }
        return rows.stream().map(r -> new MerchantIncidentAlertDto(
                r.getId(), r.getDeviceId(), r.getAlertType(), r.getStatus(),
                r.getTitle(), r.getDetail(), r.getFirstSeenAt(), r.getMerchantSentAt(),
                r.getAckedAt(), r.getAckedByUserId(), r.getSmsCount())).toList();
    }

    /**
     * 设备恢复上线 / 解除停售结案：台账转 RESOLVED 并清边沿标记，
     * 下一次同类事件重新计时。抖动防抖标记保留到 TTL（防闪断刷屏，
     * 但新事件挂 PENDING 不再丢失）。失败只记日志、不影响主流程。
     */
    public void clearIncidentAlert(String deviceId, String alertType) {
        if (deviceId == null || deviceId.isBlank() || alertType == null || alertType.isBlank()) {
            return;
        }
        String id = deviceId.trim();
        String type = alertType.trim().toUpperCase();
        try {
            incidentRepository.resolve(id, type, Instant.now());
        } catch (Exception ex) {
            log.warn("resolve incident alert failed type={} device={}", type, id, ex);
        }
        try {
            redissonClient.getBucket(incidentAlertKey(type, id), StringCodec.INSTANCE).delete();
        } catch (Exception ex) {
            log.warn("clear incident alert marker failed type={} device={}", type, id, ex);
        }
    }

    /** 设备换绑/退役/移除：清全部事件台账与标记，避免旧归属压掉新归属首次告警。 */
    public void clearAllIncidentAlerts(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        for (String type : INCIDENT_TYPES) {
            clearIncidentAlert(deviceId, type);
            clearFlapGuard(deviceId, type);
        }
    }

    // ---- 短信兜底 ----

    /** 兜底延迟钳制：0=关闭；其余钳到 30..60 分钟（任务口径，防配成即时刷短信或形同虚设）。 */
    static int clampSmsFallbackMinutes(int configured) {
        if (configured <= 0) {
            return 0;
        }
        return Math.min(60, Math.max(30, configured));
    }

    /** 是否到期发兜底短信：未确认、已过延迟、未超上限、距上次短信已过间隔。 */
    static boolean isSmsDue(Instant firstSeenAt, Instant lastSmsAt, int smsCount, Instant now,
                            int fallbackMinutes, int intervalMinutes, int maxPerIncident) {
        if (fallbackMinutes <= 0 || maxPerIncident <= 0 || smsCount >= maxPerIncident
                || firstSeenAt == null || now == null) {
            return false;
        }
        if (firstSeenAt.plus(Duration.ofMinutes(fallbackMinutes)).isAfter(now)) {
            return false;
        }
        return lastSmsAt == null
                || !lastSmsAt.plus(Duration.ofMinutes(Math.max(1, intervalMinutes))).isAfter(now);
    }

    private boolean maybeSmsFallback(MerchantIncidentAlert incident) {
        if (incident.getAckedAt() != null
                || MerchantIncidentAlert.STATUS_ACKED.equals(incident.getStatus())
                || MerchantIncidentAlert.STATUS_RESOLVED.equals(incident.getStatus())) {
            return false;
        }
        if (!systemConfigService.getBoolean(SystemConfigService.MERCHANT_INCIDENT_SMS_ENABLED, true)) {
            return false;
        }
        int fallbackMinutes = clampSmsFallbackMinutes(systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_SMS_FALLBACK_MINUTES,
                DEFAULT_SMS_FALLBACK_MINUTES));
        int intervalMinutes = Math.max(1, systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_SMS_INTERVAL_MINUTES,
                DEFAULT_SMS_INTERVAL_MINUTES));
        int maxPerIncident = systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_SMS_MAX_PER_INCIDENT,
                DEFAULT_SMS_MAX_PER_INCIDENT);
        Instant now = Instant.now();
        if (!isSmsDue(incident.getFirstSeenAt(), incident.getLastSmsAt(), incident.getSmsCount(),
                now, fallbackMinutes, intervalMinutes, maxPerIncident)) {
            return false;
        }
        String templateCode = systemConfigService.getValue(
                SystemConfigService.MERCHANT_INCIDENT_SMS_TEMPLATE_CODE, "");
        if (templateCode == null || templateCode.isBlank() || !aliyunSmsSender.isConfigured()) {
            // 未配模板/通道：不占额、不假装已兜底，留痕等运营配置（台账仍 PENDING/SENT 可见）。
            log.warn("incident sms fallback skipped (template/channel not configured) device={} type={}",
                    incident.getDeviceId(), incident.getAlertType());
            return false;
        }
        List<String> phones = smsRecipientPhones(incident.getDeviceId(), incident.getAlertType());
        if (phones.isEmpty()) {
            log.warn("incident sms fallback skipped (no subscriber phone) device={} type={}",
                    incident.getDeviceId(), incident.getAlertType());
            return false;
        }
        if (incidentRepository.claimSms(incident.getId(), now,
                now.minus(Duration.ofMinutes(intervalMinutes)), maxPerIncident) == 0) {
            return false;
        }
        int sent = 0;
        for (String phone : phones) {
            SmsQuotaService.Reservation reservation = null;
            try {
                reservation = smsQuotaService.reserve(null);
                aliyunSmsSender.sendMessage(phone, templateCode.trim(), Map.of(
                        "device", incident.getDeviceId(),
                        "title", incident.getTitle() == null ? "" : incident.getTitle(),
                        "detail", truncate(incident.getDetail(), 40),
                        "time", TIME_FMT.format(incident.getFirstSeenAt())));
                smsQuotaService.onSendSucceeded(reservation);
                sent++;
            } catch (ResponseStatusException quota) {
                // 全局日配额打满：本轮停发（异常卡已由配额服务落），不继续烧尝试。
                log.warn("incident sms fallback stopped by quota device={}", incident.getDeviceId());
                break;
            } catch (Exception ex) {
                smsQuotaService.release(reservation);
                log.warn("incident sms fallback send failed device={} type={}",
                        incident.getDeviceId(), incident.getAlertType(), ex);
            }
        }
        if (sent == 0) {
            incidentRepository.releaseSmsClaim(incident.getId(), Instant.now());
            return false;
        }
        log.info("incident sms fallback sent={} device={} type={} round={}",
                sent, incident.getDeviceId(), incident.getAlertType(), incident.getSmsCount() + 1);
        return true;
    }

    /** 短信收件人：订阅该类型 + 有告警权限 + 柜机在范围内 + 有手机号，去重限量。 */
    private List<String> smsRecipientPhones(String deviceId, String alertType) {
        Set<String> phones = new LinkedHashSet<>();
        for (MerchantSubscribePref pref : subscribePrefRepository.findByAlertTypeAndEnabledTrue(alertType)) {
            if (phones.size() >= SMS_MAX_RECIPIENTS) {
                break;
            }
            Long userId = pref.getUserId();
            if (userId == null
                    || !permissionService.hasPermission(userId, "merchant:alerts:view")
                    || !userCanAccessDevice(userId, deviceId)) {
                continue;
            }
            UserInfo user = userInfoRepository.findById(userId).orElse(null);
            String phone = user == null ? null : user.getPhoneNumber();
            if (phone != null && !phone.isBlank()) {
                phones.add(phone.trim());
            }
        }
        return new ArrayList<>(phones);
    }

    // ---- 台账与边沿标记 ----

    private MerchantIncidentAlert ensureActiveIncident(String deviceId, String type,
                                                       String title, String detail) {
        try {
            incidentRepository.insertActiveIgnore(deviceId, type, title, detail, Instant.now());
            return incidentRepository.selectActive(deviceId, type);
        } catch (Exception ex) {
            log.warn("incident ledger unavailable, dispatch without ledger device={} type={}",
                    deviceId, type, ex);
            return null;
        }
    }

    private int dispatchWithoutLedger(String deviceId, String type, String title, String body) {
        if (flapGuardPresent(type, deviceId)) {
            return 0;
        }
        dispatchOpsAlert(type, title, deviceId, body);
        PushResult push = pushToSubscribedMerchants(deviceId, type, title, body);
        if (push.sent() > 0) {
            markEdgeAfterDelivered(type, deviceId);
            setFlapGuard(type, deviceId);
        }
        return push.sent();
    }

    /** 边沿标记只在商户腿送达后落（旧版发送前落是丢告警根因）。 */
    private void markEdgeAfterDelivered(String type, String deviceId) {
        try {
            redissonClient.getBucket(incidentAlertKey(type, deviceId), StringCodec.INSTANCE)
                    .set("1", INCIDENT_ALERT_TTL);
        } catch (Exception ex) {
            log.warn("mark incident edge failed type={} device={}", type, deviceId, ex);
        }
    }

    private boolean flapGuardPresent(String type, String deviceId) {
        try {
            return redissonClient.getBucket(flapGuardKey(type, deviceId), StringCodec.INSTANCE)
                    .get() != null;
        } catch (Exception ex) {
            log.warn("read flap guard failed type={} device={}", type, deviceId, ex);
            return false;
        }
    }

    private void setFlapGuard(String type, String deviceId) {
        int cooldownMinutes = Math.max(1, systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_NOTIFY_COOLDOWN_MINUTES, 30));
        try {
            redissonClient.getBucket(flapGuardKey(type, deviceId), StringCodec.INSTANCE)
                    .set("1", Duration.ofMinutes(cooldownMinutes));
        } catch (Exception ex) {
            log.warn("set flap guard failed type={} device={}", type, deviceId, ex);
        }
    }

    private void clearFlapGuard(String deviceId, String alertType) {
        try {
            redissonClient.getBucket(flapGuardKey(alertType, deviceId), StringCodec.INSTANCE).delete();
        } catch (Exception e) {
            log.warn("clear incident flap guard failed device={} type={}: {}",
                    deviceId, alertType, e.getMessage());
        }
    }

    private static String incidentAlertKey(String alertType, String deviceId) {
        return COOLDOWN_KEY_PREFIX + alertType + ":" + deviceId;
    }

    private static String flapGuardKey(String alertType, String deviceId) {
        return FLAP_GUARD_KEY_PREFIX + alertType + ":" + deviceId;
    }

    private boolean dispatchOpsAlert(String type, String title, String deviceId, String detail) {
        try {
            return opsAlertDispatcher.trySend(
                    type,
                    "[" + title + "] " + deviceId,
                    detail,
                    Map.of("deviceId", deviceId, "alertType", type));
        } catch (Exception ex) {
            log.warn("ops incident alert failed type={} device={}", type, deviceId, ex);
            return false;
        }
    }

    private record PushResult(int sent, int eligible) {}

    private PushResult pushToSubscribedMerchants(String deviceId, String alertType,
                                                 String title, String detail) {
        List<MerchantSubscribePref> prefs = subscribePrefRepository.findByAlertTypeAndEnabledTrue(alertType);
        if (prefs.isEmpty()) {
            return new PushResult(0, 0);
        }
        String summary = title + " " + deviceId + " " + truncate(detail, 40);
        String digest = sha256("INCIDENT:" + alertType + ":" + deviceId);
        int cooldownMinutes = Math.max(1, systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_NOTIFY_COOLDOWN_MINUTES, 30));
        Instant since = Instant.now().minusSeconds(cooldownMinutes * 60L);
        String templateId = weChatMiniAppProperties.subscribeTemplateId();
        int sent = 0;
        int eligible = 0;
        for (MerchantSubscribePref pref : prefs) {
            Long userId = pref.getUserId();
            if (userId == null) {
                continue;
            }
            try {
                if (!permissionService.hasPermission(userId, "merchant:alerts:view")) {
                    continue;
                }
                if (!userCanAccessDevice(userId, deviceId)) {
                    continue;
                }
                UserInfo user = userInfoRepository.findById(userId).orElse(null);
                if (user == null || user.getWxMerchantOpenId() == null
                        || user.getWxMerchantOpenId().isBlank()) {
                    continue;
                }
                eligible++;
                if (notifyLogRepository.findFirstByUserIdAndDigestAndSentAtAfter(
                        userId, digest, since).isPresent()) {
                    // 冷却内已送达过同柜同类型（抖动再发）：计为已触达，短信兜底仍按未确认走。
                    sent++;
                    continue;
                }
                boolean ok = weChatMiniAppClient.sendSubscribeMessage(
                        user.getWxMerchantOpenId(),
                        templateId != null ? templateId : "mock-template",
                        weChatMiniAppProperties.resolveNotifyPage(),
                        Map.of(
                                "thing2", summary,
                                "thing11", title,
                                "time5", TIME_FMT.format(Instant.now())
                        ),
                        MiniAppTarget.MERCHANT);
                if (ok) {
                    MerchantNotifyLog row = new MerchantNotifyLog();
                    row.setUserId(userId);
                    row.setDigest(digest);
                    row.setPayload(summary);
                    row.setSentAt(Instant.now());
                    notifyLogRepository.save(row);
                    sent++;
                }
            } catch (Exception ex) {
                log.warn("incident merchant push failed user={} device={} type={}",
                        userId, deviceId, alertType, ex);
            }
        }
        if (sent > 0) {
            log.info("incident merchant notify sent={} type={} device={}", sent, alertType, deviceId);
        }
        return new PushResult(sent, eligible);
    }

    private boolean userCanAccessDevice(Long userId, String deviceId) {
        try {
            Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                    userId, MerchantFeaturePacks.FIELD);
            if (allowed == null) {
                return true;
            }
            return allowed.contains(deviceId);
        } catch (Exception ex) {
            log.debug("device scope check failed user={} device={}", userId, deviceId, ex);
            return false;
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String t = text.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return input;
        }
    }
}
