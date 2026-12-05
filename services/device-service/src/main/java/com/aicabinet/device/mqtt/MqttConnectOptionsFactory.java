package com.aicabinet.device.mqtt;

import com.aicabinet.device.config.MqttProperties;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

@Component
public class MqttConnectOptionsFactory {

    private static final Logger log = LoggerFactory.getLogger(MqttConnectOptionsFactory.class);

    private final MqttProperties properties;

    public MqttConnectOptionsFactory(MqttProperties properties) {
        this.properties = properties;
    }

    /** 订阅端 options：{@code cleanSession=false}。 */
    public MqttConnectOptions create() {
        return build(false);
    }

    /**
     * 发布端 options：{@code cleanSession=true}。
     *
     * <p>报告 §04#19（P2）：发布端 clientId 每次启动都带随机后缀，若沿用订阅端的
     * {@code cleanSession=false}，broker 会为每个新 clientId 保留一份持久会话（订阅关系、
     * 未读消息、会话状态），重启 N 次就堆积 N 个<b>永不有人连回</b>的孤儿会话。
     * 发布端没有「断线后补投」的需求（连接由 {@code ensureConnected} 现连现发），
     * 也不需要持久订阅，因此 cleanSession=true：会话随断连丢弃，不占 broker 资源。</p>
     */
    public MqttConnectOptions createPublisher() {
        return build(true);
    }

    private MqttConnectOptions build(boolean cleanSession) {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setAutomaticReconnect(true);
        options.setCleanSession(cleanSession);
        // C11（订阅端）：cleanSession=false 保证处理失败未 ACK 的 QoS1 消息在重连后由 broker 重投；
        // 手动 ACK 开关在 MqttEventListener.connect() 里对 client 实例调用 setManualAcks(true)。
        options.setConnectionTimeout(10);
        options.setKeepAliveInterval(30);
        if (properties.hasCredentials()) {
            options.setUserName(properties.username());
            options.setPassword(properties.password().toCharArray());
        }
        if (properties.isSsl()) {
            try {
                options.setSocketFactory(createSslSocketFactory());
            } catch (GeneralSecurityException | IOException e) {
                throw new IllegalStateException("failed to configure MQTT SSL", e);
            }
        }
        return options;
    }

    private SSLSocketFactory createSslSocketFactory() throws GeneralSecurityException, IOException {
        if (properties.trustStorePath() != null && !properties.trustStorePath().isBlank()) {
            KeyStore trustStore = KeyStore.getInstance("JKS");
            char[] password = properties.trustStorePassword() != null
                    ? properties.trustStorePassword().toCharArray()
                    : new char[0];
            try (FileInputStream in = new FileInputStream(properties.trustStorePath())) {
                trustStore.load(in, password);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trustStore);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), null);
            log.info("MQTT SSL using trust store {}", properties.trustStorePath());
            return ctx.getSocketFactory();
        }
        return SSLContext.getDefault().getSocketFactory();
    }
}
