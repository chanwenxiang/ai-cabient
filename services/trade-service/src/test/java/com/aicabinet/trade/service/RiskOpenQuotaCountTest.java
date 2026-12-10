package com.aicabinet.trade.service;

import com.aicabinet.trade.config.RiskControlProperties;
import com.aicabinet.trade.mapper.RiskEventMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 小时开门配额的**计数口径**判据（2026-12-09 服务器真机事故回归）。
 *
 * <p>事故：柜机 D 门被设备判为占用（{@code openDoubleDoorError}）连续拒开 5 次，5 条会话全为
 * {@code FAILED}；旧口径 {@code countByUserIdAndCreatedAtAfter} 不分状态，把 5 次**失败**算成
 * 5 次**开门** ⇒ 用户第 6 次点开门直接 429「开门过于频繁」，设备故障被伪装成用户刷门。
 *
 * <p>本类钉两件事：
 * <ol>
 *   <li>必须走「只数真实开门」的 {@code countRealOpensByUserIdAndCreatedAtAfter}，
 *       且**不再调用**旧的按行数统计（改回去必红）；</li>
 *   <li>阈值边界不变：&lt; max 放行、&gt;= max 429 并带 TOO_MANY_OPENS 文案。</li>
 * </ol>
 *
 * <p>SQL 层的「FAILED/CANCELLED 真的被排除」由 mapper 的 where 子句保证，这里 mock 掉了 SQL，
 * 只钉调用契约；口径本身另有真库/真机验证记录，改 where 条件时须同步改本注释并补真库用例。
 */
@ExtendWith(MockitoExtension.class)
class RiskOpenQuotaCountTest {

    private static final long USER_ID = 10001L;
    private static final String DEVICE_ID = "EG858564255060";

    @Mock private UserBlacklistMapper blacklistRepository;
    @Mock private RiskEventMapper riskEventRepository;
    @Mock private ShoppingSessionMapper sessionRepository;
    @Mock private DistributedLockService distributedLockService;

    private RiskControlService service;

    @BeforeEach
    void setUp() {
        // 与线上默认一致：max-opens-per-hour = 5
        service = new RiskControlService(new RiskControlProperties(true, 5, 3),
                blacklistRepository, riskEventRepository, sessionRepository,
                new ObjectMapper(), distributedLockService);
    }

    @Test
    void failedOpensDoNotConsumeQuota() {
        // 5 条 FAILED 会话在旧口径下会让计数 = 5（>= 5 ⇒ 429）；新口径返回 0 ⇒ 必须放行。
        when(sessionRepository.countRealOpensByUserIdAndCreatedAtAfter(eq(USER_ID), any(Instant.class)))
                .thenReturn(0L);

        assertDoesNotThrow(() -> service.validateCanOpenDoor(USER_ID, DEVICE_ID));

        verify(sessionRepository).countRealOpensByUserIdAndCreatedAtAfter(eq(USER_ID), any(Instant.class));
        // 负向：绝不能回退到不分状态的旧统计（否则设备故障又会锁死用户）
        verify(sessionRepository, never()).countByUserIdAndCreatedAtAfter(anyLong(), any(Instant.class));
    }

    @Test
    void realOpensBelowThresholdAreAllowed() {
        when(sessionRepository.countRealOpensByUserIdAndCreatedAtAfter(eq(USER_ID), any(Instant.class)))
                .thenReturn(4L);

        assertDoesNotThrow(() -> service.validateCanOpenDoor(USER_ID, DEVICE_ID));
    }

    @Test
    void realOpensAtThresholdAreBlockedWithFrequentMessage() {
        when(sessionRepository.countRealOpensByUserIdAndCreatedAtAfter(eq(USER_ID), any(Instant.class)))
                .thenReturn(5L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.validateCanOpenDoor(USER_ID, DEVICE_ID));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        assertEquals(ApiMessages.TOO_MANY_OPENS, ex.getReason());
    }
}
