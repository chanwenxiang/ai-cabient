package com.aicabinet.common.dto;

/**
 * 服务号网页授权一次性票据。
 *
 * <p>{@code authorizeUrl} 是微信 OAuth 授权链接（语义不变）；{@code openUrl} 是
 * <b>前端实际应打开</b>的地址——小程序 web-view 场景因 wx.request 与 web-view 的
 * Cookie 存储隔离（2026-12-02 修复 P1），必须先经同域桥接页 {@code /bridge} 种
 * nonce Cookie 再 302 到授权链接，故 {@code openUrl = bridgeUrl}；浏览器直开场景
 * （admin/商户后台）Cookie 本就可达，{@code openUrl = authorizeUrl}。</p>
 */
public record WeChatOfficialBindTicketDto(String authorizeUrl, String openUrl, int expiresInSeconds) {}
