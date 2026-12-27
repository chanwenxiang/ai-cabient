package com.aicabinet.trade.auth;

import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;

/**
 * RFC 6238 TOTP（HMAC-SHA1、6 位、30 秒步长、±1 窗口），不引入外部依赖。
 */
@Component
public class TotpService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SECRET_BYTES = 20;
    private static final long STEP_SECONDS = 30;
    private static final int WINDOW = 1;
    private static final int CODE_DIGITS = 6;
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    /** 已消费 counter 的 key 前缀；TTL 覆盖整个 ±1 窗口（3 步）。 */
    private static final String USED_KEY_PREFIX = "totp:used:";
    private static final long CONSUME_TTL_SECONDS = 3L * STEP_SECONDS;

    private final RedissonClient redissonClient;

    public TotpService(RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    public String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return base32Encode(bytes);
    }

    public String otpauthUri(String secret, String account) {
        // label 前缀须与 issuer 一致，部分验证器不一致时警告/拒绝；账号为空不拼 "null"
        String label = "AI开门柜:" + (account == null || account.isBlank() ? "运营账号" : account.trim());
        return "otpauth://totp/" + percentEncode(label)
                + "?secret=" + secret
                + "&issuer=" + percentEncode("AI开门柜")
                + "&digits=" + CODE_DIGITS
                + "&period=" + STEP_SECONDS;
    }

    public boolean verify(String secret, String code) {
        return matchCounter(secret, code) != null;
    }

    /**
     * P2（CODE_REVIEW_2026-12 §04，2026-12-05）：校验并**消费**——同一 subject 的同一 counter
     * 只能成功一次，阻断 ±1 窗口（90 秒）内的重放。
     *
     * <p>原实现只做「码是否匹配」：截获一次动态码后，在窗口内可反复用它完成登录 / 开关 2FA，
     * 而这正是 MA-072 认定的「账号接管最后一道门」。窗口 90 秒足够一次重放。
     *
     * <p>消费记账放 Redis 而不是进程内 Map：trade 默认 2 副本，进程内去重等于没去重。
     * 用 {@code compareAndSet} 而非 set：两个并发请求只有一个能把 counter 推进（另一个 CAS 失败）。
     * 只允许 counter 前进（{@code prev >= matched} 直接拒），顺带挡住「时钟回拨后旧码复活」。
     */
    public boolean verifyAndConsume(String secret, String code, String subject) {
        if (redissonClient == null) {
            throw new IllegalStateException("TotpService 未注入 RedissonClient，无法保证动态码一次性");
        }
        Long matched = matchCounter(secret, code);
        if (matched == null) {
            return false;
        }
        RBucket<Long> bucket = redissonClient.getBucket(USED_KEY_PREFIX + subject);
        Long prev = bucket.get();
        if (prev != null && prev >= matched) {
            return false;
        }
        if (!bucket.compareAndSet(prev, matched)) {
            return false;
        }
        bucket.expire(Duration.ofSeconds(CONSUME_TTL_SECONDS));
        return true;
    }

    /** 命中的 counter（-WINDOW..+WINDOW），不命中返回 null。抽出来是为了让「校验」与「消费」共用一次计算。 */
    Long matchCounter(String secret, String code) {
        // 身份验证器常以「123 456」分组展示，粘贴带空格不得误判动态码不正确
        String normalized = code == null ? null : code.replaceAll("\\s", "");
        if (secret == null || secret.isBlank()
                || normalized == null || !normalized.matches("\\d{" + CODE_DIGITS + "}")) {
            return null;
        }
        long counter = Instant.now().getEpochSecond() / STEP_SECONDS;
        for (long c = counter - WINDOW; c <= counter + WINDOW; c++) {
            if (constantTimeEquals(normalized, generateCode(secret, c))) {
                return c;
            }
        }
        return null;
    }

    String generateCode(String secret, long counter) {
        byte[] key = base32Decode(secret);
        byte[] msg = ByteBuffer.allocate(8).putLong(counter).array();
        byte[] hash = hmacSha1(key, msg);
        int offset = hash[hash.length - 1] & 0x0F;
        int bin = ((hash[offset] & 0x7F) << 24)
                | ((hash[offset + 1] & 0xFF) << 16)
                | ((hash[offset + 2] & 0xFF) << 8)
                | (hash[offset + 3] & 0xFF);
        int otp = bin % (int) Math.pow(10, CODE_DIGITS);
        return String.format("%0" + CODE_DIGITS + "d", otp);
    }

    private static byte[] hmacSha1(byte[] key, byte[] msg) {
        try {
            // RFC 6238 / Google Authenticator 要求 HMAC-SHA1；非通用口令哈希
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            return mac.doFinal(msg);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA1 unavailable", e);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }

    static String base32Encode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int bits = 0;
        int value = 0;
        for (byte b : data) {
            value = (value << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 5) {
                sb.append(BASE32_ALPHABET.charAt((value >>> (bits - 5)) & 0x1F));
                bits -= 5;
            }
        }
        if (bits > 0) {
            sb.append(BASE32_ALPHABET.charAt((value << (5 - bits)) & 0x1F));
        }
        return sb.toString();
    }

    static byte[] base32Decode(String secret) {
        String s = secret.toUpperCase().replace("=", "").replace(" ", "");
        int bits = 0;
        int value = 0;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            int idx = BASE32_ALPHABET.indexOf(s.charAt(i));
            if (idx < 0) {
                throw new IllegalArgumentException("invalid base32 char: " + s.charAt(i));
            }
            value = (value << 5) | idx;
            bits += 5;
            if (bits >= 8) {
                out.write((value >>> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }

    private static String percentEncode(String value) {
        StringBuilder sb = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            int v = b & 0xFF;
            if ((v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z') || (v >= '0' && v <= '9')
                    || v == '-' || v == '_' || v == '.' || v == '~' || v == ':') {
                sb.append((char) v);
            } else {
                sb.append('%').append(String.format("%02X", v));
            }
        }
        return sb.toString();
    }
}
