package com.aicabinet.trade.service;

import com.aicabinet.trade.config.RateLimitProperties;
import com.aicabinet.trade.support.ApiMessages;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;

/**
 * 按用户 + 动作的小时窗口限流（Redisson 计数），用于领券、待支付收款、建会话、开门等写接口。
 * 开门额外按设备维度计数，防单用户多柜机刷门。
 */
@Service
public class ApiRateLimitService {

    private static final Logger log = LoggerFactory.getLogger(ApiRateLimitService.class);
    private static final Duration WINDOW = Duration.ofHours(1);
    /** 匿名公开页的滑动窗口（按分钟），与登录态小时窗口区分（L04）。 */
    private static final Duration IP_WINDOW = Duration.ofMinutes(1);
    private static final String KEY_PREFIX = "aicabinet:rate:";

    public static final String ACTION_COUPON_CLAIM = "coupon_claim";
    public static final String ACTION_ORDER_PAY = "order_pay";
    public static final String ACTION_SESSION_CREATE = "session_create";
    /** 会话幂等回放（R2-D7）：与 session_create 分开计数，正常超时重试不吃创建配额。 */
    public static final String ACTION_SESSION_REPLAY = "session_replay";
    public static final String ACTION_OPEN_DOOR = "open_door";
    public static final String ACTION_OPEN_DOOR_DEVICE = "open_door_device";
    public static final String ACTION_OPEN_LANDING = "open_landing";
    public static final String ACTION_FAULT_REPORT = "fault_report";
    /** 安全路2：导出/搜索/附近柜/验证码/退款/争议/反馈/上传统一限流动作。 */
    public static final String ACTION_EXPORT = "export";
    public static final String ACTION_SEARCH = "search";
    public static final String ACTION_NEARBY = "nearby";
    public static final String ACTION_CAPTCHA = "captcha";
    public static final String ACTION_REFUND_APPLY = "refund_apply";
    public static final String ACTION_DISPUTE_FILE = "dispute_file";
    public static final String ACTION_FEEDBACK = "feedback";
    public static final String ACTION_UPLOAD = "upload";

    // 上限取「正常运营/消费者用不满、脚本刷得动」的量级；与既有动作同走 enabled 总开关。
    static final int MAX_EXPORTS_PER_HOUR = 30;
    static final int MAX_SEARCHES_PER_HOUR = 1200;
    static final int MAX_NEARBY_PER_HOUR = 300;
    /** 验证码匿名端点按 IP 分钟窗：共享出口（办公 NAT）多人刷新也不误拦，刷图/刷 Redis 被截断。 */
    static final int MAX_CAPTCHA_PER_MINUTE_PER_IP = 60;
    static final int MAX_REFUND_APPLIES_PER_HOUR = 10;
    static final int MAX_DISPUTE_FILES_PER_HOUR = 10;
    static final int MAX_FEEDBACK_PER_HOUR = 20;
    static final int MAX_UPLOADS_PER_HOUR = 60;
    /** 开门落地页 IP 分钟窗上限，与 CabinetOpenLandingController 现行直调口径一致。 */
    static final int MAX_OPEN_LANDING_PER_MINUTE_PER_IP = 20;
    static final String TOO_MANY_REQUESTS = "请求过于频繁，请稍后再试";

    private final RedissonClient redisson;
    private final RateLimitProperties properties;

    public ApiRateLimitService(RedissonClient redisson, RateLimitProperties properties) {
        this.redisson = redisson;
        this.properties = properties;
    }

    public void assertCouponClaimAllowed(Long userId) {
        assertAllowed(ACTION_COUPON_CLAIM, String.valueOf(userId), userId, properties.maxCouponClaimsPerHour(),
                ApiMessages.TOO_MANY_COUPON_CLAIMS);
    }

    public void assertOrderPayAllowed(Long userId) {
        assertAllowed(ACTION_ORDER_PAY, String.valueOf(userId), userId, properties.maxOrderPaysPerHour(),
                ApiMessages.TOO_MANY_ORDER_PAYS);
    }

