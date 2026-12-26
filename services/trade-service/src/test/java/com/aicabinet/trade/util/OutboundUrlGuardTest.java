package com.aicabinet.trade.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 第11轮 SSRF 守卫：内网/环回/元数据/非 http 形态必须拒绝，公网机器人域名放行（写时不做 DNS）。 */
class OutboundUrlGuardTest {

    @Test
    void rejectsPrivateAndLoopbackLiteralTargets() {
        for (String url : new String[]{
                "http://127.0.0.1:8080/internal",
                "http://10.0.0.5/hook",
                "http://172.16.1.2/hook",
                "http://192.168.1.10/hook",
                "http://169.254.169.254/latest/meta-data",
                "http://[::1]/hook",
                "http://[fd00::1]/hook",
                "http://localhost:9200/",
                "https://voice-gw.internal/call",
                "http://2130706433/",
        }) {
            assertThatThrownBy(() -> OutboundUrlGuard.requirePublicHttpUrlSyntax(url))
                    .as(url).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rejectsNonHttpSchemesAndUserinfo() {
        assertThatThrownBy(() -> OutboundUrlGuard.requirePublicHttpUrlSyntax("file:///etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OutboundUrlGuard.requirePublicHttpUrlSyntax("gopher://example.com/"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OutboundUrlGuard.requirePublicHttpUrlSyntax("https://user:pass@example.com/hook"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void allowsPublicRobotHostsAtWriteTime() {
        assertThatCode(() -> OutboundUrlGuard.requirePublicHttpUrlSyntax(
                "https://open.feishu.cn/open-apis/bot/v2/hook/abc")).doesNotThrowAnyException();
        assertThatCode(() -> OutboundUrlGuard.requirePublicHttpUrlSyntax(
                "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc")).doesNotThrowAnyException();
    }

    @Test
    void sendTimeRejectsLoopbackResolution() {
        assertThatThrownBy(() -> OutboundUrlGuard.requirePublicHttpUrl("http://127.0.0.1/hook"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
