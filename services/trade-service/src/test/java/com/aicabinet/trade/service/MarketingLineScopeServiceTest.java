package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.LineDevice;
import com.aicabinet.trade.domain.LineManager;
import com.aicabinet.trade.mapper.LineDeviceMapper;
import com.aicabinet.trade.mapper.LineManagerMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MarketingLineScopeServiceTest {

    @Mock private LineManagerMapper managerMapper;
    @Mock private LineDeviceMapper deviceMapper;
    private MarketingLineScopeService service;

    @BeforeEach
    void setUp() {
        service = new MarketingLineScopeService(managerMapper, deviceMapper);
    }

    private LineManager manager(long id, String status) {
        LineManager m = new LineManager();
        m.setManagerId(id);
        m.setManagerName("线长" + id);
        m.setStatus(status);
        return m;
    }

    private LineDevice binding(long managerId, String deviceId, String status) {
        LineDevice d = new LineDevice();
        d.setManagerId(managerId);
        d.setDeviceId(deviceId);
        d.setStatus(status);
        return d;
    }

    @Test
    void allows_intersectsConfiguredAndCurrentManagers() {
        assertTrue(MarketingLineScopeService.allows(List.of(1L, 2L), Set.of(2L, 3L)));
        assertFalse(MarketingLineScopeService.allows(List.of(1L), Set.of(2L)));
        assertFalse(MarketingLineScopeService.allows(List.of(), Set.of(1L)));
        assertFalse(MarketingLineScopeService.allows(List.of(1L), Set.of()));
        assertFalse(MarketingLineScopeService.allows(null, Set.of(1L)));
    }

    @Test
    void findActiveManagerIds_requiresActiveBindingAndActiveManager() {
        when(deviceMapper.findAllByDeviceIdAndStatus("D-1", "ACTIVE"))
                .thenReturn(List.of(binding(11L, "D-1", "ACTIVE"), binding(12L, "D-1", "ACTIVE")));
        when(managerMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(manager(11L, "ACTIVE"), manager(12L, "DISABLED")));

        assertEquals(Set.of(11L), service.findActiveManagerIds("D-1"));
    }

    @Test
    void findActiveManagerIds_withoutDeviceOrBinding_failsClosed() {
        assertTrue(service.findActiveManagerIds(" ").isEmpty());
        when(deviceMapper.findAllByDeviceIdAndStatus("D-EMPTY", "ACTIVE")).thenReturn(List.of());
        assertTrue(service.findActiveManagerIds("D-EMPTY").isEmpty());
    }

    @Test
    void validateAndNormalize_deduplicatesAndRejectsDisabledOrMissing() {
        when(managerMapper.selectBatchIds(anyCollection())).thenReturn(List.of(manager(11L, "ACTIVE")));
        assertEquals(List.of(11L), service.validateAndNormalize(List.of(11L, 11L)));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.validateAndNormalize(List.of(11L, 12L)));
        assertEquals(400, e.getStatusCode().value());
        assertTrue(e.getReason().contains("12"));
    }

    @Test
    void validateAndNormalize_rejectsEmptyAndNonPositive() {
        assertThrows(ResponseStatusException.class, () -> service.validateAndNormalize(List.of()));
        assertThrows(ResponseStatusException.class, () -> service.validateAndNormalize(List.of(0L)));
    }
}
