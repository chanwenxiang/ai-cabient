package com.aicabinet.jiangyi.auth;

import com.aicabinet.jiangyi.client.TradeInternalClient.JiangyiDeviceView;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 将邑设备 token 服务（CB-022，方案 §3）：JWT HS256 签发/校验。
 * <p>claims：sn/deviceId/identifier/ver（签发时表内 token_version）/exp（默认 7 天）。
 * 密钥 {@code JIANGYI_JWT_SECRET} env-only 无默认值：未配置或强度不足（&lt;32 字节）
 * 时签发即抛异常 → 端点 503 fail-closed；表/日志不落 token 本体。</p>
 *
 * <p>吊销语义（方案 §3）：吊销时表 token_version+1；校验方比对 claims.ver 与
 * 表值（claims.ver &lt; 表值 = 已吊销）。本服务只管签发与验签，比对在调用方。</p>
 */
@Service
public class DeviceTokenService {

    private static final Logger log = LoggerFactory.getLogger(DeviceTokenService.class);

    public static final String CLAIM_SN = "sn";
    public static final String CLAIM_DEVICE_ID = "deviceId";
    public static final String CLAIM_IDENTIFIER = "identifier";
    public static final String CLAIM_VER = "ver";

    private final String jwtSecret;
    private final long tokenTtlSeconds;

    private volatile SecretKey key;

    public DeviceTokenService(@Value("${aicabinet.jiangyi.jwt-secret:}") String jwtSecret,
                              @Value("${aicabinet.jiangyi.token-ttl-seconds:604800}") long tokenTtlSeconds) {
        this.jwtSecret = jwtSecret;
        this.tokenTtlSeconds = tokenTtlSeconds;
    }

    /** fail-closed：密钥未配置/强度不足（HS256 需 ≥32 字节）直接拒绝签发。 */
    public void ensureKeyAvailable() {
        secretKey();
    }

    /** 签发设备 token（ver = 签发时表内 token_version）。 */
    public String issue(JiangyiDeviceView device) {
        SecretKey k = secretKey();
        Instant now = Instant.now();
        return Jwts.builder()
                .id(UUID.randomUUID().toString().replace("-", ""))
                .subject(device.deviceId())
                .claim(CLAIM_SN, device.deviceSn())
                .claim(CLAIM_DEVICE_ID, device.deviceId())
                .claim(CLAIM_IDENTIFIER, device.identifier())
                .claim(CLAIM_VER, device.tokenVersion() == null ? 0L : device.tokenVersion())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(tokenTtlSeconds)))
                .signWith(k)
                .compact();
    }

    /** 验签 + 解 claims；签名不符/过期抛 {@link JwtException}。 */
    public Claims verify(String token) {
        // GHSA-j78m-9g88-c867 缓解（M-09，与 trade JwtService 同口径）：设备 token 只用
        // HMAC 签名 JWS，从不用 JWE/压缩；清空 zip 算法集禁用解压，带 zip 头的 token
        // 在解压前即被拒，堵无界解压内存耗尽（设备面 token 由外部设备持有，须防伪造压缩包）。
        return Jwts.parser()
                .zip().clear().and()
                .verifyWith(secretKey()).build()
                .parseSignedClaims(token).getPayload();
    }

    /**
     * 批次B鉴权收敛：HTTP 拦截器 / WS 握手 / WS 逐帧复核共用同一条 claim↔DB 校验链，
     * 不再三处各写一半。此前三处共同缺口：不比对 sn/identifier/deviceId claim 与 DB 行、
     * {@code authEnabled=false} 不吊销存量 token、tokenVersion 只用 {@code <} 拒绝
     * （ver 高于 DB 的 token 也放行）。
     *
     * <p>版本语义：签发时 ver = 表内 token_version，吊销时表值 +1，故合法 token 的
     * ver 必须与 DB <b>严格相等</b>；小于 = 已吊销（revoked），大于 = 与 DB 不一致
     * （version_mismatch，如 DB 回滚/串环境），一律拒绝。</p>
     *
     * @return empty = 通过；非空 = 拒绝 outcome（供指标/日志分型，不含敏感值）
     */
    public Optional<String> validateAgainstDevice(Claims claims, JiangyiDeviceView device) {
        if (device == null) {
            return Optional.of("unknown_device");
        }
        // subject 必须严格一致；其余 claim 签发时恒写入，存在即必须与 DB 一致
        // （缺席不单独拒绝，避免误杀字段上线前签发的存量 token，TTL 内自然淘汰）。
        if (!Objects.equals(claims.getSubject(), device.deviceId())
                || claimDiffers(claims.get(CLAIM_DEVICE_ID, String.class), device.deviceId())
                || claimDiffers(claims.get(CLAIM_SN, String.class), device.deviceSn())
                || claimDiffers(claims.get(CLAIM_IDENTIFIER, String.class), device.identifier())) {
            return Optional.of("claim_mismatch");
        }
        if (!"BOUND".equals(device.status())) {
            return Optional.of("not_bound");
        }
        // 仅显式 false 拒绝：字段缺席（旧版 trade 未下发）不全量锁死存量设备
        if (Boolean.FALSE.equals(device.authEnabled())) {
            return Optional.of("auth_disabled");
        }
        Long verClaim = claims.get(CLAIM_VER, Long.class);
        long tokenVer = verClaim == null ? 0L : verClaim;
        long dbVer = device.tokenVersion() == null ? 0L : device.tokenVersion();
        if (tokenVer < dbVer) {
            return Optional.of("revoked");
        }
        if (tokenVer > dbVer) {
            return Optional.of("version_mismatch");
        }
        return Optional.empty();
    }

    private static boolean claimDiffers(String claim, String dbValue) {
        return claim != null && !claim.equals(dbValue);
    }

    private SecretKey secretKey() {
        SecretKey k = key;
        if (k != null) {
            return k;
        }
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException("JIANGYI_JWT_SECRET 未配置（fail-closed，方案 §3）");
        }
        byte[] bytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("JIANGYI_JWT_SECRET 强度不足（需 ≥32 字节）");
        }
        k = Keys.hmacShaKeyFor(bytes);
        key = k;
        log.info("jiangyi device token key initialized (ttl={}s)", tokenTtlSeconds);
        return k;
    }
}
