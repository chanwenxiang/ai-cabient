package com.aicabinet.trade.api;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.security.SecureRandom;
import java.util.Base64;

final class WeChatOfficialBindingCookie {
    static final String NAME = "aicabinet_wx_official_bind_nonce";
    static final String BRIDGE_CSRF_NAME = "aicabinet_wx_official_bridge_csrf";
    private static final String PATH = "/api/v2/public/wechat-official-account";
    private static final String BRIDGE_PATH = "/api/v2/public/wechat-official-account/bridge";
    private static final int MAX_AGE_SECONDS = 300;
    private static final int BRIDGE_CSRF_MAX_AGE_SECONDS = 180;
    private static final SecureRandom RANDOM = new SecureRandom();

    private WeChatOfficialBindingCookie() {}

    static String issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static void add(HttpServletResponse response, String nonce, boolean secure) {
        addCookie(response, NAME, nonce, PATH, MAX_AGE_SECONDS, secure);
    }

    static String read(HttpServletRequest request) {
        return readCookie(request, NAME);
    }

    static void clear(HttpServletResponse response, boolean secure) {
        addCookie(response, NAME, "", PATH, 0, secure);
    }

    static void addBridgeCsrf(HttpServletResponse response, String csrf, boolean secure) {
        addCookie(response, BRIDGE_CSRF_NAME, csrf, BRIDGE_PATH, BRIDGE_CSRF_MAX_AGE_SECONDS, secure);
    }

    static String readBridgeCsrf(HttpServletRequest request) {
        return readCookie(request, BRIDGE_CSRF_NAME);
    }

    static void clearBridgeCsrf(HttpServletResponse response, boolean secure) {
        addCookie(response, BRIDGE_CSRF_NAME, "", BRIDGE_PATH, 0, secure);
    }

    private static void addCookie(HttpServletResponse response, String name, String value,
                                  String path, int maxAge, boolean secure) {
        Cookie cookie = new Cookie(name, value);
        cookie.setHttpOnly(true);
        cookie.setSecure(secure);
        cookie.setPath(path);
        cookie.setMaxAge(maxAge);
        cookie.setAttribute("SameSite", "Lax");
        response.addCookie(cookie);
    }

    private static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
