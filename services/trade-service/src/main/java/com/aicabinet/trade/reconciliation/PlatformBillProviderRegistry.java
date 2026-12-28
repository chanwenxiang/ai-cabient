package com.aicabinet.trade.reconciliation;

import com.aicabinet.trade.config.ReconciliationProperties;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

@Component
public class PlatformBillProviderRegistry {

    private final ReconciliationProperties properties;
    private final MockPlatformBillProvider mockProvider;
    private final WeChatPlatformBillProvider weChatProvider;
    private final AlipayPlatformBillProvider alipayProvider;

    public PlatformBillProviderRegistry(ReconciliationProperties properties,
                                        MockPlatformBillProvider mockProvider,
                                        WeChatPlatformBillProvider weChatProvider,
                                        AlipayPlatformBillProvider alipayProvider) {
        this.properties = properties;
        this.mockProvider = mockProvider;
        this.weChatProvider = weChatProvider;
        this.alipayProvider = alipayProvider;
    }

    public List<PlatformBillLine> fetchBill(String channel, LocalDate date) {
        String ch = channel != null && !channel.isBlank() ? channel.trim().toUpperCase() : "WECHAT";
        if (properties.mockEnabled()) {
            // mock 账单是全网关聚合视图，只对真实网关渠道/MOCK 本身成立；
            // 旧实现对任意渠道（含 BALANCE/BANK）都返回聚合账单，台账侧却按该渠道过滤，必然假差异。
            if (!"WECHAT".equals(ch) && !"ALIPAY".equals(ch) && !"MOCK".equals(ch)) {
                throw new IllegalArgumentException(ApiMessages.UNSUPPORTED_CHANNEL + "：" + channel);
            }
            return mockProvider.fetchDailyBill(date);
        }
        return switch (ch) {
            case "WECHAT" -> weChatProvider.fetchDailyBill(date);
            case "ALIPAY" -> alipayProvider.fetchDailyBill(date);
            default -> throw new IllegalArgumentException(ApiMessages.UNSUPPORTED_CHANNEL + "：" + channel);
        };
    }
}
