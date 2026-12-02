package com.aicabinet.trade.service;

import com.aicabinet.common.dto.WeChatOfficialBindTicketDto;
import com.aicabinet.common.dto.WeChatOfficialBindingStatusDto;
import com.aicabinet.trade.config.WeChatOfficialAccountProperties;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.wechat.WeChatOfficialAccountClient;
import com.aicabinet.trade.wechat.MiniAppTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeChatOfficialAccountBindingServiceTest {

    private static final WeChatOfficialAccountProperties PROPS =
            new WeChatOfficialAccountProperties(true, "gh_test", "secret", "consumer-tpl",
                    "", "https://example.test/callback", "consumer-app", "pages/messages/messages",
                    "merchant-app", "pages/home/home", "merchant-report-tpl", "refund-tpl",
                    "withdraw-tpl", "withdraw-failed-tpl", "dispute-tpl", "测试品牌");

    @Mock private WeChatOfficialAccountClient client;
    @Mock private WeChatOfficialBindingTicketStore ticketStore;
    @Mock private AccountService accountService;
    @Mock private NotifyChannelSwitchService channelSwitch;

    private WeChatOfficialAccountBindingService service() {
        return new WeChatOfficialAccountBindingService(PROPS, client, ticketStore, accountService, channelSwitch);
    }

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(channelSwitch.wechatEnabled()).thenReturn(true);
    }

    @Test
    void createTicketReturnsAuthorizeUrlWithoutExposingOpenId() {
        WeChatOfficialBindingTicketStore.Issued issued =
                new WeChatOfficialBindingTicketStore.Issued("raw-ticket", 100L, "gh_test", Instant.now().plusSeconds(300), "nonce-hash");
        when(ticketStore.issue(100L, "gh_test", "browser-nonce")).thenReturn(issued);
        when(client.authorizeUrl("raw-ticket", "https://example.test/callback"))
                .thenReturn("https://open.weixin.qq.com/authorize");
        // 2026-12-02 P1：CONSUMER 场景 openUrl=同域桥接页（web-view Cookie 隔离修复）
        when(client.bridgeUrl("raw-ticket", "https://example.test/callback"))
                .thenReturn("https://example.test/api/v2/public/wechat-official-account/bridge?ticket=raw-ticket");

        WeChatOfficialBindTicketDto dto = service().createTicket(100L, "browser-nonce");

        assertEquals("https://open.weixin.qq.com/authorize", dto.authorizeUrl());
        assertEquals("https://example.test/api/v2/public/wechat-official-account/bridge?ticket=raw-ticket", dto.openUrl());
        assertEquals(300, dto.expiresInSeconds());
    }

    @Test
    void statusOnlyReportsBoundForCurrentAppId() {
        UserInfo user = new UserInfo();
        user.setWxOfficialOpenId("official-openid");
        user.setWxOfficialAppId("gh_test");
        when(accountService.officialAccountBinding(100L)).thenReturn(user);

        WeChatOfficialBindingStatusDto dto = service().status(100L);

        assertTrue(dto.configured());
        assertTrue(dto.bound());
    }

    @Test
    void consumerBindingUnavailableWhenOnlyRefundTemplateConfigured() {
        WeChatOfficialAccountProperties props = new WeChatOfficialAccountProperties(
                true, "gh_test", "secret", "", "", "https://example.test/callback",
                "consumer-app", "pages/messages/messages", "merchant-app", "pages/home/home",
                "", "refund-tpl", "", "", "", "");
        WeChatOfficialAccountBindingService service =
                new WeChatOfficialAccountBindingService(props, client, ticketStore, accountService, channelSwitch);

        assertFalse(service.status(100L).configured());
    }

    @Test
    void merchantBindingUnavailableWhenOnlyWithdrawTemplateConfigured() {
        WeChatOfficialAccountProperties props = new WeChatOfficialAccountProperties(
                true, "gh_test", "secret", "", "", "https://example.test/callback",
                "consumer-app", "pages/messages/messages", "merchant-app", "pages/home/home",
                "", "", "withdraw-tpl", "", "", "");
        WeChatOfficialAccountBindingService service =
                new WeChatOfficialAccountBindingService(props, client, ticketStore, accountService, channelSwitch);

        assertFalse(service.status(100L, com.aicabinet.trade.wechat.MiniAppTarget.MERCHANT).configured());
    }

    @Test
    void merchantBindingAvailableWhenAllMerchantTemplatesConfigured() {
        assertTrue(service().status(100L, com.aicabinet.trade.wechat.MiniAppTarget.MERCHANT).configured());
    }

    @Test
    void globalWechatSwitchOff_hidesBindingCapability() {
        when(channelSwitch.wechatEnabled()).thenReturn(false);

        assertFalse(service().status(100L).configured());
    }

    @Test
    void completeRejectsReplayedTicketBeforeCallingWechat() {
        when(ticketStore.consume("state", "browser-nonce")).thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service().complete("code", "state", "browser-nonce"));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(client, never()).exchangeCodeForOpenId(any());
    }

    @Test
    void completeRejectsAppIdChange() {
        when(ticketStore.consume("state", "browser-nonce")).thenReturn(Optional.of(
                new WeChatOfficialBindingTicketStore.Issued("state", 100L, "gh_old", Instant.now().plusSeconds(300), "nonce-hash")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service().complete("code", "state", "browser-nonce"));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(client, never()).exchangeCodeForOpenId(any());
    }

    @Test
    void completeBindsOfficialOpenId() {
        when(ticketStore.consume("state", "browser-nonce")).thenReturn(Optional.of(
                new WeChatOfficialBindingTicketStore.Issued("state", 100L, "gh_test", Instant.now().plusSeconds(300), "nonce-hash")));
        when(client.exchangeCodeForOpenId("code")).thenReturn("official-openid");

        service().complete("code", "state", "browser-nonce");

        verify(accountService).bindWxOfficialOpenId(100L, "gh_test", "official-openid");
    }

    @Test
    void completeBindsOfficialOpenIdIdempotently() {
        when(ticketStore.consume("state", "browser-nonce")).thenReturn(Optional.of(
                new WeChatOfficialBindingTicketStore.Issued("state", 100L, "gh_test", Instant.now().plusSeconds(300), "nonce-hash")));
        when(client.exchangeCodeForOpenId("code")).thenReturn("official-openid");

        // 同账号重复绑定走 UPDATE 覆盖、天然幂等（WA-020 清理死唯一约束后无冲突分支）。
        service().complete("code", "state", "browser-nonce");
        service().complete("code", "state", "browser-nonce");

        verify(accountService, times(2)).bindWxOfficialOpenId(100L, "gh_test", "official-openid");
    }

    @Test
    void merchantBindingRejectsMissingRedirectUri() {
        WeChatOfficialAccountProperties noRedirect = new WeChatOfficialAccountProperties(
                true, "gh_test", "secret", "consumer-tpl", "", "", "consumer-app", "pages/messages/messages",
                "merchant-app", "pages/home/home", "merchant-report-tpl", "refund-tpl",
                "withdraw-tpl", "withdraw-failed-tpl", "dispute-tpl", "测试品牌");
        WeChatOfficialAccountBindingService service =
                new WeChatOfficialAccountBindingService(noRedirect, client, ticketStore, accountService, channelSwitch);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.createTicket(100L, MiniAppTarget.MERCHANT, "browser-nonce"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
        verify(ticketStore, never()).issue(anyLong(), any(), any());
    }

    @Test
    void operatorCanCreateTicketForMerchantReport() {
        WeChatOfficialBindingTicketStore.Issued issued = new WeChatOfficialBindingTicketStore.Issued(
                "raw-ticket", 100000006L, "gh_test", Instant.now().plusSeconds(300), "nonce-hash");
        when(ticketStore.issue(100000006L, "gh_test", "browser-nonce")).thenReturn(issued);
        when(client.authorizeUrl("raw-ticket", "https://example.test/callback"))
                .thenReturn("https://open.weixin.qq.com/authorize");
        // 二审复核：MERCHANT 的唯一调用方也是商户小程序 web-view（notify.vue:183），后台前端无调用
        // ⇒ MERCHANT 与 CONSUMER 同走桥接（2026-12-02 二审 P1）
        when(client.bridgeUrl("raw-ticket", "https://example.test/callback"))
                .thenReturn("https://example.test/api/v2/public/wechat-official-account/bridge?ticket=raw-ticket");

        WeChatOfficialBindTicketDto dto = service().createTicket(100000006L, MiniAppTarget.MERCHANT, "browser-nonce");

        assertEquals("https://open.weixin.qq.com/authorize", dto.authorizeUrl());
        assertEquals("https://example.test/api/v2/public/wechat-official-account/bridge?ticket=raw-ticket", dto.openUrl());
        verify(ticketStore).issue(100000006L, "gh_test", "browser-nonce");
    }

    @Test
    void bridgeConsumesOldTicketAtomicallyAndIssuesNewNonce() {
        WeChatOfficialBindingTicketStore.Issued issued = new WeChatOfficialBindingTicketStore.Issued(
                "old-ticket", 100L, "gh_test", Instant.now().plusSeconds(300), "old-nonce-hash");
        when(ticketStore.consumeTicket("old-ticket")).thenReturn(Optional.of(issued));
        final String[] issuedNonce = {null};
        when(ticketStore.issue(eq(100L), eq("gh_test"), anyString()))
                .thenAnswer(inv -> {
                    issuedNonce[0] = inv.getArgument(2);
                    return new WeChatOfficialBindingTicketStore.Issued(
                            "new-ticket", 100L, "gh_test", Instant.now().plusSeconds(300), "new-nonce-hash");
                });
        when(client.authorizeUrl("new-ticket", "https://example.test/callback"))
                .thenReturn("https://open.weixin.qq.com/authorize");

        var result = service().bridge("old-ticket");

        assertEquals("https://open.weixin.qq.com/authorize", result.authorizeUrl());
        assertEquals(issuedNonce[0], result.browserNonce(), "桥下发的新 nonce 与新票绑定的 nonceHash 同源");
        verify(ticketStore).consumeTicket("old-ticket");
        verify(ticketStore, never()).lookup("old-ticket");
    }

    @Test
    void bridgePreviewIssuesConfirmTokenBoundToBridgeCsrfWithoutConsumingTicket() {
        WeChatOfficialBindingTicketStore.Issued issued = new WeChatOfficialBindingTicketStore.Issued(
                "old-ticket", 100L, "gh_test", Instant.now().plusSeconds(300), "old-nonce-hash");
        UserInfo user = new UserInfo();
        user.setPhoneNumber("13800138000");
        when(ticketStore.lookup("old-ticket")).thenReturn(Optional.of(issued));
        when(accountService.officialAccountBinding(100L)).thenReturn(user);
        final String[] boundCsrf = {null};
        when(ticketStore.issueConfirmToken(eq("old-ticket"), anyString())).thenAnswer(inv -> {
            boundCsrf[0] = inv.getArgument(1);
            return "confirm-tok";
        });

        var preview = service().bridgePreview("old-ticket");

        assertEquals("confirm-tok", preview.confirmToken());
        assertEquals("138****8000", preview.maskedPhone());
        assertEquals(boundCsrf[0], preview.bridgeCsrf());
        verify(ticketStore, never()).consumeTicket(anyString());
    }

    @Test
    void resolveConfirmTicketRejectsWrongOrMissingCsrf() {
        when(ticketStore.consumeConfirmToken("confirm-tok", "wrong-csrf")).thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service().resolveConfirmTicket("confirm-tok", "wrong-csrf"));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }
}
