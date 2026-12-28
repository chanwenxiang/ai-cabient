package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 运维工具地址下发门禁：本机/内网地址只供服务端健康检查，不得下发浏览器
 * （远程打开会指向访问者自己的电脑）；公网入口才可下发。
 */
class DevOpsHubServiceTest {

    @Test
    void localAndPrivateUrlsAreNonPublic() {
        assertThat(DevOpsHubService.isNonPublicUrl("http://localhost:13000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://127.0.0.1:9090")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://10.0.0.5:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://192.168.1.10:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://172.16.0.9:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://172.31.255.1:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("https://grafana.internal")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl(null)).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("not a url")).isTrue();
    }

    @Test
    void singleLabelCgnatAndIpv6PrivateUrlsAreNonPublic() {
        assertThat(DevOpsHubService.isNonPublicUrl("http://grafana:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://100.64.0.1:9090")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://100.127.0.1:9090")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://[fd00::1]:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://[fe80::1]:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("https://grafana.corp")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://100.128.0.1:9090")).isFalse();
    }

    @Test
    void sanitizePublicUrlStripsUserInfo() {
        assertThat(DevOpsHubService.sanitizePublicUrl("https://user:pass@grafana.example.com/d/x"))
                .isEqualTo("https://grafana.example.com/d/x");
        assertThat(DevOpsHubService.sanitizePublicUrl("https://grafana.example.com"))
                .isEqualTo("https://grafana.example.com");
    }

    @Test
    void publicUrlsArePublic() {
        assertThat(DevOpsHubService.isNonPublicUrl("https://grafana.example.com")).isFalse();
        assertThat(DevOpsHubService.isNonPublicUrl("https://github.com")).isFalse();
        assertThat(DevOpsHubService.isNonPublicUrl("http://172.32.0.1:3000")).isFalse();
        // fc/fd/fe8 开头的公网域名不是 IPv6 ULA/链路本地，不得误判内网
        assertThat(DevOpsHubService.isNonPublicUrl("https://fcdn.example.com")).isFalse();
        assertThat(DevOpsHubService.isNonPublicUrl("https://fd-tools.example.com")).isFalse();
        assertThat(DevOpsHubService.isNonPublicUrl("https://fe89.example.com")).isFalse();
        assertThat(DevOpsHubService.isNonPublicUrl("http://[fc00::1]:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://[febf::1]:3000")).isTrue();
        assertThat(DevOpsHubService.isNonPublicUrl("http://[2001:db8::1]:3000")).isFalse();
    }
}
