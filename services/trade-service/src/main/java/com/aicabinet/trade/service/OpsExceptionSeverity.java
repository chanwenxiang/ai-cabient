package com.aicabinet.trade.service;

import java.time.Instant;
import java.util.Locale;

/**
 * 异常卡严重度枚举（第五轮路B）：此前 severity 为自由字符串，非法值 rank=0、SLA 落 48h，
 * 等于把未知严重度当最低级藏起来。现统一归一：合法值大小写不敏感；非法/空归一为
 * {@link #MEDIUM} 并由调用方告警（不静默降级为 LOW）。
 *
 * <p>SLA：CRITICAL 1h &lt; HIGH 4h &lt; MEDIUM 24h &lt; LOW 48h（此前 CRITICAL 与 HIGH 同为 4h）。</p>
 */
public enum OpsExceptionSeverity {
    LOW(1, 48),
    MEDIUM(2, 24),
    HIGH(3, 4),
    CRITICAL(4, 1);

    private final int rank;
    private final long slaHours;

    OpsExceptionSeverity(int rank, long slaHours) {
        this.rank = rank;
        this.slaHours = slaHours;
    }

    public int rank() {
        return rank;
    }

    public long slaHours() {
        return slaHours;
    }

    public Instant slaDueFrom(Instant from) {
        return from.plusSeconds(slaHours * 3600L);
    }

    /** 超时升级一级；CRITICAL 已最高保持不变。 */
    public OpsExceptionSeverity escalated() {
        return switch (this) {
            case LOW -> MEDIUM;
            case MEDIUM -> HIGH;
            case HIGH, CRITICAL -> CRITICAL;
        };
    }

    public boolean isValidRaw(String raw) {
        return parse(raw) != null;
    }

    /** 合法值解析；非法/空返回 null（调用方据此告警后归一）。 */
    public static OpsExceptionSeverity parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 归一：非法/空 → MEDIUM（fail-visible，不藏匿）。 */
    public static OpsExceptionSeverity normalize(String raw) {
        OpsExceptionSeverity parsed = parse(raw);
        return parsed == null ? MEDIUM : parsed;
    }
}
