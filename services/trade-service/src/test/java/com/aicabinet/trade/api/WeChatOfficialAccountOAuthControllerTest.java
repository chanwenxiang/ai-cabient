package com.aicabinet.trade.api;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.service.WeChatOfficialAccountBindingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class WeChatOfficialAccountOAuthControllerTest {

    @Mock private WeChatOfficialAccountBindingService bindingService;
    @Mock private AuthProperties authProperties;

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(
                new WeChatOfficialAccountOAuthController(bindingService, authProperties)).build();
    }

    @Test
    void callbackReturnsChineseSuccessWithoutOpenId() throws Exception {
        when(authProperties.cookieSecure()).thenReturn(true);
        MvcResult result = mvc().perform(get("/api/v2/public/wechat-official-account/callback")
                        .param("code", "code-1").param("state", "state-1")
                        .cookie(new jakarta.servlet.http.Cookie("aicabinet_wx_official_bind_nonce", "browser-nonce")))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("绑定成功")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("openid"))))
                .andReturn();

        jakarta.servlet.http.Cookie cleared = result.getResponse().getCookie("aicabinet_wx_official_bind_nonce");
        assertTrue(cleared.getSecure());
        assertEquals(0, cleared.getMaxAge());
        verify(bindingService).complete("code-1", "state-1", "browser-nonce");
    }

    @Test
    void callbackEscapesFailureMessage() throws Exception {
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                "<script>alert(1)</script>")).when(bindingService).complete("code-1", "state-1", "browser-nonce");

        mvc().perform(get("/api/v2/public/wechat-official-account/callback")
                        .param("code", "code-1").param("state", "state-1")
                        .cookie(new jakarta.servlet.http.Cookie("aicabinet_wx_official_bind_nonce", "browser-nonce")))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<script>"))));
    }

    @Test
    void bridgeSetsNonceCookieAndRedirectsToAuthorize() throws Exception {
        // 2026-12-02 P1 修复：桥页下发新 nonce Cookie 后 302 到授权链接——
        // wx.request/web-view Cookie 隔离下，nonce 只有经桥才能落进 web-view 浏览器环境
        when(bindingService.bridge("old-ticket")).thenReturn(
                new WeChatOfficialAccountBindingService.BridgeResult(
                        "https://open.weixin.qq.com/connect/oauth2/authorize?state=new-ticket", "new-nonce"));
        when(authProperties.cookieSecure()).thenReturn(true);

        MvcResult result = mvc().perform(get("/api/v2/public/wechat-official-account/bridge/confirm")
                        .param("ticket", "old-ticket"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location",
                        "https://open.weixin.qq.com/connect/oauth2/authorize?state=new-ticket"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();

        jakarta.servlet.http.Cookie cookie = result.getResponse().getCookie("aicabinet_wx_official_bind_nonce");
        assertNotNull(cookie);
        assertEquals("new-nonce", cookie.getValue());
        assertEquals("/api/v2/public/wechat-official-account", cookie.getPath());
    }

    @Test
    void bridgePageShowsConfirmationWithMaskedAccount() throws Exception {
        // 二审 P2 确认页：匿名桥必须先显示将绑定的账号并要求显式确认（不直接种 Cookie）
        when(bindingService.bridgePreview("old-ticket")).thenReturn(
                new WeChatOfficialAccountBindingService.BridgePreview("old-ticket", "138****8000"));

        MvcResult result = mvc().perform(get("/api/v2/public/wechat-official-account/bridge")
                        .param("ticket", "old-ticket"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("确认绑定")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("138****8000")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("bridge/confirm?ticket=old-ticket")))
                .andReturn();

        assertNull(result.getResponse().getCookie("aicabinet_wx_official_bind_nonce"),
                "确认页阶段不得种 nonce Cookie（须用户显式确认后才种）");
    }

    @Test
    void bridgeWithInvalidTicketReturnsHtmlErrorPageWithoutCookie() throws Exception {
        when(bindingService.bridge("bad-ticket")).thenThrow(new ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "绑定凭证无效或已过期"));

        MvcResult result = mvc().perform(get("/api/v2/public/wechat-official-account/bridge/confirm")
                        .param("ticket", "bad-ticket"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("绑定未完成")))
                .andReturn();

        assertNull(result.getResponse().getCookie("aicabinet_wx_official_bind_nonce"),
                "无效票据不得种 nonce Cookie");
    }
}
