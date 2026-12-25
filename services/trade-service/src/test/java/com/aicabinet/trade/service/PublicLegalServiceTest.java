package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicLegalServiceTest {

    @Test
    void helpHasFaqsAndHotline() {
        var help = new PublicLegalService().help();
        assertEquals("4000182992", help.supportPhone());
        assertEquals(8, help.faqs().size());
        assertTrue(help.faqs().get(0).q().contains("开门"));
    }

    @Test
    void policiesCoverFourTypes() {
        var policies = new PublicLegalService().policies();
        assertEquals(4, policies.size());
        assertEquals("agreement", policies.get(0).type());
        assertEquals("V1.3", policies.get(0).version());
        assertFalse(policies.get(0).sections().isEmpty());
        assertTrue(policies.stream().anyMatch(p -> "privacy".equals(p.type())));
        assertTrue(policies.stream().anyMatch(p -> "refund".equals(p.type())));
        assertTrue(policies.stream().anyMatch(p -> "billing".equals(p.type())));
    }

    @Test
    void alipayPoliciesHaveNoWechatWording() {
        var service = new PublicLegalService();
        var alipay = service.policies("alipay");
        assertEquals(4, alipay.size());
        String all = alipay.toString();
        assertFalse(all.contains("微信"), "支付宝版协议不得含微信字样");
        assertFalse(all.contains("OpenID"), "支付宝版协议不得含 OpenID");
        assertFalse(all.contains("财付通"), "支付宝版协议不得含财付通");
        assertTrue(all.contains("支付宝用户标识"));
        // 2026-12-24 用户确认主体已填实，不得再留占位
        assertFalse(all.contains("【待填"), "协议主体占位必须填实");
        assertTrue(all.contains("阿里云计算有限公司"));
        assertTrue(all.contains("湖南将邑智能科技有限公司"));
        assertTrue(all.contains("错误上报信息由本平台自行处理"));
    }

    @Test
    void missingOrUnknownChannelFallsBackToDefaultPolicies() {
        var service = new PublicLegalService();
        assertEquals(service.policies(), service.policies(null));
        assertEquals(service.policies(), service.policies(""));
        assertEquals(service.policies(), service.policies("wechat"));
        assertEquals(service.policies(), service.policies("unknown"));
        assertEquals(service.policies("alipay"), service.policies(" ALIPAY "));
    }
}
