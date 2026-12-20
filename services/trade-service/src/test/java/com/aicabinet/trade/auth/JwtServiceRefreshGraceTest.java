package com.aicabinet.trade.auth;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.support.ServerBootMarker;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * refresh 过期宽限期（validateForRefresh）行为：
 * 过期在宽限内可换新 / 超宽限期拒绝 / 已吊销拒绝 / 业务接口仍拒绝过期 token。
 */
@ExtendWith(MockitoExtension.class)
class JwtServiceRefreshGraceTest {

    private static final String SECRET = "unit-test-jwt-secret-key-32bytes!!";
    private static final long BOOT = 1728800000000L;
    private static final long GRACE_SECONDS = 3600L;

    @Mock private ServerBootMarker serverBootMarker;
    @Mock private SessionRevocationService sessionRevocationService;

    private JwtService jwtService;
    private SecretKey key;

    @BeforeEach
    void setUp() {
        AuthProperties props = new AuthProperties(
                SECRET, 1800L, true, false, 5, 15, null, GRACE_SECONDS,
                AuthProperties.DEFAULT_MAX_SESSION_SECONDS);
        jwtService = new JwtService(props, serverBootMarker, sessionRevocationService);
        key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        lenient().when(serverBootMarker.epochMillis()).thenReturn(BOOT);
        lenient().when(sessionRevocationService.isRevoked(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(false);
    }

    /** 手工签发一个 boot 匹配、过期 offsetSeconds 秒的会话 token。 */
    private String expiredToken(long offsetSeconds, String jti) {
        Instant now = Instant.now();
        return Jwts.builder()
                .id(jti)
                .subject("13800138001")
                .claim("boot", BOOT)
                .claim("scope", "session")
                .issuedAt(Date.from(now.minusSeconds(offsetSeconds + 60)))
                .expiration(Date.from(now.minusSeconds(offsetSeconds)))
                .signWith(key)
                .compact();
    }

    @Test
    void validateForRefresh_expiredWithinGrace_succeeds() {
        String token = expiredToken(300, "jti-grace-ok"); // 过期 5 分钟 < 1h 宽限

        JwtService.SessionPrincipal principal = jwtService.validateForRefresh(token);

        assertEquals(13800138001L, principal.userId());
        assertEquals("jti-grace-ok", principal.jti());
    }

    @Test
    void validateForRefresh_expiredBeyondGrace_rejected() {
        String token = expiredToken(GRACE_SECONDS + 60, "jti-grace-out"); // 过期 1h+1min

        JwtService.InvalidSessionTokenException ex =
                assertThrows(JwtService.InvalidSessionTokenException.class,
                        () -> jwtService.validateForRefresh(token));
        // CB-070：refresh 端点靠这个成因出「超过有效期」的话术，别压成一句「登录已失效」
        assertEquals(JwtService.SessionReject.EXPIRED_BEYOND_GRACE, ex.reason());
    }

    @Test
    void validateForRefresh_revokedJti_rejectedEvenWithinGrace() {
        String token = expiredToken(60, "jti-revoked");
        when(sessionRevocationService.isRevoked("jti-revoked")).thenReturn(true);

        JwtService.InvalidSessionTokenException ex =
                assertThrows(JwtService.InvalidSessionTokenException.class,
                        () -> jwtService.validateForRefresh(token));
        assertEquals(JwtService.SessionReject.REVOKED, ex.reason());
    }

    /**
     * boot 不匹配仍拒绝。2026-10-27 拍板 B 后，boot 是**集群会话纪元**（Redis）而非进程启动时刻：
     * 常规发版/重启不再走到这里，只有运维删掉纪元键（全员下线）或 token 由另一套环境签发才会。
     */
    @Test
    void validateForRefresh_bootMismatch_rejected() {
        Instant now = Instant.now();
        String token = Jwts.builder()
                .id(UUID.randomUUID().toString().replace("-", ""))
                .subject("13800138001")
                .claim("boot", BOOT - 1)
                .claim("scope", "session")
                .issuedAt(Date.from(now.minusSeconds(120)))
                .expiration(Date.from(now.minusSeconds(60)))
                .signWith(key)
                .compact();

        JwtService.InvalidSessionTokenException ex =
                assertThrows(JwtService.InvalidSessionTokenException.class,
                        () -> jwtService.validateForRefresh(token));
        assertEquals(JwtService.SessionReject.BOOT_CHANGED, ex.reason());
    }

    @Test
    void validateAndGetPrincipal_expiredToken_stillRejected() {
        // 业务接口路径不变：过期 token 一律拒绝（只能走 refresh 换新）
        String token = expiredToken(60, "jti-biz");

        assertThrows(ExpiredJwtException.class,
                () -> jwtService.validateAndGetPrincipal(token));
    }

    @Test
    void validateForRefresh_unexpiredToken_stillWorks() {
        String token = jwtService.createToken(13800138001L);

        JwtService.SessionPrincipal principal = jwtService.validateForRefresh(token);

        assertEquals(13800138001L, principal.userId());
        assertTrue(principal.expiresAt().isAfter(Instant.now()));
    }

    @Test
    void revokeTokenQuietly_expiredWithinGrace_passesGraceToRevocation() {
        // e2e-4 实证缺口：过期 token 的 revoke 若不带 grace，黑名单写不进去 ⇒ 轮换/登出拦不住宽限窗口重放
        String token = expiredToken(60, "jti-grace-revoke");

        jwtService.revokeTokenQuietly(token);

        org.mockito.Mockito.verify(sessionRevocationService).revoke(
                org.mockito.ArgumentMatchers.eq("jti-grace-revoke"),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(GRACE_SECONDS));
    }

    // —— P1-9：会话绝对上限 ————————————————————————————————————————————

    /**
     * 🔴 P1-9 主判据：从**首次登录**算起超过 {@code max-session-seconds} ⇒ refresh 必须拒。
     *
     * <p>缺陷形态：`validateForRefresh` 只判「单 token 过期是否在宽限期内」，而 refresh 每次都发
     * 新 token、新 token 又有新宽限窗口 ⇒ 泄露的 Bearer token 每 7 天刷一次即可**永久**保持会话，
     * 服务端也答不出「这个账号最长能在线多久」。
     *
     * <p>为什么这条必须靠 sst 而不是 iat：iat 在每次 refresh 时都被重置成「现在」，
     * 用它判绝对上限等于永远判不出来。
     */
    @Test
    void validateForRefresh_sessionBeyondAbsoluteLifetime_rejected() {
        Instant sessionStart = Instant.now()
                .minusSeconds(AuthProperties.DEFAULT_MAX_SESSION_SECONDS + 60);
        // token 本身没过期（exp = now+1800），只有「会话起点」越界
        String token = jwtService.createToken(13800138001L, "CONSUMER", sessionStart);

        JwtService.InvalidSessionTokenException ex = assertThrows(
                JwtService.InvalidSessionTokenException.class,
                () -> jwtService.validateForRefresh(token));

        assertEquals(JwtService.SessionReject.SESSION_LIFETIME_EXCEEDED, ex.reason(),
                "超过绝对会话寿命必须用独立成因拒绝（不能混进宽限期/纪元/吊销）");
    }

    /** 会话起点在上限内 ⇒ 照常放行（别把正常用户挡在外面）。 */
    @Test
    void validateForRefresh_sessionWithinAbsoluteLifetime_succeeds() {
        Instant sessionStart = Instant.now().minusSeconds(3600);
        String token = jwtService.createToken(13800138001L, "CONSUMER", sessionStart);

        JwtService.SessionPrincipal principal = jwtService.validateForRefresh(token);

        assertEquals(13800138001L, principal.userId());
    }

    /**
     * 🔴 P1-9 另一半：refresh **必须继承 sst**，不能重置。
     *
     * <p>如果只加校验、不加继承，每次 refresh 都会把会话起点刷新成「现在」⇒ 绝对上限永远撞不到，
     * 等于没修。这条钉的是「继承」这个动作本身。
     */
    @Test
    void refreshSession_inheritsSessionStart() {
        Instant sessionStart = Instant.now().minusSeconds(7200);
        String token = jwtService.createToken(13800138001L, "CONSUMER", sessionStart);

        JwtService.SessionPrincipal principal = jwtService.validateForRefresh(token);

        // sst 是毫秒精度，允许 1ms 抖动
        long delta = Math.abs(principal.sessionStart().toEpochMilli() - sessionStart.toEpochMilli());
        assertTrue(delta <= 1,
                "refresh 必须继承原 token 的会话起点（实测差 " + delta + " ms），否则绝对上限失效");
    }

    // —— P1-10：按用户吊销（会话纪元）————————————————————————————————

    /**
     * 🔴 P1-10 主判据：用户会话纪元变了 ⇒ 旧 token 一律作废。
     *
     * <p>缺陷形态：全仓只有「按 jti 吊销」，不存在按用户吊销 ⇒ 改密/重置/封禁/注销之后，
     * 攻击者的会话仍能用满 30 分钟（配合 P1-9 还能自己续期）。改密本该是「账号可能已被接管」
     * 的应急动作，却踢不掉任何既有会话。
     *
     * <p>判据靠 token 里的 {@code ue} 与 Redis 当前纪元比对：签发时是 0、改密后 Redis 变 1 ⇒ 拒。
     */
    @Test
    void validate_afterUserEpochBumped_rejectsExistingToken() {
        // 签发时纪元=0（且 boot 从 mock 取）
        org.mockito.Mockito.when(sessionRevocationService.currentUserEpoch(13800138001L))
                .thenReturn(0L, 1L);
        String token = jwtService.createToken(13800138001L, "CONSUMER");

        JwtService.InvalidSessionTokenException ex = assertThrows(
                JwtService.InvalidSessionTokenException.class,
                () -> jwtService.validateAndGetPrincipal(token));

        assertEquals(JwtService.SessionReject.USER_EPOCH_CHANGED, ex.reason(),
                "改密/封禁后旧 token 必须以独立成因被拒（不能混进 REVOKED/EXPIRED）");
    }

    /** 纪元未变 ⇒ 正常放行（bump 不该误伤同代 token）。 */
    @Test
    void validate_userEpochUnchanged_passes() {
        org.mockito.Mockito.when(sessionRevocationService.currentUserEpoch(13800138001L))
                .thenReturn(3L, 3L);
        String token = jwtService.createToken(13800138001L, "CONSUMER");

        JwtService.SessionPrincipal principal = jwtService.validateAndGetPrincipal(token);

        assertEquals(13800138001L, principal.userId());
    }

    /** 首登强制改密 claim：createToken(...,true) 编入 mc，validate 解出 mustChangePassword=true；false 时不带。 */
    @Test
    void createToken_mustChangeClaim_roundTrips() {
        org.mockito.Mockito.when(sessionRevocationService.currentUserEpoch(100000001L))
                .thenReturn(0L, 0L, 0L, 0L);

        String mcToken = jwtService.createToken(100000001L, "OPERATOR", null, true);
        assertTrue(jwtService.validateAndGetPrincipal(mcToken).mustChangePassword());

        String cleanToken = jwtService.createToken(100000001L, "OPERATOR", null, false);
        assertEquals(false, jwtService.validateAndGetPrincipal(cleanToken).mustChangePassword());
    }
}
