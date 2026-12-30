package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceFaultReportRequest;
import com.aicabinet.trade.domain.DeviceFaultReport;
import com.aicabinet.trade.mapper.DeviceFaultReportMapper;
import com.aicabinet.trade.support.IdempotencyKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V672 消费者故障报修后端幂等键：同键回放（含终态）、异载荷 409、超长 400、异主体不冲突。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeviceFaultReportIdempotencyTest {

    @Mock private DeviceFaultReportMapper repository;
    @Mock private DeviceValidationService deviceValidationService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SysDictService sysDictService;
    @Mock private ApiRateLimitService apiRateLimitService;

    private DeviceFaultReportService service;

    @BeforeEach
    void setUp() {
        service = new DeviceFaultReportService(repository, deviceValidationService,
                opsExceptionService, distributedLockService, sysDictService, apiRateLimitService);
        lenient().when(sysDictService.isActiveDictValue(
                        SysDictService.DEVICE_FAULT_ISSUE, "DOOR_OPEN"))
                .thenReturn(true);
    }

    private String fingerprint() {
        return IdempotencyKeys.fingerprint("CAB-007", "DOOR_OPEN", "门打不开", null);
    }

    private DeviceFaultReport existing(long userId, String fingerprint) {
        DeviceFaultReport row = new DeviceFaultReport();
        row.setId(42L);
        row.setUserId(userId);
        row.setDeviceId("CAB-007");
        row.setIssueType("DOOR_OPEN");
        row.setDescription("门打不开");
        row.setStatus("HANDLED");
        row.setIdempotencyKey("fault-key-1");
        row.setPayloadFingerprint(fingerprint);
        return row;
    }

    @Test
    void sameKeySamePayload_replaysOriginalEvenWhenHandled() {
        when(repository.findByUserIdAndIdempotencyKey(700L, "fault-key-1"))
                .thenReturn(Optional.of(existing(700L, fingerprint())));

        var result = service.report(700L, "CAB-007",
                new DeviceFaultReportRequest("DOOR_OPEN", "门打不开", null, "fault-key-1"));

        assertEquals("42", result.get("reportId"));
        verify(repository, never()).insertIfAbsent(any());
        verify(repository, never()).save(any());
        verify(opsExceptionService, never())
                .report(anyString(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void sameKeyDifferentPayload_conflict409() {
        when(repository.findByUserIdAndIdempotencyKey(700L, "fault-key-1"))
                .thenReturn(Optional.of(existing(700L, fingerprint())));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.report(700L, "CAB-007",
                        new DeviceFaultReportRequest("DOOR_OPEN", "屏幕坏了", null,
                                "fault-key-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(repository, never()).insertIfAbsent(any());
    }

    @Test
    void overlongKey_badRequest400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.report(700L, "CAB-007",
                        new DeviceFaultReportRequest("DOOR_OPEN", "门打不开", null,
                                "x".repeat(65))));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repository, never()).insertIfAbsent(any());
    }

    @Test
    void sameKeyDifferentUser_createsNewReport() {
        when(repository.findByUserIdAndIdempotencyKey(701L, "fault-key-1"))
                .thenReturn(Optional.empty());
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        when(repository.findOpenByUserDeviceIssue(701L, "CAB-007", "DOOR_OPEN"))
                .thenReturn(Optional.empty());
        when(repository.insertIfAbsent(any(DeviceFaultReport.class))).thenAnswer(inv -> {
            DeviceFaultReport row = inv.getArgument(0);
            row.setId(99L);
            assertEquals("fault-key-1", row.getIdempotencyKey());
            assertEquals(fingerprint(), row.getPayloadFingerprint());
            return 1;
        });

        var result = service.report(701L, "CAB-007",
                new DeviceFaultReportRequest("DOOR_OPEN", "门打不开", null, "fault-key-1"));

        assertEquals("99", result.get("reportId"));
        verify(apiRateLimitService).assertFaultReportAllowed(701L);
    }
}
