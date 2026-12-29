package com.aicabinet.trade.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "aicabinet.alipay")
public record AlipayProperties(
        boolean enabled,
        String appId,
        /** 支付宝 PID（seller_id）；配置后回调须匹配 */
        String sellerId,
        String privateKey,
        String gatewayUrl,
        String notifyUrl,
        String returnUrl,
        /** 个人产品码，如 GENERAL_WITHHOLDING / CYCLE_PAY_AUTH_P */
        String agreementProductCode,
        /** 协议签约异步通知；空则回落 notifyUrl */
        String agreementNotifyUrl,
        /** 签约场景码，空则 DEFAULT */
        String agreementSignScene,
        String certPath,
        String alipayPublicCertPath,
        String rootCertPath
) {
    public boolean isConfigured() {
        return enabled && appId != null && !appId.isBlank()
                && privateKey != null && !privateKey.isBlank()
                && gatewayUrl != null && !gatewayUrl.isBlank()
                && certPath != null && !certPath.isBlank()
                && alipayPublicCertPath != null && !alipayPublicCertPath.isBlank()
                && rootCertPath != null && !rootCertPath.isBlank();
    }

    /**
     * A-1：证书路径非空不等于证书可用——路径写错/挂载缺失时 {@link #isConfigured()}
     * 仍为 true，启动期无信号、新用户授权才失败。此处只查文件存在且可读
     * （元数据，不读证书内容），返回缺失的**配置项名**（不回显路径/密钥值），
     * 供启动校验与告警精确指出运维要补哪一项。
     */
    public List<String> missingCertificateConfigItems() {
        List<String> missing = new ArrayList<>();
        if (!isReadableFile(certPath)) {
            missing.add("ALIPAY_CERT_PATH");
        }
        if (!isReadableFile(alipayPublicCertPath)) {
            missing.add("ALIPAY_ALIPAY_PUBLIC_CERT_PATH");
        }
        if (!isReadableFile(rootCertPath)) {
            missing.add("ALIPAY_ROOT_CERT_PATH");
        }
        return List.copyOf(missing);
    }

    public boolean certificateFilesPresent() {
        return missingCertificateConfigItems().isEmpty();
    }

    private static boolean isReadableFile(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        try {
            Path file = Path.of(path.trim());
            return Files.isRegularFile(file) && Files.isReadable(file);
        } catch (RuntimeException e) {
            // 路径非法（InvalidPathException 等）按缺失处理，启动校验 fail-closed
            return false;
        }
    }

    public String resolvedAgreementNotifyUrl() {
        if (agreementNotifyUrl != null && !agreementNotifyUrl.isBlank()) {
            return agreementNotifyUrl.trim();
        }
        return notifyUrl;
    }

    public String resolvedAgreementProductCode() {
        if (agreementProductCode == null || agreementProductCode.isBlank()) {
            return "GENERAL_WITHHOLDING";
        }
        return agreementProductCode.trim();
    }

    public String resolvedAgreementSignScene() {
        if (agreementSignScene == null || agreementSignScene.isBlank()) {
            return "DEFAULT";
        }
        return agreementSignScene.trim();
    }
}
