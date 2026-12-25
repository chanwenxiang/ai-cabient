package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSettlementCredential;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSettlementCredentialMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 设备结算凭据（P2 一机一密兼容层，2026-12-24）：结算驱动型内部端点
 * （POST /internal/v1/vision/edge-results、/internal/v1/sessions/door-event、
 * /internal/v1/sessions/gravity-deltas）的一机一密凭据签发/轮换/吊销/校验。
 *
 * <p>现状背景：三端点此前只认 fleet 共享 INTERNAL_API_KEY（X-Internal-Api-Key）
 * + 来源 CIDR（InternalApiAuthInterceptor），靠 body deviceId 与会话绑定兜底；
 * 任一持有共享 key 的调用方（device-service、jiangyi-gateway、端侧盒子、模拟器）
 * 理论上可冒充任意柜机驱动结算。本服务提供作用域独立的单机凭据：运营签发
 * （明文仅签发响应返回一次，表里只存随机盐 + sha256(salt:secret)）→ 注入该柜机
 * 对应的端侧/转发方配置 → 调用时带 X-Device-Id + X-Device-Secret 优先校验
 * （SettlementDeviceCredentialInterceptor），未带单机凭据时回退共享 key 并告警，
 * 存量调用方零改动兼容。</p>
 *
 * <p>语义对齐 DeviceHttpCredentialService（L-09/MA-119）：轮换必须显式、
 * 行已存在一律 UPDATE、凭据只能签给真实存在的 12 位数字 deviceId。
 * 与设备面 HTTP 凭据拆表拆 secret：作用域隔离，互不打断。</p>
 */
@Service
public class DeviceSettlementCredentialService {
    private static final Logger log = LoggerFactory.getLogger(DeviceSettlementCredentialService.class);
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_REVOKED = "REVOKED";

    private static final int SECRET_BYTES = 32;
    private static final int SALT_BYTES = 16;

    private final DeviceSettlementCredentialMapper repository;
    private final DeviceInfoMapper deviceRepository;
    private final SecureRandom secureRandom = new SecureRandom();

    public DeviceSettlementCredentialService(DeviceSettlementCredentialMapper repository,
                                             DeviceInfoMapper deviceRepository) {
        this.repository = repository;
        this.deviceRepository = deviceRepository;
    }

    /** 签发结果：明文 secret 仅在此返回一次；不回传盐/hash，避免经接口二次扩散。 */
    public record IssuedCredential(String deviceId, String secret, Instant issuedAt) {
    }

    public record CredentialStatus(String deviceId, String status,
                                   Instant issuedAt, Instant rotatedAt, Instant revokedAt,
                                   String revokeReason) {
    }

    /**
     * 签发（首次）或轮换（显式）。
     *
     * <p>轮换会立刻废掉现场正在用的 secret，而新明文只在本次响应出现一次——
     * {@code explicitRotate=false} 撞上已生效凭据直接 409（L-09 同语义）；
     * 行已存在（含已吊销）一律走显式 UPDATE，避免撞主键 500。</p>
     */
    @Transactional
    public IssuedCredential issue(String deviceId, Long operatorId, boolean explicitRotate) {
        String id = requireDeviceId(deviceId);
        requireDeviceExists(id);
        String secret = randomSecret();
        String salt = randomSaltHex();
        String hash = saltedHashHex(salt, secret);
        Instant now = Instant.now();

        DeviceSettlementCredential existing = repository.findById(id).orElse(null);
        boolean hasLiveSecret = existing != null && existing.getSecretHash() != null
                && !existing.getSecretHash().isBlank();
        if (hasLiveSecret && !explicitRotate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该设备已有生效结算凭据；轮换会立刻使现场调用方鉴权失败（新明文只在本次响应可见）。"
                            + "确需轮换请显式提交 {\"mode\":\"rotate\"}");
        }

