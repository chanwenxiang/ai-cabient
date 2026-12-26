package com.aicabinet.trade.api;

import com.aicabinet.trade.config.WeChatKfProperties;
import com.aicabinet.trade.service.WeChatKfCallbackService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 微信小程序客服消息推送回调（CB-039 骨架）。
 *
 * <p>微信后台配置路径（待人工在小程序后台完成，本端点不假装已通）：
 * 「开发管理-开发设置-消息推送」填 URL {@code https://<域名>/api/v2/wechat/kf/callback}、
 * Token 与 {@code wechat.kf.callback-token} 一致、消息格式 JSON 或 XML 均可、
 * 加密方式当前仅支持明文模式（安全模式待 EncodingAESKey 解密实现）。
 *
 * <p>🔴 fail-closed：未启用/未配 token → 503；签名校验失败 → 403 不落库；
 * 加密推送 → 501 明确拒绝。端点在 WebConfig AUTH_EXCLUDE_PATTERNS 精确放行，
 * 安全性由上述签名校验提供（同支付回调口径）。
 */
@RestController
@RequestMapping("/api/v2/wechat/kf")
public class WeChatKfCallbackController {

    private static final Logger log = LoggerFactory.getLogger(WeChatKfCallbackController.class);

    private final WeChatKfProperties properties;
    private final WeChatKfCallbackService service;

    public WeChatKfCallbackController(WeChatKfProperties properties, WeChatKfCallbackService service) {
        this.properties = properties;
        this.service = service;
    }

    /** 微信后台保存消息推送配置时的 URL 有效性校验：验签通过原样回 echostr。 */
    @GetMapping(value = "/callback", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> verify(
            @RequestParam(required = false) String signature,
            @RequestParam(required = false) String timestamp,
            @RequestParam(required = false) String nonce,
            @RequestParam(required = false) String echostr) {
        if (!properties.isConfigured()) {
            log.warn("wechat kf callback verify rejected: not configured (wechat.kf.enabled/callback-token)");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("kf callback not configured");
        }
        if (!WeChatKfCallbackService.verifySignature(
                properties.callbackToken(), timestamp, nonce, signature)
                || !WeChatKfCallbackService.isFreshTimestamp(
                        timestamp, java.time.Instant.now().getEpochSecond())) {
            log.warn("wechat kf callback verify rejected: bad signature or stale timestamp");
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("bad signature");
        }
        return ResponseEntity.ok(echostr == null ? "" : echostr);
    }

    /** 客服消息/进入会话事件推送：验签 → 明文落库 → 回 success（微信约定）。 */
    @PostMapping(value = "/callback", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> callback(
            @RequestParam(required = false) String signature,
            @RequestParam(required = false) String timestamp,
            @RequestParam(required = false) String nonce,
            @RequestBody(required = false) String body) {
        if (!properties.isConfigured()) {
            log.warn("wechat kf callback push rejected: not configured (wechat.kf.enabled/callback-token)");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("kf callback not configured");
        }
        if (!WeChatKfCallbackService.verifySignature(
                properties.callbackToken(), timestamp, nonce, signature)
                || !WeChatKfCallbackService.isFreshTimestamp(
                        timestamp, java.time.Instant.now().getEpochSecond())) {
            log.warn("wechat kf callback push rejected: bad signature or stale timestamp");
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("bad signature");
        }
        if (WeChatKfCallbackService.isEncryptedPayload(body)) {
            // 安全模式待 EncodingAESKey 解密实现；明确拒绝而非假装收下丢弃。
            log.warn("wechat kf callback push rejected: encrypted payload not supported yet "
                    + "(configure plain mode or implement wechat.kf.encoding-aes-key decryption)");
            return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED).body("encrypted kf payload not supported");
        }
        try {
            service.handlePlainMessage(body);
        } catch (IllegalArgumentException e) {
            log.warn("wechat kf callback push rejected: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("bad payload");
        }
        return ResponseEntity.ok("success");
    }
}
