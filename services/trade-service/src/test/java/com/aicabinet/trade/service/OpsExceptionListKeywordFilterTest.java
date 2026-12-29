package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.service.support.OpsExceptionServiceSupport;
import com.aicabinet.trade.storage.MinioVideoService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 争议行无 exceptionId，跳转异常中心带 sessionId（keyword）/deviceId 落当前记录：
 * 定位过滤必须 trim 后下传 mapper，且与商户设备范围取交集、权限校验不变；
 * 无定位过滤时仍走原查询，行为不变。includeArchived=1 时归档与未归档都看
 * （跳转目标已归档也不被默认仅未归档藏掉），archived=true 仍仅看已归档。
 */
@ExtendWith(MockitoExtension.class)
class OpsExceptionListKeywordFilterTest {

    @Mock OpsExceptionMapper repository;
    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock AdminAuditService auditService;
    @Mock AdminAuditLogMapper auditRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock SettlementService settlementService;
    @Mock DisputeService disputeService;
    @Mock RepairTicketService repairTicketService;
    @Mock DistributedLockService distributedLockService;
    @Mock SessionService sessionService;
    @Mock MinioVideoService minioVideoService;
    @Mock JiangyiOrderVideoService jiangyiOrderVideoService;

    private OpsExceptionService service;

    @BeforeEach
    void setUp() {
        OpsExceptionServiceSupport support = new OpsExceptionServiceSupport(
                auditService, auditRepository, sessionRepository, settlementService, disputeService,
                repairTicketService, sessionService, minioVideoService, jiangyiOrderVideoService);
        service = new OpsExceptionService(repository, permissionService, merchantScopeService, support,
                distributedLockService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        lenient().when(sessionRepository.findAllById(anyCollection())).thenReturn(List.of());
    }

    @Test
    void keywordSessionJump_trimmedAndIntersectsDeviceScope() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(Set.of("DEV-KW-1"));
        OpsException item = openException("EX-KW-1", "S-KW-1", "DEV-KW-1");
        when(repository.findFiltered(isNull(String.class), isNull(String.class),
                isNull(String.class), eq(false), eq(false), isNull(Boolean.class), eq(false),
                eq(Set.of("DEV-KW-1")), eq("S-KW-1"), isNull(String.class),
                isNull(String.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(item), PageRequest.of(0, 20), 1));

        PageResult<OpsExceptionDto> page = service.list(10001L, null, null, null, false, false,
                null, " S-KW-1 ", null, null, 0, 20);

        assertEquals(1, page.total());
        assertEquals("EX-KW-1", page.items().get(0).exceptionId());
        assertEquals("S-KW-1", page.items().get(0).sessionId());
        verify(permissionService).requireAnyPermission(10001L,
                "ops:exception:list", "ops:exception:handle");
    }

    @Test
    void sessionAndDeviceExactFilters_passedThrough() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(null);
        OpsException item = openException("EX-KW-2", "S-KW-2", "DEV-KW-2");
        when(repository.findFiltered(isNull(String.class), isNull(String.class),
                isNull(String.class), eq(false), eq(true), isNull(Boolean.class), eq(false),
                isNull(), isNull(String.class), eq("S-KW-2"), eq("DEV-KW-2"),
                any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(item), PageRequest.of(0, 20), 1));

        PageResult<OpsExceptionDto> page = service.list(10001L, null, null, null, false, true,
                null, null, " S-KW-2 ", " DEV-KW-2 ", 0, 20);

        assertEquals(1, page.total());
        assertEquals("DEV-KW-2", page.items().get(0).deviceId());
    }

    @Test
    void blankLocateFilters_useOriginalQuery() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(null);
        when(repository.findFiltered(any(), any(), any(), anyBoolean(), anyBoolean(), any(),
                any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PageResult<OpsExceptionDto> page = service.list(10001L, null, null, null, false, false,
                null, "  ", "", null, 0, 20);

        assertEquals(0, page.total());
        verify(repository, never()).findFiltered(any(), any(), any(), anyBoolean(), anyBoolean(),
                any(), anyBoolean(), any(), any(), any(), any(), any(Pageable.class));
    }

    @Test
    void emptyDeviceScope_keywordDoesNotBypassScope() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(Set.of());

        PageResult<OpsExceptionDto> page = service.list(10001L, null, null, null, false, false,
                null, "S-KW-3", "S-KW-3", "DEV-KW-3", 0, 20);

        assertEquals(0, page.total());
        assertTrue(page.items().isEmpty());
        verifyNoInteractions(repository);
    }

    @Test
    void includeArchivedWithKeyword_passedThroughAndIntersectsScope() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(Set.of("DEV-KW-4"));
        OpsException item = openException("EX-KW-4", "S-KW-4", "DEV-KW-4");
        item.setArchived(true);
        when(repository.findFiltered(isNull(String.class), isNull(String.class),
                isNull(String.class), eq(false), eq(false), isNull(Boolean.class), eq(true),
                eq(Set.of("DEV-KW-4")), eq("S-KW-4"), isNull(String.class),
                isNull(String.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(item), PageRequest.of(0, 20), 1));

        PageResult<OpsExceptionDto> page = service.list(10001L, null, null, null, false, false,
                null, true, " S-KW-4 ", null, null, 0, 20);

        assertEquals(1, page.total());
        assertEquals("EX-KW-4", page.items().get(0).exceptionId());
    }

    @Test
    void includeArchivedWithoutLocateFilters_usesIncludeArchivedQuery() {
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(null);
        when(repository.findFiltered(isNull(String.class), isNull(String.class),
                isNull(String.class), eq(false), eq(false), isNull(Boolean.class), eq(true),
                isNull(), isNull(String.class), isNull(String.class), isNull(String.class),
                any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PageResult<OpsExceptionDto> page = service.list(10001L, null, null, null, false, false,
                null, true, "  ", null, null, 0, 20);

        assertEquals(0, page.total());
        verify(repository, never()).findFiltered(any(), any(), any(), anyBoolean(), anyBoolean(),
                any(), any(), any(Pageable.class));
    }

    @Test
    void archivedTrueWithIncludeArchived_bothPassedThroughArchivedWinsInMapper() {
        // archived=true + includeArchived 同时下传，mapper 谓词以显式 archived=true
        // 为准仅看已归档（见 OpsExceptionMapper.findFiltered 注释）。
        when(merchantScopeService.allowedDeviceIds(10001L)).thenReturn(null);
        when(repository.findFiltered(isNull(String.class), isNull(String.class),
                isNull(String.class), eq(false), eq(false), eq(Boolean.TRUE), eq(true),
                isNull(), eq("S-KW-5"), isNull(String.class), isNull(String.class),
                any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PageResult<OpsExceptionDto> page = service.list(10001L, null, null, null, false, false,
                Boolean.TRUE, true, "S-KW-5", null, null, 0, 20);

        assertEquals(0, page.total());
    }

    private static OpsException openException(String exceptionId, String sessionId,
                                              String deviceId) {
        OpsException item = new OpsException();
        item.setExceptionId(exceptionId);
        item.setExceptionType("RECOGNITION_FAILED");
        item.setStatus("OPEN");
        item.setSessionId(sessionId);
        item.setDeviceId(deviceId);
        item.setOrderId("ORD-" + sessionId);
        item.setUserId(10001L);
        item.setSeverity("HIGH");
        item.setTitle("test");
        return item;
    }
}
