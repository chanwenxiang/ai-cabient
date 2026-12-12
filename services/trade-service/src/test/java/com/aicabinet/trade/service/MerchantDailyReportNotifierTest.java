package com.aicabinet.trade.service;

import com.aicabinet.trade.config.MerchantDailyReportProperties;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.config.WeChatOfficialAccountProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.NotificationLog;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.NotificationLogMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import com.aicabinet.trade.wechat.WeChatOfficialAccountClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商户每日经营日报（MA-377）。
 *
 * <p>钉住的四件事：① 未配模板/渠道关/商户没人绑微信时**不发且不抛**（fail-closed）；
 * ② 目标端必须是 MERCHANT（用消费者 token 发商户 openid 必回 400，静默废掉整个功能）；
 * ③ data 键名全部来自配置（模板换关键词不用改代码）；④ 同一人同一天只发一条（重跑不轰炸）。
 */
class MerchantDailyReportNotifierTest {

    private static final String MERCHANT_ID = "M1";
    private static final String BIZ_ID = "2026-10-15";

    private MerchantDailyReportNotifier.MerchantDailyReport report() {
        return new MerchantDailyReportNotifier.MerchantDailyReport(
                MERCHANT_ID, BIZ_ID, "2026年10月15日", 190_123L, 293);
    }

    private WeChatMiniAppProperties merchantReady() {
        return new WeChatMiniAppProperties(true, "legacy-id", "legacy-secret",
                "tpl-merchant", "pages/alerts/alerts",
                null, null,
                "consumer-app", "consumer-secret", "merchant-app", "merchant-secret", "formal");
    }

    private MerchantDailyReportProperties configured() {
        return new MerchantDailyReportProperties(true, "tpl-daily-report", "", "", "", "", "", "", "");
    }

    private WeChatOfficialAccountProperties officialDisabled() {
        return new WeChatOfficialAccountProperties(false, "", "", "", "", "", "", "", "", "", "", "", "", "", "", "");
    }

    private WeChatOfficialAccountProperties officialReady() {
        return new WeChatOfficialAccountProperties(true, "gh_official", "secret", "consumer-tpl",
                "", "https://example.test/callback", "consumer-app", "pages/messages/messages",
                "merchant-app", "pages/home/home", "official-report-tpl", "official-refund-tpl", "",
                "", "official-dispute-tpl", "测试品牌");
    }

    private UserInfo operator(long userId, String openId) {
        UserInfo u = new UserInfo();
        u.setUserId(userId);
        u.setWxMerchantOpenId(openId);
        return u;
    }

    private OpsUserMerchant bind(long userId) {
        return new OpsUserMerchant(userId, MERCHANT_ID);
    }

    private record Fixture(MerchantDailyReportNotifier notifier,
                           WeChatMiniAppClient client,
                           WeChatOfficialAccountClient officialClient,
                           UserInfoMapper userRepo,
                           NotificationLogMapper logRepo) {
    }

    private Fixture fixture(MerchantDailyReportProperties props, boolean wechatOn, long logCount) {
        return fixture(props, wechatOn, logCount, officialDisabled());
    }

