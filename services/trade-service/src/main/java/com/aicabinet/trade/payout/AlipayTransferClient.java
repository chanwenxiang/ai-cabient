package com.aicabinet.trade.payout;

import com.aicabinet.common.http.OutboundHttp;
import com.aicabinet.trade.config.AlipayPayoutProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.util.YuanFen;
import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.CertAlipayRequest;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayFundTransCommonQueryModel;
import com.alipay.api.domain.AlipayFundTransUniTransferModel;
import com.alipay.api.domain.Participant;
import com.alipay.api.domain.TransferSceneReportInfo;
import com.alipay.api.request.AlipayFundTransCommonQueryRequest;
import com.alipay.api.request.AlipayFundTransUniTransferRequest;
import com.alipay.api.response.AlipayFundTransCommonQueryResponse;
import com.alipay.api.response.AlipayFundTransUniTransferResponse;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class AlipayTransferClient {

    private static final Logger log = LoggerFactory.getLogger(AlipayTransferClient.class);
    /** 支付宝转账场景：商户货款结算（商户提现）。 */
    static final String SCENE_MERCHANT_SETTLEMENT = "业务结算";
    /** 支付宝转账场景：线长佣金报酬（线长提现）。 */
    static final String SCENE_LINE_COMMISSION = "佣金报酬";
    private static final Pattern ALIPAY_USER_ID_RE = Pattern.compile("^2088[0-9]{12}$");
    private static final Pattern ALIPAY_OPEN_ID_RE = Pattern.compile("^(?=.*[A-Za-z_-])[A-Za-z0-9_-]{16,128}$");
    private static final Set<String> DEFINITE_REJECTIONS = Set.of(
            "PAYEE_NOT_EXIST",
            "PAYEE_ACCOUNT_STATUS_ERROR",
            "PERMIT_NON_BANK_LIMIT_PAYEE",
            "BALANCE_IS_NOT_ENOUGH",
            "EXCEED_LIMIT",
            "EXCEED_LIMIT_PERSONAL_SM_AMOUNT",
            "EXCEED_LIMIT_DM_MAX_AMOUNT",
            "PARAM_ERROR",
            "INVALID_PARAMETER",
            "TRANSFER_SCENE_NAME_BLANK",
            "TRANSFER_SCENE_NAME_ILLEGAL");

    /**
     * WA-065：配置指纹——resolved 五件套 + 网关全部参与构键，任一 env 变化
     * （进程重启才会发生）都会得到新键，缓存无需失效逻辑。
     */
    private record ClientFingerprint(String appId, String privateKey, String certPath,
                                     String alipayPublicCertPath, String rootCertPath, String gatewayUrl) {}

    private final AlipayProperties alipayProperties;
    private final AlipayPayoutProperties payoutProperties;
    private final java.util.concurrent.ConcurrentHashMap<ClientFingerprint, AlipayClient> clientCache =
            new java.util.concurrent.ConcurrentHashMap<>();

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
        String accountNo = command.accountNo() == null ? "" : command.accountNo().trim();
        String identityType;
        if (ALIPAY_USER_ID_RE.matcher(accountNo).matches()) {
            identityType = "ALIPAY_USER_ID";
        } else if (ALIPAY_OPEN_ID_RE.matcher(accountNo).matches()) {
            identityType = "ALIPAY_OPEN_ID";
        } else {
            return PayoutChannel.PayoutResult.rejected(
                    "支付宝收款账号须为 2088 开头的 16 位用户 ID（UID）或支付宝 OpenID");
        }
        try {
            AlipayFundTransUniTransferModel model = new AlipayFundTransUniTransferModel();
            model.setOutBizNo(command.idemKey());
            model.setOrderTitle(orderTitleFor(command.transferSceneName()));
            model.setRemark(command.remark());
            model.setBizScene("DIRECT_TRANSFER");
            model.setProductCode("TRANS_ACCOUNT_NO_PWD");
            model.setTransferSceneName(command.transferSceneName());
            model.setTransferSceneReportInfos(transferSceneReportInfos(command.transferSceneName()));
            model.setBusinessParams("{\"payer_show_name_use_alias\":\"true\"}");
            model.setTransAmount(YuanFen.toYuan(command.netCents()).toPlainString());
            Participant payee = new Participant();
            payee.setIdentity(accountNo);
            payee.setIdentityType(identityType);
            if ("ALIPAY_USER_ID".equals(identityType)) {
                payee.setName(command.accountName());
            }
            model.setPayeeInfo(payee);

            AlipayFundTransUniTransferRequest request = new AlipayFundTransUniTransferRequest();
            request.setBizModel(model);
            if (payoutProperties.notifyUrl() != null && !payoutProperties.notifyUrl().isBlank()) {
                request.setNotifyUrl(payoutProperties.notifyUrl());
            }
            AlipayFundTransUniTransferResponse response = cachedClient().certificateExecute(request);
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
            model.setProductCode("TRANS_ACCOUNT_NO_PWD");
            model.setBizScene("DIRECT_TRANSFER");
            AlipayFundTransCommonQueryRequest request = new AlipayFundTransCommonQueryRequest();
            request.setBizModel(model);
            AlipayFundTransCommonQueryResponse response = cachedClient().certificateExecute(request);
            if (!response.isSuccess()) {
                log.warn("alipay transfer query rejected idemKey={} subCode={}", idemKey, response.getSubCode());
                return Optional.empty();
            }
            String status = response.getStatus();
            String orderNo = response.getOrderId() == null ? idemKey : response.getOrderId();
            Long amountCents = parseTransAmountCents(response.getBody());
            if ("SUCCESS".equals(status)) {
                return Optional.of(new PayoutChannel.BillState(status, true, false, orderNo,
                        "支付宝确认到账", amountCents, null));
            }
            if ("FAIL".equals(status) || "REFUND".equals(status)) {
                return Optional.of(new PayoutChannel.BillState(status, false, true, orderNo,
                        response.getErrorCode() == null ? status : response.getErrorCode(),
                        amountCents, null));
            }
            return Optional.of(new PayoutChannel.BillState(status, false, false, orderNo,
                    "支付宝转账处理中", amountCents, null));
        } catch (AlipayApiException e) {
            log.warn("alipay transfer query failed idemKey={} err={}", idemKey, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** 查单应答 trans_amount（元字符串）→整数分；缺失/不可解析返回 null 由上层按渠道口径处置。 */
    private static Long parseTransAmountCents(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        java.util.regex.Matcher m = Pattern.compile(
                "\"trans_amount\"\\s*:\\s*\"?([0-9]+(?:\\.[0-9]{1,2})?)\"?").matcher(body);
        if (!m.find()) {
            return null;
        }
        try {
            return YuanFen.toCents(new BigDecimal(m.group(1)));
        } catch (RuntimeException e) {
            return null;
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
        // A6：SDK 默认 3s/15s 不在本仓超时单源内，显式对齐 OutboundHttp 公网档（3s/10s），
        // 避免 SDK 升级静默改变超时；CertAlipayRequest 无超时字段，须在 client 构造后设置。
        DefaultAlipayClient client = new DefaultAlipayClient(request);
        client.setConnectTimeout(OutboundHttp.CONNECT_PUBLIC_MS);
        client.setReadTimeout(OutboundHttp.READ_PUBLIC_MS);
        return client;
    }

    /**
     * WA-065：按配置指纹取缓存 client；未命中才构建（构建重读三份证书文件，
     * 每请求一次的代价在打款/查单同步链路上不可接受）。get + putIfAbsent 而非
     * computeIfAbsent：构建抛受检 {@link AlipayApiException}，须保持 transfer()
     * 现有的「构链失败 = pending」语义；极端并发下多建一个瞬时实例被丢弃，无害。
     * 证书轮换 = 改 env + 重启进程（env 驱动），进程内指纹不变即无失效问题。
     */
    AlipayClient cachedClient() throws AlipayApiException {
        ClientFingerprint key = new ClientFingerprint(resolvedAppId(), resolvedPrivateKey(),
                resolvedCertPath(), resolvedAlipayPublicCertPath(), resolvedRootCertPath(),
                alipayProperties.gatewayUrl());
        AlipayClient cached = clientCache.get(key);
        if (cached != null) {
            return cached;
        }
        AlipayClient built = newClient();
        AlipayClient winner = clientCache.putIfAbsent(key, built);
        return winner != null ? winner : built;
    }

    /**
     * 支付宝转账账单标题（收款方账单与商户账都会显示）。
     *
     * <p>🔴 不能对线长出款沿用「商户提现」（2026-12-01 前为硬编码）：线长提现的收款方是线长
     * 个人，账单标题写成商户业务会让收款人误以为是商户误付款而拒收/申诉。未识别场景走中性
     * 标题，不冒充任何一方业务。
     */
    static String orderTitleFor(String transferSceneName) {
        if (SCENE_LINE_COMMISSION.equals(transferSceneName)) {
            return "线长佣金提现";
        }
        if (SCENE_MERCHANT_SETTLEMENT.equals(transferSceneName)) {
            return "商户提现";
        }
        return "提现";
    }

    private List<TransferSceneReportInfo> transferSceneReportInfos(String sceneName) {
        if (SCENE_MERCHANT_SETTLEMENT.equals(sceneName)) {
            return List.of(sceneReportInfo("结算款项名称", "商户货款结算"));
        }
        if (SCENE_LINE_COMMISSION.equals(sceneName)) {
            return List.of(sceneReportInfo("佣金报酬说明", "线长佣金分成"));
        }
        return List.of();
    }

    private TransferSceneReportInfo sceneReportInfo(String infoType, String infoContent) {
        TransferSceneReportInfo info = new TransferSceneReportInfo();
        info.setInfoType(infoType);
        info.setInfoContent(infoContent);
        return info;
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
