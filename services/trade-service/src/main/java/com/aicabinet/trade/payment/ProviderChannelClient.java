package com.aicabinet.trade.payment;

import com.aicabinet.trade.domain.ProviderProfitSharingInstruction;
import org.springframework.stereotype.Component;

/**
 * 服务商渠道调用接口（分账提交/回退）。真实实现待微信支付服务商凭据联调：
 * 无凭据时 {@link #isConfigured()} 为 false，指令停在 PENDING/RETURN_PENDING，
 * 绝不假装已提交。联调时以服务商 API（分账/分账回退）替换 Noop 实现。
 */
public interface ProviderChannelClient {

    boolean isConfigured();

    /** 提交分账指令，返回渠道单号。 */
    String submitProfitSharing(ProviderProfitSharingInstruction instruction);

    /** 提交分账回退（退款腿），返回渠道单号。 */
    String submitReturn(ProviderProfitSharingInstruction instruction, int returnCents);

    @Component
    class NoopProviderChannelClient implements ProviderChannelClient {
        @Override
        public boolean isConfigured() {
            return false;
        }

        @Override
        public String submitProfitSharing(ProviderProfitSharingInstruction instruction) {
            throw new IllegalStateException("provider channel not configured: 待服务商凭据联调");
        }

        @Override
        public String submitReturn(ProviderProfitSharingInstruction instruction, int returnCents) {
            throw new IllegalStateException("provider channel not configured: 待服务商凭据联调");
        }
    }
}
