package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import com.aicabinet.common.dto.AdminAuditLogDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.AdminAuditLog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@link OpsAuditQueryService#listAuditLogs} 筛选与脱敏钉住测试：
 * ①操作人/关键词/时间范围真传到 Mapper（不是前端摆设）；
 * ②mineOnly 时以本人为准，外部 operatorFilterId 不得改写；
 * ③detail 读时脱敏（历史行明文手机号/密钥不得经列表/导出读出），
 *   操作人显姓名且手机号脱敏；④时间范围倒置直接 400。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpsAuditQueryServiceTest {

    @Mock PermissionService permissionService;
    @Mock AdminAuditLogMapper auditLogRepository;
    @Mock UserInfoMapper userInfoRepository;
    @Mock JdbcTemplate jdbc;

    private OpsAuditQueryService service;

    @BeforeEach
    void setUp() {
        service = new OpsAuditQueryService(permissionService, auditLogRepository, userInfoRepository, jdbc);
    }

    private AdminAuditLog logRow() {
        AdminAuditLog log = new AdminAuditLog();
        log.setLogId(42L);
        log.setOperatorId(7L);
        log.setAction("DATA_UPDATE");
        log.setTargetType("USER");
        log.setTargetId("7");
        // 历史行形态：写时脱敏上线前 detail 可能含明文手机号与密钥
        log.setDetail("phone_number=13800138000,api_key=sk-live-secret");
        log.setCreatedAt(Instant.parse("2026-12-27T00:00:00Z"));
        return log;
    }

    private void stubPage() {
        when(auditLogRepository.searchPage(any(), any(), any(), any(), any(), any(),
                anyBoolean(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(logRow()), PageRequest.of(0, 20), 1));
        UserInfo operator = new UserInfo();
        operator.setUserId(7L);
        operator.setName("张三");
        operator.setPhoneNumber("13900139000");
        when(userInfoRepository.findByUserIdIn(anyList())).thenReturn(List.of(operator));
    }

    @Test
    void listAuditLogs_filtersReachMapper_andDetailMaskedOnRead() {
        stubPage();
        Instant from = Instant.parse("2026-12-26T00:00:00Z");
        Instant to = Instant.parse("2026-12-28T00:00:00Z");

        PageResult<AdminAuditLogDto> page = service.listAuditLogs(
                9L, 0, 20, false, "DATA_UPDATE", "USER", false, 7L, "138", from, to);

        verify(permissionService).requirePermission(9L, "ops:audit:list");
        verify(auditLogRepository).searchPage(eq(7L), eq("DATA_UPDATE"), eq("USER"),
                eq("138"), eq(from), eq(to), eq(false), eq(0), eq(20));
        AdminAuditLogDto dto = page.items().get(0);
        assertEquals("张三", dto.operatorName());
        assertEquals("139****9000", dto.operatorPhone());
        assertFalse(dto.detail().contains("13800138000"), "detail 明文手机号必须读时脱敏");
        assertFalse(dto.detail().contains("sk-live-secret"), "detail 密钥必须读时脱敏");
    }

    @Test
    void listAuditLogs_mineOnlyOverridesOperatorFilter() {
        stubPage();

        service.listAuditLogs(9L, 0, 20, false, null, null, true, 7L, null, null, null);

        verify(auditLogRepository).searchPage(eq(9L), isNull(), isNull(), isNull(),
                isNull(), isNull(), eq(false), eq(0), eq(20));
    }

    @Test
    void listAuditLogs_invertedTimeRangeRejected() {
        assertThrows(ResponseStatusException.class, () -> service.listAuditLogs(
                9L, 0, 20, false, null, null, false, null, null,
                Instant.parse("2026-12-28T00:00:00Z"), Instant.parse("2026-12-26T00:00:00Z")));
    }
}
