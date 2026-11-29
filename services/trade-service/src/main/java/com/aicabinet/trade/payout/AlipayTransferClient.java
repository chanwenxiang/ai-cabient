package com.aicabinet.trade.payout;

import com.aicabinet.trade.config.AlipayPayoutProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.CertAlipayRequest;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayFundTransCommonQueryModel;
import com.alipay.api.domain.AlipayFundTransUniTransferModel;
import com.alipay.api.domain.Participant;
import com.alipay.api.request.AlipayFundTransCommonQueryRequest;
import com.alipay.api.request.AlipayFundTransUniTransferRequest;
import com.alipay.api.response.AlipayFundTransCommonQueryResponse;
import com.alipay.api.response.AlipayFundTransUniTransferResponse;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class AlipayTransferClient {

    private static final Logger log = LoggerFactory.getLogger(AlipayTransferClient.class);
    private static final Set<String> DEFINITE_REJECTIONS = Set.of(
            "PAYEE_NOT_EXIST",
            "PAYEE_ACCOUNT_STATUS_ERROR",
            "PERMIT_NON_BANK_LIMIT_PAYEE",
            "BALANCE_IS_NOT_ENOUGH",
            "EXCEED_LIMIT",
            "EXCEED_LIMIT_PERSONAL_SM_AMOUNT",
            "EXCEED_LIMIT_DM_MAX_AMOUNT",
            "PARAM_ERROR",
            "INVALID_PARAMETER");

    private final AlipayProperties alipayProperties;
    private final AlipayPayoutProperties payoutProperties;

    public AlipayTransferClient(AlipayProperties alipayProperties, AlipayPayoutProperties payoutProperties) {
        this.alipayProperties = alipayProperties;
        this.payoutProperties = payoutProperties;
    }

    public boolean isReady() {
        if (!payoutProperties.enabled()
                || resolvedAppId() == null || resolvedAppId().isBlank()
                || resolvedPrivateKey() == null || resolvedPrivateKey().isBlank()
                || alipayProperties.gatewayUrl() == null || alipayProperties.gatewayUrl().isBlank()
                || !isReadableCertificate(resolvedCertPath())
                || !isReadableCertificate(resolvedAlipayPublicCertPath())
                || !isReadableCertificate(resolvedRootCertPath())) {
            return false;
        }
        // 路径非空不代表证书已挂载或内容可初始化；后台“就绪”必须以真实客户端初始化成功为准。
        try {
            newClient();
            return true;
        } catch (AlipayApiException | RuntimeException e) {
            log.warn("alipay payout client initialization failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    private boolean isReadableCertificate(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        try {
            Path certificate = Path.of(path);
            return Files.isRegularFile(certificate) && Files.isReadable(certificate);
        } catch (InvalidPathException | SecurityException e) {
            return false;
        }
    }

    String resolvedAppId() {
        return payoutProperties.appId() == null || payoutProperties.appId().isBlank()
                ? alipayProperties.appId()
                : payoutProperties.appId();
    }

    String resolvedPrivateKey() {
        return payoutProperties.privateKey() == null || payoutProperties.privateKey().isBlank()
                ? alipayProperties.privateKey()
                : payoutProperties.privateKey();
    }

    String resolvedCertPath() {
        return payoutProperties.certPath() == null || payoutProperties.certPath().isBlank()
                ? alipayProperties.certPath()
                : payoutProperties.certPath();
    }

    String resolvedAlipayPublicCertPath() {
        return payoutProperties.alipayPublicCertPath() == null || payoutProperties.alipayPublicCertPath().isBlank()
                ? alipayProperties.alipayPublicCertPath()
                : payoutProperties.alipayPublicCertPath();
    }

    String resolvedRootCertPath() {
        return payoutProperties.rootCertPath() == null || payoutProperties.rootCertPath().isBlank()
                ? alipayProperties.rootCertPath()
                : payoutProperties.rootCertPath();
    }

    public PayoutChannel.PayoutResult transfer(PayoutChannel.PayoutCommand command) {
        try {
            AlipayFundTransUniTransferModel model = new AlipayFundTransUniTransferModel();
            model.setOutBizNo(command.idemKey());
            model.setOrderTitle("商户提现");
            model.setRemark(command.remark());
            model.setBizScene("DIRECT_TRANSFER");
            model.setProductCode("TRANS_ACCOUNT_NO_PWD");
            model.setBusinessParams("{\"payer_show_name_use_alias\":\"true\"}");
            model.setTransAmount(BigDecimal.valueOf(command.netCents(), 2).toPlainString());
            Participant payee = new Participant();
            payee.setIdentity(command.accountNo());
            payee.setIdentityType("ALIPAY_LOGON_ID");
            payee.setName(command.accountName());
            model.setPayeeInfo(payee);

            AlipayFundTransUniTransferRequest request = new AlipayFundTransUniTransferRequest();
            request.setBizModel(model);
            if (payoutProperties.notifyUrl() != null && !payoutProperties.notifyUrl().isBlank()) {
                request.setNotifyUrl(payoutProperties.notifyUrl());
            }
            AlipayFundTransUniTransferResponse response = newClient().certificateExecute(request);
            return adjudicate(command, response);
        } catch (AlipayApiException e) {
            throw pending(command, "支付宝转账请求结果不确定");
        }
    }

    public Optional<PayoutChannel.BillState> queryBill(String idemKey) {
        if (!isReady() || idemKey == null || idemKey.isBlank()) {
            return Optional.empty();
        }
        try {
            AlipayFundTransCommonQueryModel model = new AlipayFundTransCommonQueryModel();
            model.setOutBizNo(idemKey);
            AlipayFundTransCommonQueryRequest request = new AlipayFundTransCommonQueryRequest();
            request.setBizModel(model);
            AlipayFundTransCommonQueryResponse response = newClient().certificateExecute(request);
            if (!response.isSuccess()) {
                log.warn("alipay transfer query rejected idemKey={} subCode={}", idemKey, response.getSubCode());
                return Optional.empty();
            }
            String status = response.getStatus();
            String orderNo = response.getOrderId() == null ? idemKey : response.getOrderId();
            if ("SUCCESS".equals(status)) {
                return Optional.of(new PayoutChannel.BillState(status, true, false, orderNo, "支付宝确认到账"));
            }
            if ("FAIL".equals(status) || "REFUND".equals(status)) {
                return Optional.of(new PayoutChannel.BillState(status, false, true, orderNo,
                        response.getErrorCode() == null ? status : response.getErrorCode()));
            }
            return Optional.of(new PayoutChannel.BillState(status, false, false, orderNo, "支付宝转账处理中"));
        } catch (AlipayApiException e) {
            log.warn("alipay transfer query failed idemKey={} err={}", idemKey, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    AlipayClient newClient() throws AlipayApiException {
        CertAlipayRequest request = new CertAlipayRequest();
        request.setAppId(resolvedAppId());
        request.setPrivateKey(resolvedPrivateKey());
        request.setServerUrl(alipayProperties.gatewayUrl());
        request.setFormat("json");
        request.setCharset("UTF-8");
        request.setSignType("RSA2");
        request.setCertPath(resolvedCertPath());
        request.setAlipayPublicCertPath(resolvedAlipayPublicCertPath());
        request.setRootCertPath(resolvedRootCertPath());
        return new DefaultAlipayClient(request);
    }

    private PayoutChannel.PayoutResult adjudicate(PayoutChannel.PayoutCommand command,
                                                   AlipayFundTransUniTransferResponse response) {
        String status = response.getStatus();
        String orderNo = response.getOrderId() == null ? command.idemKey() : response.getOrderId();
        if (response.isSuccess() && "SUCCESS".equals(status)) {
            return PayoutChannel.PayoutResult.paid(orderNo, "支付宝转账成功");
        }
        if (response.isSuccess() && ("FAIL".equals(status) || "REFUND".equals(status))) {
            return PayoutChannel.PayoutResult.rejected("支付宝转账终态=" + status
                    + (response.getSubMsg() == null ? "" : "：" + response.getSubMsg()));
        }
        if (response.isSuccess()) {
            throw pending(command, "支付宝转账已受理，等待终态 " + status);
        }
        if (DEFINITE_REJECTIONS.contains(response.getSubCode())) {
            return PayoutChannel.PayoutResult.rejected("支付宝拒绝转账：" + response.getSubCode()
                    + (response.getSubMsg() == null ? "" : "：" + response.getSubMsg()));
        }
        throw pending(command, "支付宝转账结果不确定 " + response.getSubCode());
    }

    private PayoutChannel.PayoutPendingException pending(PayoutChannel.PayoutCommand command,
                                                          String message) {
        log.warn("alipay transfer pending requestId={} idemKey={} reason={}",
                command.requestId(), command.idemKey(), message);
        return new PayoutChannel.PayoutPendingException(message, command.idemKey());
    }
}
