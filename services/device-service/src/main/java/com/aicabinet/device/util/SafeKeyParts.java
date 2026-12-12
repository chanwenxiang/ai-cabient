package com.aicabinet.device.util;

import java.util.regex.Pattern;

/**
 * 设备可控字符串拼进 Redis key / 本地 Map 键前的字符集+长度白名单判据。
 *
 * <p>与 jiangyi-gateway {@code CommandTracker.isSafeSessionKey}（AU-061）**同口径**：
 * 只放行 {@code [A-Za-z0-9_-]{1,64}}。我方 sessionId=BizIds 纯数字、commandId=UUID、
 * doorState=枚举名、eventSeq=数字/短串，全部落在白名单内；空白、冒号、超长串一律拒绝。
 *
 * <p>为什么必须有：单条 MQTT 报文上限 64 KiB，若原样 format 进 Redis key，一条畸形报文就能
 * 造出一个 64 KiB 的键（去重键 TTL 60s、命令 hash TTL 1h），并让按 sessionId+doorState 建的
 * 本地窗口 Map 持续增长 ⇒ 持有效凭据的柜机即可低成本放大内存/键空间。
 *
 * <p>2026-12-12：放在 device-service 而不是 common-core——common 下的类会被
 * {@code check-openapi-regen-required} 当成 API DTO（新增字段即要求重生成 openapi.ts，
 * 而工具类永远不可能出现在 spec 里 ⇒ 结构性假红）；本判据目前只有 device-service 用。
 */
public final class SafeKeyParts {

    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

    private SafeKeyParts() {
    }

    /** @return true=可安全拼键；null/空白/含非法字符/超 64 字符一律 false。 */
    public static boolean isSafe(String value) {
        return value != null && SAFE.matcher(value).matches();
    }
}
