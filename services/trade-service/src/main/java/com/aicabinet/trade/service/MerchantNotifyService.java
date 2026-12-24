package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantNotifyPrefDto;
import com.aicabinet.common.dto.MerchantSubscribeRequest;
import com.aicabinet.common.dto.MerchantWorkbenchDto;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.MerchantNotifyLog;
import com.aicabinet.trade.domain.MerchantSubscribePref;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MerchantNotifyLogMapper;
import com.aicabinet.trade.mapper.MerchantSubscribePrefMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;
import com.aicabinet.trade.wechat.MiniAppTarget;

@Service
public class MerchantNotifyService {
    private static final String DEVICE_OFFLINE = "DEVICE_OFFLINE";
    private static final String SALES_LOCKED = "SALES_LOCKED";
    private static final String REPLENISHMENT = "REPLENISHMENT";
    private static final String EXCEPTION = "EXCEPTION";
    private static final String LOW_STOCK = "LOW_STOCK";
    private static final String DISPUTE = "DISPUTE";
    private static final String EXPIRY = "EXPIRY";
    private static final String SLOW_MOVER = "SLOW_MOVER";


    private static final Logger log = LoggerFactory.getLogger(MerchantNotifyService.class);
    private static final Set<String> ALLOWED_ALERT_TYPES = Set.of(
            DISPUTE, DEVICE_OFFLINE, SALES_LOCKED, LOW_STOCK, EXPIRY, REPLENISHMENT, EXCEPTION,
            SLOW_MOVER);
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"));

    private final MerchantPortalGuard merchantPortalGuard;
    private final PermissionService permissionService;
    private final MerchantPortalService merchantPortalService;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final OpsExceptionService opsExceptionService;
    private final UserInfoMapper userInfoRepository;
    private final MerchantSubscribePrefMapper subscribePrefRepository;
    private final MerchantNotifyLogMapper notifyLogRepository;
    private final WeChatMiniAppClient weChatMiniAppClient;
    private final WeChatMiniAppProperties weChatMiniAppProperties;
    private final NotifyChannelSwitchService channelSwitch;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final MerchantNotifyService self;

    public MerchantNotifyService(MerchantPortalGuard merchantPortalGuard,
                                 PermissionService permissionService,
                                 @Lazy MerchantPortalService merchantPortalService,
                                 MerchantFeaturePackService merchantFeaturePackService,
                                 OpsExceptionService opsExceptionService,
                                 UserInfoMapper userInfoRepository,
                                 MerchantSubscribePrefMapper subscribePrefRepository,
                                 MerchantNotifyLogMapper notifyLogRepository,
                                 WeChatMiniAppClient weChatMiniAppClient,
                                 WeChatMiniAppProperties weChatMiniAppProperties,
                                 NotifyChannelSwitchService channelSwitch,
                                 DistributedLockService distributedLockService, @Lazy MerchantNotifyService self) {
        this.merchantPortalGuard = merchantPortalGuard;
        this.permissionService = permissionService;
        this.merchantPortalService = merchantPortalService;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.opsExceptionService = opsExceptionService;
        this.userInfoRepository = userInfoRepository;
        this.subscribePrefRepository = subscribePrefRepository;
        this.notifyLogRepository = notifyLogRepository;
        this.weChatMiniAppClient = weChatMiniAppClient;
        this.weChatMiniAppProperties = weChatMiniAppProperties;
        this.channelSwitch = channelSwitch;
        this.distributedLockService = distributedLockService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public MerchantNotifyPrefDto getPrefs(Long userId) {
        merchantPortalGuard.requireAccess(userId);
        UserInfo user = requireUser(userId);
        List<String> enabled = subscribePrefRepository.findByIdUserIdAndEnabledTrue(userId).stream()
                .map(p -> p.getId().getAlertType())
                .sorted()
                .toList();
        return new MerchantNotifyPrefDto(user.getWxMerchantOpenId() != null && !user.getWxMerchantOpenId().isBlank(), enabled);
    }

    /**
     * 2026-12-09：商户端小程序解绑。
     * 🔴 MyBatis-Plus updateById 跳 null——清 openId/appId 必须走 wrapper 显式 set(null)
     * （check:mybatis-null-clear 口径，同 AccountService 匿名化）。
     * 订阅偏好一并删除（解绑后不应再被 notifyIncident 选中）；notify_log 保留审计。
     */
    @Transactional
    public MerchantNotifyPrefDto unbindWxOpenId(Long userId) {
        merchantPortalGuard.requireAccess(userId);
        userInfoRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<UserInfo>lambdaUpdate()
                .eq(UserInfo::getUserId, userId)
                .set(UserInfo::getWxMerchantOpenId, null)
                .set(UserInfo::getWxMerchantAppId, null));
        subscribePrefRepository.delete(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantSubscribePref>lambdaQuery()
                        .eq(MerchantSubscribePref::getUserId, userId));
        return new MerchantNotifyPrefDto(false, java.util.List.of());
    }

