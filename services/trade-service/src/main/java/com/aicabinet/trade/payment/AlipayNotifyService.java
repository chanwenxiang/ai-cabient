package com.aicabinet.trade.payment;

import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.support.ApiMessages;
import com.alipay.api.AlipayApiException;
import com.alipay.api.internal.util.AlipaySignature;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

@Component
public class AlipayNotifyService {

    private static final Logger log = LoggerFactory.getLogger(AlipayNotifyService.class);
    private static final Duration NOTIFY_ID_TTL = Duration.ofHours(24);
    private static final String NOTIFY_ID_KEY_PREFIX = "aicabinet:alipay:notify:id:";

    private final AlipayProperties properties;
    private final AlipayMiniProperties miniProperties;
    private final RedissonClient redisson;

    public AlipayNotifyService(AlipayProperties properties,
                               AlipayMiniProperties miniProperties,
                               RedissonClient redisson) {
        this.properties = properties;
        this.miniProperties = miniProperties;
        this.redisson = redisson;
    }

    public Map<String, String> parseAndVerify(Map<String, String> params) {
        if (!properties.isConfigured()) {
            throw new IllegalStateException(ApiMessages.ALIPAY_PAY_NOT_CONFIGURED);
        }
        String sign = params.get("sign");
        boolean verified;
        try {
            verified = AlipaySignature.certVerifyV1(params, sign, properties.alipayPublicCertPath(),
                    "UTF-8");
        } catch (AlipayApiException e) {
            log.error("支付宝证书验签异常（按失败处理）", e);
            verified = false;
        }
        if (!verified) {
            throw new IllegalArgumentException(ApiMessages.INVALID_ALIPAY_NOTIFY);
        }
        // 第13轮：sign_type 必须为 RSA2（证书验签口径）。缺失/降级为 RSA 的通知
        // 即使验签偶然通过也不入账，防算法降级与异口径报文混入。
        if (!"RSA2".equals(params.getOrDefault("sign_type", "").trim())) {
            log.warn("alipay notify sign_type not RSA2: {}", params.get("sign_type"));
            throw new IllegalArgumentException(ApiMessages.INVALID_ALIPAY_NOTIFY);
        }
        assertAppIdMatches(params);
        assertSellerIdMatches(params);
        // H13: notify_id 去重占位不在验签阶段执行 —— 移到「金额校验通过之后、入账之前」
        // 由 PaymentService.handleAlipayNotify 调用 assertNotifyIdOnce，保证金额不符的通知
        // 不会消耗 notify_id 槽位，且同一 notify_id 只入账一次。
        return new HashMap<>(params);
    }

    /**
     * H13: notify_id 去重占位（金额校验通过后、入账前调用）。
     * 同一 notify_id 第二次到达会抛 {@link ApiMessages#ALIPAY_NOTIFY_REPLAY}。
     */
    public void assertNotifyIdOnce(String notifyId) {
        if (notifyId == null || notifyId.isBlank()) {
            return;
        }
        String key = NOTIFY_ID_KEY_PREFIX + notifyId.trim();
        RBucket<String> bucket = redisson.getBucket(key, StringCodec.INSTANCE);
        boolean first = bucket.setIfAbsent("1", NOTIFY_ID_TTL);
        if (!first) {
            log.warn("alipay notify_id replay key={}", key);
            throw new IllegalArgumentException(ApiMessages.ALIPAY_NOTIFY_REPLAY);
        }
    }

    /**
     * MA-314（R23X-03 同族，2026-11-17）：入账抛异常时归还 notify_id 占位。
     *
     * <p>支付宝这一族的占位 TTL 是 <b>24 小时</b>（微信 10 分钟）：入账失败后不归还，
     * 渠道当天所有重投都会被 {@link ApiMessages#ALIPAY_NOTIFY_REPLAY} 挡掉，
     * 「钱已到、余额未加」只能靠人工。入账本身幂等，归还后重投可自愈。</p>
     */
    public void releaseNotifyId(String notifyId) {
        if (notifyId == null || notifyId.isBlank()) {
            return;
        }
        try {
            redisson.getBucket(NOTIFY_ID_KEY_PREFIX + notifyId.trim(), StringCodec.INSTANCE).delete();
            log.info("alipay notify_id released for retry（入账未完成，交回渠道重投）");
        } catch (Exception e) {
            log.warn("alipay notify_id release failed（等 TTL 过期）: {}", e.getMessage());
        }
    }

    private void assertAppIdMatches(Map<String, String> params) {
        String appId = params.get("app_id");
        if (appId == null || appId.isBlank()) {
            // 第13轮：与 seller_id 同口径 fail-closed。isConfigured 已保证本端
            // appId 有值，官方异步通知必带 app_id；缺失即异口径报文，不再放行
            // （原实现缺失直接 return，等于这一层校验可被省略字段绕过）。
            log.warn("alipay notify missing app_id");
            throw new IllegalArgumentException(ApiMessages.INVALID_ALIPAY_NOTIFY);
        }
        boolean matched = properties.appId() != null && properties.appId().equals(appId.trim());
        matched = matched || (miniProperties.appId() != null && miniProperties.appId().equals(appId.trim()));
        if (!matched) {
            log.warn("alipay notify app_id mismatch expected={}/{}, actual={}",
                    properties.appId(), miniProperties.appId(), appId);
            throw new IllegalArgumentException(ApiMessages.INVALID_ALIPAY_NOTIFY);
        }
    }

    private void assertSellerIdMatches(Map<String, String> params) {
        String expected = properties.sellerId();
        if (expected == null || expected.isBlank()) {
            return;
        }
        // 协议签约/解约通知不带 seller_id（也无 trade_status/out_trade_no）：
        // 对它套交易通知的 seller 闸会把合法签约通知全拒，免密永远绑不上。
        // 判据与 PaymentService.isAlipayAgreementNotify 同口径：有 agreement_no
        // 且无交易字段才跳过；交易通知缺 seller_id 仍 fail-closed。
        String agreementNo = params.get("agreement_no");
        String notifyType = params.get("notify_type");
        // 与 PaymentService.isAlipayAgreementNotify 同判据：notify_type 明示协议通知，
        // 或带 agreement_no 且无 trade_status（external 在场时可带 out_trade_no）。
        // 旧判据更窄，handler 认得的合法签约通知会先被这里的 seller 闸拒掉、永不绑定。
        boolean agreementNotify = (notifyType != null
                && notifyType.toLowerCase(java.util.Locale.ROOT).contains("agreement"))
                || (agreementNo != null && !agreementNo.isBlank()
                && isBlank(params.get("trade_status"))
                && (isBlank(params.get("out_trade_no"))
                || !isBlank(params.get("external_agreement_no"))));
        if (agreementNotify) {
            return;
        }
        String sellerId = params.get("seller_id");
        if (sellerId == null || sellerId.isBlank()) {
            // 部分通知不含 seller_id：有配置时拒绝，防漏检
            log.warn("alipay notify missing seller_id while configured");
            throw new IllegalArgumentException(ApiMessages.INVALID_ALIPAY_NOTIFY);
        }
        if (!expected.trim().equals(sellerId.trim())) {
            log.warn("alipay notify seller_id mismatch expected={} actual={}", expected, sellerId);
            throw new IllegalArgumentException(ApiMessages.INVALID_ALIPAY_NOTIFY);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
