package com.aicabinet.common.security;

import com.aicabinet.common.constants.InternalApiConstants;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalApiAuthInterceptorTest {

    private static InternalApiProperties props(String key, String cidrs, String proxyCidrs, boolean allowAny) {
        return new InternalApiProperties(key, cidrs, proxyCidrs, allowAny);
    }

    private static MockHttpServletRequest req(String remoteAddr, String apiKey) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remoteAddr);
        if (apiKey != null) {
            r.addHeader(InternalApiConstants.API_KEY_HEADER, apiKey);
        }
        return r;
    }

    @Test
    void properties_splitCidrsTrimsAndDropsEmptyAndBlankMeansUnrestricted() {
        InternalApiProperties p = props("k", " 10.0.0.0/8 , ,192.168.1.0/24 ", " ", false);
        assertEquals(List.of("10.0.0.0/8", "192.168.1.0/24"), p.allowedCidrList());
        assertTrue(p.hasCidrRestriction());
        assertFalse(p.hasTrustedProxy());
        assertTrue(props(null, "10.0.0.0/8", null, false).hasCidrRestriction());
        assertFalse(props("k", " , , ", null, false).hasCidrRestriction(), "全是逗号空白也算未配置 CIDR");
        assertTrue(props("k", null, null, false).isConfigured());
        assertFalse(props("  ", null, null, false).isConfigured());
        assertFalse(props("", null, null, false).isConfigured());
    }

    @Test
    void missingOrBlankConfiguredKey_returns503() throws Exception {
        for (String key : new String[]{null, "", "  "}) {
            MockHttpServletResponse res = new MockHttpServletResponse();
            assertFalse(new InternalApiAuthInterceptor(props(key, "10.0.0.0/8", null, false))
                    .preHandle(req("10.1.1.1", "whatever"), res, new Object()));
            assertEquals(503, res.getStatus());
        }
    }

    @Test
    void wrongOrMissingKey_returns401() {
        InternalApiAuthInterceptor it = new InternalApiAuthInterceptor(props("secret-key", "10.0.0.0/8", null, false));
        MockHttpServletResponse r1 = new MockHttpServletResponse();
        assertFalse(it.preHandle(req("10.1.1.1", null), r1, new Object()));
        assertEquals(401, r1.getStatus());

        MockHttpServletResponse r2 = new MockHttpServletResponse();
        assertFalse(it.preHandle(req("10.1.1.1", "secret-key-extra"), r2, new Object()));
        assertEquals(401, r2.getStatus());
    }

    @Test
    void noCidrWithoutAllowAny_isFailClosed403WithDiagnosticBody_evenWithCorrectKey() throws Exception {
        InternalApiAuthInterceptor it = new InternalApiAuthInterceptor(props("secret", null, null, false));
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertFalse(it.preHandle(req("10.1.1.1", "secret"), res, new Object()));
        assertEquals(403, res.getStatus());
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains("INTERNAL_API_SOURCE_NOT_CONFIGURED"), body);
        assertFalse(body.contains("secret"), "拒绝响应不得泄露密钥本身");
    }

    @Test
    void noCidrWithAllowAnyEscapeHatch_passesWithCorrectKey() {
        InternalApiAuthInterceptor it = new InternalApiAuthInterceptor(props("secret", null, null, true));
        assertTrue(it.preHandle(req("8.8.8.8", "secret"), new MockHttpServletResponse(), new Object()));
    }

    @Test
    void configuredCidr_enforcesSourceIp() {
        InternalApiAuthInterceptor it = new InternalApiAuthInterceptor(props("secret", "10.0.0.0/8", null, false));
        assertTrue(it.preHandle(req("10.2.3.4", "secret"), new MockHttpServletResponse(), new Object()));

        MockHttpServletResponse denied = new MockHttpServletResponse();
        assertFalse(it.preHandle(req("8.8.8.8", "secret"), denied, new Object()));
        assertEquals(403, denied.getStatus());
    }

    @Test
    void spoofedForwardedHeaderIgnoredWhenRemoteNotInTrustedProxy() {
        // 来源白名单放 10/8；可信代理只有 127/8；直连 10.1.2.3 自带伪造 XFF=8.8.8.8 不得生效
        InternalApiAuthInterceptor it = new InternalApiAuthInterceptor(
                props("secret", "10.0.0.0/8", "127.0.0.0/8", false));
        MockHttpServletRequest r = req("10.1.2.3", "secret");
        r.addHeader("X-Forwarded-For", "8.8.8.8");
        assertTrue(it.preHandle(r, new MockHttpServletResponse(), new Object()), "非可信代理的 XFF 必须忽略");

        // 同理，若直连 8.8.8.8 伪装 XFF=10.1.2.3，也不能被放进 10/8
        MockHttpServletRequest evil = req("8.8.8.8", "secret");
        evil.addHeader("X-Forwarded-For", "10.1.2.3");
        assertFalse(it.preHandle(evil, new MockHttpServletResponse(), new Object()));
    }

    @Test
    void trustedProxyUsesFirstValidXffOrFallsBackToRealIpThenRemoteAddr() {
        InternalApiAuthInterceptor it = new InternalApiAuthInterceptor(
                props("secret", "10.0.0.0/8", "127.0.0.0/8", false));

        // ① XFF 左值合法且为 10/8 ⇒ 放行
        MockHttpServletRequest ok = req("127.0.0.1", "secret");
        ok.addHeader("X-Forwarded-For", " 10.9.9.9 , 8.8.8.8 ");
        assertTrue(it.preHandle(ok, new MockHttpServletResponse(), new Object()));

        // ② XFF 第一个左值非法（如内部反代写了 unknown）⇒ 回落 X-Real-IP=10.8.8.8 ⇒ 放行
        MockHttpServletRequest viaReal = req("127.0.0.1", "secret");
        viaReal.addHeader("X-Forwarded-For", "unknown, 8.8.8.8");
        viaReal.addHeader("X-Real-IP", "10.8.8.8");
        assertTrue(it.preHandle(viaReal, new MockHttpServletResponse(), new Object()));

        // ③ XFF 与 X-Real-IP 全非法 ⇒ 用直连地址 127.0.0.1（不在 10/8）⇒ 拒绝
        MockHttpServletRequest bothBad = req("127.0.0.1", "secret");
        bothBad.addHeader("X-Forwarded-For", "999.999.1.1");
        bothBad.addHeader("X-Real-IP", "garbage");
        assertFalse(it.preHandle(bothBad, new MockHttpServletResponse(), new Object()));

        // ④ 未配 trustedProxyCidrs（默认空）⇒ 即使 XFF 是 10/8 也不采用
        InternalApiAuthInterceptor noProxy = new InternalApiAuthInterceptor(
                props("secret", "10.0.0.0/8", null, false));
        MockHttpServletRequest noTrust = req("8.8.8.8", "secret");
        noTrust.addHeader("X-Forwarded-For", "10.1.1.1");
        assertFalse(noProxy.preHandle(noTrust, new MockHttpServletResponse(), new Object()));
    }
}
