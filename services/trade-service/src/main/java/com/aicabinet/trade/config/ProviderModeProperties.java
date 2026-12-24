package com.aicabinet.trade.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 服务商模式开关（第三轮 P0 二清整改骨架）。
 * 货属商户、平台供柜收费：开启后用户付款进商户子商户号
 * （merchant_payment_onboarding.external_mch_id），平台费用分账抽取；
 * 默认关，关时现行账本模式（LEDGER_ONLY）行为不变。
 * 真实渠道调用待服务商凭据联调，本配置不含任何密钥。
 */
@ConfigurationProperties(prefix = "aicabinet.provider-mode")
public record ProviderModeProperties(
        boolean enabled,
        /** 平台柜费比例（bps）。微信分账接收方上限 30%=3000bps，超限改租赁账单。 */
        int platformFeeBps
) {
    private static final Logger log = LoggerFactory.getLogger(ProviderModeProperties.class);

    public ProviderModeProperties {
        // 高危1：feeBps 必须夹取到 [0,10000]。此前只夹下限，>10000 时
        // platformFeeCents 超订单总额（撞 V611 CHECK 回滚整单）。
        // 非法配置夹取并告警，不静默按超额抽费；服务层另有防御性夹取。
        if (platformFeeBps < 0 || platformFeeBps > 10_000) {
            log.warn("provider-mode platformFeeBps={} out of [0,10000], clamped",
                    platformFeeBps);
            platformFeeBps = Math.max(0, Math.min(10_000, platformFeeBps));
        }
    }
}
