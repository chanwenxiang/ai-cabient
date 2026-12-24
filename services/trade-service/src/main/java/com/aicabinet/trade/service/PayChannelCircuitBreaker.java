package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 开门支付渠道熔断（简单计数 + 冷却 + 半开探针）。
 *
 * <p>背景：微信支付分建单是开门路径上的同步 HTTP，渠道抖动时每个开门请求都要
 * 等满渠道超时再失败，且失败直接拒绝开门。熔断打开后调用方直接降级余额冻结
 * 路径，不再逐单撞渠道；冷却到期放行一个探针请求，成功即闭合、失败再打开。
 *
 * <p>配置（system_config，缺失走默认，不需迁移种子）：
 * {@code pay.channel.circuit_breaker.failure_threshold}（默认 5，连续失败次数）、
 * {@code pay.channel.circuit_breaker.cooldown_seconds}（默认 60）。
 * 非法值（&lt;=0）回落默认——阈值 0 等于永久熔断、冷却 0 等于无熔断，都不是合法语义。
 *
 * <p>进程内状态：多实例部署时各实例独立熔断（渠道故障时每实例各撞 threshold 次），
 * 对「降级余额」目标足够；要做全局熔断需 Redis 计数，属后续增强。
 */
@Component
public class PayChannelCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(PayChannelCircuitBreaker.class);

    static final String KEY_FAILURE_THRESHOLD = "pay.channel.circuit_breaker.failure_threshold";
    static final String KEY_COOLDOWN_SECONDS = "pay.channel.circuit_breaker.cooldown_seconds";
    static final int DEFAULT_FAILURE_THRESHOLD = 5;
    static final int DEFAULT_COOLDOWN_SECONDS = 60;

    private final SystemConfigService systemConfigService;
    private final LongSupplier clockMillis;
    /** 测试/固定参数构造时非空，绕过配置读取。 */
    private final Integer fixedThreshold;
    private final Long fixedCooldownMillis;

    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final AtomicLong openedUntilMillis = new AtomicLong();
    private final AtomicBoolean probeInFlight = new AtomicBoolean();

    @Autowired
    public PayChannelCircuitBreaker(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
        this.clockMillis = System::currentTimeMillis;
        this.fixedThreshold = null;
        this.fixedCooldownMillis = null;
    }

    /** 单测构造：固定阈值/冷却 + 可控时钟。 */
    PayChannelCircuitBreaker(int failureThreshold, long cooldownMillis, LongSupplier clockMillis) {
        this.systemConfigService = null;
        this.clockMillis = clockMillis;
        this.fixedThreshold = failureThreshold;
        this.fixedCooldownMillis = cooldownMillis;
    }

    /**
     * 是否放行一次渠道调用。熔断打开且未到冷却 = 不放行（调用方降级）；
     * 冷却到期后只放行一个探针，其余仍不放行，直到探针回报成功/失败。
     */
    public boolean tryAcquire() {
        long openedUntil = openedUntilMillis.get();
        if (openedUntil == 0L) {
            return true;
        }
        if (clockMillis.getAsLong() < openedUntil) {
            return false;
        }
        // 半开：抢探针名额，抢不到的并发请求继续降级，避免冷却到期瞬间全量撞渠道。
        return probeInFlight.compareAndSet(false, true);
    }

    public void recordSuccess() {
        consecutiveFailures.set(0);
        openedUntilMillis.set(0L);
        probeInFlight.set(false);
    }

    public void recordFailure() {
        probeInFlight.set(false);
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= failureThreshold()) {
            long until = clockMillis.getAsLong() + cooldownMillis();
            openedUntilMillis.set(until);
            log.warn("pay channel circuit breaker OPEN failures={} cooldownMs={}",
                    failures, cooldownMillis());
        }
    }

    /** 当前是否处于熔断打开（冷却中）状态，监控/测试用。 */
    public boolean isOpen() {
        long openedUntil = openedUntilMillis.get();
        return openedUntil != 0L && clockMillis.getAsLong() < openedUntil;
    }

    private int failureThreshold() {
        if (fixedThreshold != null) {
            return Math.max(1, fixedThreshold);
        }
        int configured = systemConfigService.getInt(KEY_FAILURE_THRESHOLD, DEFAULT_FAILURE_THRESHOLD);
        return configured > 0 ? configured : DEFAULT_FAILURE_THRESHOLD;
    }

    private long cooldownMillis() {
        if (fixedCooldownMillis != null) {
            return Math.max(1L, fixedCooldownMillis);
        }
        int configured = systemConfigService.getInt(KEY_COOLDOWN_SECONDS, DEFAULT_COOLDOWN_SECONDS);
        return (configured > 0 ? configured : DEFAULT_COOLDOWN_SECONDS) * 1000L;
    }
}
