package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.WeChatKfMessage;
import com.aicabinet.trade.mapper.WeChatKfMessageMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * 微信小程序客服消息回调处理（CB-039 骨架）：签名校验 + 明文消息落 {@code wechat_kf_message}。
 *
 * <p>签名算法（微信消息推送规范）：将 token、timestamp、nonce 三者字典序排序后拼接做 SHA-1，
 * 与请求参数 {@code signature} 比对（常量时间比较）。
 *
 * <p>🔴 边界（不假装已通）：
 * <ul>
 *   <li>未配置 token / 未启用时由控制器 503 拒绝，本服务不被调用；</li>
 *   <li>安全模式（加密）推送含 {@code Encrypt} 字段，当前未实现 EncodingAESKey 解密，
 *       控制器明确 501 拒绝、不落库——启用加密模式前须补解密；明文模式可直接落库；</li>
 *   <li>落库仅存必要字段（openid/类型/内容/session_from），不存原始报文。</li>
 * </ul>
 */
@Service
public class WeChatKfCallbackService {

    private static final Logger log = LoggerFactory.getLogger(WeChatKfCallbackService.class);
    private static final int CONTENT_MAX = 2048;
    private static final int FIELD_MAX = 256;

    private final WeChatKfMessageMapper mapper;
    private final ObjectMapper objectMapper;

    public WeChatKfCallbackService(WeChatKfMessageMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    /** 第13轮：明文模式签名只覆盖 token/timestamp/nonce、<b>不覆盖 body</b>，
     * 截获一组合法三元组即可无限重放并任意改报文落库。时效窗把重放面压到
     * 10 分钟内（微信重推间隔在窗内；超窗按坏签名拒绝，宁可丢一条客服消息
     * 也不开无限重放口）。 */
    static final long MAX_TIMESTAMP_SKEW_SECONDS = 600L;

    /** timestamp 是否在时效窗内（秒级 epoch；解析失败/超窗一律 false）。 */
    public static boolean isFreshTimestamp(String timestamp, long nowEpochSeconds) {
        if (isBlank(timestamp)) {
            return false;
        }
        try {
            long ts = Long.parseLong(timestamp.trim());
            return Math.abs(nowEpochSeconds - ts) <= MAX_TIMESTAMP_SKEW_SECONDS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** 微信消息推送签名校验：SHA-1(sort(token, timestamp, nonce)) == signature。 */
    public static boolean verifySignature(String token, String timestamp, String nonce, String signature) {
        if (isBlank(token) || isBlank(timestamp) || isBlank(nonce) || isBlank(signature)) {
            return false;
        }
        String[] parts = {token, timestamp, nonce};
        Arrays.sort(parts);
        String expected = digestHex("SHA-1", String.join("", parts));
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    /** 报文是否为安全模式加密推送（含 Encrypt 字段）。 */
    public static boolean isEncryptedPayload(String body) {
        if (body == null) {
            return false;
        }
        String trimmed = body.trim();
        return trimmed.contains("<Encrypt>") || trimmed.contains("\"Encrypt\"");
    }

    /**
     * 解析明文推送（JSON 或 XML，取决于微信后台消息格式配置）并落库。
     *
     * @return true=新落行；false=微信重推的重复消息（幂等跳过）
     * @throws IllegalArgumentException 报文无法解析或缺 FromUserName/MsgType
     */
    public boolean handlePlainMessage(String body) {
        Map<String, String> fields = parse(body);
        String openid = fields.get("FromUserName");
        String msgType = fields.get("MsgType");
        if (isBlank(openid) || isBlank(msgType)) {
            throw new IllegalArgumentException("wechat kf payload missing FromUserName/MsgType");
        }
        WeChatKfMessage row = new WeChatKfMessage();
        row.setOpenid(truncate(openid, FIELD_MAX));
        row.setMsgType(truncate(msgType, 32));
        row.setEvent(truncate(fields.get("Event"), 64));
        row.setContent(truncate(fields.get("Content"), CONTENT_MAX));
        row.setMediaId(truncate(fields.get("MediaId"), FIELD_MAX));
        row.setSessionFrom(truncate(fields.get("SessionFrom"), FIELD_MAX));
        row.setMsgId(truncate(fields.get("MsgId"), 64));
        row.setWxCreateTime(parseLong(fields.get("CreateTime")));
        row.setDedupeKey(dedupeKey(row));
        try {
            mapper.insert(row);
            return true;
        } catch (DuplicateKeyException e) {
            log.info("wechat kf duplicate push skipped msgType={} sessionFrom={}",
                    row.getMsgType(), row.getSessionFrom());
            return false;
        }
    }

    private Map<String, String> parse(String body) {
        if (isBlank(body)) {
            throw new IllegalArgumentException("wechat kf payload empty");
        }
        String trimmed = body.trim();
        try {
            return trimmed.startsWith("<") ? parseXml(trimmed) : parseJson(trimmed);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("wechat kf payload unparsable", e);
        }
    }

    private Map<String, String> parseJson(String body) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        Map<String, String> out = new LinkedHashMap<>();
        root.fields().forEachRemaining(e -> {
            if (e.getValue() != null && e.getValue().isValueNode()) {
                out.put(e.getKey(), e.getValue().asText());
            }
        });
        return out;
    }

    private Map<String, String> parseXml(String body) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        // XXE 硬化：回调报文来自外部，严禁 DTD/外部实体展开。
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        var doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(body)));
        Map<String, String> out = new LinkedHashMap<>();
        NodeList children = doc.getDocumentElement().getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            var node = children.item(i);
            if (node.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE) {
                out.put(node.getNodeName(), node.getTextContent());
            }
        }
        return out;
    }

    private static String dedupeKey(WeChatKfMessage row) {
        String basis = !isBlank(row.getMsgId())
                ? row.getOpenid() + "|" + row.getMsgId()
                : row.getOpenid() + "|" + nullToEmpty(row.getEvent()) + "|" + row.getWxCreateTime()
                        + "|" + nullToEmpty(row.getSessionFrom()) + "|" + nullToEmpty(row.getContent());
        return digestHex("SHA-256", basis);
    }

    private static String digestHex(String algorithm, String input) {
        try {
            byte[] digest = MessageDigest.getInstance(algorithm)
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("digest unavailable: " + algorithm, e);
        }
    }

    private static Long parseLong(String v) {
        if (isBlank(v)) {
            return null;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String truncate(String v, int max) {
        if (v == null) {
            return null;
        }
        String trimmed = v.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    private static String nullToEmpty(String v) {
        return v == null ? "" : v;
    }
}
