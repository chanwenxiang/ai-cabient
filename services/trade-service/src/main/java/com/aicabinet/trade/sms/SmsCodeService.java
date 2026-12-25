package com.aicabinet.trade.sms;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.domain.SmsVerificationCode;
import com.aicabinet.trade.mapper.SmsVerificationCodeMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

@Component
public class SmsCodeService {

    private static final Logger log = LoggerFactory.getLogger(SmsCodeService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 同一手机号发送冷却 */
    private static final Duration SEND_COOLDOWN = Duration.ofSeconds(60);
    /** 同一手机号每小时最多发送次数 */
    private static final int SEND_MAX_PER_HOUR = 5;
    private static final Duration SEND_HOUR_WINDOW = Duration.ofHours(1);
    /** 同一验证码错误次数上限后作废 */
    private static final int VERIFY_MAX_FAILURES = 5;
    private static final Duration VERIFY_FAIL_TTL = Duration.ofMinutes(10);

    private static final String SEND_COOLDOWN_KEY = "aicabinet:sms:send:cd:";
    private static final String SEND_HOUR_KEY = "aicabinet:sms:send:hr:";
    private static final String VERIFY_FAIL_KEY = "aicabinet:sms:verify:fail:";

    /** 盐长与设备结算凭据一致（DeviceSettlementCredentialService：16 字节随机盐 hex）。 */
    private static final int SALT_BYTES = 16;

    private final AuthProperties authProperties;
    private final SecurityProperties securityProperties;
    private final SmsSender smsSender;
    private final SmsVerificationCodeMapper codeRepository;
    private final RedissonClient redisson;
    /**
     * 验证码哈希 pepper（V623）：6 位码熵低，只加盐拖库后仍可离线穷举（每行 10^6 次哈希），
     * 必须叠加服务端 pepper。口径与 2FA 恢复码一致：HMAC-SHA256 以 JWT_SECRET 为密钥。
     * 轮换 JWT_SECRET 会使在途验证码（TTL 分钟级）全部失效，用户重发即可。
     */
    private final byte[] codePepper;

    public SmsCodeService(AuthProperties authProperties,
                          SecurityProperties securityProperties,
                          SmsSender smsSender,
                          SmsVerificationCodeMapper codeRepository,
                          RedissonClient redisson) {
        this.authProperties = authProperties;
        this.securityProperties = securityProperties;
        this.smsSender = smsSender;
        this.codeRepository = codeRepository;
        this.redisson = redisson;
        String secret = authProperties == null ? null : authProperties.jwtSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("aicabinet.auth.jwt-secret required for sms code hash pepper");
        }
        this.codePepper = secret.getBytes(StandardCharsets.UTF_8);
    }

    /** 第五轮路A 全局/IP 配额：setter 注入免改构造器；生产由 Spring 注入。 */
    private SmsQuotaService smsQuotaService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSmsQuotaService(SmsQuotaService smsQuotaService) {
        this.smsQuotaService = smsQuotaService;
    }

    @Transactional
    public void sendCode(String phoneNumber) {
        sendCode(phoneNumber, null);
    }

    /** 带来源 IP 的发码入口（匿名发码端点透传；IP 缺失只计全局配额）。 */
    @Transactional
    public void sendCode(String phoneNumber, String clientIp) {
        String normalized = normalizePhone(phoneNumber);
        assertSendAllowed(normalized);
        // 全局/IP 配额预留（mock 环境不烧真实配额）；发送失败回退，见下方 catch
        SmsQuotaService.Reservation quota = smsQuotaService == null
                || securityProperties.mockEnabled()
                ? null : smsQuotaService.reserve(clientIp);
        try {
            doSendCode(normalized);
        } catch (RuntimeException e) {
            if (quota != null) {
                smsQuotaService.release(quota);
            }
            throw e;
        }
        if (quota != null) {
            smsQuotaService.onSendSucceeded(quota);
        }
    }

