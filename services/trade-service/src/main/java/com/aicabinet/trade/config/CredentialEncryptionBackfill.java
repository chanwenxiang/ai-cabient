package com.aicabinet.trade.config;

import com.aicabinet.trade.domain.DeviceMqttCredential;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.DeviceMqttCredentialMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * V623 存量明文凭据加密回填：运营 TOTP secret（user_info.totp_secret）与设备
 * MQTT secret（device_mqtt_credential.mqtt_secret）改存 AES-256-GCM 密文后，
 * 存量明文行在应用启动时用 {@link PayoutFieldCipher}（密钥
 * {@code AICABINET_PAYOUT_ENCRYPTION_KEY}）加密回填。
 *
 * <p>为什么不在 Flyway SQL 里做：密钥只在 env，写进迁移文件等于把密钥提交进 git。
 *
 * <p>幂等：密文格式 {@code base64(iv):base64(ct)} 必含 ':'，而 TOTP Base32 与
 * MQTT base64url 明文均不含 ':'，以此判别明文行；已加密行跳过，每次启动都可安全重跑
 * （也兜住滚动部署期间旧实例写入的明文行，下次启动补加密）。
 *
 * <p>fail-closed：存在明文行但密钥未配置/无效时启动直接失败——宁可起不来，
 * 也不让明文凭据继续留在库里被当作已加固。无明文行时不要求密钥（dev 无 2FA/MQTT
 * 凭据可正常启动；真正 enroll/签发时 cipher 仍会 fail-closed）。
 *
 * <p>更新走 CAS（WHERE 旧值相等）：回填与并发 enroll/轮换/吊销撞车时不覆盖新值，
 * 输掉的行留待下次启动或由新值本身已是密文而自然收敛。日志只打计数，不打凭据值。
 */
@Component
public class CredentialEncryptionBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CredentialEncryptionBackfill.class);

    private final UserInfoMapper userInfoMapper;
    private final DeviceMqttCredentialMapper mqttCredentialMapper;
    private final PayoutFieldCipher cipher;

    public CredentialEncryptionBackfill(UserInfoMapper userInfoMapper,
                                        DeviceMqttCredentialMapper mqttCredentialMapper,
                                        PayoutFieldCipher cipher) {
        this.userInfoMapper = userInfoMapper;
        this.mqttCredentialMapper = mqttCredentialMapper;
        this.cipher = cipher;
    }

    @Override
    public void run(ApplicationArguments args) {
        int totp = backfillTotpSecrets();
        int mqtt = backfillMqttSecrets();
        if (totp > 0 || mqtt > 0) {
            log.info("credential at-rest backfill encrypted plaintext rows: totp={}, mqtt={}", totp, mqtt);
        }
    }

    int backfillTotpSecrets() {
        List<UserInfo> rows = userInfoMapper.selectList(Wrappers.<UserInfo>lambdaQuery()
                .isNotNull(UserInfo::getTotpSecret)
                .ne(UserInfo::getTotpSecret, ""));
        int done = 0;
        for (UserInfo row : rows) {
            String stored = row.getTotpSecret();
            if (isCiphertext(stored)) {
                continue;
            }
            String encrypted = encryptOrFailStartup(stored, "totp_secret");
            done += userInfoMapper.update(null, Wrappers.<UserInfo>lambdaUpdate()
                    .set(UserInfo::getTotpSecret, encrypted)
                    .eq(UserInfo::getUserId, row.getUserId())
                    .eq(UserInfo::getTotpSecret, stored));
        }
        return done;
    }

    int backfillMqttSecrets() {
        List<DeviceMqttCredential> rows = mqttCredentialMapper.selectList(
                Wrappers.<DeviceMqttCredential>lambdaQuery()
                        .isNotNull(DeviceMqttCredential::getMqttSecret)
                        .ne(DeviceMqttCredential::getMqttSecret, ""));
        int done = 0;
        for (DeviceMqttCredential row : rows) {
            String stored = row.getMqttSecret();
            if (isCiphertext(stored)) {
                continue;
            }
            String encrypted = encryptOrFailStartup(stored, "mqtt_secret");
            done += mqttCredentialMapper.update(null, Wrappers.<DeviceMqttCredential>lambdaUpdate()
                    .set(DeviceMqttCredential::getMqttSecret, encrypted)
                    .eq(DeviceMqttCredential::getDeviceId, row.getDeviceId())
                    .eq(DeviceMqttCredential::getMqttSecret, stored));
        }
        return done;
    }

    private String encryptOrFailStartup(String plaintext, String column) {
        if (!cipher.isReady()) {
            throw new IllegalStateException(
                    "存在明文 " + column + " 存量行但 AICABINET_PAYOUT_ENCRYPTION_KEY 未配置/无效，"
                            + "拒绝带明文凭据启动；请先配置密钥（Base64 的 32 字节）再部署");
        }
        return cipher.encrypt(plaintext);
    }

    /** 密文判据：PayoutFieldCipher 格式 base64(iv):base64(ct) 必含 ':'；明文（Base32/base64url）不含。 */
    static boolean isCiphertext(String stored) {
        return stored != null && stored.contains(":");
    }
}
