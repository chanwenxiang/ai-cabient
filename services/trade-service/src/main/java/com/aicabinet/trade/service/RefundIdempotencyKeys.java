package com.aicabinet.trade.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

final class RefundIdempotencyKeys {

    private static final int MAX_RAW_CLIENT_REFUND_ID_LENGTH = 32;
    private static final int HASH_HEX_LENGTH = 31;

    private RefundIdempotencyKeys() {}

    static String clientSuffix(String clientRefundId) {
        String normalized = clientRefundId.trim();
        if (normalized.length() <= MAX_RAW_CLIENT_REFUND_ID_LENGTH) {
            return ":C:" + normalized;
        }
        // ~ is outside the accepted CID charset, so a raw CID cannot impersonate a hashed suffix.
        return ":C:~" + hash(normalized).substring(0, HASH_HEX_LENGTH);
    }

    static List<String> candidateClientSuffixes(String clientRefundId) {
        String normalized = clientRefundId.trim();
        String rawSuffix = ":C:" + normalized;
        if (normalized.length() <= MAX_RAW_CLIENT_REFUND_ID_LENGTH) {
            return List.of(rawSuffix);
        }
        return List.of(rawSuffix, clientSuffix(normalized));
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
