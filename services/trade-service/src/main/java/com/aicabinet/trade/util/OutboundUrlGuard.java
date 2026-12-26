package com.aicabinet.trade.util;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * 出站 URL SSRF 守卫（第11轮）：系统参数里可写的 webhook 地址由运营台写入，
 * 若不校验，持 ops:config:edit 的账号可让 trade-service 向内网/环回/云元数据
 * 地址发 POST（试发接口还会回显上游业务码，形成探测 oracle），升级链报文
 * 还含值班人手机号，指向自有公网地址即可外泄。
 *
 * <p>推荐默认值：只允许 http/https 公网目标；合法内网 webhook 网关如确有需要，
 * 应另设显式 allowlist 配置，而不是默认放行。残余：DNS rebinding 的 TOCTOU
 * 无法仅靠预解析根治，彻底修复需固定解析结果连接或出站代理。</p>
 */
public final class OutboundUrlGuard {

    private OutboundUrlGuard() {
    }

    /** 写时校验：语法 + 主机名/字面 IP，不做 DNS（避免瞬时解析失败误杀配置保存）。 */
    public static void requirePublicHttpUrlSyntax(String url) {
        URI uri = parse(url);
        requireHttpScheme(uri);
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("webhook URL 不得包含 userinfo");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("webhook URL 缺少主机名");
        }
        requirePublicHostSyntax(host);
    }

    /** 发送时校验：语法校验 + DNS 全部解析结果必须为公网地址（任一落入禁止网段即拒绝）。 */
    public static void requirePublicHttpUrl(String url) {
        requirePublicHttpUrlSyntax(url);
        String host = URI.create(url.trim()).getHost();
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("webhook 主机无法解析: " + host, e);
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("webhook 主机无解析结果: " + host);
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new IllegalArgumentException(
                        "webhook 目标解析到非公网地址，已拒绝: " + host);
            }
        }
    }

    /** SMTP 主机写/发时字面校验（不做 DNS，避免误杀公网邮箱服务商域名）。 */
    public static void requirePublicHostSyntax(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("主机名不能为空");
        }
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.equals("localhost") || h.endsWith(".localhost")
                || h.endsWith(".local") || h.endsWith(".internal")
                || h.endsWith(".intranet") || h.endsWith(".home.arpa")) {
            throw new IllegalArgumentException("目标主机为内网域名，已拒绝: " + host);
        }
        if (h.matches("[0-9]+") || h.matches("0x[0-9a-f]+")) {
            throw new IllegalArgumentException("目标主机为数字型 IP 形态，已拒绝: " + host);
        }
        InetAddress literal = parseIpLiteral(h);
        if (literal != null && !isPublicAddress(literal)) {
            throw new IllegalArgumentException("目标为非公网 IP，已拒绝: " + host);
        }
    }

    static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int o1 = b[0] & 0xFF;
            int o2 = b[1] & 0xFF;
            if (o1 == 0 || o1 == 10 || o1 == 127) return false;
            if (o1 == 100 && o2 >= 64 && o2 <= 127) return false;      // CGNAT 100.64/10
            if (o1 == 169 && o2 == 254) return false;                   // link-local/云元数据
            if (o1 == 172 && o2 >= 16 && o2 <= 31) return false;
            if (o1 == 192 && o2 == 0) return false;                     // 192.0.0/24 等保留
            if (o1 == 192 && o2 == 88) return false;                    // 6to4 relay 已弃用段
            if (o1 == 192 && o2 == 168) return false;
            if (o1 == 198 && (o2 == 18 || o2 == 19)) return false;      // 基准测试段
            if (o1 >= 240) return false;                                // 保留/广播
            return true;
        }
        if (b.length == 16) {
            int o1 = b[0] & 0xFF;
            if ((o1 & 0xFE) == 0xFC) return false;                      // ULA fc00::/7
            if (o1 == 0xFE && (b[1] & 0xC0) == 0x80) return false;      // link-local fe80::/10
            if (o1 == 0xFF) return false;                               // 组播
            // IPv4-mapped ::ffff:a.b.c.d 按内嵌 IPv4 判定
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                if (b[i] != 0) { mapped = false; break; }
            }
            if (mapped && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
                try {
                    return isPublicAddress(InetAddress.getByAddress(
                            new byte[]{b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static URI parse(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("webhook URL 不能为空");
        }
        try {
            return URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("webhook URL 格式非法", e);
        }
    }

    private static void requireHttpScheme(URI uri) {
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("webhook URL 只允许 http/https");
        }
    }

    /** 仅当 host 是 IP 字面量时解析；域名返回 null（不触发 DNS）。 */
    private static InetAddress parseIpLiteral(String host) {
        String h = host.startsWith("[") && host.endsWith("]")
                ? host.substring(1, host.length() - 1) : host;
        boolean ipv4 = h.matches("\\d{1,3}(\\.\\d{1,3}){3}");
        boolean ipv6 = h.contains(":");
        if (!ipv4 && !ipv6) {
            return null;
        }
        try {
            return InetAddress.getByName(h);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("IP 字面量非法: " + host, e);
        }
    }
}
