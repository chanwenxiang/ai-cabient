package com.aicabinet.trade.service;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.domain.AccountDeletionRecord;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.AccountDeletionRecordMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/**
 * 注销重注册新人冷却（第二轮审查 #13）：注销时记录手机号/微信 openid 的哈希
 * 与注销时间（不存明文，见 V606 account_deletion_record）；冷却期内（默认 180 天，
 * system_config {@code account.delete.newcomer_cooldown_days} 可调）同一标识重注册
 * 不视为新人——邀请绑定与新人券发放处拦截（MemberInviteService）。
 *
 * <p>口径说明：哈希带类型前缀（phone:/wx_openid:）防跨类型碰撞；手机号先归一化
 * （去非数字、去 +86 前缀）再哈希，避免同一号码不同写法绕过。冷却只影响新人权益，
 * 不限制正常注册/登录/消费。无手机号账号以 openid 哈希兜底判定。
 *
 * <p>哈希形态（橙项B-4）：新写入为 HMAC-SHA256(pepper=JWT_SECRET,
 * "account-deletion:v2:phone:"+标识) hex，与短信验证码/2FA 恢复码同一 pepper 口径
 * （V623）。手机号空间仅约 10^10，无盐 SHA-256 拖库后可离线全量反查；pepper 不落库，
 * 拖库者无密钥无法穷举。等值查询要求确定性哈希，故不用逐行随机盐。
 * 存量无盐 SHA-256 行（V606 上线至本修复之间）冷却判定双读兼容：HMAC 与旧哈希
 * 任一命中即在冷却；新写入只写 HMAC，旧行随冷却期满自然失效。
 * 注意：轮换 JWT_SECRET 后旧 HMAC 行无法再命中（与短信码 pepper 同约束），
 * 轮换前须评估冷却窗口内注销记录的失效影响。pepper 缺失时 fail-closed 抛错，
 * 绝不降级为无盐哈希静默落库。
 */
@Service
public class NewcomerCooldownService {

    public static final String KEY_COOLDOWN_DAYS = "account.delete.newcomer_cooldown_days";
    public static final int DEFAULT_COOLDOWN_DAYS = 180;

    public static final String TYPE_PHONE = "PHONE";
    public static final String TYPE_WX_OPENID = "WX_OPENID";

    private final AccountDeletionRecordMapper deletionRecordRepository;
    private final SystemConfigService systemConfigService;
    private final UserInfoMapper userInfoRepository;
    private final AuthProperties authProperties;

    public NewcomerCooldownService(AccountDeletionRecordMapper deletionRecordRepository,
                                   SystemConfigService systemConfigService,
                                   UserInfoMapper userInfoRepository,
                                   AuthProperties authProperties) {
        this.deletionRecordRepository = deletionRecordRepository;
        this.systemConfigService = systemConfigService;
        this.userInfoRepository = userInfoRepository;
        this.authProperties = authProperties;
    }

    public int cooldownDays() {
        int days = systemConfigService.getInt(KEY_COOLDOWN_DAYS, DEFAULT_COOLDOWN_DAYS);
        return days > 0 ? days : DEFAULT_COOLDOWN_DAYS;
    }

    /** 注销落库前调用（标识尚未匿名化清空时）：每个非空标识写一行 HMAC 哈希留痕。 */
    public void recordDeletion(Long userId, String phoneNumber, String wxOpenId, Instant deletedAt) {
        Instant at = deletedAt != null ? deletedAt : Instant.now();
        insertIfPresent(userId, TYPE_PHONE, hashPhone(phoneNumber), at);
        insertIfPresent(userId, TYPE_WX_OPENID, hashWxOpenId(wxOpenId), at);
    }

    private void insertIfPresent(Long userId, String type, String hash, Instant at) {
        if (hash == null) {
            return;
        }
        AccountDeletionRecord row = new AccountDeletionRecord();
        row.setUserId(userId);
        row.setIdentityType(type);
        row.setIdentityHash(hash);
        row.setDeletedAt(at);
        deletionRecordRepository.insert(row);
    }

    public boolean isPhoneInCooldown(String phoneNumber) {
        return isInCooldown(TYPE_PHONE, hashPhone(phoneNumber), legacyHashPhone(phoneNumber));
    }

    public boolean isWxOpenIdInCooldown(String wxOpenId) {
        return isInCooldown(TYPE_WX_OPENID, hashWxOpenId(wxOpenId), legacyHashWxOpenId(wxOpenId));
    }

    /** 按当前账号的手机号/openid 判定（新人权益发放处用）。查不到用户按不在冷却处理。 */
    public boolean isUserInCooldown(Long userId) {
        if (userId == null) {
            return false;
        }
        UserInfo user = userInfoRepository.findById(userId).orElse(null);
        if (user == null) {
            return false;
        }
        return isPhoneInCooldown(user.getPhoneNumber())
                || isWxOpenIdInCooldown(user.getWxOpenId());
    }

    /** HMAC 新行与无盐旧行双读：取两者最近注销时间判定冷却。 */
    private boolean isInCooldown(String type, String hash, String legacyHash) {
        if (hash == null && legacyHash == null) {
            return false;
        }
        Instant latest = null;
        if (hash != null) {
            latest = deletionRecordRepository.findLatestDeletedAt(type, hash);
        }
        if (legacyHash != null && !legacyHash.equals(hash)) {
            Instant legacyLatest = deletionRecordRepository.findLatestDeletedAt(type, legacyHash);
            if (legacyLatest != null && (latest == null || legacyLatest.isAfter(latest))) {
                latest = legacyLatest;
            }
        }
        if (latest == null) {
            return false;
        }
        return latest.plus(Duration.ofDays(cooldownDays())).isAfter(Instant.now());
    }

    /** HMAC-SHA256(pepper=JWT_SECRET) 哈希（新写入形态）。 */
    String hashPhone(String phoneNumber) {
        String normalized = normalizePhone(phoneNumber);
        return normalized == null ? null : hmacHex("account-deletion:v2:phone:" + normalized);
    }

    String hashWxOpenId(String wxOpenId) {
        if (wxOpenId == null || wxOpenId.isBlank()) {
            return null;
        }
        return hmacHex("account-deletion:v2:wx_openid:" + wxOpenId.trim());
    }

    /** 存量无盐 SHA-256 哈希（仅冷却判定双读兼容，禁止新写入）。 */
    static String legacyHashPhone(String phoneNumber) {
        String normalized = normalizePhone(phoneNumber);
        return normalized == null ? null : sha256Hex("phone:" + normalized);
    }

    static String legacyHashWxOpenId(String wxOpenId) {
        if (wxOpenId == null || wxOpenId.isBlank()) {
            return null;
        }
        return sha256Hex("wx_openid:" + wxOpenId.trim());
    }

    static String normalizePhone(String phoneNumber) {
        if (phoneNumber == null) {
            return null;
        }
        String digits = phoneNumber.replaceAll("\\D", "");
        if (digits.length() == 13 && digits.startsWith("86")) {
            digits = digits.substring(2);
        }
        return digits.isEmpty() ? null : digits;
    }

    private String hmacHex(String input) {
        String pepper = authProperties == null ? null : authProperties.jwtSecret();
        if (pepper == null || pepper.isBlank()) {
            throw new IllegalStateException(
                    "JWT_SECRET 未配置：注销标识哈希拒绝降级为无盐 SHA-256");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
