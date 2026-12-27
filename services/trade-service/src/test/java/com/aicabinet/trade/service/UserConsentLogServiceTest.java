package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserConsentLog;
import com.aicabinet.trade.mapper.UserConsentLogMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserConsentLogServiceTest {

    @Mock private UserConsentLogMapper consentLogMapper;

    private UserConsentLogService service() {
        UserConsentLogService service = new UserConsentLogService(consentLogMapper, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        return service;
    }

    @Test
    void privacyConsent_requiresNewTransaction_refreshStaysReadOnly() throws Exception {
        Transactional consentTx = UserConsentLogService.class
                .getMethod("recordPrivacyConsentInNewTransaction", Long.class)
                .getAnnotation(Transactional.class);
        assertNotNull(consentTx);
        assertEquals(Propagation.REQUIRES_NEW, consentTx.propagation());

        // P1-9（35038238）：refreshSession 拆成「无注解委托 refreshSession(Long)」+
        // 「带 @Transactional(readOnly) 的 refreshSession(Long, Instant)」。事务语义随内层，
        // 断言必须打在内层方法上——否则测到的是一条根本没有事务注解的委托方法。
        Transactional refreshTx = AuthService.class
                .getMethod("refreshSession", Long.class, java.time.Instant.class)
                .getAnnotation(Transactional.class);
        assertNotNull(refreshTx);
        assertTrue(refreshTx.readOnly());
        // 委托层刻意不加 @Transactional：内层已声明，外层再包一层会让 readOnly 语义重复且
        // 掩盖「sst 透传」这条契约。钉住这一点，防后人「顺手补注解」把两层都包起来。
        assertNull(AuthService.class.getMethod("refreshSession", Long.class)
                .getAnnotation(Transactional.class));
    }

    @Test
    void accountDelete_doesNotStartIndependentTransaction() throws Exception {
        Transactional tx = UserConsentLogService.class
                .getMethod("recordAccountDelete", Long.class)
                .getAnnotation(Transactional.class);
        assertNull(tx, "注销外层已持 UserInfo 行锁，不能另起事务与 FK 检查互锁");
    }

    @Test
    void accountDelete_withinTransaction_defersWriteUntilAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service().recordAccountDelete(100L);

            verify(consentLogMapper, never()).insertIgnoreConflict(anyLong(), anyString(), anyString());
            assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size());
            TransactionSynchronization synchronization = TransactionSynchronizationManager.getSynchronizations().get(0);
            synchronization.afterCommit();

            verify(consentLogMapper).insertIgnoreConflict(100L,
                    UserConsentLog.TYPE_ACCOUNT_DELETE, UserConsentLogService.PRIVACY_POLICY_VERSION);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void accountDelete_afterCommitFailure_doesNotThrowOrRollbackDeletion() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            doThrow(new RuntimeException("db down")).when(consentLogMapper)
                    .insertIgnoreConflict(anyLong(), anyString(), anyString());
            service().recordAccountDelete(100L);
            TransactionSynchronization synchronization = TransactionSynchronizationManager.getSynchronizations().get(0);

            assertDoesNotThrow(synchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void accountDelete_withoutTransaction_writesImmediatelyAndSwallowsFailure() {
        assertDoesNotThrow(() -> service().recordAccountDelete(100L));
        verify(consentLogMapper).insertIgnoreConflict(100L,
                UserConsentLog.TYPE_ACCOUNT_DELETE, UserConsentLogService.PRIVACY_POLICY_VERSION);
    }

    @Test
    void accountDelete_withoutTransaction_writeFailureIsNonBlocking() {
        doThrow(new RuntimeException("db down")).when(consentLogMapper)
                .insertIgnoreConflict(anyLong(), anyString(), anyString());

        assertDoesNotThrow(() -> service().recordAccountDelete(100L));
    }

    @Test
    void privacyConsent_insertsIdempotently() {
        service().recordPrivacyConsent(100L);
        verify(consentLogMapper).insertIgnoreConflict(100L,
                UserConsentLog.TYPE_PRIVACY_POLICY, UserConsentLogService.PRIVACY_POLICY_VERSION);
    }

    @Test
    void privacyConsent_nullUser_skipsWrite() {
        service().recordPrivacyConsent(null);
        verify(consentLogMapper, never()).insertIgnoreConflict(anyLong(), anyString(), anyString());
    }

    @Test
    void videoConsent_notRecorded_statusFalseWithCurrentVersion() {
        when(consentLogMapper.findByUserTypeVersion(100L, UserConsentLog.TYPE_VIDEO_RECORDING_WITHDRAW,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION))
                .thenReturn(Optional.empty());
        when(consentLogMapper.findByUserTypeVersion(100L, UserConsentLog.TYPE_VIDEO_RECORDING,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION))
                .thenReturn(Optional.empty());

        var status = service().videoRecordingConsentStatus(100L);

        assertFalse(status.consented());
        assertEquals(UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION, status.version());
        assertNull(status.consentedAt());
        assertFalse(service().hasVideoRecordingConsent(100L));
    }

    @Test
    void videoConsent_record_insertsAndReturnsConsentedAt() {
        UserConsentLog row = new UserConsentLog();
        row.setConsentedAt(Instant.parse("2026-12-24T01:00:00Z"));
        when(consentLogMapper.findByUserTypeVersion(100L, UserConsentLog.TYPE_VIDEO_RECORDING_WITHDRAW,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION))
                .thenReturn(Optional.empty());
        when(consentLogMapper.findByUserTypeVersion(100L, UserConsentLog.TYPE_VIDEO_RECORDING,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION))
                .thenReturn(Optional.of(row));

        var status = service().recordVideoRecordingConsent(100L,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION);

        assertTrue(status.consented());
        assertEquals(Instant.parse("2026-12-24T01:00:00Z"), status.consentedAt());
        verify(consentLogMapper).insertIgnoreConflict(100L,
                UserConsentLog.TYPE_VIDEO_RECORDING,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION);
    }

    @Test
    void videoConsent_staleVersion_rejectedWithoutWrite() {
        assertThrows(IllegalArgumentException.class,
                () -> service().recordVideoRecordingConsent(100L, "2020-01"));
        verify(consentLogMapper, never()).insertIgnoreConflict(anyLong(), anyString(), anyString());
    }

    @Test
    void videoConsent_writeFailure_throwsSoDoorStaysClosed() {
        doThrow(new RuntimeException("db down")).when(consentLogMapper)
                .insertIgnoreConflict(anyLong(), anyString(), anyString());
        assertThrows(RuntimeException.class, () -> service().recordVideoRecordingConsent(100L,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION));
    }

    @Test
    void privacyConsent_writeFailure_doesNotBreakLogin() {
        doThrow(new RuntimeException("db down")).when(consentLogMapper)
                .insertIgnoreConflict(anyLong(), anyString(), anyString());
        assertDoesNotThrow(() -> service().recordPrivacyConsent(100L));
    }
}
