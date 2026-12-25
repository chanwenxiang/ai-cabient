package com.aicabinet.common.security;

import com.aicabinet.common.constants.InternalApiConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 转发方单机结算凭据提供器（V595 一机一密启用，2026-12-24）：
 * jiangyi-gateway / device-service 调结算驱动型内部端点
 * （POST /internal/v1/vision/edge-results、/internal/v1/sessions/door-event、
 * /internal/v1/sessions/gravity-deltas）前，按 body deviceId 取本机 secret
 * 组装 {@code X-Device-Id} + {@code X-Device-Secret} 头，与 trade 侧
 * SettlementDeviceCredentialInterceptor 对齐（带凭据优先校验、失败 401 不回退）。
 *
 * <p>凭据来源：部署配置 {@link SettlementCredentialProperties}（env
 * {@code DEVICE_SETTLEMENT_SECRETS}，{@code deviceId:secret} 对分隔注入），
 * 明文由 ops 签发接口一次性返回后人工/流水线注入转发方。trade 表里只有
 * 盐+哈希、无法也不应回取明文。</p>
 *
 * <p>缺失语义（逐机迁移）：某机未注入凭据时返回空头，调用方原样只带 fleet
 * 共享 key 走 trade 回退（不阻断结算）；本类 WARN（每机首次，防刷屏）+
 * 回退计数 + 缺失设备集合，供运维对账——与 trade 侧回退 WARN/计数双向可观测，
 * 缺失集合清零且 trade 回退计数停增后方可关闭 fleet 回退。
 * 日志永不打印 secret 本身。</p>
 */
public class DeviceSettlementCredentialProvider {

    private static final Logger log =
            LoggerFactory.getLogger(DeviceSettlementCredentialProvider.class);

    private final Map<String, String> secretByDeviceId;
    private final AtomicLong fleetFallbackCount = new AtomicLong();
    private final Set<String> missingDeviceIds = ConcurrentHashMap.newKeySet();

    public DeviceSettlementCredentialProvider(SettlementCredentialProperties properties) {
        this.secretByDeviceId = parse(properties == null ? null : properties.secrets());
        if (!secretByDeviceId.isEmpty()) {
            log.info("device settlement credentials loaded devices={}", secretByDeviceId.size());
        }
    }

    public static DeviceSettlementCredentialProvider empty() {
        return new DeviceSettlementCredentialProvider(SettlementCredentialProperties.empty());
    }

    /** 已注入凭据的设备数（启动/运维对账用，不含 secret）。 */
    public int configuredDeviceCount() {
        return secretByDeviceId.size();
    }

    public Optional<String> secretFor(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(secretByDeviceId.get(deviceId.trim()));
    }

    /**
     * 结算端点单机凭据头：命中返回 {@code X-Device-Id}/{@code X-Device-Secret} 两头；
     * 未命中返回空 Map 并记 WARN（每机首次）+ 回退计数 + 缺失集合，
     * 调用方据此只带 fleet key 回退。{@code endpoint} 仅用于日志定位。
     */
    public Map<String, String> headersFor(String deviceId, String endpoint) {
        Optional<String> secret = secretFor(deviceId);
        if (secret.isPresent()) {
            return Map.of(
                    InternalApiConstants.DEVICE_ID_HEADER, deviceId.trim(),
                    InternalApiConstants.DEVICE_SECRET_HEADER, secret.get());
        }
        fleetFallbackCount.incrementAndGet();
        String id = deviceId == null ? "" : deviceId.trim();
        if (missingDeviceIds.add(id)) {
            log.warn("settlement credential missing deviceId={} endpoint={} "
                            + "(falling back to fleet key; issue + inject per-device credential)",
                    id, endpoint);
        }
        return Map.of();
    }

    /** 本进程累计 fleet 回退次数（凭据缺失的结算调用数）。 */
    public long fleetFallbackCount() {
        return fleetFallbackCount.get();
    }

    /** 本进程观测到的凭据缺失设备（只读快照）。 */
    public Set<String> missingDeviceIds() {
        return Collections.unmodifiableSet(Set.copyOf(missingDeviceIds));
    }

    /**
     * 解析 {@code deviceId:secret} 对（逗号/分号/换行分隔）。
     * deviceId 须为 12 位数字（与 trade 签发口径一致）；格式坏/空 secret/
     * 非法 deviceId 的条目丢弃并 WARN（只打 deviceId 段，不打 secret），
     * 避免一条坏配置拖垮全部设备或静默失效。重复 deviceId 后者覆盖并 WARN。
     */
    static Map<String, String> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, String> parsed = new LinkedHashMap<>();
        for (String entry : raw.split("[,;\\n]")) {
            String pair = entry.trim();
            if (pair.isEmpty()) {
                continue;
            }
            int sep = pair.indexOf(':');
            String deviceId = sep > 0 ? pair.substring(0, sep).trim() : "";
            String secret = sep > 0 ? pair.substring(sep + 1).trim() : "";
            if (!deviceId.matches("[0-9]{12}") || secret.isEmpty()) {
                log.warn("settlement credential entry ignored deviceId={} "
                        + "(expect 12-digit deviceId:secret)", deviceId);
                continue;
            }
            if (parsed.put(deviceId, secret) != null) {
                log.warn("settlement credential duplicated deviceId={} (last wins)", deviceId);
            }
        }
        return Collections.unmodifiableMap(parsed);
    }
}
