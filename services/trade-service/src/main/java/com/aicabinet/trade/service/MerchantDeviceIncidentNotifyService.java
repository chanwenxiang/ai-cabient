package com.aicabinet.trade.service;

import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.MerchantNotifyLog;
import com.aicabinet.trade.domain.MerchantSubscribePref;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MerchantNotifyLogMapper;
import com.aicabinet.trade.mapper.MerchantSubscribePrefMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.aicabinet.trade.wechat.MiniAppTarget;

/**
 * 柜机意外事件即时通知：离线 / 停售。
 * <p>设备级 Redis「已告警」标记做<b>边沿触发</b>：同一柜机同一事件只在事件发生时告警一次，
 * 持续离线/停售期间巡检每轮重复上报都静默跳过；待设备<b>恢复上线 / 解除停售</b>时由
 * {@link #clearIncidentAlert} 清除标记，下次再发生才重新计时。商户侧按订阅偏好 + 柜机权限
 * 推送微信订阅消息；运营侧走钉钉/企微 Webhook。</p>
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
    /**
     * 短周期抖动防抖标记前缀：与边沿标记分离。设备恢复时只清边沿标记，本标记保留到 TTL 到期，
     * 避免「离线→恢复→再离线」短时间抖动重复告警；持续离线/停售仍由边沿标记保证只报一次。
     */
    private static final String FLAP_GUARD_KEY_PREFIX = "aicabinet:notify:incident-flap-guard:";
    /**
     * 「已告警」标记的安全兜底 TTL。正常由恢复上线 / 解锁即时清除（边沿触发，只报一次）；
     * 此项<b>刻意取足够长</b>而非旧的 30 分钟冷却——否则柜机持续离线超过冷却窗口就会被每 30 分钟刷屏。
     * 仅当恢复信号缺失（设备被移除、长期不回报）时兜底防止 Redis key 永久残留。
     */
    private static final Duration INCIDENT_ALERT_TTL = Duration.ofDays(30);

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

    public MerchantDeviceIncidentNotifyService(MerchantSubscribePrefMapper subscribePrefRepository,
                                               MerchantNotifyLogMapper notifyLogRepository,
                                               UserInfoMapper userInfoRepository,
                                               MerchantFeaturePackService merchantFeaturePackService,
                                               PermissionService permissionService,
                                               WeChatMiniAppClient weChatMiniAppClient,
                                               WeChatMiniAppProperties weChatMiniAppProperties,
                                               OpsAlertDispatcher opsAlertDispatcher,
                                               SystemConfigService systemConfigService,
                                               RedissonClient redissonClient) {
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
    }

    /** 柜机离线即时通知（失败只打日志，不抛）。 */
    public int notifyDeviceOffline(String deviceId, String detail) {
        return notifyIncident(deviceId, ALERT_DEVICE_OFFLINE, "柜机离线", detail);
    }

    /** 柜机停售（营业锁机）即时通知（失败只打日志，不抛）。 */
    public int notifySalesLocked(String deviceId, String reason) {
        String detail = reason == null || reason.isBlank() ? "营业锁机停售" : reason.trim();
        return notifyIncident(deviceId, ALERT_SALES_LOCKED, "柜机停售", detail);
    }

    /**
     * @return 成功推送的商户用户数（不含运营 Webhook）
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
        try {
            if (!tryAcquireIncidentAlert(type, id)) {
                log.info("incident notify skipped (already alerted for this incident) type={} device={}", type, id);
                return 0;
            }
            String body = (detail == null || detail.isBlank()) ? title : detail.trim();
            dispatchOpsAlert(type, title, id, body);
            return pushToSubscribedMerchants(id, type, title, body);
        } catch (Exception ex) {
            log.warn("incident notify failed type={} device={}", type, id, ex);
            return 0;
        }
    }

    /**
     * 边沿触发闸门：抢到「本次事件已告警」标记才放行告警，标记存在即说明本次离线/停售已报过、静默跳过。
     * 标记由设备恢复上线 / 解除停售时 {@link #clearIncidentAlert} 清除（正常路径），并以
     * {@link #INCIDENT_ALERT_TTL} 兜底防止恢复信号缺失时 key 永久残留。
     */
    private boolean tryAcquireIncidentAlert(String alertType, String deviceId) {
        RBucket<String> bucket = redissonClient.getBucket(incidentAlertKey(alertType, deviceId), StringCodec.INSTANCE);
        if (!Boolean.TRUE.equals(bucket.setIfAbsent("1", INCIDENT_ALERT_TTL))) {
            return false;
        }
        // 抖动防抖：冷却窗口内同类事件刚告警过则本次静默（但边沿标记已落，持续离线不会在冷却到期后补报）。
        int cooldownMinutes = Math.max(1, systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_NOTIFY_COOLDOWN_MINUTES, 30));
        RBucket<String> flapGuard = redissonClient.getBucket(
                flapGuardKey(alertType, deviceId), StringCodec.INSTANCE);
        return Boolean.TRUE.equals(flapGuard.setIfAbsent("1", Duration.ofMinutes(cooldownMinutes)));
    }

    /**
     * 清除某柜机某事件的「已告警」标记，使下一次同类事件重新计一次告警（恢复静默，不发恢复通知）。
     * <p>调用方在设备恢复上线 / 解除停售的确切时机调用；失败只记日志、不影响主流程。</p>
     */
    public void clearIncidentAlert(String deviceId, String alertType) {
        if (deviceId == null || deviceId.isBlank() || alertType == null || alertType.isBlank()) {
            return;
        }
        try {
            redissonClient.getBucket(incidentAlertKey(alertType, deviceId.trim()), StringCodec.INSTANCE).delete();
        } catch (Exception ex) {
            log.warn("clear incident alert marker failed type={} device={}", alertType, deviceId, ex);
        }
    }

    /**
     * 清除某柜机全部事件类型的边沿标记与抖动防抖标记：设备换绑/退役/移除属于归属/生命周期变更，
     * 不应让原事件的 30 分钟防抖窗口压掉新归属下的首次告警；边沿标记也需清除，避免恢复信号缺失时
     * 30 天 TTL 内静默。
     */
    public void clearAllIncidentAlerts(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        for (String type : INCIDENT_TYPES) {
            clearIncidentAlert(deviceId, type);
            clearFlapGuard(deviceId, type);
        }
    }

    private void clearFlapGuard(String deviceId, String alertType) {
        try {
            redissonClient.getBucket(flapGuardKey(alertType, deviceId), StringCodec.INSTANCE).delete();
        } catch (Exception e) {
            log.warn("clear incident flap guard failed device={} type={}: {}", deviceId, alertType, e.getMessage());
        }
    }

    private static String incidentAlertKey(String alertType, String deviceId) {
        return COOLDOWN_KEY_PREFIX + alertType + ":" + deviceId;
    }

    private static String flapGuardKey(String alertType, String deviceId) {
        return FLAP_GUARD_KEY_PREFIX + alertType + ":" + deviceId;
    }

    private void dispatchOpsAlert(String type, String title, String deviceId, String detail) {
        opsAlertDispatcher.send(
                type,
                "[" + title + "] " + deviceId,
                detail,
                Map.of("deviceId", deviceId, "alertType", type));
    }

    private int pushToSubscribedMerchants(String deviceId, String alertType, String title, String detail) {
        List<MerchantSubscribePref> prefs = subscribePrefRepository.findByAlertTypeAndEnabledTrue(alertType);
        if (prefs.isEmpty()) {
            return 0;
        }
        String summary = title + " " + deviceId + " " + truncate(detail, 40);
        String digest = sha256("INCIDENT:" + alertType + ":" + deviceId);
        int cooldownMinutes = Math.max(1, systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_NOTIFY_COOLDOWN_MINUTES, 30));
        Instant since = Instant.now().minusSeconds(cooldownMinutes * 60L);
        String templateId = weChatMiniAppProperties.subscribeTemplateId();
        int sent = 0;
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
                if (user == null || user.getWxMerchantOpenId() == null || user.getWxMerchantOpenId().isBlank()) {
                    continue;
                }
                if (notifyLogRepository.findFirstByUserIdAndDigestAndSentAtAfter(userId, digest, since).isPresent()) {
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
        return sent;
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
