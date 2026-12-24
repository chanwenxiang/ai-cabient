package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/**
 * 将邑每机硬件拓扑建档（批次C拓扑 per-device 第一步，V594）。
 *
 * <p>背景：gateway {@code deviceInfo/getDetail} 此前对全舰队回同一台实测柜的硬编码拓扑，
 * 固件拿 doorNum/locks 当门锁驱动、usbNum* 当摄像头总线分配（log2/log3 实证）。拓扑在
 * 厂商后台本就是可改的每机配置，本服务让运营逐台建档存 DB，gateway 下发时优先 DB、
 * 未建档回退保守缺省。</p>
 *
 * <p>🔴 校验是安全边界：建档值会直接驱动执行器。只接受实测字段白名单，未知键拒绝
 * （防把任意 JSON 透传给固件）；doorNum 与 locks 长度必须一致、锁号唯一；各数值有上限。
 * 校验通过后按固定键序规范化重序列化再落库，gateway 侧再做一遍同口径校验（纵深防御）。</p>
 *
 * <p>未纳入字段：层/格口/重力秤——getDetail 实测响应无此三类键，厂商协议是否支持下发
 * 未确认，不臆造字段；确认后扩白名单即可（旧建档 JSON 向后兼容）。</p>
 */
@Service
public class JiangyiTopologyService {

    private static final Logger log = LoggerFactory.getLogger(JiangyiTopologyService.class);

    static final int MAX_DOOR_NUM = 4;
    static final int MAX_LOCK_ID = 8;
    static final int MAX_USB_NUM = 16;
    static final int MAX_MODEL_NUM = 8;
    static final int MAX_TOPOLOGY_JSON_CHARS = 2048;

    private static final Set<String> ALLOWED_KEYS = Set.of(
            "recognitionType", "doorNum", "locks",
            "usbNumLu", "usbNumLb", "usbNumRu", "usbNumRb",
            "modelNum", "huodaoNum", "industrialControlType");

    private final JiangyiDeviceMapper jiangyiDeviceMapper;
    private final ObjectMapper objectMapper;

    public JiangyiTopologyService(JiangyiDeviceMapper jiangyiDeviceMapper, ObjectMapper objectMapper) {
        this.jiangyiDeviceMapper = jiangyiDeviceMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 建档/更新某台设备拓扑；{@code topologyJson} 为 null/空白 = 清除建档回退缺省。
     *
     * @return 受影响行数；0 = 设备不存在
     */
    public int saveTopology(String deviceId, String topologyJson) {
        String canonical = (topologyJson == null || topologyJson.isBlank())
                ? null : validateAndCanonicalize(topologyJson);
        int rows = jiangyiDeviceMapper.updateTopology(deviceId, canonical, Instant.now());
        log.info("jiangyi topology saved deviceId={} cleared={} rows={}", deviceId, canonical == null, rows);
        return rows;
    }

    /** 校验并规范化（固定键序）；非法抛 400 并点名原因，绝不落库。 */
    String validateAndCanonicalize(String topologyJson) {
        if (topologyJson.length() > MAX_TOPOLOGY_JSON_CHARS) {
            throw bad("topologyJson 超长（上限 " + MAX_TOPOLOGY_JSON_CHARS + " 字符）");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(topologyJson);
        } catch (JsonProcessingException e) {
            throw bad("topologyJson 不是合法 JSON");
        }
        if (root == null || !root.isObject()) {
            throw bad("topologyJson 必须是 JSON 对象");
        }
        root.fieldNames().forEachRemaining(key -> {
            if (!ALLOWED_KEYS.contains(key)) {
                throw bad("未知拓扑字段: " + key);
            }
        });

        int doorNum = requiredInt(root, "doorNum", 1, MAX_DOOR_NUM);
        JsonNode locksNode = root.get("locks");
        if (locksNode == null || !locksNode.isArray() || locksNode.size() != doorNum) {
            throw bad("locks 必须是长度等于 doorNum 的数组");
        }
        Set<Integer> lockIds = new HashSet<>();
        for (JsonNode lock : locksNode) {
            if (!lock.isIntegralNumber()) {
                throw bad("locks 元素必须是整数锁号");
            }
            int id = lock.intValue();
            if (id < 1 || id > MAX_LOCK_ID || !lockIds.add(id)) {
                throw bad("locks 锁号须在 1.." + MAX_LOCK_ID + " 且不重复");
            }
        }

        ObjectNode out = objectMapper.createObjectNode();
        JsonNode recognitionType = root.get("recognitionType");
        if (recognitionType != null && !recognitionType.isNull()) {
            if (!recognitionType.isTextual() || recognitionType.textValue().isBlank()
                    || recognitionType.textValue().length() > 16) {
                throw bad("recognitionType 须为不超过 16 字符的字符串");
            }
            out.put("recognitionType", recognitionType.textValue());
        }
        out.put("doorNum", doorNum);
        ArrayNode locksOut = out.putArray("locks");
        lockIds.stream().sorted().forEach(locksOut::add);
        for (String usbKey : new String[]{"usbNumLu", "usbNumLb", "usbNumRu", "usbNumRb"}) {
            out.put(usbKey, requiredInt(root, usbKey, 0, MAX_USB_NUM));
        }
        out.put("modelNum", requiredInt(root, "modelNum", 0, MAX_MODEL_NUM));
        putNullableInt(out, root, "huodaoNum", 0, 64);
        putNullableInt(out, root, "industrialControlType", 0, 64);
        try {
            return objectMapper.writeValueAsString(out);
        } catch (JsonProcessingException e) {
            throw bad("topologyJson 规范化失败");
        }
    }

    private int requiredInt(JsonNode root, String key, int min, int max) {
        JsonNode node = root.get(key);
        if (node == null || !node.isIntegralNumber()) {
            throw bad(key + " 必填且须为整数");
        }
        int value = node.intValue();
        if (value < min || value > max) {
            throw bad(key + " 须在 " + min + ".." + max);
        }
        return value;
    }

    /** 可空元数据字段：缺席/null 规范化为显式 null（与云侧同答），有值须为范围内整数。 */
    private void putNullableInt(ObjectNode out, JsonNode root, String key, int min, int max) {
        JsonNode node = root.get(key);
        if (node == null || node.isNull()) {
            out.putNull(key);
            return;
        }
        if (!node.isIntegralNumber() || node.intValue() < min || node.intValue() > max) {
            throw bad(key + " 须为 null 或 " + min + ".." + max + " 整数");
        }
        out.put(key, node.intValue());
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
