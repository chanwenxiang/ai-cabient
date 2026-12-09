package com.aicabinet.trade.service;

import com.aicabinet.common.dto.WeChatOfficialBindTicketDto;
import com.aicabinet.common.dto.WeChatOfficialBindingStatusDto;
import com.aicabinet.trade.config.WeChatOfficialAccountProperties;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.wechat.WeChatOfficialAccountClient;
import com.aicabinet.trade.wechat.MiniAppTarget;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WeChatOfficialAccountBindingService {

    private final WeChatOfficialAccountProperties properties;
    private final WeChatOfficialAccountClient client;
    private final WeChatOfficialBindingTicketStore ticketStore;
    private final AccountService accountService;
    private final NotifyChannelSwitchService channelSwitch;

    public WeChatOfficialAccountBindingService(WeChatOfficialAccountProperties properties,
                                               WeChatOfficialAccountClient client,
                                               WeChatOfficialBindingTicketStore ticketStore,
                                               AccountService accountService,
                                               NotifyChannelSwitchService channelSwitch) {
        this.properties = properties;
        this.client = client;
        this.ticketStore = ticketStore;
        this.accountService = accountService;
        this.channelSwitch = channelSwitch;
    }

    public WeChatOfficialBindTicketDto createTicket(Long userId, String browserNonce) {
        return createTicket(userId, MiniAppTarget.CONSUMER, browserNonce);
    }

    public WeChatOfficialBindTicketDto createTicket(Long userId, MiniAppTarget target, String browserNonce) {
        requireAccount(userId);
        if (!isConfigured(target)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "服务号通知尚未配置");
        }
        WeChatOfficialBindingTicketStore.Issued issued = ticketStore.issue(userId, properties.appId(), browserNonce);
        String authorizeUrl = client.authorizeUrl(issued.ticket(), properties.resolveRedirectUri());
        // 2026-12-02 P1 修复：wx.request 与 web-view 的 Cookie 存储隔离 ⇒ bind-ticket 响应里
        // 种的 nonce 到不了 web-view，小程序路径直接开授权链接必失败（二审复核：MERCHANT 的
        // 唯一调用方也是商户小程序 web-view（notify.vue:183），后台前端并无调用——两端都走桥）。
        // openUrl = 前端实际应打开的地址：一律经同域桥接页种 Cookie 后 302 授权。
        String openUrl = client.bridgeUrl(issued.ticket(), properties.resolveRedirectUri());
        return new WeChatOfficialBindTicketDto(authorizeUrl, openUrl, (int) WeChatOfficialBindingTicketStore.TTL.toSeconds());
    }

    /**
     * web-view 桥接：凭旧票换新票并下发新 nonce。
     *
     * <p>2026-12-02（三审 P2）：原票必须<b>原子消费</b>（GETDEL）——原实现走只读 lookup，
     * 旧票在 TTL 内可无限次换票，泄露链接即便本人已绑完仍可被重复使用覆盖绑定。</p>
     */
    public BridgeResult bridge(String ticket) {
        WeChatOfficialBindingTicketStore.Issued issued = ticketStore.consumeTicket(ticket)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定凭证无效或已过期"));
        String nonce = newNonce();
        WeChatOfficialBindingTicketStore.Issued reissued = ticketStore.issue(issued.userId(), issued.appId(), nonce);
        return new BridgeResult(client.authorizeUrl(reissued.ticket(), properties.resolveRedirectUri()), nonce);
    }

    /**
     * 桥接确认页数据（2026-12-02 二审 P2）：桥是全匿名 GET，凭 ticket 即换新票并种 Cookie ——
     * 任何人拿到链接都能在自己的浏览器完成绑定，nonce 不再证明「票据在本浏览器创建」。
     * 加确认页把这层语义补回来：用户看到「绑定到账号 138****8000」并显式确认后才种 Cookie。
     */
    public BridgePreview bridgePreview(String ticket) {
        WeChatOfficialBindingTicketStore.Issued issued = ticketStore.lookup(ticket)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定链接无效或已过期，请返回小程序重新发起"));
        UserInfo user = accountService.officialAccountBinding(issued.userId());
        // 三审 P2：确认页下发一次性短效 token + 浏览器绑定 CSRF Cookie——
        // POST /bridge/confirm 必须同浏览器提交，钓鱼链接既不能直跳也不能跨浏览器复用 token。
        String bridgeCsrf = newNonce();
        String confirmToken = ticketStore.issueConfirmToken(ticket, bridgeCsrf);
        return new BridgePreview(confirmToken, bridgeCsrf, maskPhone(user == null ? null : user.getPhoneNumber()));
    }

    public record BridgePreview(String confirmToken, String bridgeCsrf, String maskedPhone) {}

    /** confirm 端：校验确认 Cookie 并原子解析确认 token → 原 ticket（一次性，已消费即失效）。 */
    public String resolveConfirmTicket(String confirmToken, String bridgeCsrf) {
        return ticketStore.consumeConfirmToken(confirmToken, bridgeCsrf)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "确认已失效（3 分钟内有效），请返回小程序重新发起绑定"));
    }

    private static String maskPhone(String phone) {
        String p = phone == null ? "" : phone.trim();
        if (p.length() >= 7) {
            return p.substring(0, 3) + "****" + p.substring(p.length() - 4);
        }
        return p.isEmpty() ? "当前账号" : p;
    }

    public record BridgeResult(String authorizeUrl, String browserNonce) {}

    /** 与 api 包 WeChatOfficialBindingCookie.issue() 同算法（32B SecureRandom → base64url）。 */
    private static String newNonce() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public WeChatOfficialBindingStatusDto status(Long userId) {
        return status(userId, MiniAppTarget.CONSUMER);
    }

    public WeChatOfficialBindingStatusDto status(Long userId, MiniAppTarget target) {
        requireAccount(userId);
        UserInfo user = accountService.officialAccountBinding(userId);
        boolean bound = user != null
                && user.getWxOfficialOpenId() != null && !user.getWxOfficialOpenId().isBlank()
                && properties.appId() != null && properties.appId().equals(user.getWxOfficialAppId());
        return new WeChatOfficialBindingStatusDto(isConfigured(target), bound);
    }

    private boolean isConfigured(MiniAppTarget target) {
        if (!properties.isBindingConfigured() || !channelSwitch.wechatEnabled()) {
            return false;
        }
        return target == MiniAppTarget.MERCHANT
                ? properties.isMerchantDailyReportConfigured()
                        && properties.isWithdrawConfigured()
                        && properties.isWithdrawFailedConfigured()
                : properties.isConfigured()
                        && properties.isRefundConfigured()
                        && properties.isDisputeConfigured();
    }

    /** 2026-12-09 CB-085：服务号解绑（两端共用，消费者/商户控制器分别暴露端点）。 */
    public void unbind(Long userId) {
        requireAccount(userId);
        accountService.unbindWxOfficialAccount(userId);
    }

    public void complete(String code, String state, String browserNonce) {
        WeChatOfficialBindingTicketStore.Issued issued = ticketStore.consume(state, browserNonce)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定凭证无效或已过期"));
        if (!properties.appId().equals(issued.appId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "服务号配置已变更，请重新绑定");
        }
        String openId = client.exchangeCodeForOpenId(code);
        if (openId == null || openId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "微信授权失败，请重试");
        }
        // user_id 是 user_info 主键，绑定即 UPDATE 覆盖、天然幂等，不存在唯一键冲突分支（V533 已清理死索引）。
        accountService.bindWxOfficialOpenId(issued.userId(), issued.appId(), openId);
    }

    private static void requireAccount(Long userId) {
        if (userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅正常账号支持服务号通知");
        }
    }
}
