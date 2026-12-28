package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsExceptionConcurrencyTest {

    @Mock private OpsExceptionMapper repository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private DistributedLockService distributedLockService;

    private OpsExceptionService service;

    @BeforeEach
    void setUp() {
        service = new OpsExceptionService(repository, permissionService, merchantScopeService, null,
                distributedLockService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void claim_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionLockKey("EX-1"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.claim(10001L, "EX-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void resolve_whenExceptionNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionLockKey("EX-2"), 60L, 5L))
                .thenReturn(true);
        when(repository.findByIdForUpdate("EX-2")).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.resolve(10001L, "EX-2", "done"));

        verify(distributedLockService).unlock(OpsExceptionService.exceptionLockKey("EX-2"));
    }

    /** 已解决不可领取（此前回成功 DTO，批量/单条都报「已领取」假状态）。 */
    @Test
    void claim_resolvedException_rejected() {
        OpsException item = new OpsException();
        item.setExceptionId("EX-3");
        item.setStatus("RESOLVED");
        item.setDeviceId("CAB-1");
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionLockKey("EX-3"), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate("EX-3")).thenReturn(Optional.of(item));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.claim(10001L, "EX-3"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    /** 已关闭不可解决；已解决重复解决幂等回原结果，不覆盖处理人/结果。 */
    @Test
    void resolve_closedRejected_resolvedIdempotentWithoutOverwrite() {
        OpsException closed = new OpsException();
        closed.setExceptionId("EX-4");
        closed.setStatus("CLOSED");
        closed.setDeviceId("CAB-1");
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionLockKey("EX-4"), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate("EX-4")).thenReturn(Optional.of(closed));
        assertThrows(ResponseStatusException.class, () -> service.resolve(10001L, "EX-4", "done"));
        assertEquals("CLOSED", closed.getStatus());

        OpsException resolved = new OpsException();
        resolved.setExceptionId("EX-5");
        resolved.setStatus("RESOLVED");
        resolved.setDeviceId("CAB-1");
        resolved.setAssigneeUserId(20002L);
        resolved.setResolution("原处理结果");
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionLockKey("EX-5"), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate("EX-5")).thenReturn(Optional.of(resolved));
        var dto = service.resolve(10001L, "EX-5", "覆盖尝试");
        assertEquals("原处理结果", dto.resolution());
        assertEquals(20002L, resolved.getAssigneeUserId());
    }

    @Test
    void report_whenDedupLockBusy_rejectsWithConflict() {
        String dedup = "OPEN_TIMEOUT:S-1";
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionDedupLockKey(dedup), 60L, 5L))
                .thenReturn(false);

        var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs("CAB-1", "S-1", null, 1L);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.report("OPEN_TIMEOUT", "HIGH", refs, "title", "detail"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void report_whenExistingLowCard_andIncomingHigh_upgradesSeverityAndDetailKeepsTitle() {
        String scope = "settle:M-1:2026-11";
        String dedup = "SETTLEMENT_LATE_SPLIT:" + scope;
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionDedupLockKey(dedup), 60L, 5L))
                .thenReturn(true);
        OpsException existing = new OpsException();
        existing.setExceptionId("EX-LOW");
        existing.setExceptionType("SETTLEMENT_LATE_SPLIT");
        existing.setSeverity("LOW");
        existing.setStatus("OPEN");
        existing.setDedupKey(dedup);
        existing.setTitle("口径回填，非迟到分账");
        existing.setDetail("only-settled-diff");
        when(repository.findFirstByDedupKeyAndStatusIn(dedup, List.of("OPEN", "PROCESSING")))
                .thenReturn(Optional.of(existing));
        when(repository.save(existing)).thenReturn(existing);

        var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null);
        service.report("SETTLEMENT_LATE_SPLIT", "HIGH", refs, scope,
                "已确认月结单与源头重算不一致（迟到分账）", "amounts-diff");

        // 同 dedup 的新上报严重度更高 ⇒ 必须就地升级 severity/详情，不能让旧 LOW 卡挡住
        // HIGH 的处置要求；但去重更新不改写已有卡标题（写入归一化只作用于新建卡，
        // 存量标题靠前端展示侧归一化），避免 OPEN API 等正常短语被改掉。
        assertEquals("HIGH", existing.getSeverity());
        assertEquals("口径回填，非迟到分账", existing.getTitle());
        assertEquals("amounts-diff", existing.getDetail());
        verify(distributedLockService).unlock(OpsExceptionService.exceptionDedupLockKey(dedup));
    }

    @Test
    void report_whenExistingHighCard_andIncomingLow_keepsExistingCard() {
        String scope = "settle:M-2:2026-11";
        String dedup = "SETTLEMENT_LATE_SPLIT:" + scope;
        when(distributedLockService.tryLock(
                OpsExceptionService.exceptionDedupLockKey(dedup), 60L, 5L))
                .thenReturn(true);
        OpsException existing = new OpsException();
        existing.setExceptionId("EX-HIGH");
        existing.setExceptionType("SETTLEMENT_LATE_SPLIT");
        existing.setSeverity("HIGH");
        existing.setStatus("OPEN");
        existing.setDedupKey(dedup);
        existing.setTitle("迟到分账");
        when(repository.findFirstByDedupKeyAndStatusIn(dedup, List.of("OPEN", "PROCESSING")))
                .thenReturn(Optional.of(existing));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null);
        service.report("SETTLEMENT_LATE_SPLIT", "LOW", refs, scope, "口径回填", "only-settled-diff");

        // 降级不应覆盖已开的 HIGH 卡（避免把真问题降噪掉）
        assertEquals("HIGH", existing.getSeverity());
        assertEquals("迟到分账", existing.getTitle());
    }
}
