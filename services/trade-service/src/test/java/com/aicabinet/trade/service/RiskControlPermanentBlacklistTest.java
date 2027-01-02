package com.aicabinet.trade.service;

import com.aicabinet.trade.config.RiskControlProperties;
import com.aicabinet.trade.domain.UserBlacklist;
import com.aicabinet.trade.mapper.RiskEventMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 复审⑥：永久拉黑不缩短回归钉。
 *
 * <p>expiresAt = null 语义为永久拉黑：已有永久拉黑的用户再传 1-30/365 天的拉黑请求，
 * 必须保持 null（永久），绝不把永久封禁缩短成有限期；已有有限期到期时取 max 不缩短；
 * 已有到期时新传 null 也不得抹掉（抹成 null 反而是延长？null=永久 ⇒ 按审查口径
 * 「不缩短」允许延长到永久）。关单附带拉黑走同一 addBlacklist，同理覆盖。
 */
class RiskControlPermanentBlacklistTest {

    private UserBlacklistMapper blacklistMapper;
    private com.aicabinet.trade.service.DistributedLockService lockService;
    private RiskControlService service;

    @BeforeEach
    void setUp() {
        blacklistMapper = mock(UserBlacklistMapper.class);
        com.aicabinet.trade.mapper.RiskEventMapper riskEventMapper = mock(RiskEventMapper.class);
        lockService = mock(com.aicabinet.trade.service.DistributedLockService.class);
        lenient().when(lockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        lenient().doNothing().when(lockService).unlock(anyString());
        service = new RiskControlService(
                new RiskControlProperties(true, 5, 3),
                blacklistMapper,
                riskEventMapper,
                null,
                new ObjectMapper(),
                lockService);
    }

    private UserBlacklist existingBlacklist(Long userId, Instant expiresAt) {
        UserBlacklist bl = new UserBlacklist();
        bl.setUserId(userId);
        bl.setReason("既有封禁");
        bl.setSource("MANUAL");
        bl.setExpiresAt(expiresAt);
        return bl;
    }

    @Test
    @DisplayName("永久拉黑（expiresAt=null）后新传 30 天 ⇒ 保持 null 永久，不缩短")
    void permanentBlacklist_notShortenedByShortTermRequest() {
        when(blacklistMapper.findByIdForUpdate(9L)).thenReturn(Optional.of(existingBlacklist(9L, null)));

        service.addBlacklist(1L, 9L, "再次拉黑 30 天", Instant.now().plus(30, ChronoUnit.DAYS));

        ArgumentCaptor<UserBlacklist> cap = ArgumentCaptor.forClass(UserBlacklist.class);
        verify(blacklistMapper).save(cap.capture());
        assertNull(cap.getValue().getExpiresAt(), "永久拉黑必须保持 null，不得被 1-30 天请求缩短");
    }

    @Test
    @DisplayName("永久拉黑后新传 365 天 ⇒ 仍保持 null（永久不缩短，任何有限期都不覆盖）")
    void permanentBlacklist_notShortenedEvenByMaxTerm() {
        when(blacklistMapper.findByIdForUpdate(9L)).thenReturn(Optional.of(existingBlacklist(9L, null)));

        service.addBlacklist(1L, 9L, "再次拉黑 365 天", Instant.now().plus(365, ChronoUnit.DAYS));

        ArgumentCaptor<UserBlacklist> cap = ArgumentCaptor.forClass(UserBlacklist.class);
        verify(blacklistMapper).save(cap.capture());
        assertNull(cap.getValue().getExpiresAt());
    }

    @Test
    @DisplayName("有限期 365 天后新传 7 天 ⇒ 取 max 保持 365 天不缩短")
    void finiteBlacklist_takesMaxNotShorter() {
        Instant longTerm = Instant.now().plus(365, ChronoUnit.DAYS);
        when(blacklistMapper.findByIdForUpdate(9L)).thenReturn(Optional.of(existingBlacklist(9L, longTerm)));

        service.addBlacklist(1L, 9L, "缩短尝试 7 天", Instant.now().plus(7, ChronoUnit.DAYS));

        ArgumentCaptor<UserBlacklist> cap = ArgumentCaptor.forClass(UserBlacklist.class);
        verify(blacklistMapper).save(cap.capture());
        assertEquals(longTerm, cap.getValue().getExpiresAt(), "有限期到期日取 max，不得缩短");
    }
}
