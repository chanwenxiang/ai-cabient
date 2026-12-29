package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MerchantFeeLedger;
import com.aicabinet.trade.mapper.MerchantFeeLedgerMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 审计 2026-12 §11（权限缺陷 #3）：费用台账 list 此前不收 operatorId、不做商户范围下推，
 * 任何持 {@code ops:merchant-withdraw:list} 的域受限账号不传 merchantId 就能读**全平台**商户的费用台账。
 *
 * <p>钉的是「传给 Mapper 的是什么范围」（同 {@code OpsWarehouseScopePushdownTest} 的范式），
 * 而不是只钉「没抛异常」——把范围解析改回 null 或原始字符串都会红。
 */
@ExtendWith(MockitoExtension.class)
class MerchantFeeLedgerServiceTest {

    static {
        // LambdaQueryWrapper 的 lambda 缓存需先初始化表信息（同 RefundRetrySchedulerTest 的写法）。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                MerchantFeeLedger.class);
    }

    private static final long OPERATOR = 100000003L;

    @Mock private MerchantFeeLedgerMapper feeLedgerMapper;
    @Mock private MerchantDailyIncomeNotifyScheduler dailyIncomeScheduler;
    @Mock private AdminAuditService auditService;
    @Mock private MerchantScopeService merchantScopeService;

    private MerchantFeeLedgerService service;

    @BeforeEach
    void setUp() {
        service = new MerchantFeeLedgerService(
                feeLedgerMapper, dailyIncomeScheduler, auditService, merchantScopeService);
    }

    @Test
    @DisplayName("域受限账号不传 merchantId：按 allowedMerchantIds 下推，只看范围内商户")
    void list_scopedOperatorWithoutMerchantId_pushesDownAllowedMerchants() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedMerchantIds(OPERATOR)).thenReturn(Set.of("M-1", "M-2"));
        when(feeLedgerMapper.selectPage(any(), any()))
                .thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 100));

        service.list(OPERATOR, null, null, null);

        var wrapper = captureWrapper();
        String sql = wrapper.getSqlSegment(); // MP 3.5.5 参数惰性 format：先触发才有 paramNameValuePairs
        assertTrue(sql.contains("merchant_id"),
                "范围账号必须带商户谓词，否则拿到的是全平台台账：" + sql);
        var params = wrapper.getParamNameValuePairs().values();
        // MP 既可能逐值入参，也可能整集合入参（版本差异）——两种都认。
        boolean pushed = params.containsAll(List.of("M-1", "M-2"))
                || params.stream().anyMatch(v -> v instanceof java.util.Collection<?> c
                        && c.containsAll(List.of("M-1", "M-2")));
        assertTrue(pushed, "IN 的值必须是范围内商户：" + params);
    }

    @Test
    @DisplayName("零范围账号：直接空表，不查库（deny-by-default，不是全量）")
    void list_zeroScopeReturnsEmptyWithoutQuery() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedMerchantIds(OPERATOR)).thenReturn(Set.of());

        assertTrue(service.list(OPERATOR, null, null, null).isEmpty());
        verifyNoInteractions(feeLedgerMapper);
    }

    @Test
    @DisplayName("指名范围外商户：与 settle 同源判据 403，且不查库（不静默返回空表）")
    void list_namedOutOfScopeMerchantIsDenied() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(merchantScopeService).requireMerchantAccess(OPERATOR, "M-OTHER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.list(OPERATOR, "M-OTHER", null, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(feeLedgerMapper);
    }

    @Test
    @DisplayName("全局账号：不加商户谓词（保持旧行为）")
    void list_globalOperatorKeepsUnfiltered() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(true);
        when(feeLedgerMapper.selectPage(any(), any()))
                .thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 100));

        service.list(OPERATOR, null, null, null);

        assertFalse(captureWrapper().getSqlSegment().contains("merchant_id"),
                "全局账号不应被范围谓词收窄");
        verify(merchantScopeService, never()).allowedMerchantIds(any());
    }

    @Test
    @DisplayName("列表 status 非法值 400，不静默返回空表")
    void list_invalidStatusIsBadRequest() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.list(OPERATOR, null, "BAD", null));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verifyNoInteractions(feeLedgerMapper);
    }

    @Test
    @DisplayName("结清依据必填：空白直调 400 且不落 CAS")
    void settle_blankRemarkIsBadRequest() {
        MerchantFeeLedger row = new MerchantFeeLedger();
        row.setLedgerId(1L);
        row.setMerchantId("M-1");
        row.setStatus("PENDING");
        when(feeLedgerMapper.selectById(1L)).thenReturn(row);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.settle(OPERATOR, 1L, "  "));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(feeLedgerMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("月账单费用汇总只计 PENDING/SETTLED，VOIDED 不得再扣一遍")
    void sumAmount_excludesVoided() {
        MerchantFeeLedgerMapper mapper = org.mockito.Mockito.mock(
                MerchantFeeLedgerMapper.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        MerchantFeeLedger a = new MerchantFeeLedger();
        a.setAmountCents(100L);
        MerchantFeeLedger b = new MerchantFeeLedger();
        b.setAmountCents(200L);
        when(mapper.selectList(any())).thenReturn(List.of(a, b));
        long sum = mapper.sumAmountByMerchantsAndTypeAndMonth(List.of("M-1"), "DATA",
                java.time.LocalDate.of(2026, 9, 1), java.time.LocalDate.of(2026, 9, 30));
        assertEquals(300L, sum);
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<MerchantFeeLedger>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(mapper).selectList(captor.capture());
        var wrapper = (com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<MerchantFeeLedger>)
                captor.getValue();
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("status"), "汇总必须带状态谓词排除 VOIDED：" + sql);
        var params = wrapper.getParamNameValuePairs().values();
        assertTrue(params.containsAll(List.of("PENDING", "SETTLED"))
                || params.stream().anyMatch(v -> v instanceof java.util.Collection<?> c
                        && c.containsAll(List.of("PENDING", "SETTLED"))),
                "状态谓词须为 PENDING/SETTLED：" + params);
    }

    @SuppressWarnings("unchecked")
    private com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<MerchantFeeLedger> captureWrapper() {
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<MerchantFeeLedger>> captor =
                (ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<MerchantFeeLedger>>)
                        (ArgumentCaptor<?>) ArgumentCaptor.forClass(
                                com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(feeLedgerMapper).selectPage(any(), captor.capture());
        return (com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<MerchantFeeLedger>)
                captor.getValue();
    }
}