    /** 2026-12-09：服务号通知解绑——清公众号 openId/appId/boundAt，站内订阅偏好不动。 */
    @Transactional
    public void unbindOfficialAccount(Long userId) {
        merchantPortalGuard.requireAccess(userId);
        userInfoRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<UserInfo>lambdaUpdate()
                .eq(UserInfo::getUserId, userId)
                .set(UserInfo::getWxOfficialOpenId, null)
                .set(UserInfo::getWxOfficialAppId, null)
                .set(UserInfo::getWxOfficialBoundAt, null));
    }

    /** code2Session 在事务外；落库走短事务。 */
    public MerchantNotifyPrefDto bindWxOpenId(Long userId, String wxCode) {
        merchantPortalGuard.requireAccess(userId);
        return runWithUserAccountLock(userId, () -> {
            var session = weChatMiniAppClient.code2Session(wxCode, MiniAppTarget.MERCHANT);
            self.persistWxOpenId(userId, session.openId());
            return self.getPrefs(userId);
        });
    }

    @Transactional
    public void persistWxOpenId(Long userId, String openId) {
        UserInfo user = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "用户不存在"));
        user.setWxMerchantOpenId(openId);
        user.setWxMerchantAppId(weChatMiniAppProperties.resolveAppId(MiniAppTarget.MERCHANT));
        try {
            userInfoRepository.save(user);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // CB-100：wx_merchant_open_id 有 DB 唯一索引 uk_user_wx_merchant_open_id，同一 openid 绑第二个
            // 账号时整行 update 撞唯一键 ⇒ 裸 500（2026-12-09 12:04 生产日志实锤，堆栈落在本方法 save）。
            // 这里转成可自助诊断的业务错误；本方法 @Transactional，抛出去即回滚，不会写脏。
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "该微信已绑定到另一个商户账号，请先在原账号解绑后再绑定");
        }
    }

    @Transactional
    public MerchantNotifyPrefDto updateSubscribe(Long userId, MerchantSubscribeRequest request) {
        merchantPortalGuard.requireAccess(userId);
        permissionService.requirePermission(userId, "merchant:alerts:view");
        return runWithSubscribeLock(userId, () -> doUpdateSubscribe(userId, request));
    }

    private MerchantNotifyPrefDto doUpdateSubscribe(Long userId, MerchantSubscribeRequest request) {
        List<String> types = request.alertTypes() != null ? request.alertTypes() : List.of();
        // merchant_subscribe_pref 是 (user_id, alert_type) 联合主键、无单列自增主键，
        // MyBatis-Plus 的 BaseMapper.selectById/save/updateById 依赖 @TableId 单主键，
        // 一调即抛 BindingException「Invalid bound statement (not found)…selectById」。
        // 此处照 OpsUserMerchantMapper 范式：全用 insert / update(wrapper) / delete(wrapper)，
        // 不碰任何依赖主键的 CRUD（铁律：联合主键实体禁用 selectById/save/updateById）。
        List<String> wanted = types.stream()
                .filter(Objects::nonNull)
                .map(raw -> raw.trim().toUpperCase(Locale.ROOT))
                .filter(ALLOWED_ALERT_TYPES::contains)
                .distinct()
                .toList();
        // 该用户既有偏好统一关闭，再按本次勾选重建开启
        subscribePrefRepository.update(
                null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantSubscribePref>lambdaUpdate()
                        .eq(MerchantSubscribePref::getUserId, userId)
                        .set(MerchantSubscribePref::isEnabled, false));
        for (String type : wanted) {
            boolean exists = subscribePrefRepository.selectCount(
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantSubscribePref>lambdaQuery()
                            .eq(MerchantSubscribePref::getUserId, userId)
                            .eq(MerchantSubscribePref::getAlertType, type)) > 0;
            if (exists) {
                subscribePrefRepository.update(
                        null,
                        com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantSubscribePref>lambdaUpdate()
                                .eq(MerchantSubscribePref::getUserId, userId)
                                .eq(MerchantSubscribePref::getAlertType, type)
                                .set(MerchantSubscribePref::isEnabled, true)
                                .set(MerchantSubscribePref::getUpdatedAt, Instant.now()));
            } else {
                MerchantSubscribePref pref = new MerchantSubscribePref(userId, type);
                pref.setEnabled(true);
                pref.setUpdatedAt(Instant.now());
                subscribePrefRepository.insert(pref);
            }
        }
        return self.getPrefs(userId);
    }

    /** 无外层长事务：逐用户通知内部分离微信发送与短事务落库。 */
    public DispatchResult dispatchWorkbenchAlerts() {
        List<Long> userIds = subscribePrefRepository.findAll().stream()
                .filter(MerchantSubscribePref::isEnabled)
                .map(p -> p.getId().getUserId())
                .distinct()
                .toList();
        int sent = 0;
        int failed = 0;
        for (Long userId : userIds) {
            try {
                if (self.maybeNotifyUser(userId)) {
                    sent++;
                }
            } catch (Exception ex) {
                // 2026-12-15 审查 P3：逐用户失败必须计数回传，任务不能再记 SUCCESS
                failed++;
                log.warn("merchant notify failed user={}", userId, ex);
            }
        }
        return new DispatchResult(sent, failed);
    }

    /** 本轮推送结果：sent=已推送用户数；failed=推送失败用户数（下一轮会重试）。 */
    public record DispatchResult(int sent, int failed) {}

    /** 订阅消息发送在事务外；成功后再短事务写通知日志。 */
    public boolean maybeNotifyUser(Long userId) {
        return runWithNotifyUserLock(userId, () -> doMaybeNotifyUser(userId));
    }

    private boolean doMaybeNotifyUser(Long userId) {
        // M24：与 ExternalNotificationDispatcher 同一全局开关，wechat 关闭时不得绕过直发
        if (!channelSwitch.wechatEnabled()) {
            log.info("merchant notify skipped: notify.wechat-enabled=false userId={}", userId);
            return false;
        }
        UserInfo user = userInfoRepository.findById(userId).orElse(null);
        if (user == null || user.getWxMerchantOpenId() == null || user.getWxMerchantOpenId().isBlank()) {
            return false;
        }
        if (!permissionService.hasPermission(userId, "merchant:alerts:view")) {
            return false;
        }
        Set<String> enabledTypes = new HashSet<>(subscribePrefRepository.findByIdUserIdAndEnabledTrue(userId).stream()
                .map(p -> p.getId().getAlertType())
                .toList());
        if (enabledTypes.isEmpty()) {
            return false;
        }
        MerchantWorkbenchDto wb = merchantPortalService.getWorkbench(userId);
        long openExceptions = countOpenExceptions(userId);
        if (!shouldNotify(wb, enabledTypes, openExceptions)) {
            return false;
        }
        String summary = buildSummary(wb, enabledTypes, openExceptions);
        String digest = sha256(summary);
        Instant since = Instant.now().minusSeconds(4 * 3600L);
        if (notifyLogRepository.findFirstByUserIdAndDigestAndSentAtAfter(userId, digest, since).isPresent()) {
            return false;
        }
        String templateId = weChatMiniAppProperties.subscribeTemplateId();
        boolean sent = weChatMiniAppClient.sendSubscribeMessage(
                user.getWxMerchantOpenId(),
                templateId != null ? templateId : "mock-template",
                weChatMiniAppProperties.resolveNotifyPage(),
                Map.of(
                        "thing2", summary,
                        "thing11", "商户运营待办",
                        "time5", TIME_FMT.format(Instant.now())
                ),
                MiniAppTarget.MERCHANT);
        if (sent) {
            self.persistNotifyLog(userId, digest, summary);
            return true;
        }
        return false;
    }

    @Transactional
    public void persistNotifyLog(Long userId, String digest, String summary) {
        MerchantNotifyLog row = new MerchantNotifyLog();
        row.setUserId(userId);
        row.setDigest(digest);
        row.setPayload(summary);
        notifyLogRepository.save(row);
    }

    private long countOpenExceptions(Long userId) {
        try {
            Set<String> devices = merchantFeaturePackService.allowedDeviceIdsForPack(
                    userId, MerchantFeaturePacks.FIELD);
            if (devices != null && devices.isEmpty()) return 0;
            // null = platform-wide scope; page size 1 only needs total
            return opsExceptionService.listForDevices(devices, "OPEN", 0, 1).total();
        } catch (Exception ex) {
            log.debug("count open exceptions failed user={}", userId, ex);
            return 0;
        }
    }

    private static boolean shouldNotify(MerchantWorkbenchDto wb, Set<String> enabledTypes, long openExceptions) {
        if (enabledTypes.contains(DISPUTE) && wb.openDisputes() > 0) return true;
        if (enabledTypes.contains(DEVICE_OFFLINE) && wb.offlineDevices() > 0) return true;
        if (enabledTypes.contains(LOW_STOCK) && wb.lowStockItems() > 0) return true;
        if (enabledTypes.contains(EXPIRY) && wb.expiryAlerts() > 0) return true;
        if (enabledTypes.contains(REPLENISHMENT) && countActionType(wb, REPLENISHMENT) > 0) return true;
        // 滞销含效期风险腿：已订 EXPIRY 的商户默认也触达（新类型上线前存量订阅不落空）。
        if ((enabledTypes.contains(SLOW_MOVER) || enabledTypes.contains(EXPIRY))
                && countActionType(wb, SLOW_MOVER) > 0) return true;
        return enabledTypes.contains(EXCEPTION) && openExceptions > 0;
    }

    private static String buildSummary(MerchantWorkbenchDto wb, Set<String> enabledTypes, long openExceptions) {
        List<String> parts = new ArrayList<>();
        if (enabledTypes.contains(DISPUTE) && wb.openDisputes() > 0) {
            parts.add("争议" + wb.openDisputes());
        }
        if (enabledTypes.contains(DEVICE_OFFLINE) && wb.offlineDevices() > 0) {
            parts.add("离线" + wb.offlineDevices());
        }
        if (enabledTypes.contains(LOW_STOCK) && wb.lowStockItems() > 0) {
            parts.add("低库存" + wb.lowStockItems());
        }
        if (enabledTypes.contains(EXPIRY) && wb.expiryAlerts() > 0) {
            parts.add("效期" + wb.expiryAlerts());
        }
        long replenishment = countActionType(wb, REPLENISHMENT);
        if (enabledTypes.contains(REPLENISHMENT) && replenishment > 0) {
            parts.add("补货" + replenishment);
        }
        long slowMover = countActionType(wb, SLOW_MOVER);
        if ((enabledTypes.contains(SLOW_MOVER) || enabledTypes.contains(EXPIRY)) && slowMover > 0) {
            parts.add("滞销" + slowMover);
        }
        if (enabledTypes.contains(EXCEPTION) && openExceptions > 0) {
            parts.add("异常" + openExceptions);
        }
        return String.join(" ", parts);
    }

    private static long countActionType(MerchantWorkbenchDto wb, String type) {
        if (wb.actionItems() == null || wb.actionItems().isEmpty()) return 0;
        return wb.actionItems().stream()
                .filter(i -> type.equalsIgnoreCase(i.type()))
                .count();
    }

    private UserInfo requireUser(Long userId) {
        return userInfoRepository.findById(userId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "用户不存在"));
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

    static String merchantNotifyUserLockKey(long userId) {
        return "merchant:notify:user:" + userId;
    }

    static String merchantNotifySubscribeLockKey(long userId) {
        return "merchant:notify:subscribe:" + userId;
    }

    private <T> T runWithNotifyUserLock(long userId, Supplier<T> action) {
        return runWithLock(merchantNotifyUserLockKey(userId), "通知处理中，请稍后重试", action);
    }

    private <T> T runWithSubscribeLock(long userId, Supplier<T> action) {
        return runWithLock(merchantNotifySubscribeLockKey(userId), "订阅设置处理中，请稍后重试", action);
    }

    private <T> T runWithUserAccountLock(long userId, Supplier<T> action) {
        return runWithLock(AccountService.userAccountLockKey(userId), "账号处理中，请稍后重试", action);
    }

    private <T> T runWithLock(String lockKey, String busyMessage, Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, busyMessage);
        }
        try {
            return action.get();
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }
}
