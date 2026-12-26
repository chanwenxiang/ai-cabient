package com.aicabinet.trade.util;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 真实客户端 IP 解析（第11轮）：此前短信 IP 配额与 IP 限流只信 remoteAddr，
 * 注释假设 forward-headers-strategy 还原真实 IP，但 application.yml 并未配置，
 * 经网关后 remoteAddr 恒为容器网关地址——全平台共用一个 IP 配额桶
 * （短信 20 次/小时、50 次/日），正常用户互相挤占且可被单人打满致全站发不出码。
 *
 * <p>口径：直连对端为环回/私网/链路本地（同机或容器网内的可信反代）时，
 * 才采信网关覆写的 X-Real-IP（nginx proxy_set_header 覆写，客户端伪造值
 * 到不了后端）；直连对端为公网（服务端口被直连暴露）时忽略该头，防伪造轮换。</p>
 */
public final class ClientIpResolver {

    private ClientIpResolver() {
    }

    public static String resolve(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String remote = request.getRemoteAddr();
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank() && isTrustedProxyPeer(remote)) {
            String candidate = realIp.trim();
            if (isIpLiteral(candidate)) {
                return candidate;
            }
        }
        return remote;
    }

    static boolean isTrustedProxyPeer(String remote) {
        InetAddress address = parseLiteral(remote);
        return address != null && (address.isLoopbackAddress()
                || address.isSiteLocalAddress() || address.isLinkLocalAddress());
    }

    static boolean isIpLiteral(String value) {
        return parseLiteral(value) != null;
    }

    private static InetAddress parseLiteral(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        boolean ipv4 = v.matches("\\d{1,3}(\\.\\d{1,3}){3}");
        boolean ipv6 = v.contains(":") && v.matches("[0-9a-fA-F:]+");
        if (!ipv4 && !ipv6) {
            return null;
        }
        try {
            return InetAddress.getByName(v);
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