    private void doSendCode(String normalized) {
        String code = generateCode();
        Instant expiresAt = Instant.now().plusSeconds(authProperties.sms().ttlSeconds());
        persistCode(normalized, code, expiresAt);

        if (securityProperties.mockEnabled()) {
            // L03：验证码属敏感信息，降为 debug 且只打掩码（前 2 位 + ****）
            markSendSucceeded(normalized);
            String masked = maskPhone(normalized);
            log.debug("DEV SMS code for {}: {} (hash stored in DB)", masked, maskCode(code));
            return;
        }
        // R22-2（四端审计 2026-11-12）：先发送后计额度。此前 markSendSucceeded 在 send 之前，
        // 而 Redis 冷却/小时计数不随事务回滚——provider 失败（含阿里云流控）时一条没发出去
        // 却把用户锁进 60s 冷却，连点 5 次即触发小时封禁 ⇒ 登录/开门拿不到验证码。
        // 挪到成功后：发送失败 ⇒ Redis 未动 ⇒ 用户立即可重试。
        smsSender.send(normalized, code);
        markSendSucceeded(normalized);
    }

    @Transactional
    public boolean verifyCode(String phoneNumber, String code) {
        String normalized = normalizePhone(phoneNumber);
        // dev：允许配置的万能码，便于旧脚本联调（mock-code 为空则只认 DB 中真实下发码）
        String mockCode = authProperties.sms().mockCode();
        if (securityProperties.mockEnabled()
                && mockCode != null && !mockCode.isBlank()
                && mockCode.equals(code)) {
            markLatestUsed(normalized);
            clearVerifyFailures(normalized);
            return true;
        }

        Optional<SmsVerificationCode> latest = codeRepository
                .findTopByPhoneNumberAndUsedAtIsNullOrderByCreatedAtDesc(normalized);
        if (latest.isEmpty()) {
            recordVerifyFailure(normalized);
            return false;
        }
        SmsVerificationCode entry = latest.get();
        if (entry.getExpiresAt().isBefore(Instant.now())) {
            entry.setUsedAt(Instant.now());
            codeRepository.save(entry);
            recordVerifyFailure(normalized);
            return false;
        }
        if (!matchesCode(entry, normalized, code)) {
            if (recordVerifyFailure(normalized) >= VERIFY_MAX_FAILURES) {
                entry.setUsedAt(Instant.now());
                codeRepository.save(entry);
                clearVerifyFailures(normalized);
                log.warn("sms code burned after too many failures phone={}", maskPhone(normalized));
            }
            return false;
        }
        // MA-017：条件更新抢占；抢不到说明并发请求已消费同一码 ⇒ 按失败处理，
        // 但**不计入失败次数**（不是用户输错，避免误烧下一条码）。
        if (!codeRepository.markUsedIfUnused(entry.getId())) {
            log.warn("sms code already consumed by concurrent request phone={}", maskPhone(normalized));
            return false;
        }
        clearVerifyFailures(normalized);
        return true;
    }

    /**
     * E2E/staging 探活：V623 起明文码不落库，无法再从库里读回。mock 模式下码即配置的
     * mock-code，可原样返回供旧脚本联调；非 mock（含 staging 真发码）返回 code=null，
     * 脚本须改走 mock-code 或真实短信通道，不得再依赖读库拿码。
     */
    @Transactional(readOnly = true)
    public Optional<SmsCodeSnapshot> latestActiveCode(String phoneNumber) {
        String normalized = normalizePhone(phoneNumber);
        return codeRepository.findTopByPhoneNumberAndUsedAtIsNullOrderByCreatedAtDesc(normalized)
                .filter(e -> e.getExpiresAt().isAfter(Instant.now()))
                .map(e -> new SmsCodeSnapshot(e.getPhoneNumber(),
                        securityProperties.mockEnabled() ? authProperties.sms().mockCode() : null,
                        e.getExpiresAt()));
    }

