package com.aicabinet.trade.service;

import com.aicabinet.common.dto.LoginResponse;
import com.aicabinet.common.dto.TwoFactorStatusDto;
import com.aicabinet.common.dto.TwoFactorEnrollDto;
import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.LoginThrottleService;
import com.aicabinet.trade.auth.TotpService;
import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.domain.OpsTwoFactorRecoveryCode;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsTwoFactorRecoveryCodeMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * 运营账号双因子认证（TOTP）：绑定、确认、登录校验、后备码、关闭。
 *
 * <p>V623：TOTP secret 不再明文落库——{@code user_info.totp_secret} 存
 * {@link PayoutFieldCipher} 的 AES-256-GCM 密文（与收款账户同一组件/同一密钥
 * {@code AICABINET_PAYOUT_ENCRYPTION_KEY}，密钥缺失 fail-closed 绝不降级明文）。
 * 明文只在 enroll 响应（给运营扫码绑定）与校验瞬间出现。存量明文行由启动时
 * {@code CredentialEncryptionBackfill} 加密回填，本服务只认密文、解密失败即抛错。
 */
@Service
public class OpsTwoFactorService {

    private static final int RECOVERY_CODE_COUNT = 8;
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserInfoMapper userInfoRepository;
    private final OpsTwoFactorRecoveryCodeMapper recoveryRepository;
    private final TotpService totpService;
    private final JwtService jwtService;
    private final AuthService authService;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;
    private final LoginThrottleService loginThrottleService;
    private final byte[] recoveryPepper;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final PayoutFieldCipher totpSecretCipher;