    public void assertSessionCreateAllowed(Long userId) {
        assertAllowed(ACTION_SESSION_CREATE, String.valueOf(userId), userId, properties.maxSessionCreatesPerHour(),
                ApiMessages.TOO_MANY_SESSION_CREATES);
    }

    /**
     * 幂等回放限流（R2-D7）：回放命中后直接返回既有会话、完全不进创建分支，原先没有任何限流 ——
     * 持有效 token 可对活跃幂等键无限刷（每次 1~2 次点查）。
     *
     * <p>刻意用**独立计数器**（不与 {@code session_create} 共用配额）：回放的主要来源是
     * 客户端超时重试，属于正常行为，不该消耗「新建会话」额度；但总次数仍受同一小时上限约束。
     */
    public void assertSessionReplayAllowed(Long userId) {
        assertAllowed(ACTION_SESSION_REPLAY, String.valueOf(userId), userId,
                properties.maxSessionCreatesPerHour(), ApiMessages.TOO_MANY_SESSION_CREATES);
    }

    /**
     * 开门限流：先用户维度，再设备维度（deviceId 为空时仅用户维度）。
     */
    public void assertOpenDoorAllowed(Long userId, String deviceId) {
        assertAllowed(ACTION_OPEN_DOOR, String.valueOf(userId), userId, properties.maxOpenDoorsPerHour(),
                ApiMessages.TOO_MANY_OPENS);
        if (StringUtils.hasText(deviceId)) {
            assertAllowed(ACTION_OPEN_DOOR_DEVICE, deviceId.trim(), userId,
                    properties.maxOpenDoorsPerDevicePerHour(), ApiMessages.TOO_MANY_OPENS);
        }
    }

    /**
     * 报修限流：按用户小时窗口计数，防脚本刷工单与运营告警。
     * 刻意不按柜机维度共用计数器——同一台真坏的柜机应有多个消费者各能报一次。
     */
    public void assertFaultReportAllowed(Long userId) {
        assertAllowed(ACTION_FAULT_REPORT, String.valueOf(userId), userId, properties.maxFaultReportsPerHour(),
                ApiMessages.TOO_MANY_FAULT_REPORTS);
    }

    /** 导出限流：按操作人小时窗（运营/商户共用计数口径），防拖库式批量导出。 */
    public void assertExportAllowed(Long userId) {
        assertAllowed(ACTION_EXPORT, String.valueOf(userId), userId, MAX_EXPORTS_PER_HOUR, TOO_MANY_REQUESTS);
    }

    /** 检索面限流：运营列表关键词搜索/翻页枚举，按操作人小时窗。 */
    public void assertSearchAllowed(Long userId) {
        assertAllowed(ACTION_SEARCH, String.valueOf(userId), userId, MAX_SEARCHES_PER_HOUR, TOO_MANY_REQUESTS);
    }

    /** 附近柜限流：按登录用户小时窗，防经纬度扫点枚举全平台柜机。 */
    public void assertNearbyAllowed(Long userId) {
        assertAllowed(ACTION_NEARBY, String.valueOf(userId), userId, MAX_NEARBY_PER_HOUR, TOO_MANY_REQUESTS);
    }

    /** 图形验证码匿名限流：按来源 IP 分钟窗，须在渲染图片/写 Redis 之前调用。 */
    public void assertCaptchaAllowed(String clientIp) {
        assertIpAllowed(ACTION_CAPTCHA, clientIp, MAX_CAPTCHA_PER_MINUTE_PER_IP, TOO_MANY_REQUESTS);
    }

    public void assertRefundApplyAllowed(Long userId) {
        assertAllowed(ACTION_REFUND_APPLY, String.valueOf(userId), userId,
                MAX_REFUND_APPLIES_PER_HOUR, TOO_MANY_REQUESTS);
    }

