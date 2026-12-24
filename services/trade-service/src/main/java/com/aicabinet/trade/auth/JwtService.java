package com.aicabinet.trade.auth;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.support.ServerBootMarker;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Component
@Getter
@Setter
public class JwtService {

    static final String BOOT_CLAIM = "boot";
    static final String SCOPE_CLAIM = "scope";
    /** account type: CONSUMER / OPERATOR */
    static final String ACCOUNT_TYPE_CLAIM = "act";
    /**
     * P1-9：**会话起点**（epoch millis），首次登录时写入、refresh 时**原样继承**。
     *
     * <p>没有它就无法实施绝对会话上限：refresh 每次都发新 token，`iat` 会被重置成「现在」，
     * 于是「从首登算起已过多久」在服务端不可知 ⇒ 泄露的 token 每 7 天刷一次即可永久保持会话。
     */
    static final String SESSION_START_CLAIM = "sst";
    /**
     * P1-10：**用户会话纪元**（签发时该用户的 epoch 值）。校验时与 Redis 当前值比对，
     * 不等即拒 —— 改密/重置/封禁/注销会 bump 它，从而一次性作废该用户全部既有 token。
     */
    static final String USER_EPOCH_CLAIM = "ue";
    /**
     * 首登强制改密：true 表示该会话仍持有系统下发的临时密码，{@link AuthInterceptor} 在改密前
     * 仅放行白名单端点。改密会清 DB 标记并 bump epoch，旧 mc token 自然作废；refresh 经 tokenFor
     * 从 DB 重载用户，标记已清 ⇒ 新 token 不再带 mc。
     */
    static final String MC_CLAIM = "mc";
    static final String SCOPE_SESSION = "session";
    static final String SCOPE_TWO_FACTOR_CHALLENGE = "2FA_CHALLENGE";
    private static final long TWO_FACTOR_CHALLENGE_SECONDS = 300;

    private final SecretKey key;
    private final long expirationSeconds;
    /** 过期 token 仅允许 refresh 的宽限期（秒）。 */
    private final long refreshGraceSeconds;
    /** P1-9：会话绝对上限（秒），从 {@link #SESSION_START_CLAIM} 算起。<=0 表示不限制。 */
    private final long maxSessionSeconds;
    private final ServerBootMarker serverBootMarker;
    private final SessionRevocationService sessionRevocationService;

    public JwtService(AuthProperties authProperties,
                      ServerBootMarker serverBootMarker,
                      SessionRevocationService sessionRevocationService) {
        String secret = authProperties.jwtSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("aicabinet.auth.jwt-secret must be configured");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expirationSeconds = authProperties.expirationSeconds();
        this.refreshGraceSeconds = authProperties.refreshGraceSeconds();
        this.maxSessionSeconds = authProperties.maxSessionSeconds();
        this.serverBootMarker = serverBootMarker;
        this.sessionRevocationService = sessionRevocationService;
    }

    public String createToken(Long userId) {
        return createToken(userId, null);
    }

    public String createToken(Long userId, String accountType) {
        return createToken(userId, accountType, null);
    }

    /**
     * P1-9：带**会话起点**的签发。refresh 时必须传原 token 的 {@code sst}，
     * 新 token 的时间线才接得上（否则每次刷新都等于"重新登录"，绝对上限失效）。
     *
     * @param sessionStart 会话起点；{@code null} = 本次是全新登录
     */
    public String createToken(Long userId, String accountType, Instant sessionStart) {
        return createToken(userId, accountType, sessionStart, false);
    }

