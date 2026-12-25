package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.PromotionActivityMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第五轮路A 活动日折扣熔断：达阈自动暂停+卡+审计，未达不动作，阈值 0 关闭。 */
@ExtendWith(MockitoExtension.class)
class PromotionDailyDiscountCircuitServiceTest {

    @Mock private PromotionActivityMapper activityRepository;
    @Mock private CabinetOrderLineMapper orderLineRepository;
    @Mock private SystemConfigService systemConfigService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private AdminAuditService auditService;

    private PromotionDailyDiscountCircuitService service;

    @BeforeEach
    void setUp() {
        service = new PromotionDailyDiscountCircuitService(activityRepository,
                orderLineRepository, systemConfigService, opsExceptionService, auditService);
    }

    private PromotionActivity activity(long id, String type, String status) {
        PromotionActivity a = new PromotionActivity();
        a.setActivityId(id);
        a.setActivityName("活动" + id);
        a.setActivityType(type);
        a.setStatus(status);
        return a;
    }

    @Test
    void discountAtCap_pausesActivityWithCardAndAudit() {
        when(systemConfigService.getInt(
                eq(SystemConfigService.PROMOTION_DAILY_DISCOUNT_CAP_CENTS), anyInt()))
                .thenReturn(500_000);
        PromotionActivity a = activity(1L, "SKU_DISCOUNT", "ACTIVE");
        when(activityRepository.findByStatus("ACTIVE")).thenReturn(List.of(a));
        when(orderLineRepository.sumActivityDiscountCents(eq(1L), any(), any()))
                .thenReturn(500_000L);
        when(activityRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(a));

        PromotionDailyDiscountCircuitService.Result result =
                service.runOnce(Instant.parse("2026-12-24T04:00:00Z"));

        assertEquals(1, result.paused());
        assertEquals("STOPPED", a.getStatus());
        verify(activityRepository).save(a);
        verify(opsExceptionService).reportIndependent(
                eq(PromotionDailyDiscountCircuitService.EXCEPTION_TYPE), eq("HIGH"),
                any(), anyString(), anyString(), anyString());
        verify(auditService).appendLog(eq(0L), eq("PROMOTION_AUTO_PAUSE"),
                eq("PROMOTION"), eq("1"), anyString());
    }

    @Test
    void discountBelowCap_noPause() {
        when(systemConfigService.getInt(
                eq(SystemConfigService.PROMOTION_DAILY_DISCOUNT_CAP_CENTS), anyInt()))
                .thenReturn(500_000);
        PromotionActivity a = activity(1L, "SKU_REDUCE", "ACTIVE");
        when(activityRepository.findByStatus("ACTIVE")).thenReturn(List.of(a));
        when(orderLineRepository.sumActivityDiscountCents(eq(1L), any(), any()))
                .thenReturn(499_999L);

        assertEquals(0, service.runOnce(Instant.now()).paused());
        verify(activityRepository, never()).save(any());
    }

    @Test
    void capZero_circuitDisabled() {
        when(systemConfigService.getInt(
                eq(SystemConfigService.PROMOTION_DAILY_DISCOUNT_CAP_CENTS), anyInt()))
                .thenReturn(0);
        assertEquals(0, service.runOnce(Instant.now()).evaluated());
        verify(activityRepository, never()).findByStatus(anyString());
    }

    @Test
    void nonSkuActivity_notEvaluated() {
        when(systemConfigService.getInt(
                eq(SystemConfigService.PROMOTION_DAILY_DISCOUNT_CAP_CENTS), anyInt()))
                .thenReturn(500_000);
        when(activityRepository.findByStatus("ACTIVE"))
                .thenReturn(List.of(activity(2L, "FULL_REDUCE", "ACTIVE")));
        assertEquals(0, service.runOnce(Instant.now()).evaluated());
    }
}
