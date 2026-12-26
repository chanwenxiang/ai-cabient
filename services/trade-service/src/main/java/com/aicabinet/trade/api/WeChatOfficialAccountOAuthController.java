package com.aicabinet.trade.api;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.service.WeChatOfficialAccountBindingService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/v2/public/wechat-official-account")
public class WeChatOfficialAccountOAuthController {

    private static final MediaType HTML = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

    /**
     * 第13轮 XSS 纵深：本控制器自渲染 HTML（文案已 HtmlUtils 转义），再钉 CSP——
     * 只允许内联 style 与同源表单提交，脚本/外链资源一律禁。即使将来某处漏转义，
     * 注入的 script/img onerror 也执行不了。
     */
    private static final String CSP =
            "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'";

    private final WeChatOfficialAccountBindingService bindingService;
    private final AuthProperties authProperties;

    public WeChatOfficialAccountOAuthController(WeChatOfficialAccountBindingService bindingService,
                                                AuthProperties authProperties) {
        this.bindingService = bindingService;
        this.authProperties = authProperties;
    }

    /**
     * web-view 桥接页（2026-12-02 P1 修复 + 二审 P2 确认页）：小程序 web-view 与 wx.request
     * 的 Cookie 存储隔离，bind-ticket 在 wx.request 响应里种的 nonce Cookie 到不了 web-view，
     * 回调永远读不到 ⇒ 小程序路径绑定必失败。
     *
     * <p>两步走：本端点先渲染<b>确认页</b>（显示将要绑定的账号，防「拿到链接即可绑定」），
     * 用户点确认后进 {@code /bridge/confirm} 才换新票、种 nonce Cookie 并 302 到微信授权。</p>
     */
    @GetMapping("/bridge")
    public ResponseEntity<String> bridgePage(@RequestParam(required = false) String ticket,
                                             HttpServletResponse response) {
        WeChatOfficialAccountBindingService.BridgePreview preview;
        try {
            preview = bindingService.bridgePreview(ticket);
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .contentType(HTML)
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", CSP)
                    .body(page(false, "绑定链接已失效", e.getReason() == null ? "绑定链接无效或已过期，请返回小程序重新发起" : e.getReason()));
        }
        WeChatOfficialBindingCookie.addBridgeCsrf(response, preview.bridgeCsrf(), authProperties.cookieSecure());
        return ResponseEntity.ok()
                .contentType(HTML)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", CSP)
                .body(confirmPage(preview.maskedPhone(), preview.confirmToken()));
    }

    /** 确认页表单的落地端点（POST）：校验同浏览器确认 Cookie + 一次性 confirm token → 原子消费原票换新票 → 种 nonce Cookie → 302 微信授权。 */
    @PostMapping("/bridge/confirm")
    public ResponseEntity<String> bridgeConfirm(@RequestParam(required = false) String c,
                                                HttpServletRequest request,
                                                HttpServletResponse response) {
        WeChatOfficialAccountBindingService.BridgeResult result;
        try {
            // 三审 P2：POST 表单 + 浏览器绑定 CSRF Cookie + 一次性 confirm token（3 分钟），
            // 防 GET 链接预抓误消费，也防攻击者自行 GET 确认页拿 token 发给受害者绕过确认页。
            String ticket = bindingService.resolveConfirmTicket(c, WeChatOfficialBindingCookie.readBridgeCsrf(request));
            result = bindingService.bridge(ticket);
        } catch (ResponseStatusException e) {
            // 无效票返回 HTML 错误页（非 302+Location：web-view 里 Location+空 body 会白屏）
            return ResponseEntity.status(e.getStatusCode())
                    .contentType(HTML)
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", CSP)
                    .body(page(false, "绑定链接已失效", e.getReason() == null ? "绑定链接无效或已过期，请返回小程序重新发起" : e.getReason()));
        } finally {
            WeChatOfficialBindingCookie.clearBridgeCsrf(response, authProperties.cookieSecure());
        }
        WeChatOfficialBindingCookie.add(response, result.browserNonce(), authProperties.cookieSecure());
        return ResponseEntity.status(302)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .location(java.net.URI.create(result.authorizeUrl()))
                .build();
    }

