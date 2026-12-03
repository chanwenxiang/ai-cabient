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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
    void bridgeConfirmPostSetsNonceCookieClearsCsrfAndRedirectsToAuthorize() throws Exception {
        // 2026-12-02 三审 P2：POST 表单 + 同浏览器确认 Cookie + 一次性 confirm token → 消费原票换新票并 302 授权
        when(bindingService.resolveConfirmTicket("confirm-tok", "csrf-1")).thenReturn("old-ticket");
        when(bindingService.bridge("old-ticket")).thenReturn(
                new WeChatOfficialAccountBindingService.BridgeResult(
                        "https://open.weixin.qq.com/connect/oauth2/authorize?state=new-ticket", "new-nonce"));
        when(authProperties.cookieSecure()).thenReturn(true);

        MvcResult result = mvc().perform(post("/api/v2/public/wechat-official-account/bridge/confirm")
                        .param("c", "confirm-tok")
                        .cookie(new jakarta.servlet.http.Cookie(WeChatOfficialBindingCookie.BRIDGE_CSRF_NAME, "csrf-1")))
                .andExpect(status().isFound())
                .andExpect(header().string("Location",
                        "https://open.weixin.qq.com/connect/oauth2/authorize?state=new-ticket"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();

        jakarta.servlet.http.Cookie cookie = result.getResponse().getCookie("aicabinet_wx_official_bind_nonce");
        assertNotNull(cookie);
        assertEquals("new-nonce", cookie.getValue());
        assertEquals("/api/v2/public/wechat-official-account", cookie.getPath());
        jakarta.servlet.http.Cookie clearedCsrf = result.getResponse().getCookie(WeChatOfficialBindingCookie.BRIDGE_CSRF_NAME);
        assertNotNull(clearedCsrf);
        assertEquals(0, clearedCsrf.getMaxAge());
    }

    @Test
    void bridgeConfirmGetIsRejectedAsMethodNotAllowed() throws Exception {
        // 确认端点必须仅允许 POST（防钓鱼直链跳过确认页与微信/网关 GET 预抓误消费 token）
        mvc().perform(get("/api/v2/public/wechat-official-account/bridge/confirm")
                        .param("c", "confirm-tok"))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void bridgePageShowsPostConfirmFormAndSetsBridgeCsrfCookie() throws Exception {
        // 二审+三审 P2：匿名桥先显示将绑定的脱敏账号，种下同浏览器 CSRF Cookie，并用 POST 表单携带 confirm token
        when(bindingService.bridgePreview("old-ticket")).thenReturn(
                new WeChatOfficialAccountBindingService.BridgePreview("confirm-tok", "csrf-1", "138****8000"));
        when(authProperties.cookieSecure()).thenReturn(true);

        MvcResult result = mvc().perform(get("/api/v2/public/wechat-official-account/bridge")
                        .param("ticket", "old-ticket"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("确认绑定")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("138****8000")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("method=\"post\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"c\" value=\"confirm-tok\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("old-ticket"))))
                .andReturn();

        assertNull(result.getResponse().getCookie("aicabinet_wx_official_bind_nonce"),
                "确认页阶段不得种 nonce Cookie（须用户显式确认后才种）");
        jakarta.servlet.http.Cookie csrfCookie = result.getResponse().getCookie(WeChatOfficialBindingCookie.BRIDGE_CSRF_NAME);
        assertNotNull(csrfCookie, "确认页必须种下同浏览器 CSRF Cookie");
        assertEquals("csrf-1", csrfCookie.getValue());
        assertEquals("/api/v2/public/wechat-official-account/bridge", csrfCookie.getPath());
    }

    @Test
    void bridgeWithInvalidConfirmOrMissingCsrfReturnsHtmlErrorPageWithoutNonceCookie() throws Exception {
        when(bindingService.resolveConfirmTicket("bad-tok", null)).thenThrow(new ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "确认已失效（3 分钟内有效），请返回小程序重新发起绑定"));

        MvcResult result = mvc().perform(post("/api/v2/public/wechat-official-account/bridge/confirm")
                        .param("c", "bad-tok"))
                .andExpect(status().isBadRequest())
                // 2026-12-03：票据失效标题改中性「绑定链接已失效」（回退重载场景不误判成绑定失败）
                .andExpect(content().string(org.hamcrest.Matchers.containsString("绑定链接已失效")))
                // 回退重载提示必须在（否则用户仍会把「失效」当失败）
                .andExpect(content().string(org.hamcrest.Matchers.containsString("若你刚才已看到过「绑定成功」")))
                .andReturn();

        assertNull(result.getResponse().getCookie("aicabinet_wx_official_bind_nonce"),
                "无效确认不得种 nonce Cookie");
    }
}
