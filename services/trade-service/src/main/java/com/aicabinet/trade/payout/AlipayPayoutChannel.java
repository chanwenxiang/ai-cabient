package com.aicabinet.trade.payout;

import com.aicabinet.common.constants.CabinetConstants;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class AlipayPayoutChannel implements PayoutChannel {

    private final AlipayTransferClient transferClient;

    public AlipayPayoutChannel(AlipayTransferClient transferClient) {
        this.transferClient = transferClient;
    }

    @Override
    public String channel() {
        return CabinetConstants.PAY_CHANNEL_ALIPAY;
    }

    @Override
    public boolean isReady() {
        return transferClient.isReady();
    }

    @Override
    public String supportedAccountType() {
        return PayoutConstants.PAYEE_TYPE_PERSONAL;
    }

    @Override
    public PayoutChannelLimits channelLimits() {
        return new PayoutChannelLimits(
                5_000_000L,
                0L,
                100_000_000L
        );
    }

    @Override
    public PayoutResult transfer(PayoutCommand command) {
        if (!isReady()) {
            return PayoutResult.notReady(channel(), "支付宝应用凭据 + 商家转账开关 + 三份证书");
        }
        if (!PayoutConstants.isPersonal(command.accountType())) {
            return PayoutResult.rejected("支付宝提现仅支持个人支付宝账户");
        }
        return transferClient.transfer(command);
    }

    @Override
    public Optional<BillState> queryBill(String idemKey) {
        return transferClient.queryBill(idemKey);
    }
}
