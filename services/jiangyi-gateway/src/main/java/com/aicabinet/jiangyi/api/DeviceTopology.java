package com.aicabinet.jiangyi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 每机拓扑建档的网关侧解析（批次C拓扑 per-device，V594）。
 *
 * <p>trade 落库前已校验一遍（JiangyiTopologyService 白名单+上限），此处同口径再验一遍
 * 纵深防御：DB 被直改/旧版本写入的坏拓扑绝不下发给固件——固件拿 doorNum/locks 当门锁
 * 驱动，坏值会驱动不存在的执行器。任一校验失败回 {@link Optional#empty()}，调用方回退
 * 保守缺省并告警。</p>
 */
final class DeviceTopology {

    private static final Logger log = LoggerFactory.getLogger(DeviceTopology.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final int MAX_DOOR_NUM = 4;
    private static final int MAX_LOCK_ID = 8;
    private static final int MAX_USB_NUM = 16;
    private static final int MAX_MODEL_NUM = 8;

    private static final Set<String> ALLOWED_KEYS = Set.of(
            "recognitionType", "doorNum", "locks",
            "usbNumLu", "usbNumLb", "usbNumRu", "usbNumRb",
            "modelNum", "huodaoNum", "industrialControlType");

    private DeviceTopology() {}

    /**
     * 解析建档 JSON 为可直接覆盖进 getDetail data 的字段表；空/非法回 empty。
     * 只产出白名单键，键序由调用方的 data 表决定。
     */
    static Optional<Map<String, Object>> parse(String topologyJson, String deviceId) {
        if (topologyJson == null || topologyJson.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = MAPPER.readTree(topologyJson);
            if (root == null || !root.isObject()) {
                return reject(deviceId, "not an object");
            }
            var fields = root.fieldNames();
            while (fields.hasNext()) {
                String key = fields.next();
                if (!ALLOWED_KEYS.contains(key)) {
                    return reject(deviceId, "unknown key " + key);
                }
            }
            Integer doorNum = intInRange(root, "doorNum", 1, MAX_DOOR_NUM);
            JsonNode locksNode = root.get("locks");
            if (doorNum == null || locksNode == null || !locksNode.isArray()
                    || locksNode.size() != doorNum) {
                return reject(deviceId, "doorNum/locks mismatch");
            }
            List<Integer> locks = new ArrayList<>();
            Set<Integer> seen = new HashSet<>();
            for (JsonNode lock : locksNode) {
                if (!lock.isIntegralNumber() || lock.intValue() < 1
                        || lock.intValue() > MAX_LOCK_ID || !seen.add(lock.intValue())) {
                    return reject(deviceId, "bad lock id");
                }
                locks.add(lock.intValue());
            }
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            JsonNode recognitionType = root.get("recognitionType");
            if (recognitionType != null && !recognitionType.isNull()) {
                if (!recognitionType.isTextual() || recognitionType.textValue().isBlank()
                        || recognitionType.textValue().length() > 16) {
                    return reject(deviceId, "bad recognitionType");
                }
                out.put("recognitionType", recognitionType.textValue());
            }
            out.put("doorNum", doorNum);
            out.put("locks", locks);
            for (String usbKey : new String[]{"usbNumLu", "usbNumLb", "usbNumRu", "usbNumRb"}) {
                Integer value = intInRange(root, usbKey, 0, MAX_USB_NUM);
                if (value == null) {
                    return reject(deviceId, "bad " + usbKey);
                }
                out.put(usbKey, value);
            }
            Integer modelNum = intInRange(root, "modelNum", 0, MAX_MODEL_NUM);
            if (modelNum == null) {
                return reject(deviceId, "bad modelNum");
            }
            out.put("modelNum", modelNum);
            for (String nullableKey : new String[]{"huodaoNum", "industrialControlType"}) {
                JsonNode node = root.get(nullableKey);
                if (node == null || node.isNull()) {
                    out.put(nullableKey, null);
                } else if (node.isIntegralNumber() && node.intValue() >= 0 && node.intValue() <= 64) {
                    out.put(nullableKey, node.intValue());
                } else {
                    return reject(deviceId, "bad " + nullableKey);
                }
            }
            return Optional.of(out);
        } catch (Exception e) {
            return reject(deviceId, "unparseable: " + e.getClass().getSimpleName());
        }
    }

    private static Integer intInRange(JsonNode root, String key, int min, int max) {
        JsonNode node = root.get(key);
        if (node == null || !node.isIntegralNumber()) {
            return null;
        }
        int value = node.intValue();
        return value >= min && value <= max ? value : null;
    }

    private static Optional<Map<String, Object>> reject(String deviceId, String reason) {
        log.warn("jiangyi topology REJECTED deviceId={} reason={} — 回退保守缺省拓扑", deviceId, reason);
        return Optional.empty();
    }
}
