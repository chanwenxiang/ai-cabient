package com.aicabinet.trade.service;

import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.config.NotificationProperties;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.config.WeChatOfficialAccountProperties;
import com.aicabinet.trade.domain.NotificationLog;
import com.aicabinet.trade.domain.NotificationTemplate;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.NotificationLogMapper;
import com.aicabinet.trade.mapper.NotificationTemplateMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.WebhookSmsSender;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import com.aicabinet.trade.wechat.WeChatOfficialAccountClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.aicabinet.trade.sms.AliyunSmsSender;
import com.aicabinet.trade.wechat.MiniAppTarget;

@ExtendWith(MockitoExtension.class)
class ExternalNotificationDispatcherTest {

    @Mock private NotificationLogMapper logRepository;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private NotificationTemplateMapper templateRepository;
    @Mock private WeChatMiniAppClient weChatMiniAppClient;
    @Mock private WeChatOfficialAccountClient weChatOfficialAccountClient;
    @Mock private WebhookSmsSender smsSender;
    @Mock private AliyunSmsSender aliyunSmsSender;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> claimOps;

    private static final WeChatMiniAppProperties WECHAT_PROPS =
            new WeChatMiniAppProperties(false, null, null, "merchant-tpl", "pages/alerts/alerts",
                    "consumer-tpl", "pages/messages/messages", null, null, null, null, "formal");
    private static final WeChatOfficialAccountProperties OFFICIAL_PROPS =
            new WeChatOfficialAccountProperties(true, "gh_official", "secret", "official-tpl",
                    "", "https://example.test/callback", "consumer-app", "pages/messages/messages",
                    "merchant-app", "pages/home/home", "merchant-report-tpl", "official-refund-tpl",
                    "official-withdraw-tpl", "official-withdraw-failed-tpl", "official-dispute-tpl", "测试品牌");

    private ExternalNotificationDispatcher dispatcher(boolean wechat, boolean sms) {
        return dispatcher(wechat, sms, false);
    }

    private ExternalNotificationDispatcher dispatcher(boolean wechat, boolean sms, boolean async) {
        return dispatcher(wechat, sms, async, OFFICIAL_PROPS);
    }

    private ExternalNotificationDispatcher dispatcher(boolean wechat, boolean sms, boolean async,
                                                       WeChatOfficialAccountProperties officialProps) {
        return new ExternalNotificationDispatcher(logRepository, userInfoRepository, templateRepository,
                weChatMiniAppClient, WECHAT_PROPS, weChatOfficialAccountClient, officialProps, smsSender,
                new NotifyChannelSwitchService(org.mockito.Mockito.mock(SystemConfigService.class), new NotificationProperties(wechat, sms, async)),
                aliyunSmsSender, extClaimProvider());
    }

