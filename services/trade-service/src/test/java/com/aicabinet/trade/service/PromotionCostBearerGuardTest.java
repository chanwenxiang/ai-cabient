package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.common.constants.PromotionCostBearer;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.LineDeviceMapper;
import com.aicabinet.trade.mapper.PromotionPlacementMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class PromotionCostBearerGuardTest {

    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private LineDeviceMapper lineDeviceMapper;
    @Mock private PromotionPlacementMapper placementRepository;
    private PromotionCostBearerGuard guard;

    @BeforeEach
    void setUp() {
        guard = new PromotionCostBearerGuard(deviceInfoMapper, lineDeviceMapper);
    }

    private DeviceInfo device(String id, String coopMode) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(id);
        d.setCoopMode(coopMode);
        return d;
    }

    @Test
    void normalize_defaultsToMerchantAndRejectsUnknown() {
        assertEquals("MERCHANT", PromotionCostBearer.normalize(null));
        assertEquals("MERCHANT", PromotionCostBearer.normalize(" "));
        assertEquals("PLATFORM", PromotionCostBearer.normalize(" platform "));
        assertThrows(IllegalArgumentException.class, () -> PromotionCostBearer.normalize("SHARED"));
    }

    @Test
    void merchantBearer_neverBlocked_evenOnSelfOperatedOrAll() {
        assertDoesNotThrow(() -> guard.validateActivityScope("MERCHANT", "ALL",
                List.of(), List.of(), List.of()));
        assertDoesNotThrow(() -> guard.validateCouponScope(null, "ALL",
                List.of(), null, List.of()));
        verify(deviceInfoMapper, never()).selectCount(any());
    }

    @Test
    void platformBearer_allScope_rejectedWhenNonSelfExists() {
        when(deviceInfoMapper.selectCount(any())).thenReturn(3L);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> guard.validateActivityScope("PLATFORM", "ALL",
                        List.of(), List.of(), List.of()));
        assertEquals(400, e.getStatusCode().value());
    }

    @Test
    void platformBearer_specificSelfOperated_passes() {
        when(deviceInfoMapper.selectList(any()))
                .thenReturn(List.of(device("DEV-1", "SELF"), device("DEV-2", "SELF")));
        assertDoesNotThrow(() -> guard.validateActivityScope("PLATFORM", "SPECIFIC",
                List.of("DEV-1", "DEV-2"), List.of(), List.of()));
    }

    @Test
    void platformBearer_specificWithFranchise_rejected() {
        when(deviceInfoMapper.selectList(any()))
                .thenReturn(List.of(device("DEV-1", "SELF"), device("DEV-2", "FRANCHISE")));
        assertThrows(ResponseStatusException.class,
                () -> guard.validateCouponScope("PLATFORM", "DEVICE",
                        List.of("DEV-1", "DEV-2"), null, List.of()));
    }

    @Test
    void platformBearer_unknownDevice_rejectedFailClosed() {
        when(deviceInfoMapper.selectList(any())).thenReturn(List.of(device("DEV-1", "SELF")));
        assertThrows(ResponseStatusException.class,
                () -> guard.validateActivityScope("PLATFORM", "SPECIFIC",
                        List.of("DEV-1", "DEV-404"), List.of(), List.of()));
    }

    @Test
    void platformBearer_merchantScopeWithNonSelf_rejected() {
        when(deviceInfoMapper.selectList(any()))
                .thenReturn(List.of(device("DEV-1", "SELF"), device("DEV-2", null)));
        assertThrows(ResponseStatusException.class,
                () -> guard.validateCouponScope("PLATFORM", "MERCHANT",
                        List.of(), "M-1", List.of()));
    }

    @Test
    void platformBearer_couponDeviceEmptyScope_treatedAsAll() {
        when(deviceInfoMapper.selectCount(any())).thenReturn(1L);
        assertThrows(ResponseStatusException.class,
                () -> guard.validateCouponScope("PLATFORM", "DEVICE",
                        List.of(), null, List.of()));
    }

    @Test
    void validator_platformBearer_invokesGuardAndNormalizes() {
        PromotionActivityValidator validator = new PromotionActivityValidator(
                new ObjectMapper(), placementRepository, null);
        PromotionCostBearerGuard mockGuard = org.mockito.Mockito.mock(PromotionCostBearerGuard.class);
        validator.setCostBearerGuard(mockGuard);
        PromotionActivity a = new PromotionActivity();
        a.setActivityType("FULL_REDUCE");
        a.setDeviceScope("SPECIFIC");
        a.setActivityName("测试活动");
        a.setCostBearer("platform");
        a.setStartTime(Instant.now());
        a.setEndTime(Instant.now().plus(1, ChronoUnit.DAYS));
        a.setRuleConfig("{\"deviceIds\":[\"DEV-1\"]}");
        validator.validateForSave(a);
        assertEquals("PLATFORM", a.getCostBearer());
        verify(mockGuard).validateActivityScope("PLATFORM", "SPECIFIC",
                List.of("DEV-1"), List.of(), List.of());
    }

    @Test
    void validator_invalidBearer_rejected400() {
        PromotionActivityValidator validator = new PromotionActivityValidator(
                new ObjectMapper(), placementRepository, null);
        PromotionActivity a = new PromotionActivity();
        a.setActivityType("FULL_REDUCE");
        a.setDeviceScope("ALL");
        a.setCostBearer("SHARED");
        a.setRuleConfig("{}");
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> validator.validateForSave(a));
        assertEquals(400, e.getStatusCode().value());
    }
}
