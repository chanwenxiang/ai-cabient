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
        // 2026-12-02 P1 修复：小程序 web-view 与 wx.request 的 Cookie 存储隔离，
        // wx.request 响应里种的 nonce Cookie 到不了 web-view ⇒ 小程序路径直接开授权链接必失败。
        // openUrl = 前端实际应打开的地址：小程序（CONSUMER）经同域桥接页种 Cookie 后 302 授权；
        // 浏览器直开场景（MERCHANT 后台网页）Cookie 本就可达，仍直接开授权链接。
        String openUrl = target == MiniAppTarget.MERCHANT
                ? authorizeUrl
                : client.bridgeUrl(issued.ticket(), properties.resolveRedirectUri());
        return new WeChatOfficialBindTicketDto(authorizeUrl, openUrl, (int) WeChatOfficialBindingTicketStore.TTL.toSeconds());
    }

    /**
     * web-view 桥接：凭旧票换新票并下发新 nonce（新票 nonceHash 绑新 nonce，旧票作废语义
     * 由 TTL 自然过期承担）。回调时 Cookie 携带新 nonce 与 state（新票）匹配 ⇒ 消费成功。
     * 安全性与原路径等价：ticket 高熵随机、一次性消费、5 分钟 TTL、userId 绑定不变。
     */
    public BridgeResult bridge(String ticket) {
        WeChatOfficialBindingTicketStore.Issued issued = ticketStore.lookup(ticket)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定凭证无效或已过期"));
        String nonce = newNonce();
        WeChatOfficialBindingTicketStore.Issued reissued = ticketStore.issue(issued.userId(), issued.appId(), nonce);
        return new BridgeResult(client.authorizeUrl(reissued.ticket(), properties.resolveRedirectUri()), nonce);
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
