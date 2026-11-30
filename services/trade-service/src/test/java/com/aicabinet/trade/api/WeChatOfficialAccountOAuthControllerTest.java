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
        when(authProperties.cookieSecure()).thenReturn(true);
        return MockMvcBuilders.standaloneSetup(
                new WeChatOfficialAccountOAuthController(bindingService, authProperties)).build();
    }

    @Test
    void callbackReturnsChineseSuccessWithoutOpenId() throws Exception {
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
}
