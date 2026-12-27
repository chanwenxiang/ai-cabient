package com.aicabinet.trade.service;

import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.TotpService;
import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsTwoFactorRecoveryCodeMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsTwoFactorConcurrencyTest {

    private static final long OPERATOR_ID = 1900000001L;

    @Mock private UserInfoMapper userInfoRepository;
    @Mock private OpsTwoFactorRecoveryCodeMapper recoveryRepository;
    @Mock private TotpService totpService;
    @Mock private JwtService jwtService;
    @Mock private AuthService authService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private OpsTwoFactorService service;

    @BeforeEach
    void setUp() {
        service = new OpsTwoFactorService(userInfoRepository, recoveryRepository,
                totpService, jwtService, authService, distributedLockService,
                new AuthProperties("ai-cabinet-test-secret-key-32bytes!!", 3600L, false, false, 5, 15, null, AuthProperties.DEFAULT_REFRESH_GRACE_SECONDS, AuthProperties.DEFAULT_MAX_SESSION_SECONDS),
                org.mockito.Mockito.mock(com.aicabinet.trade.service.AdminAuditService.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.auth.LoginThrottleService.class),
                passwordEncoder,
                new com.aicabinet.trade.payout.PayoutFieldCipher(
                        new com.aicabinet.trade.payout.PayoutEncryptionProperties(
                                java.util.Base64.getEncoder().encodeToString(new byte[32]))));
    }

    @Test
    void enroll_whenLockBusy_rejectsWithConflict() {
        UserInfo user = new UserInfo();
        user.setUserId(OPERATOR_ID);
        user.setPhoneNumber("13900000001");
        user.setPasswordHash("HASH");
        when(userInfoRepository.findById(OPERATOR_ID)).thenReturn(java.util.Optional.of(user));
        when(passwordEncoder.matches("pw", "HASH")).thenReturn(true);
        when(distributedLockService.tryLock(
                OpsTwoFactorService.opsTwoFactorLockKey(OPERATOR_ID), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.enroll(OPERATOR_ID, "pw"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void confirm_whenNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                OpsTwoFactorService.opsTwoFactorLockKey(OPERATOR_ID), 60L, 5L))
                .thenReturn(true);
        // §04#13 后 step-up 在锁外先跑：本用例测的是「锁释放」，密码 stub 放行，
        // 让异常发生在 doConfirm 的 findByIdForUpdate 空用户（404）上
        UserInfo user = new UserInfo();
        user.setUserId(OPERATOR_ID);
        user.setPhoneNumber("13900000001");
        user.setPasswordHash("HASH");
        when(userInfoRepository.findById(OPERATOR_ID)).thenReturn(java.util.Optional.of(user));
        when(passwordEncoder.matches(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);

        assertThrows(ResponseStatusException.class, () -> service.confirm(OPERATOR_ID, "123456", "pw"));

        verify(distributedLockService).unlock(OpsTwoFactorService.opsTwoFactorLockKey(OPERATOR_ID));
    }
}
