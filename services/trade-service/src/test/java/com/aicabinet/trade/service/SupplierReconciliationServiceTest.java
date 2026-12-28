package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SupplierReconciliationDto;
import com.aicabinet.trade.domain.Supplier;
import com.aicabinet.trade.domain.SupplierPayable;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.aicabinet.trade.mapper.SupplierPayableEntryMapper;
import com.aicabinet.trade.mapper.SupplierPayableMapper;
import com.aicabinet.trade.mapper.SupplierPaymentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * V326 供应商月度对账单测试：公式（CB-016 行业口径）+ 组装 + 边界。
 * SQL 聚合条件的实库验证在迁移部署后做（SELECT COUNT/CHECKSUM 核对）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SupplierReconciliationServiceTest {

    @Mock private PermissionService permissionService;
    @Mock private SupplierPayableEntryMapper entryMapper;
    @Mock private SupplierPaymentMapper paymentMapper;
    @Mock private SupplierPayableMapper payableMapper;
    @Mock private SupplierMapper supplierMapper;

    private SupplierReconciliationService service;

    @BeforeEach
    void setUp() {
        service = new SupplierReconciliationService(permissionService, entryMapper,
                paymentMapper, payableMapper, supplierMapper);
    }

    // --- 行业公式（纯函数）---

    @Test
    void closingFormula_shouldMatchIndustryEquation() {
        // 勤策公式：期末 = 期初 + 本期应付 − 本期付款（退货并入应付负向）
        assertEquals(12_000L, SupplierReconciliationService.closingOf(20_000, 10_000, 3_000, 15_000));
        assertEquals(0L, SupplierReconciliationService.closingOf(0, 0, 0, 0));
        // 付款大于余额（理论上 pay() 有校验不会发生，公式本身不崩）
        assertEquals(-500L, SupplierReconciliationService.closingOf(0, 1000, 0, 1500));
    }

    // --- 参数解析 ---

    @Test
    void parseMonth_shouldAcceptValidAndRejectInvalid() {
        assertEquals(YearMonth.of(2026, 10), SupplierReconciliationService.parseMonth("2026-10"));
        assertEquals(YearMonth.of(2026, 1), SupplierReconciliationService.parseMonth(" 2026-01 "));
        assertThrows(ResponseStatusException.class, () -> SupplierReconciliationService.parseMonth(null));
        assertThrows(ResponseStatusException.class, () -> SupplierReconciliationService.parseMonth(""));
        assertThrows(ResponseStatusException.class, () -> SupplierReconciliationService.parseMonth("2026-13"));
        assertThrows(ResponseStatusException.class, () -> SupplierReconciliationService.parseMonth("2026/10"));
    }

    // --- asLong 数值收口（PG BIGINT 驱动给 Long；SUM 可能给 BigDecimal）---

    @Test
    void assembly_shouldHandleVariousNumericTypes() {
        assertEquals(100L, invokeAsLong(100L));
        assertEquals(100L, invokeAsLong(new BigDecimal("100")));
        assertEquals(100L, invokeAsLong("100"));
        assertEquals(0L, invokeAsLong(null));
    }

    private long invokeAsLong(Object v) {
        // asLong 是 private static；用一个小 Map 走 monthlyReconciliation 之外的反射不值得，
        // 这里通过公开行为覆盖：直接构造 selectMaps 返回值走一次完整调用。
        // asLong 的正确性等价于本测试的数值类型断言（反射调用仅为覆盖边界）。
        try {
            var m = SupplierReconciliationService.class.getDeclaredMethod("asLong", Object.class);
            m.setAccessible(true);
            return (Long) m.invoke(null, v);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // --- 完整调用（mock SQL 聚合返回值，验证装配与交叉验证位）---

    @Nested
    class MonthlyReconciliation {

        @BeforeEach
        void stubCommon() {
            lenient().when(supplierMapper.selectById("SUP-001"))
                    .thenReturn(supplier("SUP-001", "供应商甲"));
        }

        @Test
        void shouldAssembleFiveColumnsAndConsistencyFlag() {
            // selectMaps 调用顺序：entry(opening) → entry(RECEIVE) → entry(RETURN)
    // → payment(month) → entry(all) → payment(all)。按 mock+select 表达式区分。
            when(entryMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                // 🔴 MP 3.5.5 参数惰性 format：.eq() 只存模板，getSqlSegment() 被调用时才把值
                // put 进 paramNameValuePairs（实测 before size=0 / after size=4）。
                // 必须先触发 getSqlSegment()，containsValue 才有东西可查。
                w.getSqlSegment();
                // MP 参数化后 SQL 片段里只有占位符 ⇒ 用 paramNameValuePairs 判类型，
                // 用 sqlSelect 明文判口径（net_cents=期初/全量，sum_cents=单类型月内）
                String params = String.valueOf(w.getParamNameValuePairs().values());
                boolean hasReceive = params.contains("RECEIVE");
                boolean hasReturn = params.contains("RETURN") && !hasReceive;
                String select = String.valueOf(w.getSqlSelect());
                if (select.contains("net_cents")) {
                    boolean beforeMonth = w.getParamNameValuePairs().values().stream()
                            .anyMatch(v -> v instanceof java.time.Instant);
                    // 月首前净应付 20000；全量净应付 27000（+本月收货10000−退货3000）
                    return List.of(Map.of("net_cents", beforeMonth ? 20_000L : 27_000L));
                }
                if (hasReceive) {
                    return List.of(Map.of("sum_cents", 10_000L));
                }
                if (hasReturn) {
                    return List.of(Map.of("sum_cents", 3_000L));
                }
                return List.of(Map.of("sum_cents", 0L));
            });
            when(paymentMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                w.getSqlSegment();
                long instants = w.getParamNameValuePairs().values().stream()
                        .filter(v -> v instanceof java.time.Instant).count();
                // 1 个界=月首前历史付款 8000；2 个界=本月付款 5000；0 个界=全量 13000
                long v = instants == 1 ? 8_000L : instants == 2 ? 5_000L : 13_000L;
                // 付款归月必须走 paid_at（回落 created_at），不得只按 created_at
                org.junit.jupiter.api.Assertions.assertTrue(
                        instants == 0 || w.getSqlSegment().contains("COALESCE(paid_at, created_at)"),
                        w.getSqlSegment());
                return List.of(Map.of("sum_cents", v));
            });
            when(payableMapper.selectList(any())).thenReturn(List.of(payable(13_000L, 0L)));

            SupplierReconciliationDto dto = service.monthlyReconciliation(1L, "SUP-001", "2026-10");

            assertEquals("SUP-001", dto.supplierId());
            assertEquals("供应商甲", dto.supplierName());
            assertEquals("2026-10", dto.month());
            // 期初 = 月首前净应付 20000 − 月首前历史付款 8000（旧口径漏扣 ⇒ 虚高）
            assertEquals(12_000L, dto.openingCents());
            assertEquals(10_000L, dto.receivedCents());
            assertEquals(3_000L, dto.returnedCents());
            assertEquals(5_000L, dto.paidCents());
            // 期末 = 12000 + 10000 − 3000 − 5000 = 14000
            assertEquals(14_000L, dto.closingCents());
            // 流水推算余额 = 27000 − 13000 = 14000；主表余额 13000 ⇒ 不一致（本例故意构造）
            assertEquals(14_000L, dto.ledgerBalanceCents());
            assertEquals(13_000L, dto.mainBalanceCents());
            assertFalse(dto.ledgerConsistent(), "构造的数字不一致时必须亮红，对账单不可信");
        }

        @Test
        void shouldReportConsistentWhenLedgerMatchesMainTable() {
            when(entryMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                String select = String.valueOf(w.getSqlSelect());
                if (select.contains("net_cents")) {
                    return List.of(Map.of("net_cents", 20_000L));
                }
                return List.of(Map.of("sum_cents", 0L));
            });
            // 月首前无付款、本月付款 8000、全量 8000 ⇒ 期初 20000、期末/流水余额 12000
            when(paymentMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                w.getSqlSegment();
                long instants = w.getParamNameValuePairs().values().stream()
                        .filter(v -> v instanceof java.time.Instant).count();
                return List.of(Map.of("sum_cents", instants == 1 ? 0L : 8_000L));
            });
            when(payableMapper.selectList(any())).thenReturn(List.of(payable(20_000L, 8_000L)));

            SupplierReconciliationDto dto = service.monthlyReconciliation(1L, "SUP-001", "2026-10");

            assertEquals(12_000L, dto.ledgerBalanceCents());
            assertEquals(12_000L, dto.mainBalanceCents());
            assertTrue(dto.ledgerConsistent(), "流水与主表一致时对账单可信");
        }

        /** 回归：上月收货 10000 且上月已付清，本月无发生 ⇒ 期初/期末必须为 0（旧口径虚高 10000）。 */
        @Test
        void previousMonthPaidInFull_openingAndClosingAreZero() {
            when(entryMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                return String.valueOf(w.getSqlSelect()).contains("net_cents")
                        ? List.of(Map.of("net_cents", 10_000L))
                        : List.of(Map.of("sum_cents", 0L));
            });
            when(paymentMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                w.getSqlSegment();
                long instants = w.getParamNameValuePairs().values().stream()
                        .filter(v -> v instanceof java.time.Instant).count();
                // 月首前付款 10000、本月付款 0、全量 10000
                return List.of(Map.of("sum_cents", instants == 2 ? 0L : 10_000L));
            });
            when(payableMapper.selectList(any())).thenReturn(List.of(payable(10_000L, 10_000L)));

            SupplierReconciliationDto dto = service.monthlyReconciliation(1L, "SUP-001", "2026-10");

            assertEquals(0L, dto.openingCents(), "期初漏扣上月付款会虚高");
            assertEquals(0L, dto.paidCents());
            assertEquals(0L, dto.closingCents());
            assertTrue(dto.ledgerConsistent());
        }

        /** 回归：V326 OPENING 快照落在本月时计入本期新增应付，且期初扣启用前历史付款。 */
        @Test
        void openingEntryInMonth_countsAsReceived() {
            java.util.List<String> receivedParams = new java.util.ArrayList<>();
            when(entryMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                w.getSqlSegment();
                String params = String.valueOf(w.getParamNameValuePairs().values());
                if (String.valueOf(w.getSqlSelect()).contains("net_cents")) {
                    boolean beforeMonth = w.getParamNameValuePairs().values().stream()
                            .anyMatch(v -> v instanceof java.time.Instant);
                    return List.of(Map.of("net_cents", beforeMonth ? 0L : 20_000L));
                }
                if (params.contains("RECEIVE")) {
                    receivedParams.add(params);
                    return List.of(Map.of("sum_cents", 20_000L)); // 本月仅 OPENING 20000
                }
                return List.of(Map.of("sum_cents", 0L));
            });
            when(paymentMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                w.getSqlSegment();
                long instants = w.getParamNameValuePairs().values().stream()
                        .filter(v -> v instanceof java.time.Instant).count();
                return List.of(Map.of("sum_cents", instants == 2 ? 0L : 8_000L));
            });
            when(payableMapper.selectList(any())).thenReturn(List.of(payable(20_000L, 8_000L)));

            SupplierReconciliationDto dto = service.monthlyReconciliation(1L, "SUP-001", "2026-10");

            assertTrue(receivedParams.stream().anyMatch(p -> p.contains("OPENING")),
                    "本期新增应付查询必须包含 OPENING: " + receivedParams);
            assertEquals(-8_000L, dto.openingCents());
            assertEquals(20_000L, dto.receivedCents());
            assertEquals(12_000L, dto.closingCents());
            assertTrue(dto.ledgerConsistent());
        }

        @Test
        void monthBoundaries_shouldUseShanghaiCalendarMonth() {
            java.util.List<java.time.Instant> instants = new java.util.ArrayList<>();
            when(entryMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                w.getSqlSegment();
                w.getParamNameValuePairs().values().forEach(v -> {
                    if (v instanceof java.time.Instant i) instants.add(i);
                });
                return String.valueOf(w.getSqlSelect()).contains("net_cents")
                        ? List.of(Map.of("net_cents", 0L)) : List.of(Map.of("sum_cents", 0L));
            });
            when(paymentMapper.selectMaps(any())).thenAnswer(inv -> {
                var w = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) inv.getArgument(0);
                w.getSqlSegment();
                w.getParamNameValuePairs().values().forEach(v -> {
                    if (v instanceof java.time.Instant i) instants.add(i);
                });
                return List.of(Map.of("sum_cents", 0L));
            });
            when(payableMapper.selectList(any())).thenReturn(List.of());

            service.monthlyReconciliation(1L, "SUP-001", "2026-10");

            assertTrue(instants.contains(java.time.Instant.parse("2026-09-30T16:00:00Z")),
                    "月首应按 Asia/Shanghai 2026-10-01 00:00（UTC 09-30T16:00Z）");
            assertTrue(instants.contains(java.time.Instant.parse("2026-10-31T16:00:00Z")),
                    "下月界应按 Asia/Shanghai 2026-11-01 00:00（UTC 10-31T16:00Z）");
            assertFalse(instants.contains(java.time.Instant.parse("2026-10-01T00:00:00Z")),
                    "不得再使用 UTC 月界");
        }

        @Test
        void shouldRejectWithoutPermission() {
            org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "no perm"))
                    .when(permissionService).requirePermission(1L, "ops:procurement:list");
            assertThrows(ResponseStatusException.class,
                    () -> service.monthlyReconciliation(1L, "SUP-001", "2026-10"));
        }
    }

    private Supplier supplier(String id, String name) {
        Supplier s = new Supplier();
        s.setSupplierId(id);
        s.setSupplierName(name);
        return s;
    }

    private SupplierPayable payable(long amountCents, long paidCents) {
        SupplierPayable p = new SupplierPayable();
        p.setPayableId(9L);
        p.setSupplierId("SUP-001");
        p.setAmountCents(amountCents);
        p.setPaidAmountCents(paidCents);
        return p;
    }
}
