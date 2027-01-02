package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import com.aicabinet.trade.service.support.OpsExceptionServiceSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-1（2026-12-31 复审）：HIGH 异常必须走**独立事务**上报（{@code reportHighIndependent}）——
 * 主事务随后回滚/抛错时 HIGH 卡仍落盘可追踪；同时不重复报告、不掩盖原异常、不误报成功。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpsExceptionHighIndependentTest {

    @Mock private OpsExceptionMapper repository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private DistributedLockService distributedLockService;

    private OpsExceptionService service;

    @BeforeEach
    void setUp() {
        // toDto 需要 support（会话/订单号回填）——用全 mock 的 support 即可，本类只测上报路径
        OpsExceptionServiceSupport support = new OpsExceptionServiceSupport(
                org.mockito.Mockito.mock(AdminAuditService.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.AdminAuditLogMapper.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.ShoppingSessionMapper.class),
                org.mockito.Mockito.mock(SettlementService.class),
                org.mockito.Mockito.mock(DisputeService.class),
                org.mockito.Mockito.mock(RepairTicketService.class),
                org.mockito.Mockito.mock(SessionService.class),
                org.mockito.Mockito.mock(com.aicabinet.trade.storage.MinioVideoService.class),
                org.mockito.Mockito.mock(JiangyiOrderVideoService.class));
        service = new OpsExceptionService(repository, permissionService, merchantScopeService, support,
                distributedLockService, null);
        ReflectionTestUtils.setField(service, "self", service);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    private static OpsExceptionService.ExceptionReport.ExceptionRefs refs() {
        return new OpsExceptionService.ExceptionReport.ExceptionRefs("DEV-1", "S-1", "O-1", 10001L);
    }

    /** 1) 正常路径走带 lock_timeout 上限的独立事务入口（REQUIRES_NEW），severity 固定 HIGH，scope 透传。 */
    @Test
    void reportHighIndependent_delegatesToIndependentEntryWithHighSeverity() {
        OpsExceptionService selfMock = mock(OpsExceptionService.class);
        ReflectionTestUtils.setField(service, "self", selfMock);
        OpsExceptionDto dto = new OpsExceptionDto("EX-1", "T", "HIGH", "OPEN", null, null, null, null,
                "t", "d", null, null, null, null, null);
        when(selfMock.reportIndependentBounded(eq("T1"), eq("HIGH"), any(), eq("scope-1"), eq("title"), eq("detail")))
                .thenReturn(dto);

        OpsExceptionDto out = service.reportHighIndependent("T1", refs(), "scope-1", "title", "detail");

        assertSame(dto, out);
        verify(selfMock).reportIndependentBounded(
                eq("T1"), eq("HIGH"), any(), eq("scope-1"), eq("title"), eq("detail"));
        verify(selfMock, org.mockito.Mockito.never())
                .reportIndependent(anyString(), anyString(), any(), anyString(), anyString(), anyString());
        verify(selfMock, org.mockito.Mockito.never())
                .report(anyString(), anyString(), any(), anyString(), anyString());
    }

    /**
     * 1b) B（2026-12-31 第三轮复审）：外层主事务持行锁 ⇒ 带外键列的独立事务等锁失败
     *     ⇒ 降级为「去外键列」的独立上报（**同样 bounded**、同一 dedup_key、标识**前置**写进 detail），卡不能丢。
     */
    @Test
    void reportHighIndependent_whenFkLockBlocked_fallsBackToFkFreeReport() {
        OpsExceptionService selfMock = mock(OpsExceptionService.class);
        ReflectionTestUtils.setField(service, "self", selfMock);
        OpsExceptionDto dto = new OpsExceptionDto("EX-2", "T", "HIGH", "OPEN", null, null, null, null,
                "t", "d", null, null, null, null, null);
        when(selfMock.reportIndependentBounded(eq("T1B"), eq("HIGH"), any(), eq("scope-1b"), eq("title"), anyString()))
                .thenThrow(new IllegalStateException("canceling statement due to lock timeout"))
                .thenReturn(dto);

        OpsExceptionDto out = service.reportHighIndependent("T1B", refs(), "scope-1b", "title", "detail");

        assertSame(dto, out, "降级上报成功仍返回卡片");
        org.mockito.ArgumentCaptor<OpsExceptionService.ExceptionReport.ExceptionRefs> captor =
                org.mockito.ArgumentCaptor.forClass(OpsExceptionService.ExceptionReport.ExceptionRefs.class);
        org.mockito.ArgumentCaptor<String> detailCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(selfMock, org.mockito.Mockito.times(2)).reportIndependentBounded(
                eq("T1B"), eq("HIGH"), captor.capture(), eq("scope-1b"), eq("title"), detailCaptor.capture());
        var degradedRefs = captor.getAllValues().get(1);
        assertNull(degradedRefs.orderId(), "降级上报不得写 order_id 外键列");
        assertNull(degradedRefs.sessionId(), "降级上报不得写 session_id 外键列");
        assertNull(degradedRefs.deviceId(), "降级上报不得写 device_id 外键列");
        assertNull(degradedRefs.userId(), "降级上报不得写 user_id 外键列");
        String degradedDetail = detailCaptor.getAllValues().get(1);
        assertTrue(degradedDetail.startsWith("[降级上报"), "标识必须前置：" + degradedDetail);
        assertTrue(degradedDetail.contains("orderId=O-1"), "标识写进 detail 以便检索：" + degradedDetail);
        assertTrue(degradedDetail.contains("sessionId=S-1"), "会话标识写进 detail");
        assertTrue(degradedDetail.endsWith("detail"), "原 detail 保留在后");
        verify(selfMock, org.mockito.Mockito.never())
                .reportIndependent(anyString(), anyString(), any(), anyString(), anyString(), anyString());
    }

    /**
     * 1c) B（第三轮复审）：标识前置防截断 —— 超长 detail 截到 1000 字后标识仍在（追加在尾部会被切掉）。
     */
    @Test
    void reportHighIndependent_degradedDetailKeepsIdsWithinColumnLimit() {
        OpsExceptionService selfMock = mock(OpsExceptionService.class);
        ReflectionTestUtils.setField(service, "self", selfMock);
        OpsExceptionDto dto = new OpsExceptionDto("EX-3", "T", "HIGH", "OPEN", null, null, null, null,
                "t", "d", null, null, null, null, null);
        when(selfMock.reportIndependentBounded(eq("T1C"), eq("HIGH"), any(), eq("scope-1c"), eq("title"), anyString()))
                .thenThrow(new IllegalStateException("lock timeout"))
                .thenReturn(dto);
        String longDetail = "X".repeat(1200);

        service.reportHighIndependent("T1C", refs(), "scope-1c", "title", longDetail);

        org.mockito.ArgumentCaptor<String> detailCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(selfMock, org.mockito.Mockito.times(2)).reportIndependentBounded(
                eq("T1C"), eq("HIGH"), any(), eq("scope-1c"), eq("title"), detailCaptor.capture());
        String written = detailCaptor.getAllValues().get(1);
        String stored = written.length() > 1000 ? written.substring(0, 1000) : written;
        assertTrue(stored.startsWith("[降级上报"), "截断后仍以标识开头：" + stored.substring(0, 40));
        assertTrue(stored.contains("orderId=O-1") && stored.contains("sessionId=S-1"),
                "截断后标识仍在：" + stored.substring(0, 120));
    }

    /**
     * 1d) B（第三轮复审）：去重命中回填外键列 —— 降级卡（外键列 NULL）在后续同 scope 上报带真实标识时
     *     把 order/session/device/user 补上（只补空、不覆盖），卡片自愈为商户范围可见。
     */
    @Test
    void dedupHit_backfillsNullFkColumns_onlyFillsBlanks() {
        AtomicReference<OpsException> stored = new AtomicReference<>();
        when(repository.findFirstByDedupKeyAndStatusIn(anyString(), any()))
                .thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(repository.save(any(OpsException.class))).thenAnswer(inv -> {
            OpsException e = inv.getArgument(0);
            stored.set(e);
            return e;
        });

        OpsException degraded = new OpsException();
        degraded.setExceptionId("EX-DEG");
        degraded.setExceptionType("T-BF");
        degraded.setSeverity("HIGH");
        degraded.setStatus("OPEN");
        degraded.setDetail("[降级上报·行锁占用未写外键列] orderId=O-1 sessionId=S-1 deviceId=DEV-1 userId=10001");
        degraded.setDedupKey("T-BF:scope-bf");
        degraded.setOccurrenceCount(1);
        stored.set(degraded);

        service.reportHighIndependent("T-BF", refs(), "scope-bf", "title", "detail");

        assertEquals("O-1", stored.get().getOrderId(), "去重命中回填 order_id");
        assertEquals("S-1", stored.get().getSessionId(), "去重命中回填 session_id");
        assertEquals("DEV-1", stored.get().getDeviceId(), "去重命中回填 device_id");
        assertEquals(10001L, stored.get().getUserId(), "去重命中回填 user_id");

        stored.get().setDeviceId("DEV-OLD");
        service.reportHighIndependent("T-BF", refs(), "scope-bf", "title", "detail");
        assertEquals("DEV-OLD", stored.get().getDeviceId(), "已有外键值不得被覆盖");
    }

    /** 2) 上报本身失败（两条路径都失败）：只吞掉上报异常（返回 null），绝不掩盖调用方原异常。 */
    @Test
    void reportHighIndependent_reportFailure_doesNotMaskCallerException() {
        OpsExceptionService selfMock = mock(OpsExceptionService.class);
        ReflectionTestUtils.setField(service, "self", selfMock);
        when(selfMock.reportIndependentBounded(anyString(), anyString(), any(), any(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("ops_exception insert failed"));

        OpsExceptionDto out = service.reportHighIndependent("T2", refs(), null, "title", "detail");
        assertNull(out, "上报失败返回 null，不抛");

        // 调用方形态：report 失败后仍抛原业务异常（原异常不被替换/吞掉）
        IllegalStateException original = assertThrows(IllegalStateException.class, () -> {
            service.reportHighIndependent("T2", refs(), null, "title", "detail");
            throw new IllegalStateException("原始业务异常");
        });
        assertEquals("原始业务异常", original.getMessage());
    }

    /** 3) 重复触发同一 scope：复用同一张卡（occurrenceCount 累加），不新建第二张。 */
    @Test
    void reportHighIndependent_repeatedTrigger_reusesSameCard() {
        AtomicReference<OpsException> stored = new AtomicReference<>();
        when(repository.findFirstByDedupKeyAndStatusIn(anyString(), any()))
                .thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(repository.save(any(OpsException.class))).thenAnswer(inv -> {
            OpsException e = inv.getArgument(0);
            stored.set(e);
            return e;
        });

        OpsExceptionDto first = service.reportHighIndependent("T3", refs(), null, "title", "detail");
        OpsExceptionDto second = service.reportHighIndependent("T3", refs(), null, "title", "detail");

        assertNotNull(first);
        assertNotNull(second);
        assertEquals(first.exceptionId(), second.exceptionId(), "同 type+scope 复用同一张卡，不重复建卡");
        assertEquals(2, stored.get().getOccurrenceCount(), "重复触发只累加次数");
    }

    /** 4) 重试：上报失败后再调一次仍能落卡（不因上一次失败卡死）。 */
    @Test
    void reportHighIndependent_retryAfterFailure_succeeds() {
        AtomicReference<OpsException> stored = new AtomicReference<>();
        when(repository.findFirstByDedupKeyAndStatusIn(anyString(), any()))
                .thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(repository.save(any(OpsException.class))).thenAnswer(inv -> {
            OpsException e = inv.getArgument(0);
            stored.set(e);
            return e;
        });
        // 第一次：带外键列路径拿不到去重锁 ⇒ 抛错 → 降级路径再试也拿不到（两次都 false）⇒ 返回 null
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(false, false, true, true);

        assertNull(service.reportHighIndependent("T4", refs(), null, "title", "detail"));
        assertNull(stored.get(), "第一次失败不落卡");

        OpsExceptionDto retry = service.reportHighIndependent("T4", refs(), null, "title", "detail");
        assertNotNull(retry, "重试必须能正常落卡");
        assertEquals("HIGH", stored.get().getSeverity());
    }
}
