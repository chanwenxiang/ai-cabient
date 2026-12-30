package com.aicabinet.trade.support;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 客户端幂等键归一与载荷指纹（V672，口径对齐 V668 采购退货）：
 * 键 trim 后为空视为无键（旧客户端兼容），超 64 字符 400 先行拦截不截断；
 * 指纹为客户端意图字段的 SHA-256 hex，字段间以控制符分隔、null 显式标记，
 * 任一意图字段变化即异载荷（同键 409）。主体（userId/operatorId）不入指纹——
 * 唯一索引已按主体分维，同主体换设备重试应回放而非 409。
 */
public final class IdempotencyKeys {

    public static final int MAX_KEY_LENGTH = 64;

    private IdempotencyKeys() {
    }

    /** 归一幂等键：null/空白 → null（无键旧行为）；超长 400。 */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim();
        if (key.length() > MAX_KEY_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "idempotencyKey 不能超过 " + MAX_KEY_LENGTH + " 个字符");
        }
        return key;
    }

    /** 载荷指纹：意图字段按调用方固定顺序传入，null 与空串区分。 */
    public static String fingerprint(String... parts) {
        StringBuilder canonical = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                canonical.append('\u0002');
            }
            canonical.append(parts[i] == null ? "\u0000" : parts[i]);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
