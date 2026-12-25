package com.aicabinet.trade.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 微信小程序客服消息回调配置（CB-039 衔接骨架）。
 *
 * <p>配置键（占位，默认不启用）：
 * <ul>
 *   <li>{@code wechat.kf.enabled}（env {@code WECHAT_KF_ENABLED}，默认 false）</li>
 *   <li>{@code wechat.kf.callback-token}（env {@code WECHAT_KF_CALLBACK_TOKEN}，默认空）
 *       —— 须与微信小程序后台「开发管理-开发设置-消息推送」里填写的 Token 一致</li>
 *   <li>{@code wechat.kf.encoding-aes-key}（env {@code WECHAT_KF_ENCODING_AES_KEY}，默认空）
 *       —— 安全模式（加密）时后台生成的 EncodingAESKey；当前骨架尚未实现解密，
 *       加密推送会被明确拒绝（501），启用前须先补解密或在后台选明文模式</li>
 * </ul>
 *
 * <p>🔴 fail-closed：{@code enabled=false} 或 token 为空时回调端点一律 503 不启用，
 * 不假装已接通；签名校验失败 403 拒绝且不落库。
 */
@Component
public class WeChatKfProperties {

    private final boolean enabled;
    private final String callbackToken;
    private final String encodingAesKey;

    public WeChatKfProperties(
            @Value("${wechat.kf.enabled:${WECHAT_KF_ENABLED:false}}") boolean enabled,
            @Value("${wechat.kf.callback-token:${WECHAT_KF_CALLBACK_TOKEN:}}") String callbackToken,
            @Value("${wechat.kf.encoding-aes-key:${WECHAT_KF_ENCODING_AES_KEY:}}") String encodingAesKey) {
        this.enabled = enabled;
        this.callbackToken = callbackToken;
        this.encodingAesKey = encodingAesKey;
    }

    /** 是否已启用且配齐 token（未配置时回调不启用）。 */
    public boolean isConfigured() {
        return enabled && callbackToken != null && !callbackToken.isBlank();
    }

    public String callbackToken() {
        return callbackToken;
    }

    public String encodingAesKey() {
        return encodingAesKey;
    }
}
