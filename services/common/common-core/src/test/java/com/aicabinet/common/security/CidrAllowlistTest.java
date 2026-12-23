package com.aicabinet.common.security;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CidrAllowlistTest {

    @Test
    void isIpv4Literal_acceptsPlainAndHostPortAndLoopback6() {
        assertTrue(CidrAllowlist.isIpv4Literal("10.1.2.3"));
        assertTrue(CidrAllowlist.isIpv4Literal(" 10.1.2.3:8080 "));
        assertTrue(CidrAllowlist.isIpv4Literal("::1"));
        assertTrue(CidrAllowlist.isIpv4Literal("0:0:0:0:0:0:0:1"));
    }

    @Test
    void isIpv4Literal_rejectsNonLiteralOrOutOfRange() {
        assertFalse(CidrAllowlist.isIpv4Literal(null));
        assertFalse(CidrAllowlist.isIpv4Literal("  "));
        assertFalse(CidrAllowlist.isIpv4Literal("999.1.1.1"));
        assertFalse(CidrAllowlist.isIpv4Literal("10.1.2"));
        assertFalse(CidrAllowlist.isIpv4Literal("10.1.2.3, 8.8.8.8"));
        assertFalse(CidrAllowlist.isIpv4Literal("example.com"));
        assertFalse(CidrAllowlist.isIpv4Literal("2001:db8::1"));
    }

    @Test
    void isAllowed_emptyOrNullCidrsMeansNoRestriction() {
        assertTrue(CidrAllowlist.isAllowed("8.8.8.8", null));
        assertTrue(CidrAllowlist.isAllowed("8.8.8.8", List.of()));
        assertTrue(CidrAllowlist.isAllowed("2001:db8::1", List.of()));
    }

    @Test
    void isAllowed_nonEmptyCidrsRejectsUnknownOrOutsideIp() {
        List<String> cidrs = List.of("10.0.0.0/8", "192.168.1.0/24");
        assertTrue(CidrAllowlist.isAllowed("10.255.255.255", cidrs));
        assertTrue(CidrAllowlist.isAllowed("192.168.1.255", cidrs));
        assertFalse(CidrAllowlist.isAllowed("192.168.2.1", cidrs));
        assertFalse(CidrAllowlist.isAllowed("11.0.0.1", cidrs));
        assertFalse(CidrAllowlist.isAllowed(null, cidrs), "remoteAddr 为 null 且有白名单时必须拒绝，不能 NPE 或放行");
        assertFalse(CidrAllowlist.isAllowed("not-an-ip", cidrs));
    }

    @Test
    void isAllowed_prefixBoundariesSlash32AndSlash0() {
        assertTrue(CidrAllowlist.isAllowed("10.1.2.3", List.of("10.1.2.3")));
        assertTrue(CidrAllowlist.isAllowed("10.1.2.3", List.of("10.1.2.3/32")));
        assertFalse(CidrAllowlist.isAllowed("10.1.2.4", List.of("10.1.2.3/32")));
        assertTrue(CidrAllowlist.isAllowed("0.0.0.0", List.of("0.0.0.0/0")));
        assertFalse(CidrAllowlist.isAllowed("10.1.2.3", List.of("10.1.2.0/33")));
        assertFalse(CidrAllowlist.isAllowed("10.1.2.3", List.of("10.1.2.0/-1")));
        assertFalse(CidrAllowlist.isAllowed("10.1.2.3", List.of("10.1.2.0/notnum")));
        assertTrue(CidrAllowlist.isAllowed("10.1.2.3", List.of("", "  ", "10.0.0.0/8")), "空白 CIDR 项跳过，有效项仍匹配");
        assertFalse(CidrAllowlist.isAllowed("10.1.2.3", List.of(" , ")), "全部空白 CIDR 等价无有效匹配 ⇒ 拒绝");
    }
}