    /**
     * @param mustChangePassword 首登强制改密标记；为 true 时写入 {@link #MC_CLAIM}，
     *                           由 {@link AuthInterceptor} 在改密前收紧可访问端点。
     */
    public String createToken(Long userId, String accountType, Instant sessionStart, boolean mustChangePassword) {
        Instant now = Instant.now();
        var builder = Jwts.builder()
                .id(UUID.randomUUID().toString().replace("-", ""))
                .subject(String.valueOf(userId))
                .claim(BOOT_CLAIM, serverBootMarker.epochMillis())
                .claim(SCOPE_CLAIM, SCOPE_SESSION)
                .claim(SESSION_START_CLAIM, (sessionStart == null ? now : sessionStart).toEpochMilli())
                .claim(USER_EPOCH_CLAIM, sessionRevocationService.currentUserEpoch(userId))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expirationSeconds)))
                .signWith(key);
        String act = normalizeAccountType(accountType, userId);
        if (act != null) {
            builder.claim(ACCOUNT_TYPE_CLAIM, act);
        }
        if (mustChangePassword) {
            builder.claim(MC_CLAIM, true);
        }
        return builder.compact();
    }

    /** 2FA 校验用短时 challenge token：仅允许调用 2FA 完成登录，不可访问业务接口。 */
    public String createTwoFactorChallengeToken(Long userId) {
        Instant now = Instant.now();
        return Jwts.builder()
                .id(UUID.randomUUID().toString().replace("-", ""))
                .subject(String.valueOf(userId))
                .claim(BOOT_CLAIM, serverBootMarker.epochMillis())
                .claim(SCOPE_CLAIM, SCOPE_TWO_FACTOR_CHALLENGE)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(TWO_FACTOR_CHALLENGE_SECONDS)))
                .signWith(key)
                .compact();
    }

    /** 校验 2FA challenge token，返回 userId；非 challenge 或已过期抛异常。 */
    public Long validateChallengeToken(String token) {
        Claims claims = parseClaims(token);
        if (!SCOPE_TWO_FACTOR_CHALLENGE.equals(claims.get(SCOPE_CLAIM, String.class))) {
            throw new InvalidSessionTokenException("not a 2FA challenge token");
        }
        assertBoot(claims);
        assertNotRevoked(claims);
        return Long.parseLong(claims.getSubject());
    }

    /** 校验签名、过期、boot 与吊销名单，返回会话主体。 */
    public SessionPrincipal validateAndGetPrincipal(String token) {
        Claims claims = parseClaims(token);
        return toSessionPrincipal(claims);
    }

    /**
     * refresh 专用校验：允许「过期但在宽限期内」的 token 换新。
     *
     * <p>成因：会话 JWT 有效期默认 30 分钟，此前 refresh 走标准验签（parseSignedClaims 对过期
     * token 直接抛 ExpiredJwtException），导致 refresh 只能「轮换未过期 token」而不能「续命
     * 已过期会话」——前端闲置 30 分钟后回来必然被踢回登录页。现允许 exp > now - 宽限期 的
     * token 走 refresh，安全性由三点收敛：① 仅 refresh 端点可用（业务接口仍走
     * {@link #validateAndGetPrincipal}，一律拒绝过期 token）；② jti 吊销黑名单照常校验
     * （登出/踢人立即失效）；③ boot claim 照常——它校验的是集群会话纪元
     * （{@link com.aicabinet.trade.support.ServerBootMarker}，2026-10-27 拍板 B 前取进程启动时刻，
     * 于是每次发版都把宽限期静默清零）。
     * 宽限期配置：aicabinet.auth.refresh-grace-seconds（application.yml 现取 604800=7 天，2026-10-24 拍板；
     * 属性缺失或非正数时回退 {@link com.aicabinet.trade.config.AuthProperties#DEFAULT_REFRESH_GRACE_SECONDS} 24h）。</p>
     */
    public SessionPrincipal validateForRefresh(String token) {
        Claims claims;
        try {
            claims = parseClaims(token);
        } catch (ExpiredJwtException e) {
            claims = e.getClaims();
            Instant exp = claims.getExpiration() == null ? null : claims.getExpiration().toInstant();
            if (exp == null || exp.isBefore(Instant.now().minusSeconds(refreshGraceSeconds))) {
                throw new InvalidSessionTokenException(
                        "token expired beyond refresh grace", SessionReject.EXPIRED_BEYOND_GRACE);
            }
        }
        // 🔴 P1-9（2026-12-05）：**绝对会话上限**，在宽限期判断之外单独一刀。
        //
        // 宽限期只约束「单个 token 过期后还能续多久」；refresh 每次都发新 token、新 token 又有
        // 新的 7 天宽限 ⇒ 不设这道闸，泄露的 Bearer token 每 7 天刷一次就能**永久**保持会话，
        // 服务端也答不出「这个账号最长能在线多久」。判据取 sst（首次登录时刻），不是 iat
        // （iat 每次刷新都重置，等于没判）。
        //
        // 老 token（本改动前签发）没有 sst claim ⇒ 退回用 iat，最多多给一个"从旧 token 签发时算"的
        // 完整上限，属可接受的平滑过渡；它们本来也活不过 30 天。
        Instant sessionStart = sessionStartOf(claims);
        if (maxSessionSeconds > 0
                && sessionStart.plusSeconds(maxSessionSeconds).isBefore(Instant.now())) {
            throw new InvalidSessionTokenException(
                    "session exceeded absolute lifetime (" + maxSessionSeconds + "s)",
                    SessionReject.SESSION_LIFETIME_EXCEEDED);
        }
        return toSessionPrincipal(claims);
    }

    /** 会话起点：优先 {@code sst}，老 token 退回 {@code iat}。 */
    static Instant sessionStartOf(Claims claims) {
        Object raw = claims.get(SESSION_START_CLAIM);
        if (raw instanceof Number n) {
            return Instant.ofEpochMilli(n.longValue());
        }
        Instant iat = claims.getIssuedAt() == null ? null : claims.getIssuedAt().toInstant();
        return iat == null ? Instant.now() : iat;
    }

    /** 校验签名、过期与服务启动 epoch，返回 userId；拒绝 2FA challenge 等非会话 scope。 */
    public Long validateAndGetUserId(String token) {
        return validateAndGetPrincipal(token).userId();
    }

    /** scope / boot / 吊销名单 / 账号类型归一的公共校验，供正常与 refresh 宽限两条路径复用。 */
    private SessionPrincipal toSessionPrincipal(Claims claims) {
        String scope = claims.get(SCOPE_CLAIM, String.class);
        if (SCOPE_TWO_FACTOR_CHALLENGE.equals(scope)
                || (scope != null && !SCOPE_SESSION.equals(scope))) {
            throw new InvalidSessionTokenException(
                    "token scope not allowed for session APIs", SessionReject.SCOPE_DENIED);
        }
        assertBoot(claims);
        assertNotRevoked(claims);
        long userId = Long.parseLong(claims.getSubject());
        assertUserEpoch(claims, userId);
        String act = claims.get(ACCOUNT_TYPE_CLAIM, String.class);
        if (act == null || act.isBlank()) {
            act = userId >= CabinetConstants.OPERATOR_USER_ID_START
                    ? CabinetConstants.ACCOUNT_TYPE_OPERATOR
                    : CabinetConstants.ACCOUNT_TYPE_CONSUMER;
        }
        Instant exp = claims.getExpiration() == null ? null : claims.getExpiration().toInstant();
        boolean mustChange = Boolean.TRUE.equals(claims.get(MC_CLAIM, Boolean.class));
        return new SessionPrincipal(userId, act.trim().toUpperCase(), claims.getId(), exp,
                sessionStartOf(claims), mustChange);
    }

    /** 吊销会话 token（登出 / refresh 轮换）；无效签名忽略。grace 感知：过期但在宽限内的 token 也入黑名单，防宽限窗口重放。 */
    public void revokeTokenQuietly(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        try {
            Claims claims;
            try {
                claims = parseClaims(token);
            } catch (ExpiredJwtException e) {
                // 过期但可能在宽限期内：仍需吊销，否则轮换/登出拦不住宽限窗口内的 refresh 重放
                claims = e.getClaims();
            }
            assertBoot(claims);
            String jti = claims.getId();
            Instant exp = claims.getExpiration() == null ? null : claims.getExpiration().toInstant();
            sessionRevocationService.revoke(jti, exp, refreshGraceSeconds);
        } catch (Exception ignored) {
            // 登出幂等：坏 token / boot 不匹配不抛错
        }
    }

    private void assertNotRevoked(Claims claims) {
        String jti = claims.getId();
        if (jti != null && !jti.isBlank() && sessionRevocationService.isRevoked(jti)) {
            throw new InvalidSessionTokenException("token revoked", SessionReject.REVOKED);
        }
    }

    /**
     * P1-10：用户会话纪元比对 —— 改密/重置/封禁/注销 bump 后，该用户全部旧 token 立即作废。
     *
     * <p>老 token（本改动前签发）没有 {@code ue} claim ⇒ 视为 0。若该用户从未被 bump 过
     * （当前纪元也是 0），它们继续可用（平滑过渡）；一旦发生过任一吊销动作，旧 token 一并作废 ——
     * 这正是我们要的语义。
     *
     * <p>只在 Redis 读失败时 {@code currentUserEpoch} 降级返回 0：宁可放行也不让全站掉线，
     * 且此时与"从未 bump"等价（安全面回到改动前，不新增风险）。
     */
    private void assertUserEpoch(Claims claims, long userId) {
        Object raw = claims.get(USER_EPOCH_CLAIM);
        long tokenEpoch = raw instanceof Number n ? n.longValue() : 0L;
        long current = sessionRevocationService.currentUserEpoch(userId);
        if (tokenEpoch != current) {
            throw new InvalidSessionTokenException(
                    "user session epoch changed (token=" + tokenEpoch + " current=" + current + ")",
                    SessionReject.USER_EPOCH_CHANGED);
        }
    }

    private void assertBoot(Claims claims) {
        Object bootObj = claims.get(BOOT_CLAIM);
        if (bootObj == null) {
            throw new InvalidSessionTokenException("missing boot claim", SessionReject.MISSING_BOOT);
        }
        long boot = bootObj instanceof Number n ? n.longValue() : Long.parseLong(bootObj.toString());
        if (boot != serverBootMarker.epochMillis()) {
            throw new InvalidSessionTokenException(
                    "session boot epoch mismatch", SessionReject.BOOT_CHANGED);
        }
    }

    private Claims parseClaims(String token) {
        // GHSA-j78m-9g88-c867 缓解：本项目只签发/校验 HMAC 签名 JWS，从不用 JWE/压缩；
        // 清空 zip 算法集禁用解压，带 zip 头的 token 在解压前即被拒，堵无界解压内存耗尽。
        return Jwts.parser()
                .zip().clear().and()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private static String normalizeAccountType(String accountType, Long userId) {
        if (accountType != null && !accountType.isBlank()) {
            return accountType.trim().toUpperCase();
        }
        if (userId != null && userId >= CabinetConstants.OPERATOR_USER_ID_START) {
            return CabinetConstants.ACCOUNT_TYPE_OPERATOR;
        }
        if (userId != null) {
            return CabinetConstants.ACCOUNT_TYPE_CONSUMER;
        }
        return null;
    }

    public record SessionPrincipal(long userId, String accountType, String jti, Instant expiresAt,
                                   /** P1-9：会话起点；refresh 必须继承它，否则绝对上限失效。 */ Instant sessionStart,
                                   /** 首登强制改密：true 时 AuthInterceptor 仅放行改密端点（登录/登出等在 /auth/** 免登录区）。 */ boolean mustChangePassword) {}

    public static class InvalidSessionTokenException extends RuntimeException {
        /** 会话被拒的成因（CB-070：让端点能各说各话，而不是压成一句「登录已失效」）。 */
        private final SessionReject reason;

        public InvalidSessionTokenException(String message) {
            this(message, SessionReject.UNSPECIFIED);
        }

        public InvalidSessionTokenException(String message, SessionReject reason) {
            super(message);
            this.reason = reason;
        }

        public SessionReject reason() {
            return reason;
        }
    }

    public enum SessionReject {
        MISSING_BOOT,
        BOOT_CHANGED,
        REVOKED,
        EXPIRED_BEYOND_GRACE,
        /** P1-9：从首次登录算起已超过 max-session-seconds。 */ SESSION_LIFETIME_EXCEEDED,
        /** P1-10：该用户的会话纪元已变（改密/重置/封禁/注销），旧 token 一律作废。 */ USER_EPOCH_CHANGED,
        SCOPE_DENIED,
        UNSPECIFIED
    }
}