    /** 默认无 Redis（fail-open）：外部防重只依赖 alreadySent 查库层（WA-024 声明锁缺省跳过）。 */
    private ObjectProvider<StringRedisTemplate> extClaimProvider() {
        return extClaimProviderWith(null);
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<StringRedisTemplate> extClaimProviderWith(StringRedisTemplate template) {
        ObjectProvider<StringRedisTemplate> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(template);
        return provider;
    }

    private static NotificationDispatchMessage message() {
        return new NotificationDispatchMessage("order_paid", 100L, "订单支付成功",
                "您的订单 O1 已支付 12 元", "ORDER", "O1", Map.of("amount", "12.00"), null);
    }

    private static NotificationTemplate template(String channels) {
        NotificationTemplate tpl = new NotificationTemplate();
        tpl.setTemplateCode("order_paid");
        tpl.setChannels(channels);
        return tpl;
    }

    private static NotificationTemplate template(String code, String channels, String aliyunTemplateCode) {
        NotificationTemplate tpl = new NotificationTemplate();
        tpl.setTemplateCode(code);
        tpl.setChannels(channels);
        tpl.setAliyunTemplateCode(aliyunTemplateCode);
        return tpl;
    }

    private static UserInfo user(String openId, String phone) {
        UserInfo u = new UserInfo();
        u.setUserId(100L);
        u.setWxOpenId(openId);
        u.setPhoneNumber(phone);
        return u;
    }

    private static UserInfo officialUser() {
        UserInfo u = user("mini-openid", null);
        u.setWxOfficialOpenId("official-openid");
        u.setWxOfficialAppId("gh_official");
        return u;
    }

    @Test
    void dispatch_asyncSmsFailure_rethrowsForKafkaRetry() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,SMS", null)));
        doThrow(new IllegalStateException("sms gateway down")).when(smsSender)
                .sendMessage(eq("13800138000"), anyString());
        NotificationDispatchMessage msg = new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12 元", "ORDER", "O1");

        assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(msg));
    }

    @Test
    void dispatch_asyncSmsFailure_logPersistFailureDoesNotMaskChannelFailure() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,SMS", null)));
        doThrow(new IllegalStateException("sms gateway down")).when(smsSender)
                .sendMessage(eq("13800138000"), anyString());
        doThrow(new IllegalStateException("log db down")).when(logRepository).save(any());
        NotificationDispatchMessage msg = new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12 元", "ORDER", "O1");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(msg));
        assertTrue(error.getMessage().contains("notification dispatch failed"));
        assertTrue(error.getCause().getMessage().contains("sms gateway down"));
    }

    @Test
    void dispatch_shouldPushWechatWhenEnabledAndOpenIdBound() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", null)));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), eq(MiniAppTarget.CONSUMER)))
                .thenReturn(true);

        dispatcher.dispatch(message());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatMiniAppClient).sendSubscribeMessage(
                eq("openid-1"), eq("consumer-tpl"), eq("pages/messages/messages"), data.capture(), eq(MiniAppTarget.CONSUMER));
        assertEquals(Set.of("thing8", "thing2"), data.getValue().keySet());
        assertEquals("订单支付成功", data.getValue().get("thing8"));
        assertEquals("您的订单 O1 已支付 12 元", data.getValue().get("thing2"));
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("WECHAT_SUBSCRIBE", captor.getValue().getChannel());
    }

    @Test
    void dispatch_boundOfficialAccount_usesOfficialTemplateWithClientMsgId() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-tpl"), anyMap(),
                eq("client-1"), eq(MiniAppTarget.CONSUMER),
                eq("pages/order-detail/order-detail?orderId=O1"), eq(true))).thenReturn(true);
        NotificationDispatchMessage msg = new NotificationDispatchMessage("order_paid", 100L, "订单支付成功",
                "您的订单 O1 已支付 12 元", "ORDER", "O1", Map.of("amount", "12.00"), "client-1");

        dispatcher.dispatch(msg);

        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatOfficialAccountClient).sendTemplateMessage(eq("official-openid"), eq("official-tpl"),
                data.capture(), eq("client-1"), eq(MiniAppTarget.CONSUMER),
                eq("pages/order-detail/order-detail?orderId=O1"), eq(true));
        assertEquals("订单支付成功", data.getValue().get("thing2"));
        // 服务号 amount 型字段统一带「元」单位（withYuan 收口，商户侧 2026-12-02 同款依据）
        assertEquals("12.00元", data.getValue().get("amount3"));
        assertEquals("测试品牌", data.getValue().get("thing20"));
        assertTrue(data.getValue().get("time6") != null, "消费时间必须填写");
        verify(weChatMiniAppClient, never()).sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), any());
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("WECHAT_OFFICIAL", captor.getValue().getChannel());
        assertEquals("client-1", captor.getValue().getClientMsgId());
    }

    @Test
    void dispatch_boundOfficialAccount_padsIntegerAmountToTwoDecimals() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-tpl"), anyMap(),
                eq("client-2"), eq(MiniAppTarget.CONSUMER),
                eq("pages/order-detail/order-detail?orderId=O1"), eq(true))).thenReturn(true);
        NotificationDispatchMessage msg = new NotificationDispatchMessage("order_paid", 100L, "订单支付成功",
                "您的订单 O1 已支付 1 元", "ORDER", "O1", Map.of("amount", "1"), "client-2");

        dispatcher.dispatch(msg);

        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatOfficialAccountClient).sendTemplateMessage(eq("official-openid"), eq("official-tpl"),
                data.capture(), eq("client-2"), eq(MiniAppTarget.CONSUMER),
                eq("pages/order-detail/order-detail?orderId=O1"), eq(true));
        assertEquals("1.00元", data.getValue().get("amount3"));
    }

    @Test
    void dispatch_refund_usesRefundTemplateAndFields() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-refund-tpl"), anyMap(),
                eq("refund-client"), eq(MiniAppTarget.CONSUMER),
                eq("pages/order-detail/order-detail?orderId=O1"), eq(true))).thenReturn(true);
        NotificationDispatchMessage msg = new NotificationDispatchMessage("refund_success", 100L, "退款成功",
                "您的订单 O1 已退款 5.50 元", "REFUND", "O1", Map.of("amount", "5.50"), "refund-client");

        dispatcher.dispatch(msg);

        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatOfficialAccountClient).sendTemplateMessage(eq("official-openid"), eq("official-refund-tpl"),
                data.capture(), eq("refund-client"), eq(MiniAppTarget.CONSUMER),
                eq("pages/order-detail/order-detail?orderId=O1"), eq(true));
        assertEquals("5.50元", data.getValue().get("amount3"));
        assertEquals("O1", data.getValue().get("character_string1"));
        assertEquals("测试品牌", data.getValue().get("thing16"));
        assertTrue(data.getValue().get("time5") != null);
    }

    @Test
    void dispatch_withdrawSuccess_usesMerchantTemplateAndAudience() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-withdraw-tpl"), anyMap(),
                eq("withdraw-1"), eq(MiniAppTarget.MERCHANT), eq("pages/wallet/wallet"), eq(true)))
                .thenReturn(true);
        NotificationDispatchMessage msg = new NotificationDispatchMessage("merchant_withdraw_success", 100L,
                "提现成功通知", "提现 1.00 元已到账", "WITHDRAW_SUCCESS", "W1",
                Map.of("amount", "1.00", "fee", "0.10", "receivedAmount", "0.90",
                        "requestTime", "2026年11月26日 10:00"), "withdraw-1", "MERCHANT", "M1");

        dispatcher.dispatch(msg);

        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatOfficialAccountClient).sendTemplateMessage(eq("official-openid"), eq("official-withdraw-tpl"),
                data.capture(), eq("withdraw-1"), eq(MiniAppTarget.MERCHANT), eq("pages/wallet/wallet"), eq(true));
        assertEquals("1.00元", data.getValue().get("amount2"));
        assertEquals("0.10元", data.getValue().get("amount4"));
        assertEquals("0.90元", data.getValue().get("amount5"));
        assertEquals("2026年11月26日 10:00", data.getValue().get("time3"));
        assertTrue(data.getValue().get("time9") != null);
        ArgumentCaptor<NotificationLog> logCaptor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(logCaptor.capture());
        assertEquals("MERCHANT", logCaptor.getValue().getAudience());
        assertEquals("M1", logCaptor.getValue().getMerchantId());
    }

    @Test
    void dispatch_withdrawFailed_mapsFundingShortageToOtherReason() {
        assertWithdrawFailureEnum("备付金不足", "其他原因", "withdraw-failed-1");
    }

    @Test
    void dispatch_withdrawFailed_mapsBankRejectToAccountError() {
        assertWithdrawFailureEnum("银行卡拒收", "账户信息有误", "withdraw-failed-2");
    }

    @Test
    void dispatch_withdrawFailed_mapsCountLimitToApprovedEnum() {
        assertWithdrawFailureEnum("SENDNUM_LIMIT", "提现次数超限", "withdraw-failed-3");
    }

    private void assertWithdrawFailureEnum(String reason, String expected, String clientMsgId) {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-withdraw-failed-tpl"), anyMap(),
                eq(clientMsgId), eq(MiniAppTarget.MERCHANT), eq("pages/wallet/wallet"), eq(true)))
                .thenReturn(true);
        NotificationDispatchMessage msg = new NotificationDispatchMessage("merchant_withdraw_failed", 100L,
                "提现失败提醒", "提现 1.00 元失败", "WITHDRAW_FAILED", "W1",
                Map.of("amount", "1.00", "account", "M1", "requestTime", "2026年11月26日 10:00",
                        "failureReason", reason), clientMsgId, "MERCHANT", "M1");

        dispatcher.dispatch(msg);

        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatOfficialAccountClient).sendTemplateMessage(eq("official-openid"),
                eq("official-withdraw-failed-tpl"), data.capture(), eq(clientMsgId),
                eq(MiniAppTarget.MERCHANT), eq("pages/wallet/wallet"), eq(true));
        assertEquals("M1", data.getValue().get("character_string5"));
        assertEquals("1.00元", data.getValue().get("amount2"));
        assertEquals(expected, data.getValue().get("const4"));
    }

    @Test
    void dispatch_disputeCreated_mapsToProcessingEnum() {
        assertDisputeConst7("", "处理中");
    }

    @Test
    void dispatch_disputeWaive_mapsToRefundEnum() {
        assertDisputeConst7("WAIVE", "已退款");
    }

    @Test
    void dispatch_disputeKeep_mapsToClosedEnum() {
        assertDisputeConst7("KEEP", "已关闭");
    }

    @Test
    void dispatch_disputeAdjust_mapsToClosedEnum() {
        assertDisputeConst7("ADJUST", "已关闭");
    }

    private void assertDisputeConst7(String resolutionType, String expected) {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-dispute-tpl"), anyMap(),
                anyString(), eq(MiniAppTarget.CONSUMER), anyString(), eq(true))).thenReturn(true);
        String clientMsgId = "dispute-" + (resolutionType == null || resolutionType.isBlank() ? "created" : resolutionType);
        NotificationDispatchMessage msg = new NotificationDispatchMessage("dispute_resolved", 100L,
                "售后处理完成", "订单 O1 已处理", "DISPUTE", "T1",
                Map.of("orderId", "O1", "productName", "雪碧", "orderAmount", "5.00",
                        "resolutionType", resolutionType), clientMsgId);

        dispatcher.dispatch(msg);

        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatOfficialAccountClient).sendTemplateMessage(eq("official-openid"), eq("official-dispute-tpl"),
                data.capture(), eq(clientMsgId), eq(MiniAppTarget.CONSUMER),
                eq("pages/dispute/detail?ticketId=T1"), eq(true));
        assertEquals("O1", data.getValue().get("character_string1"));
        assertEquals("雪碧", data.getValue().get("thing5"));
        assertEquals("5.00元", data.getValue().get("amount2"));
        assertEquals(expected, data.getValue().get("const7"));
    }

    @Test
    void dispatch_officialTemplateMissing_fallsBackToMiniProgram() {
        WeChatOfficialAccountProperties props = new WeChatOfficialAccountProperties(
                true, "gh_official", "secret", "official-tpl", "", "https://example.test/callback",
                "consumer-app", "pages/messages/messages", "merchant-app", "pages/home/home",
                "merchant-report-tpl", "", "official-withdraw-tpl", "official-withdraw-failed-tpl",
                "official-dispute-tpl", "测试品牌");
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false, false, props);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(),
                eq(MiniAppTarget.CONSUMER))).thenReturn(true);
        NotificationDispatchMessage msg = new NotificationDispatchMessage("refund_success", 100L, "退款成功",
                "您的订单 O1 已退款 5.50 元", "REFUND", "O1", Map.of("amount", "5.50"), "refund-client");

        dispatcher.dispatch(msg);

        verify(weChatOfficialAccountClient, never()).sendTemplateMessage(anyString(), anyString(), anyMap(),
                anyString(), any(MiniAppTarget.class), anyString(), anyBoolean());
        verify(weChatMiniAppClient).sendSubscribeMessage(eq("mini-openid"), eq("consumer-tpl"),
                eq("pages/messages/messages"), anyMap(), eq(MiniAppTarget.CONSUMER));
    }

    @Test
    void dispatch_officialFailure_doesNotFallbackToMiniProgram() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-tpl"), anyMap(),
                anyString(), eq(MiniAppTarget.CONSUMER), anyString(), eq(true))).thenReturn(false);

        dispatcher.dispatch(message());

        verify(weChatMiniAppClient, never()).sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), any());
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("WECHAT_OFFICIAL", captor.getValue().getChannel());
        assertEquals("FAILED", captor.getValue().getStatus());
    }

    @Test
    void dispatch_officialAppIdMismatch_fallsBackToMiniProgram() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        UserInfo user = officialUser();
        user.setWxOfficialAppId("gh_other");
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), eq(MiniAppTarget.CONSUMER)))
                .thenReturn(true);

        dispatcher.dispatch(message());

        verify(weChatOfficialAccountClient, never()).sendTemplateMessage(anyString(), anyString(), anyMap(),
                anyString(), any(MiniAppTarget.class), anyString(), anyBoolean());
        verify(weChatMiniAppClient).sendSubscribeMessage(eq("mini-openid"), eq("consumer-tpl"),
                eq("pages/messages/messages"), anyMap(), eq(MiniAppTarget.CONSUMER));
    }

    @Test
    void dispatch_wechatFailureIsLoggedWithoutBlockingInApp() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", null)));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), eq(MiniAppTarget.CONSUMER)))
                .thenReturn(false);

        dispatcher.dispatch(message());

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
        assertTrue(captor.getValue().getBody().contains("投递失败"));
    }

    @Test
    void dispatch_asyncWechatFalse_rethrowsForKafkaRetry() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", null)));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(),
                eq(MiniAppTarget.CONSUMER))).thenReturn(false);

        assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(message()));

        ArgumentCaptor<NotificationLog> saved = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertTrue(saved.getAllValues().stream().anyMatch(row -> "FAILED".equals(row.getStatus())));
    }

    @Test
    void dispatch_asyncWechatException_rethrowsOriginalCause() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", null)));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(),
                eq(MiniAppTarget.CONSUMER))).thenThrow(new IllegalStateException("wechat down"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> dispatcher.dispatch(message()));

        assertTrue(error.getMessage().contains("notification dispatch failed"));
        assertTrue(error.getCause().getMessage().contains("wechat down"));
    }

    @Test
    void dispatch_aliyunTemplatePath_mapsParamsAndUsesRegisteredCode() {
        // V441：CODE 来自模板行自身（未登记就不发），参数只保留模板声明的两组（不再注入 service_phone）
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(aliyunSmsSender.isConfigured()).thenReturn(true);
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,WECHAT_SUBSCRIBE,SMS", "SMS_512512665")));

        NotificationDispatchMessage msg = new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12.5 元", "ORDER", "O1",
                Map.of("orderId", "O1", "amount", "12.5"));
        dispatcher.dispatch(msg);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> captor =
                ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        verify(aliyunSmsSender).sendMessage(eq("13800138000"), eq("SMS_512512665"), captor.capture());
        assertEquals(Map.of("order_no", "O1", "amount", "12.5"), captor.getValue());
        verify(smsSender, never()).sendMessage(anyString(), anyString());
        ArgumentCaptor<NotificationLog> logCaptor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(logCaptor.capture());
        assertEquals("SMS", logCaptor.getValue().getChannel());
    }

    @Test
    void dispatch_otherTemplatesNeverReuseDunningAliyunCode() {
        // 回归（2026-11-04）：order_paid 与催缴同键 {orderId, amount}，此前会被套成催缴文案；
        // 现在必须用该模板自己登记的 CODE。
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(aliyunSmsSender.isConfigured()).thenReturn(true);
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("order_paid", "IN_APP,WECHAT_SUBSCRIBE,SMS", "SMS_ORDER_PAID")));

        NotificationDispatchMessage msg = new NotificationDispatchMessage("order_paid", 100L,
                "订单支付成功", "您的订单 O1 已支付 12 元", "ORDER", "O1",
                Map.of("orderId", "O1", "amount", "12"));
        dispatcher.dispatch(msg);

        verify(aliyunSmsSender).sendMessage(eq("13800138000"), eq("SMS_ORDER_PAID"), anyMap());
        verify(aliyunSmsSender, never()).sendMessage(anyString(), eq("SMS_512512665"), anyMap());
    }

    @Test
    void dispatch_templateWithoutAliyunCodeFallsBackToWebhook() {
        // 模板 channels 含 SMS 但没登记阿里云 CODE ⇒ 不得猜用别的模板，回退既有 webhook 文本通道
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,SMS", null)));

        NotificationDispatchMessage msg = new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12.5 元", "ORDER", "O1",
                Map.of("orderId", "O1", "amount", "12.5"));
        dispatcher.dispatch(msg);

        verify(aliyunSmsSender, never()).sendMessage(anyString(), anyString(), anyMap());
        verify(smsSender).sendMessage(eq("13800138000"), anyString());
    }

    @Test
    void dispatch_webhookFallback_whenAliyunNotConfigured() {
        // 已登记 CODE 但阿里云未配齐 ⇒ 回退 webhook 文本通道（既有行为不变）
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,SMS", "SMS_512512665")));
        when(aliyunSmsSender.isConfigured()).thenReturn(false);

        NotificationDispatchMessage msg = new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12.5 元", "ORDER", "O1",
                Map.of("orderId", "O1", "amount", "12.5"));
        dispatcher.dispatch(msg);

        verify(aliyunSmsSender, never()).sendMessage(anyString(), anyString(), anyMap());
        verify(smsSender).sendMessage(eq("13800138000"), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_wechatThingFieldsClippedTo20Chars() {
        // 2026-10-20：微信 thing 字段限 20 字符，超长整条拒发——发送侧必须兜底截断
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", null)));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), eq(MiniAppTarget.CONSUMER)))
                .thenReturn(true);

        NotificationDispatchMessage longMsg = new NotificationDispatchMessage("order_paid", 100L,
                "这是一个超过二十个字符的超长订单通知标题用于验证截断逻辑生效",
                "这也是一段超过二十个字符的超长正文内容用于验证 thing 字段截断兜底是否正常生效", "ORDER", "O1");
        dispatcher.dispatch(longMsg);

        ArgumentCaptor<Map<String, String>> payloadCaptor =
                ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        verify(weChatMiniAppClient).sendSubscribeMessage(
                anyString(), anyString(), anyString(), payloadCaptor.capture(), eq(MiniAppTarget.CONSUMER));
        assertEquals(Set.of("thing8", "thing2"), payloadCaptor.getValue().keySet());
        assertEquals(20, payloadCaptor.getValue().get("thing8").length());
        assertEquals(20, payloadCaptor.getValue().get("thing2").length());
    }

    @Test
    void dispatch_shouldPushSmsWhenEnabledAndPhoneBound() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        // CB-102：短信只在模板**明确登记了 SMS 渠道**时才发
        when(templateRepository.findByCode("order_paid")).thenReturn(Optional.of(smsTemplate()));

        dispatcher.dispatch(message());

        verify(smsSender).sendMessage(eq("13800138000"), anyString());
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("SMS", captor.getValue().getChannel());
    }

    /**
     * CB-102：模板查不到（停用/缺失/未登记）⇒ **不发短信**。
     *
     * <p>原实现对 {@code template == null} fail-open 返回 true，任何通知类型都会去尝试发短信——
     * 2026-12-08 {@code order_paid} 那 4 条 SMS FAILED 就是这么来的。短信只用于催缴与登录/换绑验证码。</p>
     */
    @Test
    void dispatch_shouldNotPushSmsWhenTemplateMissing() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("order_paid")).thenReturn(Optional.empty());

        dispatcher.dispatch(message());

        verify(smsSender, never()).sendMessage(anyString(), anyString());
    }

    /** 登记了 SMS 渠道、但没有阿里云 CODE ⇒ 走 webhook 文本兜底（与既有断言一致）。 */
    private com.aicabinet.trade.domain.NotificationTemplate smsTemplate() {
        com.aicabinet.trade.domain.NotificationTemplate t = new com.aicabinet.trade.domain.NotificationTemplate();
        t.setTemplateCode("order_paid");
        t.setChannels("IN_APP,WECHAT_SUBSCRIBE,SMS");
        return t;
    }

    @Test
    void dispatch_shouldDoNothingWhenChannelsDisabled() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, false);

        dispatcher.dispatch(message());

        verify(logRepository, never()).save(any(NotificationLog.class));
        verify(weChatMiniAppClient, never()).sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), any());
        verify(smsSender, never()).sendMessage(anyString(), anyString());
    }

    @Test
    void dispatch_shouldSkipWhenUserMissing() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.empty());

        dispatcher.dispatch(message());

        verify(weChatMiniAppClient, never()).sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), any());
        verify(smsSender, never()).sendMessage(anyString(), anyString());
    }

    @Test
    void dispatch_wechatOnlyTemplate_shouldNotSendSms() {
        // M09：模板 channels 仅 IN_APP,WECHAT_SUBSCRIBE（如 coupon_expiring），全局 sms 开启也不发短信
        ExternalNotificationDispatcher dispatcher = dispatcher(true, true);
        when(templateRepository.findByCode("order_paid")).thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE")));
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", "13800138000")));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), eq(MiniAppTarget.CONSUMER)))
                .thenReturn(true);

        dispatcher.dispatch(message());

        verify(smsSender, never()).sendMessage(anyString(), anyString());
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("WECHAT_SUBSCRIBE", captor.getValue().getChannel());
    }

    @Test
    void dispatch_smsChannelTemplate_shouldSendSms() {
        // M09：模板 channels 含 SMS 时短信照常发送
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(templateRepository.findByCode("order_paid")).thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE,SMS")));
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));

        dispatcher.dispatch(message());

        verify(smsSender).sendMessage(eq("13800138000"), anyString());
    }

    // ── SENT 语义三钉（2026-11-06 拍板 B 档：钉语义 + 改文案，回执采集暂不接）──

    @Test
    void sentStatusMeansChannelAccepted_notUserDelivery() {
        // 钉「SENT 的唯一含义 = 渠道已受理」：阿里云返回 OK 即写 SENT，与用户是否收到无关
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,SMS", "SMS_512512665")));
        when(aliyunSmsSender.isConfigured()).thenReturn(true);

        dispatcher.dispatch(new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12.5 元", "ORDER", "O1",
                Map.of("orderId", "O1", "amount", "12.5")));

        verify(aliyunSmsSender).sendMessage(eq("13800138000"), eq("SMS_512512665"), anyMap());
        ArgumentCaptor<NotificationLog> saved = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(saved.capture());
        assertEquals("SENT", saved.getValue().getStatus());
    }

    @Test
    void failedLogWhenSmsChannelCallFails() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,SMS")));
        doThrow(new IllegalStateException("webhook down")).when(smsSender).sendMessage(anyString(), anyString());

        dispatcher.dispatch(message());

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
        assertEquals("SMS", captor.getValue().getChannel());
    }

    @Test
    void failedLogWhenWechatRejectsSubscribeSend() {
        // 微信侧 false（errcode≠0）⇒ 不落 SENT，但必须留 FAILED 供运营排查。
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", null)));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(),
                eq(MiniAppTarget.CONSUMER))).thenReturn(false);

        dispatcher.dispatch(message());

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
    }

    @Test
    void dispatch_partialChannelRetry_doesNotResendSuccessfulWechat() {
        ExternalNotificationDispatcher dispatcher = dispatcher(true, true, true);
        UserInfo u = officialUser();
        u.setPhoneNumber("13800138000");
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(u));
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE,SMS")));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), eq("official-tpl"), anyMap(),
                anyString(), eq(MiniAppTarget.CONSUMER), anyString(), eq(true))).thenReturn(true);
        doThrow(new IllegalStateException("sms gateway down")).when(smsSender)
                .sendMessage(eq("13800138000"), anyString());
        // selectCount 调用序：轮1 微信 alreadySent=0、短信 alreadySent=0、FAILED 查重=0；
        // 轮2 微信 alreadySent=1（已发跳过）、短信 alreadySent=0、FAILED 查重=1（已有行不重复落）
        when(logRepository.selectCount(any())).thenReturn(0L, 0L, 0L, 1L, 0L, 1L);

        assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(message()));
        assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(message()));

        verify(weChatOfficialAccountClient).sendTemplateMessage(anyString(), eq("official-tpl"), anyMap(),
                anyString(), eq(MiniAppTarget.CONSUMER), anyString(), eq(true));
        verify(smsSender, org.mockito.Mockito.times(2)).sendMessage(eq("13800138000"), anyString());
    }

    @Test
    void dispatch_aliyunAmbiguousFailure_doesNotFallbackToWebhook() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(aliyunSmsSender.isConfigured()).thenReturn(true);
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,SMS", "SMS_512512665")));
        doThrow(new AliyunSmsSender.AmbiguousDispatchException("read timeout", null))
                .when(aliyunSmsSender).sendMessage(anyString(), anyString(), anyMap());
        NotificationDispatchMessage msg = new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12 元", "ORDER", "O1",
                Map.of("orderId", "O1", "amount", "12"));

        dispatcher.dispatch(msg);

        verify(smsSender, never()).sendMessage(anyString(), anyString());
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
        assertEquals("SMS", captor.getValue().getChannel());
    }

    @Test
    void dispatch_aliyunExplicitRejection_fallsBackToWebhook() {
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(aliyunSmsSender.isConfigured()).thenReturn(true);
        when(templateRepository.findByCode("unpaid_order_dunning"))
                .thenReturn(Optional.of(template("unpaid_order_dunning", "IN_APP,SMS", "SMS_512512665")));
        doThrow(new AliyunSmsSender.RejectedDispatchException("template rejected"))
                .when(aliyunSmsSender).sendMessage(anyString(), anyString(), anyMap());
        NotificationDispatchMessage msg = new NotificationDispatchMessage("unpaid_order_dunning", 100L,
                "订单未支付提醒", "您的订单 O1 尚未支付 12 元", "ORDER", "O1",
                Map.of("orderId", "O1", "amount", "12"));

        dispatcher.dispatch(msg);

        verify(smsSender).sendMessage(eq("13800138000"), anyString());
    }

    @Test
    void notificationLogCarriesNoDeliveryReceiptSoSentCannotMeanArrival() {
        // 表里没有到达/回执列 ⇒ 任何把 SENT 读成「到达率」的界面/报表都是错的。
        // 将来真要接回执，必须同时新增列、改这条钉测与 javadoc 语义，不能悄悄把 SENT 升级成「已送达」。
        for (java.lang.reflect.Field f : NotificationLog.class.getDeclaredFields()) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            assertTrue(!n.contains("deliver") && !n.contains("receipt") && !n.contains("arrive"),
                    () -> "notification_log 出现了投递/回执列：" + f.getName() + " ⇒ SENT 的语义必须重新定义");
        }
    }

    @Test
    void dispatch_wechatOfficial_extClaimHeldByConcurrentSender_throwsNotifyClaimBusy() {
        // WA-024：SETNX 声明锁被并发发送方持有 → 抛 NotifyClaimBusyException（异步链路据此 release
        // 去重槽交 Kafka 重投补发）。旧实现静默跳过会被上游当「成功」终态化，持锁方随后发送失败
        // ⇒ 通知被吞不重试；故此处必须抛，绝不静默 return。
        ExternalNotificationDispatcher dispatcher = new ExternalNotificationDispatcher(
                logRepository, userInfoRepository, templateRepository,
                weChatMiniAppClient, WECHAT_PROPS, weChatOfficialAccountClient, OFFICIAL_PROPS, smsSender,
                new NotifyChannelSwitchService(org.mockito.Mockito.mock(SystemConfigService.class),
                        new NotificationProperties(true, false, false)),
                aliyunSmsSender, extClaimProviderWith(redisTemplate));
        when(redisTemplate.opsForValue()).thenReturn(claimOps);
        when(claimOps.setIfAbsent(org.mockito.ArgumentMatchers.startsWith("aicabinet:notify:ext-claim:"),
                eq("SENDING"), any())).thenReturn(false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));

        com.aicabinet.trade.messaging.NotifyClaimBusyException error = assertThrows(
                com.aicabinet.trade.messaging.NotifyClaimBusyException.class,
                () -> dispatcher.dispatch(message()));

        assertTrue(error.getMessage().contains("claim busy"));
        assertTrue(error.getMessage().contains("WECHAT_OFFICIAL"));
        verify(weChatOfficialAccountClient, never()).sendTemplateMessage(anyString(), anyString(), anyMap(),
                anyString(), any(), anyString(), anyBoolean());
        verify(logRepository, never()).save(any());
    }

    @Test
    void dispatch_wechatOfficial_claimAcquiredThenSendFailure_releasesClaimForRetry() {
        // WA-024：拿到声明锁但发送未成功 → 删除声明 key 允许后续重试。
        ExternalNotificationDispatcher dispatcher = new ExternalNotificationDispatcher(
                logRepository, userInfoRepository, templateRepository,
                weChatMiniAppClient, WECHAT_PROPS, weChatOfficialAccountClient, OFFICIAL_PROPS, smsSender,
                new NotifyChannelSwitchService(org.mockito.Mockito.mock(SystemConfigService.class),
                        new NotificationProperties(true, false, false)),
                aliyunSmsSender, extClaimProviderWith(redisTemplate));
        when(redisTemplate.opsForValue()).thenReturn(claimOps);
        when(claimOps.setIfAbsent(org.mockito.ArgumentMatchers.startsWith("aicabinet:notify:ext-claim:"),
                eq("SENDING"), any())).thenReturn(true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), anyString(), anyMap(),
                anyString(), any(), anyString(), anyBoolean())).thenReturn(false);

        dispatcher.dispatch(message());

        verify(redisTemplate).delete(org.mockito.ArgumentMatchers.startsWith("aicabinet:notify:ext-claim:"));
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).save(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
    }

    @Test
    void dispatch_wechatOfficial_redisUnavailable_failOpenAndSend() {
        // WA-024：Redis 不可用 fail-open——声明锁跳过，直接发送（保持既有可用性）。
        ExternalNotificationDispatcher dispatcher = new ExternalNotificationDispatcher(
                logRepository, userInfoRepository, templateRepository,
                weChatMiniAppClient, WECHAT_PROPS, weChatOfficialAccountClient, OFFICIAL_PROPS, smsSender,
                new NotifyChannelSwitchService(org.mockito.Mockito.mock(SystemConfigService.class),
                        new NotificationProperties(true, false, false)),
                aliyunSmsSender, extClaimProviderWith(redisTemplate));
        when(redisTemplate.opsForValue()).thenReturn(claimOps);
        when(claimOps.setIfAbsent(anyString(), eq("SENDING"), any()))
                .thenThrow(new IllegalStateException("redis down"));
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(officialUser()));
        when(weChatOfficialAccountClient.sendTemplateMessage(anyString(), anyString(), anyMap(),
                anyString(), any(), anyString(), anyBoolean())).thenReturn(true);

        dispatcher.dispatch(message());

        verify(weChatOfficialAccountClient).sendTemplateMessage(anyString(), anyString(), anyMap(),
                anyString(), any(), anyString(), anyBoolean());
        verify(logRepository).save(any());
    }

    @Test
    void dispatch_blankClientMsgId_savesResolvedKeySoAlreadySentCanMatchOnRetry() {
        // 消息重复修复（lane D）：直发消息不带 clientMsgId 时，SENT 行必须存 resolved
        // 哈希（与 alreadySent 查询同口径），否则重试永不命中、短信真重发。
        ExternalNotificationDispatcher dispatcher = dispatcher(false, true);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user(null, "13800138000")));
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,SMS")));

        dispatcher.dispatch(message());
        dispatcher.dispatch(message());

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        String first = captor.getAllValues().get(0).getClientMsgId();
        assertTrue(first != null && first.matches("[0-9a-f]{32}"), "resolved key 应为 32 位哈希: " + first);
        assertEquals(first, captor.getAllValues().get(1).getClientMsgId());
        assertEquals("SMS", captor.getAllValues().get(0).getChannel());
    }

    @Test
    void dispatch_failedLogAlreadyExists_doesNotInsertDuplicateFailedRow() {
        // 每重试一轮落一条 FAILED 会刷屏运营列表：同 resolved 键+渠道已有 FAILED 行则不重复落。
        ExternalNotificationDispatcher dispatcher = dispatcher(true, false);
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user("openid-1", null)));
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(),
                eq(MiniAppTarget.CONSUMER))).thenReturn(false);
        // alreadySent=0（未成功过）→ 发送失败 → FAILED 查重=1（已有失败行）
        when(logRepository.selectCount(any())).thenReturn(0L, 1L);

        dispatcher.dispatch(message());

        verify(logRepository, never()).save(any(NotificationLog.class));
    }
}
