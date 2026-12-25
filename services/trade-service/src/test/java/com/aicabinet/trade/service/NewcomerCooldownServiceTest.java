package com.aicabinet.trade.service;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.domain.AccountDeletionRecord;
import com.aicabinet.trade.mapper.AccountDeletionRecordMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第二轮审查 #13：注销哈希留痕与 180 天新人冷却判定。 */
@ExtendWith(MockitoExtension.class)
class NewcomerCooldownServiceTest {

    @Mock private AccountDeletionRecordMapper deletionRecordRepository;
    @Mock private SystemConfigService systemConfigService;
    @Mock private UserInfoMapper userInfoRepository;

    private NewcomerCooldownService service;

    @BeforeEach
    void setUp() {
        AuthProperties authProperties = new AuthProperties(
                "test-pepper-secret-0123456789abcdef", 1800, true, false, 5, 10, null,
                AuthProperties.DEFAULT_REFRESH_GRACE_SECONDS,
                AuthProperties.DEFAULT_MAX_SESSION_SECONDS);
        service = new NewcomerCooldownService(deletionRecordRepository, systemConfigService,
                userInfoRepository, authProperties);
    }

    @Test
    void recordDeletion_storesHashesNotPlaintext() {
        Instant at = Instant.now();
        service.recordDeletion(7L, "13800001111", "openid-abc", at);

        ArgumentCaptor<AccountDeletionRecord> captor = ArgumentCaptor.forClass(AccountDeletionRecord.class);
        verify(deletionRecordRepository, times(2)).insert(captor.capture());
        List<AccountDeletionRecord> rows = captor.getAllValues();
        assertEquals("PHONE", rows.get(0).getIdentityType());
        assertEquals(64, rows.get(0).getIdentityHash().length());
        assertNotEquals("13800001111", rows.get(0).getIdentityHash());
        // 橙项B-4：新写入必须是 HMAC(pepper)，不得等于可离线反查的无盐 SHA-256
        assertNotEquals(NewcomerCooldownService.legacyHashPhone("13800001111"),
                rows.get(0).getIdentityHash());
        assertEquals(service.hashPhone("13800001111"), rows.get(0).getIdentityHash());
        assertEquals("WX_OPENID", rows.get(1).getIdentityType());
        assertEquals(at, rows.get(0).getDeletedAt());
    }

    @Test
    void recordDeletion_skipsBlankIdentifiers() {
        service.recordDeletion(7L, null, "  ", Instant.now());
        verify(deletionRecordRepository, times(0)).insert(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void phoneHash_normalizesCountryCodeAndFormatting() {
        assertEquals(service.hashPhone("13800001111"),
                service.hashPhone("+86 138-0000-1111"));
    }

    @Test
    void isPhoneInCooldown_within180Days_true_afterExpiry_false() {
        when(systemConfigService.getInt(NewcomerCooldownService.KEY_COOLDOWN_DAYS, 180)).thenReturn(180);
        String hash = service.hashPhone("13800001111");
        when(deletionRecordRepository.findLatestDeletedAt(eq("PHONE"), eq(hash)))
                .thenReturn(Instant.now().minus(Duration.ofDays(179)))
                .thenReturn(Instant.now().minus(Duration.ofDays(181)));

        assertTrue(service.isPhoneInCooldown("13800001111"));
        assertFalse(service.isPhoneInCooldown("13800001111"));
    }

    @Test
    void isPhoneInCooldown_noRecord_false() {
        when(deletionRecordRepository.findLatestDeletedAt(eq("PHONE"), anyString())).thenReturn(null);
        assertFalse(service.isPhoneInCooldown("13900002222"));
    }

    @Test
    void isPhoneInCooldown_legacyUnsaltedRowStillHits() {
        // 橙项B-4 双读：修复前落库的无盐 SHA-256 行在冷却期内仍须命中
        when(systemConfigService.getInt(NewcomerCooldownService.KEY_COOLDOWN_DAYS, 180)).thenReturn(180);
        // 橙项B-4 双读先查 HMAC 新哈希、再查无盐旧哈希
        lenient().when(deletionRecordRepository.findLatestDeletedAt(eq("PHONE"), anyString()))
                .thenReturn(null);
        when(deletionRecordRepository.findLatestDeletedAt(eq("PHONE"),
                eq(NewcomerCooldownService.legacyHashPhone("13800001111"))))
                .thenReturn(Instant.now().minus(Duration.ofDays(10)));
        assertTrue(service.isPhoneInCooldown("13800001111"));
    }

    @Test
    void cooldownDays_invalidConfig_fallsBackTo180() {
        when(systemConfigService.getInt(NewcomerCooldownService.KEY_COOLDOWN_DAYS, 180)).thenReturn(0);
        assertEquals(180, service.cooldownDays());
    }
}
