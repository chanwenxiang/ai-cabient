package com.aicabinet.trade.sms;

import com.aicabinet.trade.service.OpsExceptionService;
import com.aicabinet.trade.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第五轮路A 短信配额：全局/IP 超限拒绝并回退预留、80% 预警卡、失败释放。 */
@ExtendWith(MockitoExtension.class)
class SmsQuotaServiceTest {

    @Mock private RedissonClient redisson;
    @Mock private SystemConfigService systemConfigService;
    @Mock private OpsExceptionService opsExceptionService;

    private final Map<String, AtomicLong> counters = new HashMap<>();
    private SmsQuotaService service;

    @BeforeEach
    void setUp() {
        service = new SmsQuotaService(redisson, systemConfigService, opsExceptionService);
        lenient().when(redisson.getAtomicLong(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            AtomicLong value = counters.computeIfAbsent(key, k -> new AtomicLong());
            RAtomicLong counter = org.mockito.Mockito.mock(RAtomicLong.class);
            lenient().when(counter.incrementAndGet()).thenAnswer(i -> value.incrementAndGet());
            lenient().when(counter.decrementAndGet()).thenAnswer(i -> value.decrementAndGet());
            lenient().when(counter.remainTimeToLive()).thenReturn(3600_000L);
            return counter;
        });
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.SMS_GLOBAL_DAILY_LIMIT), anyInt()))
                .thenReturn(10);
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.SMS_IP_HOURLY_LIMIT), anyInt()))
                .thenReturn(3);
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.SMS_IP_DAILY_LIMIT), anyInt()))
                .thenReturn(5);
        lenient().when(systemConfigService.getInt(eq(SystemConfigService.SMS_QUOTA_WARN_PERCENT), anyInt()))
                .thenReturn(80);
    }

    @Test
    void globalLimitExceeded_rejects429AndRollsBack() {
        for (int i = 0; i < 10; i++) {
            service.reserve(null);
        }
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.reserve(null));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, e.getStatusCode());
        // 超限那次预留已回退，全局计数仍为 10
        long global = counters.entrySet().stream()
                .filter(en -> en.getKey().contains(":global:"))
                .mapToLong(en -> en.getValue().get()).sum();
        assertEquals(10, global);
        verify(opsExceptionService).reportIndependent(
                eq(SmsQuotaService.EXCEPTION_QUOTA_EXCEEDED), eq("HIGH"),
                any(), anyString(), anyString(), anyString());
    }

    @Test
    void warnAtEightyPercent_reportsCardOnce() {
        SmsQuotaService.Reservation eighth = null;
        for (int i = 0; i < 8; i++) {
            eighth = service.reserve(null);
        }
        service.onSendSucceeded(eighth);
        verify(opsExceptionService).reportIndependent(
                eq(SmsQuotaService.EXCEPTION_QUOTA_WARN), eq("MEDIUM"),
                any(), anyString(), anyString(), anyString());
    }

    @Test
    void ipHourlyLimitExceeded_rejectsAndRollsBackGlobal() {
        service.reserve("1.2.3.4");
        service.reserve("1.2.3.4");
        service.reserve("1.2.3.4");
        assertThrows(ResponseStatusException.class, () -> service.reserve("1.2.3.4"));
        long global = counters.entrySet().stream()
                .filter(en -> en.getKey().contains(":global:"))
                .mapToLong(en -> en.getValue().get()).sum();
        assertEquals(3, global, "IP 超限那次的全局预留应回退");
    }

    @Test
    void release_decrementsCounters() {
        SmsQuotaService.Reservation r = service.reserve("1.2.3.4");
        service.release(r);
        long total = counters.values().stream().mapToLong(AtomicLong::get).sum();
        assertEquals(0, total);
        verify(opsExceptionService, never()).reportIndependent(any(), any(), any(), any(), any(), any());
    }

    @Test
    void allLimitsDisabled_noReservation() {
        when(systemConfigService.getInt(anyString(), anyInt())).thenReturn(0);
        SmsQuotaService.Reservation r = service.reserve("1.2.3.4");
        assertEquals(0, r.counterKeys().size());
    }
}
