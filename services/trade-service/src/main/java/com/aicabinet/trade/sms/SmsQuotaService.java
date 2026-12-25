package com.aicabinet.trade.sms;

import com.aicabinet.trade.service.OpsExceptionService;
import com.aicabinet.trade.service.SystemConfigService;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.ScheduleZones;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 短信全局日配额 + IP 维度限流（第五轮路A）。
 *
 * <p>单号限流（60s 冷却 + 每小时 5 次，{@link SmsCodeService}）不变；本服务补两层
 * 此前缺失的闸：① 全局日配额（防刷号池把短信预算/通道额度打爆）；② 来源 IP
 * 小时/日计数（防单 IP 轮换手机号刷码）。计数走 Redis（Redisson RAtomicLong，
 * 与既有限流同设施），业务日按 {@link ScheduleZones#ZONE} 切分。</p>
 *
 * <p><b>预留-释放语义</b>：发送前先 {@link #reserve} 原子累加并判超（并发下不靠
 * check-then-act），provider 发送失败由调用方 {@link #release} 回退——失败不吃配额，
 * 与单号限流「先发送后计数」的既有口径一致。超阈拒绝并落异常卡（同日去重）；
 * 全局用量跨过预警百分比（默认 80%）时落预警卡（同日一张）。</p>
 *
 * <p>配置（SystemConfig，0=关闭该层）：{@code sms.global.daily_limit}（默认 10000）、
 * {@code sms.ip.hourly_limit}（默认 20）、{@code sms.ip.daily_limit}（默认 50）、
 * {@code sms.quota.warn_percent}（默认 80）。IP 缺失（内部调用/已登录换绑等）
 * 只计全局层。</p>
 */
@Service
public class SmsQuotaService {

    private static final Logger log = LoggerFactory.getLogger(SmsQuotaService.class);

    public static final String EXCEPTION_QUOTA_EXCEEDED = "SMS_QUOTA_EXCEEDED";
    public static final String EXCEPTION_QUOTA_WARN = "SMS_QUOTA_WARN";

    static final int DEFAULT_GLOBAL_DAILY_LIMIT = 10_000;
    static final int DEFAULT_IP_HOURLY_LIMIT = 20;
    static final int DEFAULT_IP_DAILY_LIMIT = 50;
    static final int DEFAULT_WARN_PERCENT = 80;

    private static final String KEY_PREFIX = "aicabinet:sms:quota:";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH");

    private final RedissonClient redisson;
    private final SystemConfigService systemConfigService;
    private final OpsExceptionService opsExceptionService;

    public SmsQuotaService(RedissonClient redisson,
                           SystemConfigService systemConfigService,
                           OpsExceptionService opsExceptionService) {
        this.redisson = redisson;
        this.systemConfigService = systemConfigService;
        this.opsExceptionService = opsExceptionService;
    }

    /** 一次预留的回退凭证：记录实际累加过的计数键与当时的全局用量。 */
    public record Reservation(List<String> counterKeys, long globalCount, int globalLimit,
                              String dayKey) {
        static Reservation none() {
            return new Reservation(List.of(), 0, 0, null);
        }
    }

    /**
     * 发送前预留配额：任一层超限即回退本次已累加的计数并抛 429 + 异常卡。
     * 返回的凭证须在发送失败时 {@link #release}、成功时 {@link #onSendSucceeded}。
     */
    public Reservation reserve(String clientIp) {
        Instant now = Instant.now();
        LocalDate today = LocalDateTime.ofInstant(now, ScheduleZones.ZONE).toLocalDate();
        String dayKey = DAY.format(today);
        int globalLimit = systemConfigService.getInt(
                SystemConfigService.SMS_GLOBAL_DAILY_LIMIT, DEFAULT_GLOBAL_DAILY_LIMIT);
        int ipHourlyLimit = systemConfigService.getInt(
                SystemConfigService.SMS_IP_HOURLY_LIMIT, DEFAULT_IP_HOURLY_LIMIT);
        int ipDailyLimit = systemConfigService.getInt(
                SystemConfigService.SMS_IP_DAILY_LIMIT, DEFAULT_IP_DAILY_LIMIT);
        String ip = clientIp == null || clientIp.isBlank() ? null : clientIp.trim();

        List<String> reserved = new ArrayList<>();
        long globalCount = 0;
        try {
            if (globalLimit > 0) {
                String key = KEY_PREFIX + "global:" + dayKey;
                globalCount = increment(key, ttlUntil(today.plusDays(1).atStartOfDay(), now));
                reserved.add(key);
                if (globalCount > globalLimit) {
                    throw quotaExceeded("global:" + dayKey,
                            "短信全局日配额已达上限",
                            "day=" + dayKey + " count=" + globalCount + " limit=" + globalLimit
                                    + "，当日后续验证码发送将被拒绝；如为正常业务高峰请调高 sms.global.daily_limit");
                }
            }
            if (ip != null && ipHourlyLimit > 0) {
                LocalDateTime hourStart = LocalDateTime.ofInstant(now, ScheduleZones.ZONE)
                        .withMinute(0).withSecond(0).withNano(0);
                String key = KEY_PREFIX + "ip:hour:" + ip + ":" + HOUR.format(hourStart);
                long count = increment(key, ttlUntil(hourStart.plusHours(1), now));
                reserved.add(key);
                if (count > ipHourlyLimit) {
                    throw quotaExceeded("ip-hour:" + ip + ":" + dayKey,
                            "短信 IP 小时限流触发",
                            "ip=" + ip + " hourCount=" + count + " limit=" + ipHourlyLimit);
                }
            }
            if (ip != null && ipDailyLimit > 0) {
                String key = KEY_PREFIX + "ip:day:" + ip + ":" + dayKey;
                long count = increment(key, ttlUntil(today.plusDays(1).atStartOfDay(), now));
                reserved.add(key);
                if (count > ipDailyLimit) {
                    throw quotaExceeded("ip-day:" + ip + ":" + dayKey,
                            "短信 IP 日限流触发",
                            "ip=" + ip + " dayCount=" + count + " limit=" + ipDailyLimit);
                }
            }
        } catch (ResponseStatusException e) {
            reserved.forEach(this::decrementQuietly);
            throw e;
        }
        if (reserved.isEmpty()) {
            return Reservation.none();
        }
        return new Reservation(List.copyOf(reserved), globalCount, globalLimit, dayKey);
    }

    /** 发送失败回退预留（失败不吃配额）。 */
    public void release(Reservation reservation) {
        if (reservation == null) {
            return;
        }
        reservation.counterKeys().forEach(this::decrementQuietly);
    }

    /** 发送成功后检查全局用量预警线：跨线当次落预警卡（同日去重，不刷屏）。 */
    public void onSendSucceeded(Reservation reservation) {
        if (reservation == null || reservation.globalLimit() <= 0 || reservation.dayKey() == null) {
            return;
        }
        int warnPercent = systemConfigService.getInt(
                SystemConfigService.SMS_QUOTA_WARN_PERCENT, DEFAULT_WARN_PERCENT);
        if (warnPercent <= 0 || warnPercent >= 100) {
            return;
        }
        long warnAt = (long) Math.ceil(reservation.globalLimit() * warnPercent / 100.0);
        if (reservation.globalCount() == warnAt) {
            log.warn("sms global quota warn day={} count={} limit={} warnPercent={}",
                    reservation.dayKey(), reservation.globalCount(),
                    reservation.globalLimit(), warnPercent);
            reportCard(EXCEPTION_QUOTA_WARN, "MEDIUM", "global:" + reservation.dayKey(),
                    "短信全局日配额用量预警",
                    "day=" + reservation.dayKey() + " count=" + reservation.globalCount()
                            + " limit=" + reservation.globalLimit() + "（已达 " + warnPercent
                            + "%），请确认是否为正常业务量，必要时调高 sms.global.daily_limit");
        }
    }

    private ResponseStatusException quotaExceeded(String dedupScope, String title, String detail) {
        log.warn("sms quota exceeded scope={} {}", dedupScope, detail);
        reportCard(EXCEPTION_QUOTA_EXCEEDED, "HIGH", dedupScope, title, detail);
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                ApiMessages.SMS_QUOTA_EXCEEDED);
    }

    private void reportCard(String type, String severity, String dedupScope,
                            String title, String detail) {
        try {
            opsExceptionService.reportIndependent(type, severity,
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    dedupScope, title, detail);
        } catch (Exception e) {
            log.error("sms quota exception card failed type={} scope={}", type, dedupScope, e);
        }
    }

    private long increment(String key, Duration ttl) {
        RAtomicLong counter = redisson.getAtomicLong(key);
        long next = counter.incrementAndGet();
        // 首写与 expire 之间崩溃会留下无 TTL 永久键（同既有限流 O4 口径）：发现无 TTL 补挂
        if (next == 1 || counter.remainTimeToLive() < 0) {
            counter.expire(ttl);
        }
        return next;
    }

    private void decrementQuietly(String key) {
        try {
            redisson.getAtomicLong(key).decrementAndGet();
        } catch (Exception e) {
            log.warn("sms quota counter decrement failed key={}", key, e);
        }
    }

    /** 窗口结束时刻距今的 TTL（至少 60s，防时钟偏差下刚写即过期）。 */
    private static Duration ttlUntil(LocalDateTime windowEnd, Instant now) {
        Instant end = windowEnd.atZone(ScheduleZones.ZONE).toInstant();
        Duration ttl = Duration.between(now, end).plus(Duration.ofHours(1));
        return ttl.compareTo(Duration.ofMinutes(1)) < 0 ? Duration.ofMinutes(1) : ttl;
    }
}
