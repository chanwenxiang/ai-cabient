package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** 外部82条微信消费者 W-1/W-2/W-4/W-6/W-7/W-8/W-9/W-10 后端钉（2026-12-29）。 */
class ConsumerWBatch20261229Test {

    private static String source(String rel) throws Exception {
        Path module = Path.of("src/main/java/com/aicabinet/trade", rel);
        if (Files.exists(module)) {
            return Files.readString(module);
        }
        return Files.readString(Path.of(
                "services/trade-service/src/main/java/com/aicabinet/trade", rel));
    }

    @Test
    void w4ClaimKeyValidationAndSourceRef() {
        assertNull(ConsumerMarketingService.normalizeClaimIdempotencyKey(null));
        assertNull(ConsumerMarketingService.normalizeClaimIdempotencyKey("  "));
        assertEquals("abc12345", ConsumerMarketingService.normalizeClaimIdempotencyKey(" abc12345 "));
        assertThrows(ResponseStatusException.class,
                () -> ConsumerMarketingService.normalizeClaimIdempotencyKey("short"));
        assertThrows(ResponseStatusException.class,
                () -> ConsumerMarketingService.normalizeClaimIdempotencyKey("bad key!234"));
        assertEquals("CAMPAIGN:7:42",
                ConsumerMarketingService.campaignSourceRef(1, 7L, 42L, "ignoredkey1"));
        assertEquals("CAMPAIGN:7:42:key12345",
                ConsumerMarketingService.campaignSourceRef(3, 7L, 42L, "key12345"));
        assertNull(ConsumerMarketingService.campaignSourceRef(3, 7L, 42L, null));
        assertThrows(ResponseStatusException.class, () -> ConsumerMarketingService
                .campaignSourceRef(3, 1234567890123456789L, 1234567890123456789L,
                        "12345678901234567890123456789012"));
    }

    @Test
    void w1AsyncLegKeepsPendingAndW2ExplicitChannelWins() throws Exception {
        String unpaid = source("service/UnpaidOrderService.java");
        int asyncAt = unpaid.indexOf("ChargeLeg.ASYNC");
        assertTrue(asyncAt >= 0);
        // 按分支边界取整段（原固定 1600 窗口随 W-1 补强注释增长截掉了 netCompletedCents）
        int elseAt = unpaid.indexOf("} else {", asyncAt);
        String asyncBlock = unpaid.substring(asyncAt, elseAt < 0
                ? Math.min(unpaid.length(), asyncAt + 3000) : elseAt);
        assertTrue(asyncBlock.contains("return;"));
        // W-1 补强后 ASYNC 腿仅在净实收覆盖应付（回落同步扣款）时才收口，
        // 证据守卫必须出现在 finalizeCollected 之前。
        // P1-2（2026-12-31）：复检口径改名 effectivePaidNetCents（单源），位置仍在收口之前
        assertTrue(asyncBlock.indexOf("effectivePaidNetCents") >= 0
                && asyncBlock.indexOf("effectivePaidNetCents")
                < asyncBlock.indexOf("finalizeCollected(order.getOrderId())"));
        String payment = source("service/OrderPaymentService.java");
        assertTrue(payment.contains("explicitNonWechat"));
        assertTrue(payment.indexOf("explicitNonWechat")
                < payment.indexOf("shouldCompleteWeChatPayScore(session)"));
        // W-1 补强：finalize 自带实收证据断言（净实收或支付分 DONE），迟到失败回调
        // 在 PAID 无证据时不被忽略。
        assertTrue(unpaid.contains("hasPayScoreDoneEvidence"));
        assertTrue(unpaid.contains("实收证据不足"));
        String notify = source("service/PayScoreOrderNotifyService.java");
        assertTrue(notify.contains("PAYSCORE_ORDER_PAID_NO_EVIDENCE"));
        assertTrue(notify.contains("chargedEvidence"));
    }

    @Test
    void w6ReadAllFullAndW7AuthorizationEndpoints() throws Exception {
        String mapper = source("mapper/NotificationLogMapper.java");
        assertTrue(mapper.contains("markConsumerAllRead"));
        assertTrue(mapper.contains("read_at IS NULL"));
        String client = source("payout/WeChatTransferClient.java");
        assertTrue(client.contains("queryAuthorization"));
        assertTrue(client.contains("closeAuthorization"));
        assertTrue(client.contains("/close"));
        // W-7 补强：close 非 CLOSED 不报已解约、query 未知态不透传。
        assertTrue(client.contains("CLOSE_NOT_CONFIRMED"));
        assertTrue(client.contains("UNKNOWN_STATE"));
        String authService = source("service/WeChatPayoutAuthorizationService.java");
        assertTrue(authService.contains("尚未解除"));
        assertTrue(authService.contains("微信支付设置"));
        String controller = source("api/WechatPayoutAuthorizationController.java");
        assertTrue(controller.contains("/close"));
    }

    @Test
    void w8Session404W9SanitizedW10NetEstimate() throws Exception {
        String session = source("service/SessionService.java");
        assertTrue(session.contains("W-8"));
        assertTrue(session.contains("开门指令下发失败，请稍后重试或联系客服"));
        assertTrue(!session.contains("请确认 device-service 在线"));
        String order = source("service/OrderService.java");
        assertTrue(order.contains("effectivePaidNetCents"));
    }
}
