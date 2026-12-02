package com.aicabinet.trade.service;

import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Component
public class WeChatOfficialBindingTicketStore {

    static final Duration TTL = Duration.ofMinutes(5);
    private static final String KEY_PREFIX = "aicabinet:wechat-official:bind:v1:";
    private static final String CONSUME_LUA = """
            local raw = redis.call('get', KEYS[1])
            if not raw then return nil end
            local nonceHash = string.match(raw, '|([^|]+)$')
            if nonceHash ~= ARGV[1] then return nil end
            redis.call('del', KEYS[1])
            return raw
            """;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RedissonClient redisson;

    public WeChatOfficialBindingTicketStore(RedissonClient redisson) {
        this.redisson = redisson;
    }

    public record Issued(String ticket, long userId, String appId, Instant expireAt,
                         String browserNonceHash) {}

    public Issued issue(long userId, String appId, String browserNonce) {
        if (browserNonce == null || browserNonce.isBlank()) {
            throw new IllegalArgumentException("browser nonce required");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expireAt = Instant.now().plus(TTL);
        String nonceHash = hash(browserNonce);
        String raw = userId + "|" + appId + "|" + expireAt.toEpochMilli() + "|" + nonceHash;
        redisson.getBucket(KEY_PREFIX + hash(ticket), StringCodec.INSTANCE).set(raw, TTL);
        return new Issued(ticket, userId, appId, expireAt, nonceHash);
    }

    /** 只读查询（不消费、不校验 nonce）：web-view 桥接页用它取 ticket 归属后再换发新票。 */
    public Optional<Issued> lookup(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        Object raw = redisson.getBucket(KEY_PREFIX + hash(ticket.trim()), StringCodec.INSTANCE).get();
        if (raw == null || raw.toString().isBlank()) {
            return Optional.empty();
        }
        String[] parts = raw.toString().split("\\|", 4);
        if (parts.length != 4) {
            return Optional.empty();
        }
        try {
            long userId = Long.parseLong(parts[0]);
            Instant expireAt = Instant.ofEpochMilli(Long.parseLong(parts[2]));
            if (!expireAt.isAfter(Instant.now())) {
                return Optional.empty();
            }
            return Optional.of(new Issued(ticket.trim(), userId, parts[1], expireAt, parts[3]));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    public Optional<Issued> consume(String ticket, String browserNonce) {
        if (ticket == null || ticket.isBlank() || browserNonce == null || browserNonce.isBlank()) {
            return Optional.empty();
        }
        String raw = redisson.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE, CONSUME_LUA, RScript.ReturnType.VALUE,
                List.of(KEY_PREFIX + hash(ticket.trim())), hash(browserNonce));
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String[] parts = raw.split("\\|", 4);
        if (parts.length != 4) {
            return Optional.empty();
        }
        try {
            long userId = Long.parseLong(parts[0]);
            Instant expireAt = Instant.ofEpochMilli(Long.parseLong(parts[2]));
            if (!expireAt.isAfter(Instant.now())) {
                return Optional.empty();
            }
            return Optional.of(new Issued(ticket.trim(), userId, parts[1], expireAt, parts[3]));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static String hash(String ticket) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(ticket.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
