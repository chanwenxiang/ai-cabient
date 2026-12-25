package com.aicabinet.trade.config;

import com.aicabinet.trade.domain.DeviceMqttCredential;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.DeviceMqttCredentialMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payout.PayoutEncryptionProperties;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V623 存量明文凭据回填：明文行加密、密文行跳过（幂等）、密钥缺失且有明文行时
 * fail-closed 阻断启动。
 */
@ExtendWith(MockitoExtension.class)
class CredentialEncryptionBackfillTest {

    static {
        TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                UserInfo.class);
        TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                DeviceMqttCredential.class);
    }

    @Mock private UserInfoMapper userInfoMapper;
    @Mock private DeviceMqttCredentialMapper mqttCredentialMapper;

    private static PayoutFieldCipher cipherWithKey() {
        return new PayoutFieldCipher(new PayoutEncryptionProperties(
                Base64.getEncoder().encodeToString(new byte[32])));
    }

    @Test
    void isCiphertext_discriminatesBySeparator() {
        assertFalse(CredentialEncryptionBackfill.isCiphertext("JBSWY3DPEHPK3PXP"), "Base32 明文无冒号");
        assertFalse(CredentialEncryptionBackfill.isCiphertext("abcDEF123-_"), "base64url 明文无冒号");
        assertTrue(CredentialEncryptionBackfill.isCiphertext(cipherWithKey().encrypt("JBSWY3DPEHPK3PXP")));
        assertFalse(CredentialEncryptionBackfill.isCiphertext(null));
    }

    @Test
    void backfill_encryptsPlaintextTotpAndMqtt_skipsCiphertext() {
        PayoutFieldCipher cipher = cipherWithKey();
        UserInfo plain = new UserInfo();
        plain.setUserId(1900000001L);
        plain.setTotpSecret("JBSWY3DPEHPK3PXP");
        UserInfo already = new UserInfo();
        already.setUserId(1900000002L);
        already.setTotpSecret(cipher.encrypt("JBSWY3DPEHPK3PXQ"));
        when(userInfoMapper.selectList(any())).thenReturn(List.of(plain, already));
        when(userInfoMapper.update(any(), any())).thenReturn(1);

        DeviceMqttCredential mqtt = new DeviceMqttCredential();
        mqtt.setDeviceId("123456789012");
        mqtt.setMqttSecret("plain-mqtt-secret");
        when(mqttCredentialMapper.selectList(any())).thenReturn(List.of(mqtt));
        when(mqttCredentialMapper.update(any(), any())).thenReturn(1);

        CredentialEncryptionBackfill backfill =
                new CredentialEncryptionBackfill(userInfoMapper, mqttCredentialMapper, cipher);

        assertEquals(1, backfill.backfillTotpSecrets(), "只有明文行被回填");
        assertEquals(1, backfill.backfillMqttSecrets());
        verify(userInfoMapper).update(any(), any());
        verify(mqttCredentialMapper).update(any(), any());
    }

    @Test
    void backfill_plaintextRowsWithoutKey_failsStartup() {
        UserInfo plain = new UserInfo();
        plain.setUserId(1900000001L);
        plain.setTotpSecret("JBSWY3DPEHPK3PXP");
        when(userInfoMapper.selectList(any())).thenReturn(List.of(plain));

        CredentialEncryptionBackfill backfill = new CredentialEncryptionBackfill(
                userInfoMapper, mqttCredentialMapper,
                new PayoutFieldCipher(new PayoutEncryptionProperties(null)));

        assertThrows(IllegalStateException.class, backfill::backfillTotpSecrets);
        verify(userInfoMapper, never()).update(any(), any());
    }

    @Test
    void backfill_noPlaintextRowsWithoutKey_ok() {
        when(userInfoMapper.selectList(any())).thenReturn(List.of());
        when(mqttCredentialMapper.selectList(any())).thenReturn(List.of());

        CredentialEncryptionBackfill backfill = new CredentialEncryptionBackfill(
                userInfoMapper, mqttCredentialMapper,
                new PayoutFieldCipher(new PayoutEncryptionProperties(null)));

        assertEquals(0, backfill.backfillTotpSecrets());
        assertEquals(0, backfill.backfillMqttSecrets());
    }
}
