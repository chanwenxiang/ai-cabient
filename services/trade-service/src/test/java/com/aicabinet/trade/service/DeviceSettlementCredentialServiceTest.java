package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSettlementCredential;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSettlementCredentialMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 设备结算凭据单测（P2 一机一密兼容层）：签发只存盐+哈希不存明文、明文一次性返回、
 * 轮换显式、吊销即刻失效、verify 恒定时间比对口径。
 */
@ExtendWith(MockitoExtension.class)
class DeviceSettlementCredentialServiceTest {

    @Mock
    private DeviceSettlementCredentialMapper repository;

    @Mock
    private DeviceInfoMapper deviceRepository;

    private DeviceSettlementCredentialService service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(deviceRepository.selectById(any()))
                .thenReturn(mock(DeviceInfo.class));
        service = new DeviceSettlementCredentialService(repository, deviceRepository);
    }

    @Test
    void issue_storesSaltedHashOnlyNeverPlaintext() {
        when(repository.findById("123456789012")).thenReturn(Optional.empty());

        DeviceSettlementCredentialService.IssuedCredential issued =
                service.issue("123456789012", 9L, false);

        assertThat(issued.secret()).isNotBlank();
        ArgumentCaptor<DeviceSettlementCredential> captor =
                ArgumentCaptor.forClass(DeviceSettlementCredential.class);
        verify(repository).save(captor.capture());
        DeviceSettlementCredential saved = captor.getValue();
        assertThat(saved.getDeviceId()).isEqualTo("123456789012");
        assertThat(saved.getStatus()).isEqualTo("ACTIVE");
        // 只存盐+哈希：盐非空、哈希=sha256(salt:secret)，且两者都不等于明文
        assertThat(saved.getSecretSalt()).isNotBlank().isNotEqualTo(issued.secret());
        assertThat(saved.getSecretHash())
                .isEqualTo(DeviceSettlementCredentialService.saltedHashHex(
                        saved.getSecretSalt(), issued.secret()))
                .isNotEqualTo(issued.secret());
    }

    @Test
    void verify_acceptsOnlyMatchingActiveSecret() {
        String secret = "settlement-secret";
        String salt = "00112233445566778899aabbccddeeff";
        DeviceSettlementCredential cred = activeCredential("123456789012");
        cred.setSecretSalt(salt);
        cred.setSecretHash(DeviceSettlementCredentialService.saltedHashHex(salt, secret));
        when(repository.findById("123456789012")).thenReturn(Optional.of(cred));

        assertThat(service.verify("123456789012", secret)).isTrue();
        assertThat(service.verify("123456789012", "wrong")).isFalse();
        assertThat(service.verify("123456789012", " ")).isFalse();
        assertThat(service.verify(null, secret)).isFalse();
        assertThat(service.verify("123456789012", null)).isFalse();
    }

    @Test
    void verify_unknownOrRevokedDeviceIsFalse() {
        when(repository.findById("123456789012")).thenReturn(Optional.empty());
        assertThat(service.verify("123456789012", "whatever")).isFalse();

        DeviceSettlementCredential revoked = activeCredential("123456789012");
        revoked.setStatus("REVOKED");
        revoked.setSecretSalt("");
        revoked.setSecretHash("");
        when(repository.findById("123456789012")).thenReturn(Optional.of(revoked));
        assertThat(service.verify("123456789012", "whatever")).isFalse();
    }

    @Test
    void issue_existingLiveSecret_withoutExplicitRotate_is409AndTouchesNothing() {
        when(repository.findById("123456789012"))
                .thenReturn(Optional.of(activeCredential("123456789012")));

        assertThatThrownBy(() -> service.issue("123456789012", 9L, false))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        verify(repository, never()).clearRevocationAndRotate(any(), any(), any(), any(), any());
        verify(repository, never()).save(any());
    }

    @Test
    void reissue_afterRevoke_updatesSaltAndHashAndClearsRevocation() {
        DeviceSettlementCredential revoked = activeCredential("123456789012");
        revoked.setStatus("REVOKED");
        revoked.setSecretSalt("");
        revoked.setSecretHash("");
        revoked.setRevokedAt(Instant.now());
        when(repository.findById("123456789012")).thenReturn(Optional.of(revoked));

        DeviceSettlementCredentialService.IssuedCredential issued =
                service.issue("123456789012", 9L, false);

        // 吊销后复签走显式 UPDATE（新盐+新哈希），绝不 insert 撞主键
        ArgumentCaptor<String> saltCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).clearRevocationAndRotate(eq("123456789012"),
                saltCaptor.capture(), hashCaptor.capture(), eq(9L), any());
        assertThat(hashCaptor.getValue()).isEqualTo(
                DeviceSettlementCredentialService.saltedHashHex(
                        saltCaptor.getValue(), issued.secret()));
        verify(repository, never()).save(any());
    }

    @Test
    void revoke_clearsSaltAndHashAndVerifyFails() {
        String secret = "settlement-secret";
        DeviceSettlementCredential cred = activeCredential("123456789012");
        cred.setSecretSalt("00112233445566778899aabbccddeeff");
        cred.setSecretHash(DeviceSettlementCredentialService.saltedHashHex(
                cred.getSecretSalt(), secret));
        when(repository.findById("123456789012")).thenReturn(Optional.of(cred));

        boolean revoked = service.revoke("123456789012", 9L, "设备退役");

        assertThat(revoked).isTrue();
        assertThat(cred.getStatus()).isEqualTo("REVOKED");
        assertThat(cred.getSecretSalt()).isBlank();
        assertThat(cred.getSecretHash()).isBlank();
        assertThat(service.verify("123456789012", secret)).isFalse();
    }

    @Test
    void issue_rejectsNonTwelveDigitDeviceIdAndUnknownDevice() {
        assertThatThrownBy(() -> service.issue("EDGE-XXXXXXXXXXXX", 9L, false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(ApiMessages.INVALID_REQUEST);

        when(deviceRepository.selectById(any())).thenReturn(null);
        assertThatThrownBy(() -> service.issue("123456789012", 9L, false))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(repository, never()).save(any());
    }

    @Test
    void coverage_listsMissingAndRevokedExcludingRetired() {
        DeviceInfo active = device("111111111111", "DEPLOYED");
        DeviceInfo neverIssued = device("222222222222", "DEPLOYED");
        DeviceInfo revokedDevice = device("333333333333", "DEPLOYED");
        DeviceInfo retired = device("444444444444", "RETIRED");
        when(deviceRepository.findAllOrderByDeviceIdAsc())
                .thenReturn(java.util.List.of(active, neverIssued, revokedDevice, retired));
        DeviceSettlementCredential revoked = activeCredential("333333333333");
        revoked.setStatus("REVOKED");
        revoked.setSecretSalt("");
        revoked.setSecretHash("");
        when(repository.findAll()).thenReturn(java.util.List.of(
                activeCredential("111111111111"), revoked));

        DeviceSettlementCredentialService.CredentialCoverage coverage = service.coverage();

        assertThat(coverage.totalDevices()).isEqualTo(3);
        assertThat(coverage.activeCount()).isEqualTo(1);
        assertThat(coverage.missing()).extracting(
                        DeviceSettlementCredentialService.MissingCredential::deviceId,
                        DeviceSettlementCredentialService.MissingCredential::credentialStatus)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("222222222222", "NONE"),
                        org.assertj.core.groups.Tuple.tuple("333333333333", "REVOKED"));
    }

    private static DeviceInfo device(String deviceId, String lifecycleStatus) {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId(deviceId);
        device.setDeviceName("柜-" + deviceId);
        device.setLifecycleStatus(lifecycleStatus);
        return device;
    }

    private static DeviceSettlementCredential activeCredential(String deviceId) {
        DeviceSettlementCredential cred = new DeviceSettlementCredential();
        cred.setDeviceId(deviceId);
        cred.setSecretSalt("salt");
        cred.setSecretHash("hash");
        cred.setStatus("ACTIVE");
        cred.setIssuedAt(Instant.now());
        return cred;
    }
}