    public void assertDisputeFileAllowed(Long userId) {
        assertAllowed(ACTION_DISPUTE_FILE, String.valueOf(userId), userId,
                MAX_DISPUTE_FILES_PER_HOUR, TOO_MANY_REQUESTS);
    }

    public void assertFeedbackAllowed(Long userId) {
        assertAllowed(ACTION_FEEDBACK, String.valueOf(userId), userId, MAX_FEEDBACK_PER_HOUR, TOO_MANY_REQUESTS);
    }

    public void assertUploadAllowed(Long userId) {
        assertAllowed(ACTION_UPLOAD, String.valueOf(userId), userId, MAX_UPLOADS_PER_HOUR, TOO_MANY_REQUESTS);
    }

    /**
     * 高危4：{@code @RateLimited(ip=false)} 的 action 登记表（用户小时窗）。
     * 全部 {@code ACTION_*} 必须在此或 {@link #assertIpActionAllowed} 登记；
     * 未知/空 action、以及 IP 型动作误走用户维度，一律告警并拒绝（fail-closed），
     * 禁止静默不限流。登记校验不受 enabled 总开关影响：标注写错须在测试环境暴露。
     * {@code open_door}/{@code open_door_device} 含设备维度、无法通用分发，
     * 标注用户型时同样拒绝，须直调 {@link #assertOpenDoorAllowed}。
     */
    public void assertUserActionAllowed(String action, Long userId) {
        if (action == null || action.isBlank()) {
            throw unknownAction(action, "user");
        }
        switch (action) {
            case ACTION_COUPON_CLAIM -> assertCouponClaimAllowed(userId);
            case ACTION_ORDER_PAY -> assertOrderPayAllowed(userId);
            case ACTION_SESSION_CREATE -> assertSessionCreateAllowed(userId);
            case ACTION_SESSION_REPLAY -> assertSessionReplayAllowed(userId);
            case ACTION_FAULT_REPORT -> assertFaultReportAllowed(userId);
            case ACTION_EXPORT -> assertExportAllowed(userId);
            case ACTION_SEARCH -> assertSearchAllowed(userId);
            case ACTION_NEARBY -> assertNearbyAllowed(userId);
            case ACTION_REFUND_APPLY -> assertRefundApplyAllowed(userId);
            case ACTION_DISPUTE_FILE -> assertDisputeFileAllowed(userId);
            case ACTION_FEEDBACK -> assertFeedbackAllowed(userId);
            case ACTION_UPLOAD -> assertUploadAllowed(userId);
            case ACTION_CAPTCHA, ACTION_OPEN_LANDING, ACTION_OPEN_DOOR, ACTION_OPEN_DOOR_DEVICE -> {
                log.warn("rate limit fail-closed: action={} not allowed in user mode", action);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "限流动作配置错误，拒绝访问");
            }
            default -> throw unknownAction(action, "user");
        }
    }

    /**
     * 高危4：{@code @RateLimited(ip=true)} 的 action 登记表（IP 分钟窗），全覆盖。
     * captcha/open_landing 用其既有 IP 上限；其余用户型动作按 IP 标注时，
     * 以其用户小时上限的数值作每分钟 IP 上限——共享出口（NAT）下不误拦正常用户，
     * 脚本刷量仍被截断。未知/空 action、IP 缺失一律告警并拒绝（fail-closed）。
     * IP 键与用户键同前缀：IP 含 '.'/':'、userId 为纯数字，不会串键。
     */
    public void assertIpActionAllowed(String action, String clientIp) {
        if (action == null || action.isBlank()) {
            throw unknownAction(action, "ip");
        }
        int limitPerMinute = switch (action) {
            case ACTION_CAPTCHA -> MAX_CAPTCHA_PER_MINUTE_PER_IP;
            case ACTION_OPEN_LANDING -> MAX_OPEN_LANDING_PER_MINUTE_PER_IP;
            case ACTION_COUPON_CLAIM -> properties.maxCouponClaimsPerHour();
            case ACTION_ORDER_PAY -> properties.maxOrderPaysPerHour();
            case ACTION_SESSION_CREATE, ACTION_SESSION_REPLAY -> properties.maxSessionCreatesPerHour();
            case ACTION_OPEN_DOOR -> properties.maxOpenDoorsPerHour();
            case ACTION_OPEN_DOOR_DEVICE -> properties.maxOpenDoorsPerDevicePerHour();
            case ACTION_FAULT_REPORT -> properties.maxFaultReportsPerHour();
            case ACTION_EXPORT -> MAX_EXPORTS_PER_HOUR;
            case ACTION_SEARCH -> MAX_SEARCHES_PER_HOUR;
            case ACTION_NEARBY -> MAX_NEARBY_PER_HOUR;
            case ACTION_REFUND_APPLY -> MAX_REFUND_APPLIES_PER_HOUR;
            case ACTION_DISPUTE_FILE -> MAX_DISPUTE_FILES_PER_HOUR;
            case ACTION_FEEDBACK -> MAX_FEEDBACK_PER_HOUR;
            case ACTION_UPLOAD -> MAX_UPLOADS_PER_HOUR;
            default -> throw unknownAction(action, "ip");
        };
        if (clientIp == null || clientIp.isBlank()) {
            log.warn("rate limit fail-closed: missing client ip action={}", action);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "限流上下文缺失，拒绝访问");
        }
        assertIpAllowed(action, clientIp, limitPerMinute, TOO_MANY_REQUESTS);
    }

    private static ResponseStatusException unknownAction(String action, String mode) {
        log.warn("rate limit fail-closed: unknown action={} mode={}", action, mode);
        return new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                "限流动作未登记，拒绝访问");
    }

    /**
     * L04：公开匿名页按来源 IP 限流（无登录态、独立分钟窗口）。
     * 超限抛 429；limitPerMinute<=0 / 限流总开关关闭 / IP 缺失时放行。
     */
    public void assertIpAllowed(String action, String clientIp, int limitPerMinute, String message) {
        if (!properties.enabled() || limitPerMinute <= 0
                || clientIp == null || clientIp.isBlank()) {
            return;
        }
        String ip = clientIp.trim();
        String key = KEY_PREFIX + action + ":" + ip;
        RAtomicLong counter = redisson.getAtomicLong(key);
        long count = counter.get();
        if (count >= limitPerMinute) {
            log.warn("rate limit hit action={} ip={} count={} max={}", action, ip, count, limitPerMinute);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
        }
        long next = counter.incrementAndGet();
        // 首次写入与 expire 之间崩溃会留下无 TTL 的永久计数键（O4）：发现无 TTL 时补挂，固定窗口口径不变
        if (next == 1 || counter.remainTimeToLive() < 0) {
            counter.expire(IP_WINDOW);
        }
        if (next > limitPerMinute) {
            // 并发下可能越过阈值：回退一次并拒绝
            counter.decrementAndGet();
            log.warn("rate limit race reject action={} ip={} next={} max={}", action, ip, next, limitPerMinute);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
        }
    }

    void assertAllowed(String action, String subjectKey, Long userId, int maxPerHour, String message) {
        if (!properties.enabled() || userId == null || userId <= 0 || maxPerHour <= 0
                || !StringUtils.hasText(subjectKey)) {
            return;
        }
        String key = KEY_PREFIX + action + ":" + subjectKey;
        RAtomicLong counter = redisson.getAtomicLong(key);
        long count = counter.get();
        if (count >= maxPerHour) {
            log.warn("rate limit hit action={} subject={} userId={} count={} max={}",
                    action, subjectKey, userId, count, maxPerHour);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
        }
        long next = counter.incrementAndGet();
        if (next == 1 || counter.remainTimeToLive() < 0) {
            counter.expire(WINDOW);
        }
        if (next > maxPerHour) {
            // 并发下可能越过阈值：回退一次并拒绝
            counter.decrementAndGet();
            log.warn("rate limit race reject action={} subject={} userId={} next={} max={}",
                    action, subjectKey, userId, next, maxPerHour);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
        }
    }
}
