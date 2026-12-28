package com.aicabinet.trade.payment;

import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class AlipayPayClient {
    private static final String OUT_TRADE_NO = "out_trade_no";


    private final AlipayProperties properties;
    private final AlipayMiniProperties miniProperties;
    private final AlipayOpenApiClient openApiClient;

    public AlipayPayClient(AlipayProperties properties,
                           AlipayMiniProperties miniProperties,
                           AlipayOpenApiClient openApiClient) {
        this.properties = properties;
        this.miniProperties = miniProperties;
        this.openApiClient = openApiClient;
    }

    public boolean isConfigured() {
        return properties.isConfigured();
    }

    /** 小程序内支付是否可用（需要**小程序应用**的 app_id，见 {@link AlipayMiniProperties}）。 */
    public boolean isMiniConfigured() {
        return properties.isConfigured() && miniProperties.isConfigured();
    }

    /**
     * 支付宝小程序支付：{@code alipay.trade.create}（JSAPI）→ trade_no，客户端用
     * {@code my.tradePay({tradeNO})} 拉起收银台。
     *
     * <p>🔴 小程序里**不能**提交 HTML 表单（支付宝客户端会拦截），只能拿 trade_no 由客户端调起；
     * {@code trade.create} **必须带 buyer_id**（= 支付宝 user_id，登录时由
     * {@code alipay.system.oauth.token} 取得）。因此只有「已在支付宝内授权登录」的
     * 用户能走这条 —— 拿不到 buyerId 时必须 fail-closed。
     *
     * @param buyerId 支付宝 user_id（user_info.alipay_user_id）
     */
    public AlipayPrepayResult createMiniPay(String outTradeNo, int amountCents, String subject, String buyerId) {
        if (!isMiniConfigured()) {
            throw new IllegalStateException("alipay mini program not configured");
        }
        if (buyerId == null || buyerId.isBlank()) {
            throw new IllegalStateException("alipay buyer_id missing");
        }
        requirePositiveCents(amountCents);
        String outNo = requireNonBlank(outTradeNo, "out_trade_no");
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put(OUT_TRADE_NO, outNo);
        biz.put("total_amount", formatAmount(amountCents));
        biz.put("subject", truncate(subject == null || subject.isBlank() ? "AI开门柜充值" : subject.trim(), 256));
        // oauth 可能只回 open_id（新口径）而非 2088 开头的 user_id：两者在
        // trade.create 里是不同字段，混填 buyer_id 会被渠道以参数错误拒绝。
        String buyer = buyerId.trim();
        if (buyer.matches("2088\\d+")) {
            biz.put("buyer_id", buyer);
        } else {
            biz.put("buyer_open_id", buyer);
        }
        // JSAPI_PAY = 小程序支付；不带 product_code 时支付宝会按 wap 处理并报「交易类型不符」
        biz.put("product_code", "JSAPI_PAY");
        JsonNode resp = openApiClient.executeAs(miniProperties.appId(), "alipay.trade.create", biz);
        String tradeNo = resp.path("trade_no").asText(null);
        if (tradeNo == null || tradeNo.isBlank()) {
            throw new IllegalStateException("alipay trade.create missing trade_no");
        }
        requireEcho(resp, OUT_TRADE_NO, outNo, "alipay trade.create");
        return new AlipayPrepayResult(tradeNo, null, null);
    }

    /**
     * 协议签约页面表单（支付宝内 H5 自动提交）。
     * externalAgreementNo 为我方单号，回调里用其绑定用户。
     */
    public String createAgreementSignForm(String externalAgreementNo) {
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("personal_product_code", properties.resolvedAgreementProductCode());
        biz.put("sign_scene", properties.resolvedAgreementSignScene());
        biz.put("external_agreement_no", requireNonBlank(externalAgreementNo, "external_agreement_no"));
        Map<String, Object> accessParams = new LinkedHashMap<>();
        accessParams.put("channel", "ALIPAYAPP");
        biz.put("access_params", accessParams);
        String returnUrl = properties.returnUrl();
        String notifyUrl = properties.resolvedAgreementNotifyUrl();
        return openApiClient.buildPagePayFormHtml(
                "alipay.user.agreement.page.sign", biz, returnUrl, notifyUrl);
    }

    /**
     * 协议代扣：alipay.trade.pay + agreement_params.agreement_no。
     * @return 支付宝 trade_no
     */
    public String payWithAgreement(String outTradeNo, String agreementNo, int amountCents, String subject) {
        requirePositiveCents(amountCents);
        String outNo = requireNonBlank(outTradeNo, "out_trade_no");
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put(OUT_TRADE_NO, outNo);
        biz.put("total_amount", formatAmount(amountCents));
        biz.put("subject", truncate(subject == null || subject.isBlank() ? "AI开门柜购物" : subject.trim(), 256));
        biz.put("product_code", "GENERAL_WITHHOLDING");
        Map<String, Object> agreementParams = new LinkedHashMap<>();
        agreementParams.put("agreement_no", requireNonBlank(agreementNo, "agreement_no"));
        biz.put("agreement_params", agreementParams);
        JsonNode resp = openApiClient.execute("alipay.trade.pay", biz);
        String tradeNo = resp.path("trade_no").asText(null);
        if (tradeNo == null || tradeNo.isBlank()) {
            throw new IllegalStateException("alipay agreement pay missing trade_no");
        }
        requireEcho(resp, OUT_TRADE_NO, outNo, "alipay agreement pay");
        requireAmountEcho(resp, "total_amount", amountCents, "alipay agreement pay");
        // code=10000 只代表接口受理：WAIT_BUYER_PAY/TRADE_CLOSED 不是已扣款，
        // 当成功记账会假已付。非成功终态一律抛错交调用方走 CHARGE_PENDING 查单。
        String tradeStatus = resp.path("trade_status").asText("");
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            throw new IllegalStateException(
                    "alipay agreement pay not settled trade_status=" + tradeStatus + " trade_no=" + tradeNo);
        }
        return tradeNo;
    }

    public JsonNode queryByOutTradeNo(String outTradeNo) {
        return queryByOutTradeNo(outTradeNo, false);
    }

    /**
     * 查单。{@code miniApp=true} 时用小程序应用 app_id——trade.create 建的单
     * 归属小程序应用，用网页应用查/关/退可能被渠道判交易不存在（两应用不可互换）。
     * 充值单现只走小程序建单，故充值侧传 true；购物协议代扣单归主应用，传 false。
     */
    public JsonNode queryByOutTradeNo(String outTradeNo, boolean miniApp) {
        String outNo = requireNonBlank(outTradeNo, "out_trade_no");
        Map<String, Object> biz = Map.of(OUT_TRADE_NO, outNo);
        return miniApp && miniProperties.isConfigured()
                ? openApiClient.executeAs(miniProperties.appId(), "alipay.trade.query", biz)
                : openApiClient.execute("alipay.trade.query", biz);
    }

    public void closeOrder(String outTradeNo) {
        closeOrder(outTradeNo, false);
    }

    public void closeOrder(String outTradeNo, boolean miniApp) {
        String outNo = requireNonBlank(outTradeNo, "out_trade_no");
        Map<String, Object> biz = Map.of(OUT_TRADE_NO, outNo);
        if (miniApp && miniProperties.isConfigured()) {
            openApiClient.executeAs(miniProperties.appId(), "alipay.trade.close", biz);
        } else {
            openApiClient.execute("alipay.trade.close", biz);
        }
    }

    public JsonNode refund(String outTradeNo, String outRefundNo, int refundCents, String reason) {
        return refund(outTradeNo, outRefundNo, refundCents, reason, false);
    }

    public JsonNode refund(String outTradeNo, String outRefundNo, int refundCents, String reason,
                           boolean miniApp) {
        requirePositiveCents(refundCents);
        String outNo = requireNonBlank(outTradeNo, "out_trade_no");
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put(OUT_TRADE_NO, outNo);
        // out_request_no 是部分退款幂等键：缺失时渠道按整单退款且重试无法去重，必须拒绝。
        biz.put("out_request_no", requireNonBlank(outRefundNo, "out_request_no"));
        biz.put("refund_amount", formatAmount(refundCents));
        biz.put("refund_reason",
                truncate(reason == null || reason.isBlank() ? "用户退款" : reason.trim(), 256));
        JsonNode resp = miniApp && miniProperties.isConfigured()
                ? openApiClient.executeAs(miniProperties.appId(), "alipay.trade.refund", biz)
                : openApiClient.execute("alipay.trade.refund", biz);
        requireEcho(resp, OUT_TRADE_NO, outNo, "alipay refund");
        // refund_fee 是渠道实际退回额：与请求额不符（同 out_request_no 已退过不同额、
        // 手工退款占用等）不得按请求额记已退，抛错交上层保留扣款转人工/查单。
        requireAmountEcho(resp, "refund_fee", refundCents, "alipay refund");
        return resp;
    }

    private static void requirePositiveCents(int amountCents) {
        if (amountCents <= 0) {
            throw new IllegalArgumentException("alipay amountCents must be positive: " + amountCents);
        }
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("alipay " + field + " must not be blank");
        }
        return value.trim();
    }

    private static void requireEcho(JsonNode resp, String field, String expected, String what) {
        String actual = resp.path(field).asText(null);
        if (actual != null && !actual.isBlank() && !expected.equals(actual.trim())) {
            throw new IllegalStateException(what + " " + field + " mismatch expected=" + expected
                    + " actual=" + actual);
        }
    }

    private static void requireAmountEcho(JsonNode resp, String field, int expectedCents, String what) {
        String actual = resp.path(field).asText(null);
        if (actual == null || actual.isBlank()) {
            // 金额回显缺失不得当成功：trade.pay/refund 成功响应必带金额字段，
            // 缺失说明响应口径异常，按请求额记账是假已付/假已退。
            throw new IllegalStateException(what + " " + field + " missing in channel response");
        }
        long actualCents;
        try {
            actualCents = com.aicabinet.trade.util.YuanFen.toCents(new BigDecimal(actual.trim()));
        } catch (RuntimeException e) {
            throw new IllegalStateException(what + " " + field + " unparseable: " + actual, e);
        }
        if (actualCents != expectedCents) {
            throw new IllegalStateException(what + " " + field + " mismatch expectedCents="
                    + expectedCents + " actualCents=" + actualCents);
        }
    }

    /** 按 code point 截断，避免把代理对劈成乱码后被渠道拒单。 */
    private static String truncate(String value, int maxCodePoints) {
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private static String formatAmount(int amountCents) {
        return BigDecimal.valueOf(amountCents, 2).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    public record AlipayPrepayResult(String tradeNo, String payUrl, String payFormHtml) {}
}