    public OpsTwoFactorService(UserInfoMapper userInfoRepository,
                               OpsTwoFactorRecoveryCodeMapper recoveryRepository,
                               TotpService totpService,
                               JwtService jwtService,
                               AuthService authService,
                               DistributedLockService distributedLockService,
                               AuthProperties authProperties,
                               AdminAuditService auditService,
                               LoginThrottleService loginThrottleService,
                               org.springframework.security.crypto.password.PasswordEncoder passwordEncoder,
                               PayoutFieldCipher totpSecretCipher) {
        this.userInfoRepository = userInfoRepository;
        this.recoveryRepository = recoveryRepository;
        this.totpService = totpService;
        this.jwtService = jwtService;
        this.authService = authService;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
        this.loginThrottleService = loginThrottleService;
        this.passwordEncoder = passwordEncoder;
        this.totpSecretCipher = totpSecretCipher;
        String secret = authProperties == null ? null : authProperties.jwtSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("aicabinet.auth.jwt-secret required for 2FA recovery hash");
        }
        this.recoveryPepper = secret.getBytes(StandardCharsets.UTF_8);
    }

    @Transactional
    public TwoFactorEnrollDto enroll(Long operatorId, String password) {
        // 绑定下发密钥并作废旧后备码，与 confirm/disable 同口径先验当前密码（锁外）
        verifyStepUpPassword(operatorId, password);
        return runWithTwoFactorLock(operatorId, () -> doEnroll(operatorId));
    }

    private TwoFactorEnrollDto doEnroll(Long operatorId) {
        UserInfo user = requireOperatorUserForUpdate(operatorId);
        if (user.isTotpEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "双因子认证已启用，请先关闭后重新绑定");
        }
        String plainSecret;
        if (user.getTotpSecret() == null || user.getTotpSecret().isBlank()) {
            plainSecret = totpService.generateSecret();
            // V623：落库只存密文；密钥未配置时 encrypt 直接抛错（fail-closed，不明文落库）
            user.setTotpSecret(totpSecretCipher.encrypt(plainSecret));
            userInfoRepository.save(user);
        } else {
            // 未确认的待绑定 secret 复用：库里是密文，解密后回给运营继续扫码
            plainSecret = totpSecretCipher.decrypt(user.getTotpSecret());
        }
        recoveryRepository.deleteByUserId(operatorId);
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODE_COUNT; i++) {
            String code = formatRecoveryCode();
            OpsTwoFactorRecoveryCode row = new OpsTwoFactorRecoveryCode();
            row.setUserId(operatorId);
            row.setCodeHash(hashRecoveryCode(operatorId, normalizeRecoveryCode(code)));
            row.setUsed(false);
            row.setCreatedAt(Instant.now());
            recoveryRepository.insert(row);
            codes.add(code);
        }
        // 绑定下发密钥/作废旧后备码同样留痕（不落 secret/后备码）
        auditService.appendLog(operatorId, "OPS_2FA_ENROLL", "USER", String.valueOf(operatorId), null);
        return new TwoFactorEnrollDto(
                plainSecret,
                totpService.otpauthUri(plainSecret, user.getPhoneNumber()),
                codes);
    }

    @Transactional(readOnly = true)
    /**
     * 高危动作 TOTP 二次确认（V639 危险配置破窗）：须已绑定并启用 2FA，动态码一次性消费。
     * 未绑定直接拒绝——破窗不能退化为「没绑 2FA 的超管单人直改」，须先在个人中心绑定。
     */
    public void verifyStepUpTotp(Long operatorId, String code) {
        UserInfo user = requireOperatorUser(operatorId);
        if (!user.isTotpEnabled() || user.getTotpSecret() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "破窗须先绑定并启用双因子认证（TOTP），请在个人中心完成绑定后再试");
        }
        // 与登录 TOTP 同一失败预算（MA-320 口径，2026-12-25 审查补齐）：破窗是
        // 超管单人改危险配置的最后一道门，6 位码无失败计数可被会话劫持者穷举。
        String phone = user.getPhoneNumber();
        if (loginThrottleService.isLocked(phone)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "动态码失败次数过多，请稍后再试");
        }
        if (!totpService.verifyAndConsume(plainTotpSecret(user), code, String.valueOf(operatorId))) {
            loginThrottleService.recordFailure(phone);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "动态码不正确或已使用");
        }
        loginThrottleService.clearFailures(phone);
    }

    @Transactional(readOnly = true)
    public TwoFactorStatusDto status(Long operatorId) {
        UserInfo user = requireOperatorUser(operatorId);
        return new TwoFactorStatusDto(user.isTotpEnabled());
    }

    @Transactional
    public void confirm(Long operatorId, String code, String password) {
        // §04#13：密码 step-up 在拿 2FA 锁之前做——验证失败不占锁、不进审计
        verifyStepUpPassword(operatorId, password);
        runWithTwoFactorLock(operatorId, () -> {
            doConfirm(operatorId, code);
            return null;
        });
    }

    private void doConfirm(Long operatorId, String code) {
        UserInfo user = requireOperatorUserForUpdate(operatorId);
        if (user.isTotpEnabled()) {
            // 不得假成功：已启用时任意动态码都报成功会误导用户以为换绑完成
            throw new ResponseStatusException(HttpStatus.CONFLICT, "双因子认证已启用，请先关闭后重新绑定");
        }
        if (user.getTotpSecret() == null
                || !totpService.verifyAndConsume(plainTotpSecret(user), code, String.valueOf(operatorId))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "动态码不正确");
        }
        user.setTotpEnabled(true);
        userInfoRepository.save(user);
        // MA-072：2FA 开关是账号接管的最后一道门，开启/关闭都必须留痕（不落 secret/token）
        auditService.appendLog(operatorId, "OPS_2FA_ENABLE", "USER", String.valueOf(operatorId), null);
    }

    /**
     * 动态码完成登录。
     *
     * <p>🔴 MA-320（2026-11-17 对抗验证轮）：修前这条链**零失败计数**——密码已经通过（challenge token
     * 是密码登录发的）之后，攻击者可以对着 6 位 TOTP 反复试，窗口内穷举成功即完成账号接管，
     * 而 2FA 正是 MA-072 认定的「账号接管最后一道门」。现在复用
     * {@link LoginThrottleService} 的**同一份**按手机号预算（与密码爆破计数合并，
     * 免得攻击者换个入口就换新配额）：先判锁定，错一次记一次，成功清零。</p>
     *
     * <p>计数在 {@code runWithTwoFactorLock} 内做，避免并发试码时 Redis 计数与校验交错。
     * 本方法刻意**不带** {@code @Transactional}（原来是 readOnly）：里面只有一次账号读 + Redis 计数，
     * 把锁包进事务正是 MA-313 记过的形态——没有 DB 写就不需要事务。</p>
     */
    public LoginResponse verifyChallenge(String challengeToken, String code) {
        Long userId = validateChallenge(challengeToken);
        LoginResponse response = runWithTwoFactorLock(userId, () -> doVerifyChallenge(userId, code));
        // challenge 一次性：成功后立即吊销，5 分钟窗口内不得凭下一周期码/后备码再登一次
        jwtService.revokeTokenQuietly(challengeToken);
        return response;
    }

    /** challenge 过期/签名坏/已吊销统一 401 可懂文案，不让 JWT 异常冒成 500。 */
    private Long validateChallenge(String challengeToken) {
        try {
            return jwtService.validateChallengeToken(challengeToken);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "登录状态已失效，请重新登录", e);
        }
    }

    private LoginResponse doVerifyChallenge(Long userId, String code) {
        UserInfo user = requireOperatorUser(userId);
        String phone = user.getPhoneNumber();
        if (loginThrottleService.isLocked(phone)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "登录失败次数过多，请稍后重新登录");
        }
        if (!user.isTotpEnabled()) {
            // challenge 发出后 2FA 被关闭等竞态：不是动态码错，不计失败预算
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "双因子认证未启用，请重新登录");
        }
        // P2（2026-12-05）：一次性消费——同一码在 ±1 窗口内重复提交一律拒，堵「截获后重放」。
        if (totpService.verifyAndConsume(plainTotpSecret(user), code, String.valueOf(userId))) {
            loginThrottleService.clearFailures(phone);
            return authService.finalizeTwoFactorLogin(userId);
        }
        loginThrottleService.recordFailure(phone);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "动态码不正确");
    }

    /**
     * 后备码完成登录。
     *
     * <p>MA-320 刻意**不**把后备码接进 {@code LoginThrottleService} 计数：后备码是 15 位（另加 2 个连字符）
     * （{@link #RECOVERY_ALPHABET} 31 字符集）且**一次一密**（命中即置 used），穷举不可行；
     * 把它计入同一预算只会让连打错三次后备码的正常运营被锁在登录门外。</p>
     */
    @Transactional
    public LoginResponse verifyRecovery(String challengeToken, String recoveryCode) {
        Long userId = validateChallenge(challengeToken);
        LoginResponse response = runWithTwoFactorLock(userId, () -> doVerifyRecovery(userId, recoveryCode));
        jwtService.revokeTokenQuietly(challengeToken);
        return response;
    }

    private LoginResponse doVerifyRecovery(Long userId, String recoveryCode) {
        UserInfo user = requireOperatorUserForUpdate(userId);
        if (!user.isTotpEnabled()) {
            // 未确认绑定时 enroll 已预生成后备码，未启用不得凭后备码完成登录
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "双因子认证未启用，请重新登录");
        }
        String hash = hashRecoveryCode(userId, normalizeRecoveryCode(recoveryCode));
        OpsTwoFactorRecoveryCode row = recoveryRepository.findByUserId(userId).stream()
                .filter(r -> !r.isUsed() && constantTimeEquals(r.getCodeHash(), hash))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "后备码不正确或已使用"));
        row.setUsed(true);
        recoveryRepository.updateById(row);
        // 后备码登录成功同样清失败预算，避免动态码连错后靠后备码进来、下次仍被锁
        loginThrottleService.clearFailures(user.getPhoneNumber());
        return authService.finalizeTwoFactorLogin(userId);
    }

    @Transactional
    public void disable(Long operatorId, String code, String password) {
        // §04#13：关闭 2FA 是攻击者最想要的一步，密码 step-up 必须同样过
        verifyStepUpPassword(operatorId, password);
        runWithTwoFactorLock(operatorId, () -> {
            doDisable(operatorId, code);
            return null;
        });
    }

    private void doDisable(Long operatorId, String code) {
        UserInfo user = requireOperatorUserForUpdate(operatorId);
        if (!user.isTotpEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "双因子认证未启用");
        }
        if (!totpService.verifyAndConsume(plainTotpSecret(user), code, String.valueOf(operatorId))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "动态码不正确");
        }
        user.setTotpEnabled(false);
        user.setTotpSecret(null);
        // M01：save→updateById 默认忽略 null 列，totp_secret 清不掉；改用显式 set(null) 的 wrapper 更新
        userInfoRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<UserInfo>lambdaUpdate()
                .eq(UserInfo::getUserId, operatorId)
                .set(UserInfo::isTotpEnabled, false)
                .set(UserInfo::getTotpSecret, null)
                .set(UserInfo::getUpdatedAt, Instant.now()));
        auditService.appendLog(operatorId, "OPS_2FA_DISABLE", "USER", String.valueOf(operatorId), null);
        recoveryRepository.deleteByUserId(operatorId);
    }

    /**
     * §04#13（2026-12-06）：2FA confirm/disable 的当前密码 step-up。
     * 原先只验 6 位动态码——会话被劫持后攻击者不需要密码就能把 2FA 关掉/换成自己的
     * （动态码在攻击者手机上），2FA 反而变成「接管后快速落锁」的工具。
     * 动态码（持有物）+ 密码（记忆物）双因子齐过才允许改 2FA 状态。
     * 密码错误与「用户不存在」统一 403，不区分（防枚举）。
     */
    /** 库里 totp_secret 是密文（V623），校验瞬间解密；解密失败抛错不放行（fail-closed）。 */
    private String plainTotpSecret(UserInfo user) {
        return totpSecretCipher.decrypt(user.getTotpSecret());
    }

    private void verifyStepUpPassword(Long operatorId, String password) {
        UserInfo user = userInfoRepository.findById(operatorId).orElse(null);
        if (user == null || !OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅运营账号可使用双因子认证");
        }
        String phone = user.getPhoneNumber();
        // 与登录同一失败预算：会话被劫持后不得无限猜当前密码去关/换 2FA
        if (loginThrottleService.isLocked(phone)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "失败次数过多，请稍后再试");
        }
        String hash = user.getPasswordHash();
        if (password == null || password.isBlank() || hash == null || hash.isBlank()
                || !passwordEncoder.matches(password, hash)) {
            if (password != null && !password.isBlank()) {
                loginThrottleService.recordFailure(phone);
            }
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前密码不正确");
        }
    }

    private UserInfo requireOperatorUser(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在"));
        // 与登录 requireOperator 同判据（accountType 优先、号段回退）：只看号段会把
        // accountType=OPERATOR 但 id 在号段外的账号锁在 2FA 门外、或放行号段内消费者
        if (!OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅运营账号可使用双因子认证");
        }
        return user;
    }

    private UserInfo requireOperatorUserForUpdate(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        UserInfo user = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在"));
        if (!OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅运营账号可使用双因子认证");
        }
        return user;
    }

    static String opsTwoFactorLockKey(Long userId) {
        return "ops:2fa:" + userId;
    }

    private <T> T runWithTwoFactorLock(Long userId, java.util.function.Supplier<T> action) {
        String key = opsTwoFactorLockKey(userId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "双因子认证处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private String formatRecoveryCode() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 15; i++) {
            if (i > 0 && i % 5 == 0) {
                sb.append('-');
            }
            sb.append(RECOVERY_ALPHABET.charAt(RANDOM.nextInt(RECOVERY_ALPHABET.length())));
        }
        return sb.toString();
    }

    private static String normalizeRecoveryCode(String code) {
        return code == null ? "" : code.toUpperCase().replace("-", "").replace(" ", "").trim();
    }

    /** HMAC-SHA256(jwt-secret, userId:code)，服务端 pepper，避免仅靠 userId 的可预测哈希。 */
    private String hashRecoveryCode(Long userId, String normalizedCode) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(recoveryPepper, "HmacSHA256"));
            byte[] digest = mac.doFinal((userId + ":" + normalizedCode).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] left = a.getBytes(StandardCharsets.UTF_8);
        byte[] right = b.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(left, right);
    }
}