        if (existing != null) {
            repository.clearRevocationAndRotate(id, salt, hash, operatorId, now);
        } else {
            DeviceSettlementCredential cred = new DeviceSettlementCredential();
            cred.setDeviceId(id);
            cred.setSecretSalt(salt);
            cred.setSecretHash(hash);
            cred.setStatus(STATUS_ACTIVE);
            cred.setIssuedBy(operatorId);
            cred.setIssuedAt(now);
            repository.save(cred);
        }
        log.info("device settlement credential issued deviceId={} rotated={} by={}",
                id, hasLiveSecret, operatorId);
        return new IssuedCredential(id, secret, now);
    }

    /** 吊销：保留行作审计，状态置 REVOKED，盐与 hash 清空（单机凭据即刻失效）。 */
    @Transactional
    public boolean revoke(String deviceId, Long operatorId, String reason) {
        String id = requireDeviceId(deviceId);
        DeviceSettlementCredential cred = repository.findById(id).orElse(null);
        if (cred == null || STATUS_REVOKED.equals(cred.getStatus())) {
            return false;
        }
        cred.setStatus(STATUS_REVOKED);
        cred.setRevokedAt(Instant.now());
        cred.setRevokeReason(reason == null ? "" : reason.trim());
        cred.setSecretSalt("");
        cred.setSecretHash("");
        repository.save(cred);
        log.info("device settlement credential revoked deviceId={} by={} reason={}",
                id, operatorId, cred.getRevokeReason());
        return true;
    }

    /** 凭据缺失设备（未签发 NONE / 已吊销 REVOKED / ACTIVE 但盐哈希为空的坏行）。 */
    public record MissingCredential(String deviceId, String deviceName,
                                    String lifecycleStatus, String credentialStatus) {
    }

    /** 覆盖率快照：非退役设备总数、已生效单机凭据数、缺失清单（按 deviceId 升序）。 */
    public record CredentialCoverage(int totalDevices, int activeCount,
                                     List<MissingCredential> missing) {
    }

    /**
     * 凭据缺失设备清单（V595 启用对账）：device_info 非退役设备中无 ACTIVE
     * 结算凭据者——这些设备调结算端点只能走 fleet 回退（或带错凭据 401），
     * 是逐机签发+注入转发方的工作清单。舰队百级，全量内存 diff 即可，
     * 不新增 SQL。RETIRED 设备不再驱动结算，不计入分母。
     * 注意：本清单只证明 trade 侧已签发；转发方是否已注入明文以其
     * fleet 回退 WARN/计数与 trade 回退 WARN 归零为准。
     */
    public CredentialCoverage coverage() {
        Map<String, DeviceSettlementCredential> byDeviceId = repository.findAll().stream()
                .collect(Collectors.toMap(DeviceSettlementCredential::getDeviceId,
                        Function.identity(), (a, b) -> a));
        List<MissingCredential> missing = new ArrayList<>();
        int total = 0;
        int active = 0;
        for (DeviceInfo device :
                deviceRepository.findAllOrderByDeviceIdAsc()) {
            if ("RETIRED".equals(device.getLifecycleStatus())) {
                continue;
            }
            total++;
            DeviceSettlementCredential cred = byDeviceId.get(device.getDeviceId());
            boolean live = cred != null && STATUS_ACTIVE.equals(cred.getStatus())
                    && cred.getSecretSalt() != null && !cred.getSecretSalt().isBlank()
                    && cred.getSecretHash() != null && !cred.getSecretHash().isBlank();
            if (live) {
                active++;
            } else {
                missing.add(new MissingCredential(device.getDeviceId(), device.getDeviceName(),
                        device.getLifecycleStatus(),
                        cred == null ? "NONE" : cred.getStatus()));
            }
        }
        return new CredentialCoverage(total, active, List.copyOf(missing));
    }

    public Optional<CredentialStatus> status(String deviceId) {
        return repository.findById(requireDeviceId(deviceId))
                .map(c -> new CredentialStatus(c.getDeviceId(), c.getStatus(),
                        c.getIssuedAt(), c.getRotatedAt(), c.getRevokedAt(), c.getRevokeReason()));
    }

    /**
     * 校验（结算端点拦截器唯一入口）：deviceId + secret 匹配 ACTIVE 行。
     * 盐参与哈希后恒定时间比对；缺参/无行/已吊销一律 false，不泄露凭据存在性。
     */
    public boolean verify(String deviceId, String secret) {
        if (deviceId == null || deviceId.isBlank() || secret == null || secret.isBlank()) {
            return false;
        }
        DeviceSettlementCredential cred = repository.findById(deviceId.trim()).orElse(null);
        if (cred == null || !STATUS_ACTIVE.equals(cred.getStatus())
                || cred.getSecretSalt() == null || cred.getSecretSalt().isBlank()
                || cred.getSecretHash() == null || cred.getSecretHash().isBlank()) {
            return false;
        }
        byte[] provided = saltedHashHex(cred.getSecretSalt(), secret)
                .getBytes(StandardCharsets.UTF_8);
        byte[] expected = cred.getSecretHash().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(provided, expected);
    }

    /** 凭据只能签给真实存在的设备：孤儿 ACTIVE 行会长期留在可驱动结算的鉴权面上（MA-119 同语义）。 */
    private void requireDeviceExists(String deviceId) {
        if (deviceRepository.selectById(deviceId) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "设备不存在：" + deviceId + "，不签发结算凭据");
        }
    }

    private String requireDeviceId(String deviceId) {
        String id = deviceId == null ? "" : deviceId.trim();
        if (id.isEmpty() || !id.matches("[0-9]{12}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    ApiMessages.INVALID_REQUEST + "：deviceId 须为 12 位数字");
        }
        return id;
    }

    private String randomSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String randomSaltHex() {
        byte[] bytes = new byte[SALT_BYTES];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /** sha256(salt + ":" + secret) hex。包级可见供单测钉住「只存哈希不存明文」。 */
    static String saltedHashHex(String saltHex, String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    (saltHex + ":" + secret).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
