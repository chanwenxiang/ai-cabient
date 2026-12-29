package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MemberLevelRuleDto;
import com.aicabinet.trade.domain.MemberLevelRule;
import com.aicabinet.trade.mapper.MemberLevelRuleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MemberLevelAdminConcurrencyTest {

    @Mock private MemberLevelRuleMapper levelRuleRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private AdminAuditService auditService;

    private MemberLevelAdminService service;

    @BeforeEach
    void setUp() {
        service = new MemberLevelAdminService(levelRuleRepository, distributedLockService, auditService);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                MemberLevelRule.class);
    }

    @Test
    void upsert_whenLevelCodeLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelCodeLockKey("GOLD"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(1L, new MemberLevelRuleDto(
                        null, "GOLD", "黄金", null, null, 0,
                        BigDecimal.ONE, BigDecimal.ZERO, 1, "ACTIVE")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void setStatus_whenLevelIdLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelIdLockKey(3L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.setStatus(1L, 3L, "INACTIVE"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void setStatus_whenLevelNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelIdLockKey(4L), 60L, 5L))
                .thenReturn(true);
        when(levelRuleRepository.findByIdForUpdate(4L)).thenReturn(java.util.Optional.empty());

        assertThrows(ResponseStatusException.class, () -> service.setStatus(1L, 4L, "ACTIVE"));

        verify(distributedLockService).unlock(MemberLevelAdminService.levelIdLockKey(4L));
    }

    @Test
    void normalizeStatus_lowercaseAndBlank_neverPersistDeadValue() {
        // 此前校验用 upper 值、落库用原串："active" 过校验却小写落库，读侧精确匹配 ⇒ 静默死档
        assertEquals("ACTIVE", MemberLevelAdminService.normalizeStatus("active"));
        assertEquals("INACTIVE", MemberLevelAdminService.normalizeStatus(" Inactive "));
        assertEquals("ACTIVE", MemberLevelAdminService.normalizeStatus(null));
        assertEquals("ACTIVE", MemberLevelAdminService.normalizeStatus("  "));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> MemberLevelAdminService.normalizeStatus("ENABLED"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void create_lowercaseStatus_persistsUppercase() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelCodeLockKey("GOLD"), 60L, 5L)).thenReturn(true);
        when(levelRuleRepository.findByLevelCode("GOLD")).thenReturn(java.util.Optional.empty());
        when(levelRuleRepository.findByLevelCodeForUpdate("GOLD")).thenReturn(java.util.Optional.empty());
        when(levelRuleRepository.save(org.mockito.ArgumentMatchers.any(MemberLevelRule.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        MemberLevelRuleDto saved = service.create(9L, new MemberLevelRuleDto(
                null, "GOLD", "黄金", null, null, 0,
                BigDecimal.ONE, BigDecimal.ZERO, 1, "active"));

        assertEquals("ACTIVE", saved.status());
    }

    @Test
    void setStatus_unknownStatus_rejectedNotSilentlyInactive() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelIdLockKey(3L), 60L, 5L)).thenReturn(true);
        MemberLevelRule rule = new MemberLevelRule();
        rule.setId(3L);
        rule.setStatus("ACTIVE");
        when(levelRuleRepository.findByIdForUpdate(3L)).thenReturn(java.util.Optional.of(rule));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.setStatus(1L, 3L, "ENABLED"));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("ACTIVE", rule.getStatus());
    }

    /** 编辑清空 maxSpent 改不设上限：updateById 跳 null，必须显式 wrapper 清列。 */
    @Test
    void update_clearingMaxSpent_explicitlyClearsColumn() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelIdLockKey(3L), 60L, 5L)).thenReturn(true);
        MemberLevelRule rule = new MemberLevelRule();
        rule.setId(3L);
        rule.setLevelCode("GOLD");
        rule.setMaxSpent(new BigDecimal("10000"));
        when(levelRuleRepository.findByIdForUpdate(3L)).thenReturn(java.util.Optional.of(rule));
        when(levelRuleRepository.findByLevelCode("GOLD")).thenReturn(java.util.Optional.of(rule));
        when(levelRuleRepository.save(org.mockito.ArgumentMatchers.any(MemberLevelRule.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        MemberLevelRuleDto saved = service.update(9L, new MemberLevelRuleDto(
                3L, "GOLD", "  ", new BigDecimal("5000"), null, 500,
                new BigDecimal("1.50"), BigDecimal.ZERO, 3, "ACTIVE"));

        assertEquals(null, saved.maxSpent());
        assertEquals("黄金会员", saved.levelName(), "空白名回退默认展示名");
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<MemberLevelRule>>
                captor = org.mockito.ArgumentCaptor.forClass(
                        com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(levelRuleRepository).update(
                org.mockito.ArgumentMatchers.isNull(), captor.capture());
        String sqlSet = ((com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<MemberLevelRule>)
                captor.getValue()).getSqlSet();
        org.junit.jupiter.api.Assertions.assertTrue(sqlSet.contains("max_spent"),
                "清列 wrapper 须含 max_spent: " + sqlSet);
    }

    @Test
    void create_negativeSortOrder_rejected() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelCodeLockKey("GOLD"), 60L, 5L)).thenReturn(true);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(9L, new MemberLevelRuleDto(
                        null, "GOLD", "黄金", null, null, 0,
                        BigDecimal.ONE, BigDecimal.ZERO, -1, "ACTIVE")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void create_shouldAuditOperator() {
        when(distributedLockService.tryLock(
                MemberLevelAdminService.levelCodeLockKey("GOLD"), 60L, 5L)).thenReturn(true);
        when(levelRuleRepository.findByLevelCode("GOLD")).thenReturn(java.util.Optional.empty());
        when(levelRuleRepository.findByLevelCodeForUpdate("GOLD")).thenReturn(java.util.Optional.empty());
        when(levelRuleRepository.save(org.mockito.ArgumentMatchers.any(MemberLevelRule.class)))
                .thenAnswer(inv -> {
                    MemberLevelRule rule = inv.getArgument(0);
                    rule.setId(5L);
                    return rule;
                });

        service.create(9L, new MemberLevelRuleDto(
                null, "GOLD", "黄金", null, null, 0,
                BigDecimal.ONE, BigDecimal.ZERO, 1, "ACTIVE"));

        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(9L),
                org.mockito.ArgumentMatchers.eq("MEMBER_LEVEL_UPSERT"),
                org.mockito.ArgumentMatchers.eq("MEMBER_LEVEL"),
                org.mockito.ArgumentMatchers.eq("5"),
                // 6-2：改码审计记「旧码->新码」（新建时旧码为 null），便于追溯会员引用迁移
                org.mockito.ArgumentMatchers.contains("code=null->GOLD"));
    }
}
