package com.aicabinet.trade.support;

import java.security.SecureRandom;

/**
 * 运营/商户账号「首登强制改密」用的随机临时密码生成器。
 *
 * <p>刻意用随机而非固定口令：固定默认密码（如全系统共用一串）会在「建号→本人首登改密」
 * 这段窗口里让任何知道手机号的人直接接管账号，且写死后会永久进 git。随机每号唯一，
 * 配合 {@code must_change_password} 首登必改，把泄露面收敛到单号且短暂。
 *
 * <p>产物满足 {@link PasswordPolicy}（6-64 位、同时含字母与数字）。默认 10 位。
 */
public final class TempPasswordGenerator {

    private static final SecureRandom RANDOM = new SecureRandom();
    // 去掉易混字符（0/O、1/l/I），降低人工转达时的歧义；仍为字母+数字，满足策略。
    private static final char[] DIGITS = "23456789".toCharArray();
    private static final char[] LETTERS = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ".toCharArray();
    private static final int DEFAULT_LENGTH = 10;

    private TempPasswordGenerator() {}

    public static String generate() {
        return generate(DEFAULT_LENGTH);
    }

    /** 生成长度 {@code length}（6-64）的随机密码，保证至少各含一个数字与一个字母。 */
    public static String generate(int length) {
        if (length < 6 || length > 64) {
            throw new IllegalArgumentException("temp password length must be 6-64");
        }
        char[] pool = new char[DIGITS.length + LETTERS.length];
        System.arraycopy(DIGITS, 0, pool, 0, DIGITS.length);
        System.arraycopy(LETTERS, 0, pool, DIGITS.length, LETTERS.length);

        char[] out = new char[length];
        // 先钉死「至少一个数字 + 一个字母」，其余从全字符池随机，避免概率上出现纯字母/纯数字。
        out[0] = DIGITS[RANDOM.nextInt(DIGITS.length)];
        out[1] = LETTERS[RANDOM.nextInt(LETTERS.length)];
        for (int i = 2; i < length; i++) {
            out[i] = pool[RANDOM.nextInt(pool.length)];
        }
        shuffle(out);
        return new String(out);
    }

    private static void shuffle(char[] a) {
        for (int i = a.length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
    }
}
