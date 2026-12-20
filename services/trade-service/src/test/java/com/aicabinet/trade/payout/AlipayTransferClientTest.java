package com.aicabinet.trade.payout;

import com.aicabinet.common.http.OutboundHttp;
import com.aicabinet.trade.config.AlipayPayoutProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayFundTransCommonQueryModel;
import com.alipay.api.domain.AlipayFundTransUniTransferModel;
import com.alipay.api.request.AlipayFundTransCommonQueryRequest;
import com.alipay.api.request.AlipayFundTransUniTransferRequest;
import com.alipay.api.response.AlipayFundTransCommonQueryResponse;
import com.alipay.api.response.AlipayFundTransUniTransferResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class AlipayTransferClientTest {

    private AlipayClient alipayClient;
    private AlipayTransferClient client;
    @TempDir Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        alipayClient = mock(AlipayClient.class);
        Path appCert = writeCertificate("app.crt");
        Path alipayCert = writeCertificate("alipay.crt");
        Path rootCert = writeCertificate("root.crt");
        AlipayProperties properties = new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                appCert.toString(), alipayCert.toString(), rootCert.toString());
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                appCert.toString(), alipayCert.toString(), rootCert.toString(), null, null, null);
        client = spy(new AlipayTransferClient(properties, payoutProperties));
        doReturn(alipayClient).when(client).newClient();
    }

    @Test
    void payoutReadiness_usesMiniProgramAppIdWithoutRechargePublicKey() throws Exception {
        Path appCert = writeCertificate("mini-app.crt");
        Path alipayCert = writeCertificate("mini-alipay.crt");
        Path rootCert = writeCertificate("mini-root.crt");
        AlipayProperties properties = new AlipayProperties(false, null, null, null,
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                null, null, null);
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                appCert.toString(), alipayCert.toString(), rootCert.toString(), null,
                "mini-app-id", "payout-private-key");

        AlipayTransferClient transferClient = readyClient(properties, payoutProperties);

        assertTrue(transferClient.isReady());
        assertEquals("mini-app-id", transferClient.resolvedAppId());
        assertEquals("payout-private-key", transferClient.resolvedPrivateKey());
    }

    @Test
    void payoutReadiness_fallsBackToMainAppCertificateConfig() throws Exception {
        Path appCert = writeCertificate("fallback-app.crt");
        Path alipayCert = writeCertificate("fallback-alipay.crt");
        Path rootCert = writeCertificate("fallback-root.crt");
        AlipayProperties properties = new AlipayProperties(false, "app-id", null, "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                appCert.toString(), alipayCert.toString(), rootCert.toString());
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                null, null, null, null, null, null);

        AlipayTransferClient transferClient = readyClient(properties, payoutProperties);

        assertTrue(transferClient.isReady());
        assertEquals(appCert.toString(), transferClient.resolvedCertPath());
        assertEquals(alipayCert.toString(), transferClient.resolvedAlipayPublicCertPath());
        assertEquals(rootCert.toString(), transferClient.resolvedRootCertPath());
    }

    @Test
    void payoutReadiness_missingCertificateIsNotReady() throws Exception {
        Path alipayCert = writeCertificate("missing-alipay.crt");
        Path rootCert = writeCertificate("missing-root.crt");
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                tempDir.resolve("not-mounted.crt").toString(), alipayCert.toString(), rootCert.toString(),
                null, "app-id", "private-key");
        AlipayTransferClient transferClient = readyClient(mainProperties(), payoutProperties);

        assertFalse(transferClient.isReady());
        Mockito.verify(transferClient, Mockito.never()).newClient();
    }

    @Test
    void payoutReadiness_certificatePathPointingToDirectoryIsNotReady() throws Exception {
        Path alipayCert = writeCertificate("directory-alipay.crt");
        Path rootCert = writeCertificate("directory-root.crt");
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                tempDir.toString(), alipayCert.toString(), rootCert.toString(), null, "app-id", "private-key");
        AlipayTransferClient transferClient = readyClient(mainProperties(), payoutProperties);

        assertFalse(transferClient.isReady());
        Mockito.verify(transferClient, Mockito.never()).newClient();
    }

    @Test
    void payoutReadiness_clientInitializationFailureIsNotReady() throws Exception {
        Path appCert = writeCertificate("init-app.crt");
        Path alipayCert = writeCertificate("init-alipay.crt");
        Path rootCert = writeCertificate("init-root.crt");
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                appCert.toString(), alipayCert.toString(), rootCert.toString(), null, "app-id", "private-key");
        AlipayTransferClient transferClient = spy(new AlipayTransferClient(mainProperties(), payoutProperties));
        doThrow(new AlipayApiException("invalid certificate")).when(transferClient).newClient();

        assertFalse(transferClient.isReady());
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
        assertEquals("业务结算", model.getTransferSceneName());
        assertEquals(1, model.getTransferSceneReportInfos().size());
        assertEquals("结算款项名称", model.getTransferSceneReportInfos().get(0).getInfoType());
        assertEquals("商户货款结算", model.getTransferSceneReportInfos().get(0).getInfoContent());
        assertEquals("ALIPAY_USER_ID", model.getPayeeInfo().getIdentityType());
        assertEquals("2088000000000001", model.getPayeeInfo().getIdentity());
        assertEquals("商户提现", model.getOrderTitle());
    }

    /** 线长提现走「佣金报酬」场景 ⇒ 账单标题必须是线长口径，不能沿用「商户提现」。 */
    @Test
    void transfer_lineCommissionUsesLineOrderTitle() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(true, "SUCCESS", "ORDER-LINE", null));
        PayoutChannel.PayoutCommand command = new PayoutChannel.PayoutCommand(
                43L, "MW0000000044", "PAYEE_TYPE_PERSONAL", "李四",
                "2088000000000002", 500L, "线长提现 MW44", "佣金报酬");

        client.transfer(command);

        ArgumentCaptor<AlipayFundTransUniTransferRequest> captor =
                ArgumentCaptor.forClass(AlipayFundTransUniTransferRequest.class);
        org.mockito.Mockito.verify(alipayClient).certificateExecute(captor.capture());
        AlipayFundTransUniTransferModel model = (AlipayFundTransUniTransferModel) captor.getValue().getBizModel();
        assertEquals("线长佣金提现", model.getOrderTitle());
        assertEquals("佣金报酬", model.getTransferSceneName());
        assertEquals("佣金报酬说明", model.getTransferSceneReportInfos().get(0).getInfoType());
        assertEquals("线长佣金分成", model.getTransferSceneReportInfos().get(0).getInfoContent());
    }

    /** 未识别场景走中性标题：既不冒充商户业务，也不冒充线长业务。 */
    @Test
    void orderTitleFor_unknownSceneIsNeutral() {
        assertEquals("提现", AlipayTransferClient.orderTitleFor(null));
        assertEquals("提现", AlipayTransferClient.orderTitleFor(""));
        assertEquals("提现", AlipayTransferClient.orderTitleFor("其他场景"));
        assertEquals("商户提现", AlipayTransferClient.orderTitleFor("业务结算"));
        assertEquals("线长佣金提现", AlipayTransferClient.orderTitleFor("佣金报酬"));
    }

    @Test
    void transfer_alipayOpenIdUsesOpenIdIdentityType() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(true, "SUCCESS", "ORDER-OPENID", null));
        PayoutChannel.PayoutCommand command = new PayoutChannel.PayoutCommand(
                42L, "MW0000000043", "PAYEE_TYPE_PERSONAL", "张三",
                "079gh_5Lno40pr1ZgI5oynXHf5bO6eQqrojeVWzK_dUw-s0", 123L, "提现 MW43", "业务结算");

        client.transfer(command);

        ArgumentCaptor<AlipayFundTransUniTransferRequest> captor =
                ArgumentCaptor.forClass(AlipayFundTransUniTransferRequest.class);
        org.mockito.Mockito.verify(alipayClient).certificateExecute(captor.capture());
        AlipayFundTransUniTransferModel model = (AlipayFundTransUniTransferModel) captor.getValue().getBizModel();
        assertEquals("ALIPAY_OPEN_ID", model.getPayeeInfo().getIdentityType());
        assertEquals("079gh_5Lno40pr1ZgI5oynXHf5bO6eQqrojeVWzK_dUw-s0",
                model.getPayeeInfo().getIdentity());
        assertNull(model.getPayeeInfo().getName());
    }

    @Test
    void transfer_commissionSceneUsesRequiredReportInfo() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(true, "SUCCESS", "ORDER-1", null));
        PayoutChannel.PayoutCommand command = new PayoutChannel.PayoutCommand(
                42L, "MW0000000042", "PAYEE_TYPE_PERSONAL", "张三",
                "2088000000000001", 123L, "线长提现", "佣金报酬");

        client.transfer(command);

        ArgumentCaptor<AlipayFundTransUniTransferRequest> captor =
                ArgumentCaptor.forClass(AlipayFundTransUniTransferRequest.class);
        org.mockito.Mockito.verify(alipayClient).certificateExecute(captor.capture());
        AlipayFundTransUniTransferModel model = (AlipayFundTransUniTransferModel) captor.getValue().getBizModel();
        assertEquals("佣金报酬", model.getTransferSceneName());
        assertEquals("佣金报酬说明", model.getTransferSceneReportInfos().get(0).getInfoType());
        assertEquals("线长佣金分成", model.getTransferSceneReportInfos().get(0).getInfoContent());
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
    void transfer_sceneRejectionIsSafeFailure() throws Exception {
        when(alipayClient.certificateExecute(any(AlipayFundTransUniTransferRequest.class)))
                .thenReturn(response(false, null, null, "TRANSFER_SCENE_NAME_ILLEGAL"));

        PayoutChannel.PayoutResult result = client.transfer(command());

        assertFalse(result.success());
        assertTrue(result.message().contains("TRANSFER_SCENE_NAME_ILLEGAL"));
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
    void transfer_invalidAlipayUidRejectedBeforeChannelCall() {
        PayoutChannel.PayoutCommand command = new PayoutChannel.PayoutCommand(
                42L, "MW0000000042", "PAYEE_TYPE_PERSONAL", "张三",
                "13800138000", 123L, "提现 MW42", "业务结算");

        PayoutChannel.PayoutResult result = client.transfer(command);

        assertFalse(result.success());
        assertTrue(result.message().contains("16 位用户 ID"));
        Mockito.verifyNoInteractions(alipayClient);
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

    @Test
    void query_sendsRequiredProductAndScene() throws Exception {
        AlipayFundTransCommonQueryResponse response = new AlipayFundTransCommonQueryResponse();
        response.setCode("10000");
        response.setStatus("SUCCESS");
        response.setOrderId("ORDER-1");
        when(alipayClient.certificateExecute(any(AlipayFundTransCommonQueryRequest.class)))
                .thenReturn(response);

        client.queryBill("MW0000000042");

        ArgumentCaptor<AlipayFundTransCommonQueryRequest> captor =
                ArgumentCaptor.forClass(AlipayFundTransCommonQueryRequest.class);
        Mockito.verify(alipayClient).certificateExecute(captor.capture());
        AlipayFundTransCommonQueryModel model =
                (AlipayFundTransCommonQueryModel) captor.getValue().getBizModel();
        assertEquals("MW0000000042", model.getOutBizNo());
        assertEquals("TRANS_ACCOUNT_NO_PWD", model.getProductCode());
        assertEquals("DIRECT_TRANSFER", model.getBizScene());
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

        // 合并后语义（dev 证书校验 × WA-065 缓存共存）：isReady 校验自建 1 个一次性 client +
        // 业务路径缓存 1 个（transfer+queryBill 共用）⇒ 共 2 次构建；关键断言是业务路径只建一次。
        Mockito.verify(client, Mockito.times(2)).newClient();
        Mockito.verify(alipayClient, Mockito.times(1))
                .certificateExecute(any(AlipayFundTransUniTransferRequest.class));
        Mockito.verify(alipayClient, Mockito.times(1))
                .certificateExecute(any(com.alipay.api.request.AlipayFundTransCommonQueryRequest.class));
    }

    /** A6：打款 client 必须显式对齐 OutboundHttp 公网档超时（不依赖 SDK 默认 3s/15s）。 */
    @Test
    void newClient_appliesOutboundHttpPublicTimeouts() throws Exception {
        Path appCert = writeCertificate("timeout-app.crt");
        Path alipayCert = writeCertificate("timeout-alipay.crt");
        Path rootCert = writeCertificate("timeout-root.crt");
        AlipayProperties properties = new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                appCert.toString(), alipayCert.toString(), rootCert.toString());
        AlipayPayoutProperties payoutProperties = new AlipayPayoutProperties(true,
                appCert.toString(), alipayCert.toString(), rootCert.toString(), null, null, null);
        AlipayTransferClient real = new AlipayTransferClient(properties, payoutProperties);

        try (MockedConstruction<DefaultAlipayClient> mocked =
                     Mockito.mockConstruction(DefaultAlipayClient.class)) {
            real.newClient();
            DefaultAlipayClient built = mocked.constructed().get(0);
            Mockito.verify(built).setConnectTimeout(OutboundHttp.CONNECT_PUBLIC_MS);
            Mockito.verify(built).setReadTimeout(OutboundHttp.READ_PUBLIC_MS);
        }
    }

    private AlipayTransferClient readyClient(AlipayProperties properties,
                                              AlipayPayoutProperties payoutProperties) throws Exception {
        AlipayTransferClient transferClient = spy(new AlipayTransferClient(properties, payoutProperties));
        doReturn(alipayClient).when(transferClient).newClient();
        return transferClient;
    }

    private AlipayProperties mainProperties() {
        return new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                null, null, null);
    }

    private Path writeCertificate(String name) throws Exception {
        Path path = tempDir.resolve(name);
        Files.writeString(path, "test-certificate");
        return path;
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
                "2088000000000001", 123L, "提现 MW42", "业务结算");
    }
}
