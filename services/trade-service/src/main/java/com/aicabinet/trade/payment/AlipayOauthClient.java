package com.aicabinet.trade.payment;

import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** 支付宝网页授权：auth.code → user_id */
@Component
public class AlipayOauthClient {

    private static final Logger log = LoggerFactory.getLogger(AlipayOauthClient.class);

    private final SecurityProperties securityProperties;
    private final AlipayOpenApiClient openApiClient;
    private final AlipayMiniProperties miniProperties;

    public AlipayOauthClient(SecurityProperties securityProperties,
                             AlipayOpenApiClient openApiClient,
                             AlipayMiniProperties miniProperties) {
        this.securityProperties = securityProperties;
        this.openApiClient = openApiClient;
        this.miniProperties = miniProperties;
    }

    public String resolveUserId(String authCode) {
        String code = authCode == null ? "" : authCode.trim();
        if (code.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "authCode 不能为空");
        }
        if (securityProperties.mockEnabled() && !openApiClient.isConfigured()) {
            // mock：直接把 code 当作支付宝 user_id（便于无沙箱联调）
            return code.startsWith("mock_") ? code : "mock_alipay_" + code;
        }
        if (!openApiClient.isConfigured()) {
            // A1：不外露证书/配置细节，给新用户明确降级路径
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "支付宝授权暂未开通，请使用手机号验证码登录");
        }
        try {
            // F-01：小程序 my.getAuthCode 的 code 由小程序应用签发，必须用小程序 app_id 换 token；
            // 仅在未配置小程序应用时回退主应用（保持旧部署兼容）。
            JsonNode response = miniProperties != null && miniProperties.isConfigured()
                    ? openApiClient.executeOauthTokenForApp(miniProperties.appId().trim(), code)
                    : openApiClient.executeOauthToken(code);
            String userId = response.path("user_id").asText(null);
            if (userId == null || userId.isBlank()) {
                userId = response.path("open_id").asText(null);
            }
            if (userId == null || userId.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "支付宝未返回用户标识");
            }
            return userId;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.warn("alipay oauth exchange failed: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "支付宝授权失败，请重试");
        }
    }
}
