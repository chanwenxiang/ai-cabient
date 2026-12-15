package com.aicabinet.trade.reconciliation;

import com.aicabinet.trade.config.ReconciliationProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.payment.WeChatPayV3Client;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * 微信支付 V3 申请交易账单：https://pay.weixin.qq.com/docs/merchant/apis/in-app-payment/bill/download-bill.html
 */
@Component
public class WeChatPlatformBillProvider implements PlatformBillProvider {

    private static final Logger log = LoggerFactory.getLogger(WeChatPlatformBillProvider.class);

    private final WeChatPayProperties weChatPayProperties;
    private final ReconciliationProperties reconciliationProperties;
    private final WeChatPayV3Client v3Client;

    public WeChatPlatformBillProvider(WeChatPayProperties weChatPayProperties,
                                        ReconciliationProperties reconciliationProperties,
                                        WeChatPayV3Client v3Client) {
        this.weChatPayProperties = weChatPayProperties;
        this.reconciliationProperties = reconciliationProperties;
        this.v3Client = v3Client;
    }

    @Override
    public String channel() {
        return "WECHAT";
    }

    @Override
    public List<PlatformBillLine> fetchDailyBill(LocalDate date) {
        if (!weChatPayProperties.isConfigured()) {
            throw new IllegalStateException(
                    "WeChat platform bill unavailable: configure WECHAT_* or set RECON_MOCK_ENABLED=true. "
                            + "Empty bill download is disabled to avoid silent MISMATCH.");
        }
        // 🔴 2026-12-07 实测缺陷：后台「立即对账」默认/可选当天日期时，微信 v3 直接返回
        // 400 PARAM_ERROR「账单日期格式不正确」——真实原因是**账单 T+1 生成**（次日 9:00 后才可下载），
        // 微信的错误文案误导（看起来像格式问题）。这里前置拦成可读提示，避免运营以为接口坏了。
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        if (!date.isBefore(today)) {
            throw new IllegalStateException("微信账单需次日生成：请选择 " + today.minusDays(1)
                    + " 及更早的日期（当天账单次日 9:00 后可下载）");
        }
        String billType = reconciliationProperties.wechatBillType();
        String path = "/v3/bill/tradebill?bill_date=" + date + "&bill_type=" + billType;
        WeChatPayV3Client.HttpResult result = v3Client.getWithStatus(path);
        JsonNode resp = result.body();
        String code = resp.path("code").asText("");
        // 零交易日不是故障：微信对当天无交易的商户返回 400 + NO_STATEMENT_EXIST。
        // 不能把任意 404 当空账单——网关/路由 404 仍是故障，必须 fail-closed。
        if ("NO_STATEMENT_EXIST".equals(code)) {
            log.info("wechat v3 trade bill no statement date={} status={}", date, result.status());
            return List.of();
        }
        // 🔴 2026-12-15 技术债收口：STATEMENT_CREATING = 账单还在生成（不是零交易日），
        // 与支付宝「平台未提供账单」同口径 —— 抛 PlatformBillNotProvidedException 让
        // ReconciliationService 按「平台侧无数据」处理（台账也空 ⇒ EMPTY 不告警；台账有交易
        // ⇒ 自然算出差额落 MISMATCH 并告警），不再当普通非 2xx 落 FAILED 发假红。
        if ("STATEMENT_CREATING".equals(code)) {
            log.info("wechat v3 trade bill creating date={} status={} code={}", date, result.status(), code);
            throw new PlatformBillNotProvidedException(
                    "wechat v3 trade bill creating (platform bill not provided yet): status=" + result.status()
                            + " code=" + code + " message=" + resp.path("message").asText(""),
                    resp.toString());
        }
        if (!result.is2xx()) {
            throw new IllegalStateException("wechat v3 bill unavailable: status=" + result.status()
                    + " code=" + code + " message=" + resp.path("message").asText(""));
        }
        String downloadUrl = resp.path("download_url").asText(null);
        if (downloadUrl == null || downloadUrl.isBlank()) {
            throw new IllegalStateException("wechat v3 bill missing download_url: " + resp);
        }
        byte[] data = v3Client.download(downloadUrl,
                resp.path("hash_type").asText(null), resp.path("hash_value").asText(null));
        String csv = new String(data, StandardCharsets.UTF_8);
        if (csv.trim().startsWith("{")) {
            throw new IllegalStateException("wechat v3 bill download failed: " + csv);
        }
        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, date);
        log.info("wechat v3 bill date={} lines={}", date, lines.size());
        return lines;
    }
}