    @GetMapping("/callback")
    public ResponseEntity<String> callback(@RequestParam(required = false) String code,
                                           @RequestParam(required = false) String state,
                                           HttpServletRequest request,
                                           HttpServletResponse response) {
        try {
            bindingService.complete(code, state, WeChatOfficialBindingCookie.read(request));
            return html(true, "服务号通知已绑定，请返回小程序查看。");
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .contentType(HTML)
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", CSP)
                    .body(page(false, e.getReason() == null ? "绑定失败，请重试" : e.getReason()));
        } catch (RuntimeException e) {
            return ResponseEntity.internalServerError()
                    .contentType(HTML)
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", CSP)
                    .body(page(false, "绑定失败，请稍后重试。"));
        } finally {
            WeChatOfficialBindingCookie.clear(response, authProperties.cookieSecure());
        }
    }

    private static ResponseEntity<String> html(boolean success, String message) {
        return ResponseEntity.ok()
                .contentType(HTML)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", CSP)
                .body(page(success, message));
    }

    private static String confirmPage(String maskedPhone, String confirmToken) {
        // 表单 POST 携带一次性 confirm token（3 分钟），配同浏览器确认 Cookie——防 GET 预抓与直链绕过
        String safeToken = HtmlUtils.htmlEscape(confirmToken == null ? "" : confirmToken);
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>服务号通知绑定</title></head>"
                + "<body style=\"margin:0;background:#f5f5f5;font-family:sans-serif;color:#111827\">"
                + "<main style=\"max-width:420px;margin:80px auto;padding:28px;background:#fff;border-radius:12px\">"
                + "<h1 style=\"font-size:22px;margin:0 0 16px;color:#0f766e\">绑服务号通知</h1>"
                + "<p style=\"font-size:16px;line-height:1.7;margin:0 0 24px\">即将把服务号通知绑定到账号 "
                + "<b>" + HtmlUtils.htmlEscape(maskedPhone) + "</b>。确认后请在微信授权页同意授权。</p>"
                + "<form method=\"post\" action=\"/api/v2/public/wechat-official-account/bridge/confirm\" style=\"margin:0\">"
                + "<input type=\"hidden\" name=\"c\" value=\"" + safeToken + "\">"
                + "<button type=\"submit\" style=\"display:block;width:100%;border:0;cursor:pointer;text-align:center;"
                + "padding:14px 0;background:#0f766e;color:#fff;border-radius:10px;font-size:17px\">"
                + "确认绑定</button></form></main></body></html>";
    }

    private static String page(boolean success, String message) {
        return page(success, null, message);
    }

    /**
     * @param caption 页面标题；null 时成功用「绑定成功」、失败用「绑定未完成」。
     *                2026-12-03：票据已消费（web-view 回退重载）用「绑定链接已失效」中性标题——
     *                回退看到「绑定未完成」会被误判成绑定失败。
     */
    private static String page(boolean success, String caption, String message) {
        String color = success ? "#0f766e" : "#b91c1c";
        String title = caption != null ? caption : (success ? "绑定成功" : "绑定未完成");
        // 2026-12-03 真机反馈（体验版实测）：票据一次性 + web-view 回退重载 ⇒ 成功页按返回键会
        // 重新请求已消费的票据，看到「绑定未完成」，被误判为失败。
        // 🔴 不用 <script>（wx.miniProgram 自动返回）解决：页面回显用户可控 reason，测试有
        //    「响应不得含 <script>」的 XSS 纵深判据，不为此放宽。改为文案区分场景。
        String hint = success
                ? "绑定已生效，可直接点击左上角返回小程序，无需重复操作。"
                : "若你刚才已看到过「绑定成功」，说明绑定已完成——本页只是回退触发的重复加载"
                        + "（绑定链接一次性，用过即失效），不影响结果，直接返回小程序即可。";
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>服务号通知绑定</title></head>"
                + "<body style=\"margin:0;background:#f5f5f5;font-family:sans-serif;color:#111827\">"
                + "<main style=\"max-width:420px;margin:80px auto;padding:28px;background:#fff;border-radius:12px\">"
                + "<h1 style=\"font-size:22px;margin:0 0 16px;color:" + color + "\">"
                + HtmlUtils.htmlEscape(title) + "</h1>"
                + "<p style=\"font-size:16px;line-height:1.7;margin:0\">" + HtmlUtils.htmlEscape(message) + "</p>"
                + "<p style=\"font-size:14px;line-height:1.6;color:#6b7280;margin:14px 0 0\">"
                + HtmlUtils.htmlEscape(hint) + "</p>"
                + "</main></body></html>";
    }
}
