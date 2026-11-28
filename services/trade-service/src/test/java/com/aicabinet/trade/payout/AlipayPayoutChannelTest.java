package com.aicabinet.trade.payout;

import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AlipayPayoutChannelTest {

    @Test
    void personalAccount_isDelegatedToTransferClient() {
        AlipayTransferClient client = mock(AlipayTransferClient.class);
        when(client.isReady()).thenReturn(true);
        PayoutChannel.PayoutCommand command = command("PAYEE_TYPE_PERSONAL");
        when(client.transfer(command)).thenReturn(PayoutChannel.PayoutResult.paid("ORDER-1", "ok"));
        AlipayPayoutChannel channel = new AlipayPayoutChannel(client);

        assertTrue(channel.transfer(command).success());
        verify(client).transfer(command);
    }

    @Test
    void companyAccount_isRejectedBeforeAnyChannelRequest() {
        AlipayTransferClient client = mock(AlipayTransferClient.class);
        when(client.isReady()).thenReturn(true);
        AlipayPayoutChannel channel = new AlipayPayoutChannel(client);

        PayoutChannel.PayoutResult result = channel.transfer(command("PAYEE_TYPE_COMPANY"));

        assertFalse(result.success());
        assertTrue(result.message().contains("个人支付宝账户"));
        verify(client, never()).transfer(any());
    }

    @Test
    void notConfigured_isNotReadyAndDoesNotCreateTransfer() {
        AlipayTransferClient client = mock(AlipayTransferClient.class);
        AlipayPayoutChannel channel = new AlipayPayoutChannel(client);

        assertFalse(channel.isReady());
        assertFalse(channel.transfer(command("PAYEE_TYPE_PERSONAL")).success());
        verify(client, never()).transfer(any());
    }

    @Test
    void query_isDelegatedWithUnchangedIdempotencyKey() {
        AlipayTransferClient client = mock(AlipayTransferClient.class);
        PayoutChannel.BillState state = new PayoutChannel.BillState("SUCCESS", true, false, "ORDER-1", "ok");
        when(client.queryBill("MW0000000042")).thenReturn(Optional.of(state));

        assertEquals(Optional.of(state), new AlipayPayoutChannel(client).queryBill("MW0000000042"));
    }

    private static PayoutChannel.PayoutCommand command(String accountType) {
        return new PayoutChannel.PayoutCommand(42L, "MW0000000042", accountType, "张三",
                "2088000000000001", null, null, null, null, null, 123L, "提现 MW42");
    }
}