    private Fixture fixture(MerchantDailyReportProperties props, boolean wechatOn, long logCount,
                            WeChatOfficialAccountProperties officialProps) {
        OpsUserMerchantMapper bindRepo = mock(OpsUserMerchantMapper.class);
        when(bindRepo.findActiveByMerchantId(MERCHANT_ID)).thenReturn(List.of(bind(101L), bind(102L)));
        UserInfoMapper userRepo = mock(UserInfoMapper.class);
        when(userRepo.findByUserIdIn(any())).thenReturn(List.of(
                operator(101L, "openid-101"), operator(102L, "")));
        MerchantMapper merchantRepo = mock(MerchantMapper.class);
        Merchant merchant = new Merchant();
        merchant.setMerchantId(MERCHANT_ID);
        merchant.setMerchantName("测试商户");
        when(merchantRepo.selectById(MERCHANT_ID)).thenReturn(merchant);
        WeChatMiniAppClient client = mock(WeChatMiniAppClient.class);
        when(client.sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(true);
        WeChatOfficialAccountClient officialClient = mock(WeChatOfficialAccountClient.class);
        NotifyChannelSwitchService channelSwitch = mock(NotifyChannelSwitchService.class);
        when(channelSwitch.wechatEnabled()).thenReturn(wechatOn);
        NotificationLogMapper logRepo = mock(NotificationLogMapper.class);
        when(logRepo.selectCount(any())).thenReturn(logCount);
        MerchantDailyReportNotifier notifier = new MerchantDailyReportNotifier(
                bindRepo, userRepo, merchantRepo, client, merchantReady(), officialClient, officialProps,
                props, channelSwitch, logRepo);
        return new Fixture(notifier, client, officialClient, userRepo, logRepo);
    }

    @Test
    void merchantFallback_doesNotUseConsumerOpenId() {
        Fixture f = fixture(configured(), true, 0L);
        UserInfo consumerOnly = operator(101L, null);
        consumerOnly.setWxOpenId("consumer-openid");
        when(f.userRepo().findByUserIdIn(any())).thenReturn(List.of(consumerOnly, operator(102L, "")));

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier.send(new MerchantDailyReportNotifier.MerchantDailyReport(
                MERCHANT_ID, "2026-11-26", "2026-11-26", 0, 0));

        assertEquals(0, result.sent());
        verify(f.client, never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
        verify(f.logRepo, never()).insert(any(NotificationLog.class));
    }

    @Test
    void sendsToMerchantMiniappWithConfiguredKeys() {
        Fixture f = fixture(configured(), true, 0L);

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().send(report());

        assertEquals(1, result.sent(), "101 有 openid、102 没有 ⇒ 只发 1 人");
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(f.client()).sendSubscribeMessage(eq("openid-101"), eq("tpl-daily-report"),
                eq("pages/home/home"), data.capture(), eq(MiniAppTarget.MERCHANT));
        assertEquals("1901.23", data.getValue().get("amount1"), "销售额（纯数字——日报模板文案自带元，2026-12-01 决策勿加）");
        assertEquals("293", data.getValue().get("number2"), "成交笔数");
        assertEquals("6.49", data.getValue().get("amount3"), "客单价（纯数字，同上）");
        assertEquals(3, data.getValue().size(), "只发模板已定义的三项，多传键会被微信拒");
    }

    @Test
    void amountUnitOnlyForAmountTypeKeys_numberStaysPlain() {
        // 运营换模板把金额键配成 number*（number 类型只收纯数字，带元会被 47003 整条拒发）
        // ⇒ 按键名前缀自适应：amount* 带元，number*/其它前缀保持纯数字
        assertEquals("1901.23", MerchantDailyReportNotifier.wechatAmount("number1", 190123L));
        assertEquals("1901.23", MerchantDailyReportNotifier.wechatAmount("salesAmount", 190123L));
        assertEquals("1901.23元", MerchantDailyReportNotifier.wechatAmount("amount9", 190123L));
        assertEquals("0.00元", MerchantDailyReportNotifier.wechatAmount("amount1", 0L));
    }

    @Test
    void keywordNamesFollowConfig_notHardcoded() {
        // 换模板（关键词叫 amount5/sales_date…）只应改 env，不该改代码
        Fixture f = fixture(new MerchantDailyReportProperties(true, "tpl-2", "pages/home/home",
                "salesAmount", "orderCount", "unitPrice", "", "", ""), true, 0L);

        f.notifier().send(report());

        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(f.client()).sendSubscribeMessage(anyString(), eq("tpl-2"), anyString(), data.capture(),
                eq(MiniAppTarget.MERCHANT));
        assertTrue(data.getValue().containsKey("salesAmount"));
        assertTrue(data.getValue().containsKey("orderCount"));
        assertTrue(data.getValue().containsKey("unitPrice"));
    }

    @Test
    void boundOfficialOperator_usesSettlementTemplateFields() {
        Fixture f = fixture(configured(), true, 0L, officialReady());
        UserInfo u = operator(101L, "mini-openid");
        u.setWxOfficialOpenId("official-openid");
        u.setWxOfficialAppId("gh_official");
        when(f.userRepo().findByUserIdIn(any())).thenReturn(List.of(u, operator(102L, "")));
        when(f.officialClient().sendTemplateMessage(anyString(), anyMap(), anyString(),
                eq(MiniAppTarget.MERCHANT), anyString())).thenReturn(true);

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().send(report());

        assertEquals(1, result.sent());
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(f.officialClient()).sendTemplateMessage(eq("official-openid"), data.capture(), anyString(),
                eq(MiniAppTarget.MERCHANT), eq("pages/home/home"));
        assertEquals(Map.of("amount9", "1901.23元", "thing16", "测试商户", "time11", "2026年10月15日"),
                data.getValue(), "服务号模板键名与金额（amount 类型结尾带元）/商户名/时间映射");
        verify(f.client(), never()).sendSubscribeMessage(anyString(), anyString(), anyString(), anyMap(), any());
    }

    @Test
    void skipsEverythingWhenTemplateNotConfigured() {
        // 未配模板：不是「发一条空消息」，而是根本不打微信接口（fail-closed）
        Fixture f = fixture(MerchantDailyReportProperties.disabled(), true, 0L);

        assertEquals(0, f.notifier().send(report()).sent());
        verify(f.client(), never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void skipsWhenWechatChannelSwitchedOff() {
        Fixture f = fixture(configured(), false, 0L);

        assertEquals(0, f.notifier().send(report()).sent());
        verify(f.client(), never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void sameOperatorSameDayNotSentTwice() {
        // 调度重跑 / 运营台按日期重跑：站内信按商户幂等，微信按「人 × 日期」幂等
        Fixture f = fixture(configured(), true, 1L);

        assertEquals(0, f.notifier().send(report()).sent());
        verify(f.client(), never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void failedWechatSendIsRecordedAsFailedAndCanBeRetried() {
        Fixture f = fixture(configured(), true, 0L);
        when(f.client().sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(false);

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().send(report());

        assertEquals(0, result.sent());
        assertEquals(1, result.failed());
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(f.logRepo()).insert(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
    }

    @Test
    void operatorsWithFailedReports_areOperatorLevelAndExcludePairsWithSent() {
        // WA-027b：同商户 A(101) SENT、B(102) FAILED —— 旧商户级判据「任一操作员 SENT 就排除
        // 整户」会把 B 的失败日报永远吞掉；改操作员级后补跑目标只含 B。
        Fixture f = fixture(configured(), true, 0L);
        when(f.logRepo().selectList(any()))
                .thenReturn(List.of(failedRow(101L), failedRow(102L)));
        when(f.logRepo().selectCount(any())).thenReturn(1L, 0L); // 101 已 SENT → 排除；102 无 SENT → 补发

        var targets = f.notifier().operatorsWithFailedReports(BIZ_ID);

        assertEquals(1, targets.size());
        assertEquals(MERCHANT_ID, targets.get(0).merchantId());
        assertEquals(102L, targets.get(0).userId());
    }

    @Test
    void sendToOperator_deliversOnlyToTheGivenOperator() {
        // WA-027b：补跑只发指定操作员——A(101) 已收到不得被重发，B(102) 失败单独补。
        Fixture f = fixture(configured(), true, 0L);
        when(f.userRepo().findByUserIdIn(List.of(102L))).thenReturn(List.of(operator(102L, "openid-102")));

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().sendToOperator(report(), 102L);

        assertEquals(1, result.sent());
        verify(f.client()).sendSubscribeMessage(eq("openid-102"), anyString(), anyString(), any(), any());
        verify(f.client(), never()).sendSubscribeMessage(eq("openid-101"), anyString(), anyString(), any(), any());
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(f.logRepo()).insert(captor.capture());
        assertEquals("SENT", captor.getValue().getStatus());
    }

    /** 主跑留下的失败日志行（与 saveLog 落库形状一致，channel/bizType/bizId 供反查命中）。 */
    private NotificationLog failedRow(long userId) {
        NotificationLog row = new NotificationLog();
        row.setTemplateCode("merchant_settlement");
        row.setChannel("WECHAT_SUBSCRIBE");
        row.setAudience("MERCHANT");
        row.setUserId(userId);
        row.setMerchantId(MERCHANT_ID);
        row.setBizType("DAILY_INCOME");
        row.setBizId(BIZ_ID);
        row.setStatus("FAILED");
        return row;
    }

    @Test
    void businessSwitchDisabled_blocksOfficialChannelToo() {
        Fixture f = fixture(MerchantDailyReportProperties.disabled(), true, 0L, officialReady());

        assertEquals(MerchantDailyReportNotifier.DeliveryResult.EMPTY, f.notifier().send(report()));

        verify(f.officialClient(), never()).sendTemplateMessage(anyString(), anyMap(), anyString(),
                any(MiniAppTarget.class), anyString());
        verify(f.client, never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
    }

    private Fixture officialFixture(boolean sendOk) {
        OpsUserMerchantMapper bindRepo = mock(OpsUserMerchantMapper.class);
        when(bindRepo.findActiveByMerchantId(MERCHANT_ID)).thenReturn(List.of(bind(101L)));
        UserInfo user = operator(101L, "mini-openid");
        user.setWxOfficialOpenId("official-openid");
        user.setWxOfficialAppId("gh_official");
        UserInfoMapper userRepo = mock(UserInfoMapper.class);
        when(userRepo.findByUserIdIn(any())).thenReturn(List.of(user));
        WeChatMiniAppClient client = mock(WeChatMiniAppClient.class);
        WeChatOfficialAccountClient officialClient = mock(WeChatOfficialAccountClient.class);
        when(officialClient.sendTemplateMessage(anyString(), anyMap(), anyString(),
                eq(MiniAppTarget.MERCHANT), eq("pages/home/home"))).thenReturn(sendOk);
        NotifyChannelSwitchService channelSwitch = mock(NotifyChannelSwitchService.class);
        when(channelSwitch.wechatEnabled()).thenReturn(true);
        NotificationLogMapper logRepo = mock(NotificationLogMapper.class);
        when(logRepo.selectCount(any())).thenReturn(0L);
        MerchantMapper merchantRepo = mock(MerchantMapper.class);
        Merchant merchant = new Merchant();
        merchant.setMerchantId(MERCHANT_ID);
        merchant.setMerchantName("测试商户");
        when(merchantRepo.selectById(MERCHANT_ID)).thenReturn(merchant);
        MerchantDailyReportNotifier notifier = new MerchantDailyReportNotifier(
                bindRepo, userRepo, merchantRepo, client, merchantReady(), officialClient, officialReady(),
                configured(), channelSwitch, logRepo);
        return new Fixture(notifier, client, officialClient, userRepo, logRepo);
    }

    @Test
    void officialBoundOperatorUsesServiceAccountAndMerchantJump() {
        Fixture f = officialFixture(true);

        assertEquals(1, f.notifier().send(report()).sent());

        String expectedClientMsgId = MerchantDailyReportNotifier.buildClientMsgId(
                MERCHANT_ID, "WECHAT_OFFICIAL", "official-openid", BIZ_ID);
        verify(f.officialClient()).sendTemplateMessage(eq("official-openid"), anyMap(),
                eq(expectedClientMsgId),
                eq(MiniAppTarget.MERCHANT),
                eq("pages/home/home"));
        verify(f.client(), never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
        ArgumentCaptor<NotificationLog> log = ArgumentCaptor.forClass(NotificationLog.class);
        verify(f.logRepo()).insert(log.capture());
        assertEquals("WECHAT_OFFICIAL", log.getValue().getChannel());
        // CB-100：幂等键带 openid、不带 user_id——微信侧「同一个 openid + client_msg_id 只发一条」
        // 才能按自然人生效；长度收口见 CLIENT_MSG_ID_MAX（明文拼接会超 varchar(64)）。
        assertEquals(expectedClientMsgId, log.getValue().getClientMsgId());
    }

    @Test
    void clientMsgIdStaysWithinColumnLimitAndStaysStable() {
        // 2026-12-12 生产实锤：明文拼接「merchant-daily-report:12位商户号:28位openid:日期」= 74 字符，
        // 超 notification_log.client_msg_id varchar(64) ⇒ 微信已发出后写日志整条失败并打断整批。
        String merchantId = "203734920585";
        String openId = "o8-9t3Vd9J9Dg8sV2jLksKO34teo1234";
        String id = MerchantDailyReportNotifier.buildClientMsgId(
                merchantId, "WECHAT_OFFICIAL", openId, "2026-12-11");

        assertTrue(id.length() <= MerchantDailyReportNotifier.CLIENT_MSG_ID_MAX,
                "幂等键必须 ≤64，实际 " + id.length());
        assertEquals(id, MerchantDailyReportNotifier.buildClientMsgId(
                        merchantId, "WECHAT_OFFICIAL", openId, "2026-12-11"),
                "同输入必须稳定（微信侧防重入靠它）");
        org.junit.jupiter.api.Assertions.assertNotEquals(id, MerchantDailyReportNotifier.buildClientMsgId(
                merchantId, "WECHAT_OFFICIAL", openId + "x", "2026-12-11"), "不同收件人必须不同键");
        org.junit.jupiter.api.Assertions.assertNotEquals(id, MerchantDailyReportNotifier.buildClientMsgId(
                merchantId, "WECHAT_SUBSCRIBE", openId, "2026-12-11"), "两条渠道 openid 空间不同，键不能撞");
    }

    @Test
    void logWriteFailureDoesNotAbortOtherOperators() {
        // 2026-12-12 生产实锤的另一半：单条落库异常曾把整个商户/整批日报打断。
        Fixture f = fixture(configured(), true, 0L);
        when(f.userRepo().findByUserIdIn(any())).thenReturn(List.of(
                operator(101L, "openid-101"), operator(102L, "openid-102")));
        org.mockito.Mockito.doThrow(new IllegalStateException("value too long for type character varying(64)"))
                .doReturn(1).when(f.logRepo()).insert(any(NotificationLog.class));

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().send(report());

        assertEquals(1, result.sent(), "第二个操作员必须照发");
        assertEquals(1, result.failed(), "落库失败的那条计失败（补跑可重来）");
        verify(f.client(), times(2)).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void operatorsMissingReports_coversPairsWithoutAnyLogRow() {
        // 补跑判据不能只靠 FAILED 行反查：写日志本身失败时库里一行痕迹都没有。
        Fixture f = fixture(configured(), true, 0L);
        when(f.logRepo().selectList(any())).thenReturn(List.of(sentRow(101L)));

        var targets = f.notifier().operatorsMissingReports(BIZ_ID, List.of(MERCHANT_ID));

        assertEquals(1, targets.size(), "101 当日已 SENT ⇒ 不补；102 无任何行 ⇒ 必须补");
        assertEquals(102L, targets.get(0).userId());
        assertEquals(MERCHANT_ID, targets.get(0).merchantId());
    }

    @Test
    void officialFailureDoesNotFallbackAndIsVisible() {
        Fixture f = officialFixture(false);

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().send(report());

        assertEquals(0, result.sent());
        assertEquals(1, result.failed());
        verify(f.client(), never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
        ArgumentCaptor<NotificationLog> log = ArgumentCaptor.forClass(NotificationLog.class);
        verify(f.logRepo()).insert(log.capture());
        assertEquals("FAILED", log.getValue().getStatus());
        assertEquals("WECHAT_OFFICIAL", log.getValue().getChannel());
    }

    @Test
    void avgCentsRoundsAndHandlesZeroOrders() {
        assertEquals(649L, new MerchantDailyReportNotifier.MerchantDailyReport(
                MERCHANT_ID, BIZ_ID, "p", 190_123L, 293).avgCents());
        assertEquals(0L, new MerchantDailyReportNotifier.MerchantDailyReport(
                MERCHANT_ID, BIZ_ID, "p", 0L, 0).avgCents(), "0 笔不得除零");
    }

    @Test
    void twoOperatorAccountsSharingOneOpenId_sendOnlyOnce() {
        // CB-100：同一个微信号绑到同商户的两个操作员账号（2026-12-11 生产实锤 100000007/100000008）
        // ⇒ 旧幂等键（user_id × 商户 × 日期）拦不住，同一人会收到两条「账单结算成功通知」。
        Fixture f = fixture(configured(), true, 0L);
        when(f.userRepo().findByUserIdIn(any())).thenReturn(List.of(
                operator(101L, "openid-shared"), operator(102L, "openid-shared")));

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().send(report());

        assertEquals(1, result.sent(), "同 openid 只发一条");
        assertEquals(1, result.skipped(), "第二个账号按 openid 去重跳过");
        verify(f.client(), times(1)).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void retryForOperatorSharingOpenIdWithAlreadySent_isSkipped() {
        // CB-100：09:40 补跑把操作员集合收窄到一个人，sentToday 只看本账号；
        // 与当天已 SENT 的另一个账号共用 openid 时，必须靠 deliveredRecipients 的库内种子拦住。
        Fixture f = fixture(configured(), true, 0L);
        when(f.userRepo().findByUserIdIn(List.of(102L))).thenReturn(List.of(operator(102L, "openid-shared")));
        when(f.userRepo().findByUserIdIn(List.of(101L))).thenReturn(List.of(operator(101L, "openid-shared")));
        when(f.logRepo().selectList(any())).thenReturn(List.of(sentRow(101L)));

        MerchantDailyReportNotifier.DeliveryResult result = f.notifier().sendToOperator(report(), 102L);

        assertEquals(0, result.sent());
        assertEquals(1, result.skipped());
        verify(f.client(), never()).sendSubscribeMessage(anyString(), anyString(), anyString(), any(), any());
    }

    /** 主跑留下的成功日志行（deliveredRecipients 靠它反查当天已投递的 openid）。 */
    private NotificationLog sentRow(long userId) {
        NotificationLog row = new NotificationLog();
        row.setTemplateCode("merchant_settlement");
        row.setChannel("WECHAT_SUBSCRIBE");
        row.setAudience("MERCHANT");
        row.setUserId(userId);
        row.setMerchantId(MERCHANT_ID);
        row.setBizType("DAILY_INCOME");
        row.setBizId(BIZ_ID);
        row.setStatus("SENT");
        return row;
    }
}
