package com.aicabinet.trade.payout;

import com.aicabinet.trade.config.AlipayPayoutProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.alipay.api.AlipayClient;
import com.alipay.api.domain.AlipayFundTransUniTransferModel;
import com.alipay.api.request.AlipayFundTransUniTransferRequest;
import com.alipay.api.response.AlipayFundTransCommonQueryResponse;
import com.alipay.api.response.AlipayFundTransUniTransferResponse;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class AlipayTransferClientTest {

    private AlipayClient alipayClient;
    private AlipayTransferClient client;

    @BeforeEach
    void setUp() throws Exception {
        alipayClient = mock(AlipayClient.class);
        AlipayProperties properties = new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                "app.crt", "alipay.crt", "root.crt");
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                "/certs/app.crt", "/certs/alipay.crt", "/certs/root.crt", null, null, null);
        client = spy(new AlipayTransferClient(properties, payoutProperties));
        doReturn(alipayClient).when(client).newClient();
    }

    @Test
    void payoutReadiness_usesMiniProgramAppIdWithoutRechargePublicKey() {
        AlipayProperties properties = new AlipayProperties(false, null, null, null,
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                null, null, null);
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                "/certs/app.crt", "/certs/alipay.crt", "/certs/root.crt", null,
                "mini-app-id", "payout-private-key");

        AlipayTransferClient transferClient = new AlipayTransferClient(properties, payoutProperties);

        assertTrue(transferClient.isReady());
        assertEquals("mini-app-id", transferClient.resolvedAppId());
        assertEquals("payout-private-key", transferClient.resolvedPrivateKey());
    }

    @Test
    void payoutReadiness_fallsBackToMainAppCertificateConfig() {
        AlipayProperties properties = new AlipayProperties(false, "app-id", null, "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                "/certs/app.crt", "/certs/alipay.crt", "/certs/root.crt");
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                null, null, null, null, null, null);

        AlipayTransferClient transferClient = new AlipayTransferClient(properties, payoutProperties);

        assertTrue(transferClient.isReady());
        assertEquals("/certs/app.crt", transferClient.resolvedCertPath());
        assertEquals("/certs/alipay.crt", transferClient.resolvedAlipayPublicCertPath());
        assertEquals("/certs/root.crt", transferClient.resolvedRootCertPath());
    }

    @Test
    void transfer_sendsOldSystemContractAndReturnsPaidOnlyOnSuccess() throws Exception {
        AlipayFundTransUniTransferResponse response = response(true, "SUCCESS", "ORDER-1", null);
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class))).thenReturn(response);

        PayoutChannel.PayoutResult result = client.transfer(command());

        assertTrue(result.success());
        assertEquals("ORDER-1", result.channelOrderNo());
        ArgumentCaptor<AlipayFundTransUniTransferRequest> captor =
                ArgumentCaptor.forClass(AlipayFundTransUniTransferRequest.class);
        org.mockito.Mockito.verify(alipayClient).certificateExecute(captor.capture());
        AlipayFundTransUniTransferModel model = (AlipayFundTransUniTransferModel) captor.getValue().getBizModel();
        assertEquals("MW0000000042", model.getOutBizNo());
        assertEquals("1.23", model.getTransAmount());
        assertEquals("TRANS_ACCOUNT_NO_PWD", model.getProductCode());
        assertEquals("ALIPAY_LOGON_ID", model.getPayeeInfo().getIdentityType());
        assertEquals("2088000000000001", model.getPayeeInfo().getIdentity());
    }

    @Test
    void transfer_acceptedButDealingStaysPending() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(true, "DEALING", "ORDER-2", null));

        assertThrows(PayoutChannel.PayoutPendingException.class, () -> client.transfer(command()));
    }

    @Test
    void transfer_systemErrorStaysPendingInsteadOfReleasingFunds() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(false, null, null, "SYSTEM_ERROR"));

        assertThrows(PayoutChannel.PayoutPendingException.class, () -> client.transfer(command()));
    }

    @Test
    void transfer_definitePayeeRejectionIsSafeFailure() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(false, null, null, "PAYEE_NOT_EXIST"));

        PayoutChannel.PayoutResult result = client.transfer(command());

        assertFalse(result.success());
        assertTrue(result.message().contains("PAYEE_NOT_EXIST"));
    }

    @Test
    void transfer_terminalFailIsSafeFailure() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(true, "FAIL", "ORDER-3", null));

        assertFalse(client.transfer(command()).success());
    }

    @Test
    void transfer_networkErrorStaysPending() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenThrow(new com.alipay.api.AlipayApiException("timeout"));

        assertThrows(PayoutChannel.PayoutPendingException.class, () -> client.transfer(command()));
    }

    @Test
    void query_mapsTerminalAndDealingStates() throws Exception {
        AlipayFundTransCommonQueryResponse success = new AlipayFundTransCommonQueryResponse();
        success.setCode("10000");
        success.setStatus("SUCCESS");
        success.setOrderId("ORDER-1");
        AlipayFundTransCommonQueryResponse dealing = new AlipayFundTransCommonQueryResponse();
        dealing.setCode("10000");
        dealing.setStatus("DEALING");
        when(alipayClient.certificateExecute(any(com.alipay.api.request.AlipayFundTransCommonQueryRequest.class)))
                .thenReturn(success, dealing);

        Optional<PayoutChannel.BillState> paid = client.queryBill("MW0000000042");
        Optional<PayoutChannel.BillState> pending = client.queryBill("MW0000000042");

        assertTrue(paid.orElseThrow().success());
        assertFalse(pending.orElseThrow().success());
        assertFalse(pending.orElseThrow().failed());
    }

    /** WA-065：同配置指纹下打款+查单复用同一 client（newClient 只构建一次）。 */
    @Test
    void cachedClient_reusesInstanceAcrossCalls() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(true, "SUCCESS", "ORDER-1", null));
        AlipayFundTransCommonQueryResponse query = new AlipayFundTransCommonQueryResponse();
        query.setCode("10000");
        query.setStatus("SUCCESS");
        query.setOrderId("ORDER-1");
        when(alipayClient.certificateExecute(any(com.alipay.api.request.AlipayFundTransCommonQueryRequest.class)))
                .thenReturn(query);

        client.transfer(command());
        client.queryBill("MW0000000042");

        Mockito.verify(client, Mockito.times(1)).newClient();
        Mockito.verify(alipayClient, Mockito.times(1))
                .certificateExecute(any(AlipayFundTransUniTransferRequest.class));
        Mockito.verify(alipayClient, Mockito.times(1))
                .certificateExecute(any(com.alipay.api.request.AlipayFundTransCommonQueryRequest.class));
    }

    private static AlipayFundTransUniTransferResponse response(boolean success, String status,
                                                                String orderId, String subCode) {
        AlipayFundTransUniTransferResponse response = new AlipayFundTransUniTransferResponse();
        response.setCode(success ? "10000" : "40004");
        response.setStatus(status);
        response.setOrderId(orderId);
        response.setSubCode(subCode);
        return response;
    }

    private static PayoutChannel.PayoutCommand command() {
        return new PayoutChannel.PayoutCommand(42L, "MW0000000042", "PAYEE_TYPE_PERSONAL", "张三",
                "2088000000000001", 123L, "提现 MW42");
    }
}
