package com.aicabinet.trade.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A-1：证书路径非空不等于可用；只查存在/可读，不读证书内容。 */
class AlipayPropertiesTest {

    @TempDir
    Path tempDir;

    private AlipayProperties withCertPaths(String cert, String alipayCert, String rootCert) {
        return new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                cert, alipayCert, rootCert);
    }

    @Test
    void certificateFilesPresent_whenAllFilesExist() throws Exception {
        Path cert = Files.writeString(tempDir.resolve("app.crt"), "dummy");
        Path alipayCert = Files.writeString(tempDir.resolve("alipay.crt"), "dummy");
        Path rootCert = Files.writeString(tempDir.resolve("root.crt"), "dummy");
        AlipayProperties properties = withCertPaths(
                cert.toString(), alipayCert.toString(), rootCert.toString());

        assertThat(properties.isConfigured()).isTrue();
        assertThat(properties.certificateFilesPresent()).isTrue();
        assertThat(properties.missingCertificateConfigItems()).isEmpty();
    }

    @Test
    void missingCertificateConfigItems_namesOnlyMissingItems() throws Exception {
        Path cert = Files.writeString(tempDir.resolve("app.crt"), "dummy");
        AlipayProperties properties = withCertPaths(cert.toString(),
                tempDir.resolve("nope-alipay.crt").toString(), "  ");

        // isConfigured 只看非空：root 空白时为 false，但缺失清单仍精确到配置项名
        assertThat(properties.certificateFilesPresent()).isFalse();
        assertThat(properties.missingCertificateConfigItems())
                .containsExactly("ALIPAY_ALIPAY_PUBLIC_CERT_PATH", "ALIPAY_ROOT_CERT_PATH");
    }

    @Test
    void missingCertificateConfigItems_illegalPathCountsAsMissing() {
        AlipayProperties properties = withCertPaths("\0illegal", null, null);

        assertThat(properties.missingCertificateConfigItems())
                .containsExactly("ALIPAY_CERT_PATH",
                        "ALIPAY_ALIPAY_PUBLIC_CERT_PATH", "ALIPAY_ROOT_CERT_PATH");
    }
}