    private void assertSendAllowed(String phone) {
        RBucket<String> cooldown = redisson.getBucket(SEND_COOLDOWN_KEY + phone, StringCodec.INSTANCE);
        if (cooldown.isExists()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ApiMessages.SMS_SEND_TOO_FREQUENT);
        }
        RAtomicLong hourly = redisson.getAtomicLong(SEND_HOUR_KEY + phone);
        long count = hourly.get();
        if (count >= SEND_MAX_PER_HOUR) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ApiMessages.SMS_SEND_LIMIT);
        }
    }

    private void markSendSucceeded(String phone) {
        redisson.getBucket(SEND_COOLDOWN_KEY + phone, StringCodec.INSTANCE)
                .set("1", SEND_COOLDOWN);
        RAtomicLong hourly = redisson.getAtomicLong(SEND_HOUR_KEY + phone);
        long n = hourly.incrementAndGet();
        // n==1 与 expire 之间崩溃/断连会留下无 TTL 的永久计数键：每次发现无 TTL 都补挂，
        // 既保留固定窗口口径，又让孤儿键在下次访问时自愈（O4）。
        if (n == 1 || hourly.remainTimeToLive() < 0) {
            hourly.expire(SEND_HOUR_WINDOW);
        }
    }

    private long recordVerifyFailure(String phone) {
        RAtomicLong counter = redisson.getAtomicLong(VERIFY_FAIL_KEY + phone);
        long attempts = counter.incrementAndGet();
        if (attempts == 1 || counter.remainTimeToLive() < 0) {
            counter.expire(VERIFY_FAIL_TTL);
        }
        return attempts;
    }

    private void clearVerifyFailures(String phone) {
        redisson.getAtomicLong(VERIFY_FAIL_KEY + phone).delete();
    }

    private void persistCode(String phoneNumber, String code, Instant expiresAt) {
        String salt = randomSaltHex();
        SmsVerificationCode row = new SmsVerificationCode();
        row.setPhoneNumber(phoneNumber);
        row.setCodeSalt(salt);
        row.setCodeHash(hashCode(salt, phoneNumber, code));
        row.setExpiresAt(expiresAt);
        codeRepository.save(row);
    }

    /** 校验比对哈希：盐/哈希缺失的坏行（含 V623 前存量行）一律判失败，不回退明文比对。 */
    private boolean matchesCode(SmsVerificationCode entry, String phoneNumber, String code) {
        if (code == null || entry.getCodeSalt() == null || entry.getCodeSalt().isBlank()
                || entry.getCodeHash() == null || entry.getCodeHash().isBlank()) {
            return false;
        }
        byte[] provided = hashCode(entry.getCodeSalt(), phoneNumber, code)
                .getBytes(StandardCharsets.UTF_8);
        byte[] expected = entry.getCodeHash().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(provided, expected);
    }

    private String randomSaltHex() {
        byte[] bytes = new byte[SALT_BYTES];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /** HMAC-SHA256(pepper, salt:phone:code) hex。包级可见供单测钉住「只存哈希不存明文」。 */
    String hashCode(String saltHex, String phoneNumber, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(codePepper, "HmacSHA256"));
            byte[] digest = mac.doFinal((saltHex + ":" + phoneNumber + ":" + code)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    } 

    private void markLatestUsed(String phoneNumber) {
        codeRepository.findTopByPhoneNumberAndUsedAtIsNullOrderByCreatedAtDesc(phoneNumber)
                .ifPresent(entry -> codeRepository.markUsedIfUnused(entry.getId()));
    }

    private String generateCode() {
        if (securityProperties.mockEnabled()) {
            String mockCode = authProperties.sms().mockCode();
            if (mockCode != null && !mockCode.isBlank()) {
                return mockCode;
            }
        }
        return String.format("%06d", RANDOM.nextInt(1_000_000));
    }

    private static String normalizePhone(String phoneNumber) {
        return phoneNumber != null ? phoneNumber.trim() : "";
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return "***";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    /** 验证码日志掩码：仅保留前 2 位，避免明文进日志。 */
    private static String maskCode(String code) {
        if (code == null || code.length() <= 2) {
            return "****";
        }
        return code.substring(0, 2) + "****";
    }

    public record SmsCodeSnapshot(String phoneNumber, String code, Instant expiresAt) {}
}
