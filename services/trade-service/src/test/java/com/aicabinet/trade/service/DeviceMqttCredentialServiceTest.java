package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceMqttCredential;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceMqttCredentialMapper;
import com.aicabinet.trade.payout.PayoutEncryptionProperties;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V623：MQTT secret 明文不落库（存密文），bootstrap 读取时解密。 */
@ExtendWith(MockitoExtension.class)
class DeviceMqttCredentialServiceTest {

    private static final String DEVICE_ID = "123456789012";

    @Mock private DeviceMqttCredentialMapper repository;
    @Mock private DeviceInfoMapper deviceRepository;

    private final PayoutFieldCipher cipher = new PayoutFieldCipher(
            new PayoutEncryptionProperties(Base64.getEncoder().encodeToString(new byte[32])));

    private DeviceMqttCredentialService service;

    @BeforeEach
    void setUp() {
        service = new DeviceMqttCredentialService(repository, deviceRepository, cipher);
    }

    @Test
    void issue_storesCiphertextNotPlaintext() {
        when(deviceRepository.selectById(DEVICE_ID)).thenReturn(new DeviceInfo());
        when(repository.findById(DEVICE_ID)).thenReturn(Optional.empty());

        DeviceMqttCredentialService.IssuedCredential issued = service.issue(DEVICE_ID, 1L);

        ArgumentCaptor<DeviceMqttCredential> captor = ArgumentCaptor.forClass(DeviceMqttCredential.class);
        verify(repository).save(captor.capture());
        String stored = captor.getValue().getMqttSecret();
        assertFalse(issued.secret().equals(stored), "mqtt_secret 不得明文落库");
        assertEquals(issued.secret(), cipher.decrypt(stored), "密文须能解回签发明文");
    }

    @Test
    void listActiveForBootstrap_decryptsStoredCiphertext() {
        DeviceMqttCredential row = new DeviceMqttCredential();
        row.setDeviceId(DEVICE_ID);
        row.setMqttSecret(cipher.encrypt("plain-secret"));
        when(repository.findByStatusOrderByDeviceId("ACTIVE")).thenReturn(List.of(row));

        List<DeviceMqttCredential> rows = service.listActiveForBootstrap();

        assertEquals("plain-secret", rows.get(0).getMqttSecret());
    }

    @Test
    void issue_withoutKey_failsClosed() {
        DeviceMqttCredentialService noKey = new DeviceMqttCredentialService(
                repository, deviceRepository,
                new PayoutFieldCipher(new PayoutEncryptionProperties(null)));
        when(deviceRepository.selectById(DEVICE_ID)).thenReturn(new DeviceInfo());
        when(repository.findById(DEVICE_ID)).thenReturn(Optional.empty());

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> noKey.issue(DEVICE_ID, 1L));
        verify(repository, org.mockito.Mockito.never()).save(any());
    }
}
