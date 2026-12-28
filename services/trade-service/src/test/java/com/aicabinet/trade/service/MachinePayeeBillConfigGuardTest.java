package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MachinePayeeBill;
import com.aicabinet.trade.domain.MachinePositionConfig;
import com.aicabinet.trade.mapper.MachinePayeeBillMapper;
import com.aicabinet.trade.mapper.MachinePositionConfigMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA-090：机器账单点位配置（按柜长期生效，出账时 gmv×bps/10000 直接成应付）。
 * 同时钉住「MP updateById 跳 null ⇒ 省略字段是保持原值」这条语义没被校验顺手破坏
 * （lessons #384）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MachinePayeeBillConfigGuardTest {

    @Mock private MachinePositionConfigMapper configMapper;
    @Mock private MachinePayeeBillMapper billMapper;
    @Mock private com.aicabinet.trade.mapper.CabinetOrderMapper orderMapper;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private SettlementPayeeService settlementPayeeService;

    private MachinePayeeBillService service;

    @Mock private AdminAuditService adminAuditService;

    @BeforeEach
    void setUp() {
        service = new MachinePayeeBillService(configMapper, billMapper, orderMapper, adminAuditService,
                merchantScopeService, settlementPayeeService);
        when(settlementPayeeService.resolveForOffline(41L, 42L, null, null, "DEV-1"))
                .thenReturn(new SettlementPayeeService.OfflinePayeeSnapshot(
                        41L, 42L, "场地方", "场地方", "****5678", "BANK"));
        when(configMapper.selectById("DEV-1")).thenReturn(null);
    }

    private static final java.time.Instant PAID_AT = java.time.Instant.parse("2026-10-31T02:00:00Z");

    private static com.aicabinet.common.dto.OfflineSettlementRequest offlineRequest() {
        return new com.aicabinet.common.dto.OfflineSettlementRequest(
                41L, 42L, "V1", PAID_AT, "线下转账");
    }

    private MachinePositionConfig cfg(int shareBps, String type, long electric, int enabled, String payee) {
        MachinePositionConfig c = new MachinePositionConfig();
        c.setShareBps(shareBps);
        c.setElectricType(type);
        c.setElectricAmountCents(electric);
        c.setEnabled(enabled);
        c.setPayeeName(payee);
        return c;
    }

    @Test
    void shareBps_aboveFull_rejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.saveConfig(9L, "DEV-1", cfg(50_000, "NONE", 0L, 1, "张三")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("shareBps"), ex.getReason());
        verify(configMapper, never()).insert(any());
    }

    @Test
    void enabledJunk_rejected() {
        // generateMonthly 只筛 enabled=1，写 2 = 整柜从出账面消失
        assertEquals("enabled 只能是 0/1",
                assertThrows(ResponseStatusException.class,
                        () -> service.saveConfig(9L, "DEV-1", cfg(0, "NONE", 0L, 2, "张三"))).getReason());
    }

    @Test
    void electricTypeOutsideVocabulary_rejected() {
        assertThrows(ResponseStatusException.class,
                () -> service.saveConfig(9L, "DEV-1", cfg(0, "METERED", 100L, 1, "张三")));
    }

    @Test
    void missingPayeeName_rejectedAsFourHundredNotNineteenCharError() {
        // 列是 NOT NULL（V356），原来只会撞成没有字段名的泛化 409
        assertEquals("payeeName 必填（场地方收款人）",
                assertThrows(ResponseStatusException.class,
                        () -> service.saveConfig(9L, "DEV-1", cfg(0, "NONE", 0L, 1, "  "))).getReason());
    }

    @Test
    void oversizePayeeName_rejected() {
        assertThrows(ResponseStatusException.class,
                () -> service.saveConfig(9L, "DEV-1", cfg(0, "NONE", 0L, 1, "名".repeat(65))));
    }

    @Test
    void validConfig_normalizedAndPersisted() {
        service.saveConfig(9L, "DEV-1", cfg(120, "fixed", 8_000L, 1, " 张三 "));
        ArgumentCaptor<MachinePositionConfig> cap = ArgumentCaptor.forClass(MachinePositionConfig.class);
        verify(configMapper).insert(cap.capture());
        assertEquals("FIXED", cap.getValue().getElectricType());
        assertEquals("张三", cap.getValue().getPayeeName());
        assertEquals(120, cap.getValue().getShareBps());
    }

    @Test
    void omittedFieldsAreNotCoercedToZero() {
        // MP 的 updateById 跳过 null：PUT 只带 payeeName 时，其余列必须原样保持
        MachinePositionConfig partial = new MachinePositionConfig();
        partial.setPayeeName("张三");
        service.saveConfig(9L, "DEV-1", partial);
        ArgumentCaptor<MachinePositionConfig> cap = ArgumentCaptor.forClass(MachinePositionConfig.class);
        verify(configMapper).insert(cap.capture());
        assertEquals(null, cap.getValue().getShareBps());
        assertEquals(null, cap.getValue().getEnabled());
        assertEquals(null, cap.getValue().getElectricType());
    }


    @Test
    void settle_idempotentOnAlreadySettled_noDuplicateAudit() {
        MachinePayeeBill settled = new MachinePayeeBill();
        settled.setBillId(7L);
        settled.setDeviceId("DEV-1");
        settled.setBillMonth("2026-10");
        settled.setStatus("SETTLED");
        when(billMapper.findByIdForUpdateRaw(7L)).thenReturn(settled);

        service.settle(9L, 7L, offlineRequest());

        verify(billMapper, never()).updateById(any());
        verify(adminAuditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void settle_alreadySettledWithDifferentVoucher_rejected() {
        MachinePayeeBill settled = new MachinePayeeBill();
        settled.setBillId(7L);
        settled.setDeviceId("DEV-1");
        settled.setBillMonth("2026-10");
        settled.setStatus("SETTLED");
        settled.setPayeeId(41L);
        settled.setPayeeAccountId(42L);
        settled.setVoucherNo("V1");
        settled.setPaidAt(PAID_AT);
        when(billMapper.findByIdForUpdateRaw(7L)).thenReturn(settled);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.settle(9L, 7L, new com.aicabinet.common.dto.OfflineSettlementRequest(
                        41L, 42L, "V2", PAID_AT, null)));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(billMapper, never()).updateById(any());
        verify(adminAuditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void settle_usesRowLockRead_notPlainSelectById() {
        MachinePayeeBill bill = new MachinePayeeBill();
        bill.setBillId(8L);
        bill.setDeviceId("DEV-1");
        bill.setBillMonth("2026-10");
        bill.setStatus("PENDING");
        when(billMapper.findByIdForUpdateRaw(8L)).thenReturn(bill);

        service.settle(9L, 8L, offlineRequest());

        // R16-MA-175：读必须走 FOR UPDATE 行锁（并发双击结清的竞态收口）
        verify(billMapper).findByIdForUpdateRaw(8L);
        verify(billMapper, never()).selectById(8L);
        verify(billMapper).updateById(bill);
        assertEquals("SETTLED", bill.getStatus());
        assertEquals(41L, bill.getPayeeId());
        assertEquals("****5678", bill.getAccountNoMaskSnapshot());
        assertEquals("V1", bill.getVoucherNo());
        assertEquals(PAID_AT, bill.getPaidAt());
    }

    @Test
    void saveConfig_takesConfigRowLockBeforeInsertOrUpdate() {
        // setUp 已 stub selectById("DEV-1")=null → insert 分支
        service.saveConfig(9L, "DEV-1", cfg(100, "NONE", 0L, 1, "张三"));

        // R16-MA-175：insert-or-update 前必须先拿配置行锁（并发双保存的竞态收口）
        verify(configMapper).findByIdForUpdateRaw("DEV-1");
        verify(configMapper).insert(any(MachinePositionConfig.class));
    }

    @Test
    void generateMonthly_usesNetGmvIncludingPartialRefundedAndDeductingRefundsOnPaid() {
        MachinePositionConfig c = cfg(1000, "NONE", 0L, 1, "场地方");
        c.setDeviceId("DEV-1");
        when(configMapper.selectList(any())).thenReturn(java.util.List.of(c));
        when(billMapper.selectCount(any())).thenReturn(0L);

        com.aicabinet.trade.domain.CabinetOrder partial = new com.aicabinet.trade.domain.CabinetOrder();
        partial.setStatus("PARTIAL_REFUNDED");
        partial.setPaidAmountCents(10_000);
        partial.setTotalAmountCents(8_000);
        partial.setRefundedCents(2_000);

        com.aicabinet.trade.domain.CabinetOrder paidWithAmountRefund = new com.aicabinet.trade.domain.CabinetOrder();
        paidWithAmountRefund.setStatus("PAID");
        paidWithAmountRefund.setPaidAmountCents(5_000);
        paidWithAmountRefund.setTotalAmountCents(5_000);
        paidWithAmountRefund.setRefundedCents(1_000);

        com.aicabinet.trade.domain.CabinetOrder fullyRefunded = new com.aicabinet.trade.domain.CabinetOrder();
        fullyRefunded.setStatus("REFUNDED");
        fullyRefunded.setPaidAmountCents(3_000);
        fullyRefunded.setRefundedCents(3_000);

        when(orderMapper.findByDeviceIdAndCreatedAtBetween(any(), any(), any()))
                .thenReturn(java.util.List.of(partial, paidWithAmountRefund, fullyRefunded));

        int created = service.generateMonthly(java.time.YearMonth.of(2026, 10));

        assertEquals(1, created);
        ArgumentCaptor<MachinePayeeBill> cap = ArgumentCaptor.forClass(MachinePayeeBill.class);
        verify(billMapper).insert(cap.capture());
        // 净 GMV = (10000 - 2000) + (5000 - 1000) + 0 = 12000；10% 分成 = 1200
        assertEquals(12_000L, cap.getValue().getGmvCents());
        assertEquals(1_200L, cap.getValue().getAmountCents());
    }

    @Test
    void generateMonthly_operatorScoped_onlyGeneratesAllowedDevices() {
        MachinePositionConfig inScope = cfg(0, "FIXED", 5_000L, 1, "甲");
        inScope.setDeviceId("DEV-IN");
        MachinePositionConfig outScope = cfg(0, "FIXED", 5_000L, 1, "乙");
        outScope.setDeviceId("DEV-OUT");
        when(merchantScopeService.allowedDeviceIds(9L)).thenReturn(java.util.Set.of("DEV-IN"));
        when(configMapper.selectList(any())).thenReturn(java.util.List.of(inScope, outScope));
        when(billMapper.selectCount(any())).thenReturn(0L);

        int created = service.generateMonthly(9L, java.time.YearMonth.of(2026, 10));

        assertEquals(1, created);
        ArgumentCaptor<MachinePayeeBill> cap = ArgumentCaptor.forClass(MachinePayeeBill.class);
        verify(billMapper).insert(cap.capture());
        assertEquals("DEV-IN", cap.getValue().getDeviceId());
    }

    @Test
    void controllerGenerate_rejectsCurrentUnfinishedMonth() {
        com.aicabinet.trade.api.OpsMachinePayeeBillController controller =
                new com.aicabinet.trade.api.OpsMachinePayeeBillController(service);
        String current = java.time.YearMonth.now(com.aicabinet.trade.support.ScheduleZones.ZONE).toString();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.generate(current));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(configMapper, never()).selectList(any());
    }

    /** VOID 账单不可结清：原实现只拦 SETTLED，作废单可被付款登记直接复活成 SETTLED。 */
    @Test
    void settle_voidBill_rejected() {
        MachinePayeeBill voided = new MachinePayeeBill();
        voided.setBillId(10L);
        voided.setDeviceId("DEV-1");
        voided.setStatus("VOID");
        when(billMapper.findByIdForUpdateRaw(10L)).thenReturn(voided);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.settle(9L, 10L, offlineRequest()));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(billMapper, never()).updateById(any());
    }

    /** 审计 §10#71：作废前置条件——已结清的账单不可作废（钱已付出）。 */
    @Test
    void voidBill_settledBill_rejected() {
        MachinePayeeBill settled = new MachinePayeeBill();
        settled.setBillId(9L);
        settled.setDeviceId("DEV-1");
        settled.setStatus("SETTLED");
        when(billMapper.findByIdForUpdateRaw(9L)).thenReturn(settled);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.voidBill(9L, 9L, "费率配错"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(billMapper, never()).updateById(any());
    }

    /** 审计 §10#71：作废后重出账复用同一行（唯一索引），按当前配置重算并复活为 PENDING。 */
    @Test
    void generateMonthly_revivesVoidRowInsteadOfInserting() {
        MachinePositionConfig c = cfg(1000, "NONE", 0L, 1, "场地方");
        c.setDeviceId("DEV-1");
        when(configMapper.selectList(any())).thenReturn(java.util.List.of(c));
        MachinePayeeBill voided = new MachinePayeeBill();
        voided.setBillId(11L);
        voided.setDeviceId("DEV-1");
        voided.setBillMonth("2026-10");
        voided.setFeeType("SHARE");
        voided.setStatus("VOID");
        voided.setAmountCents(999L);
        when(billMapper.selectOne(any())).thenReturn(voided);

        com.aicabinet.trade.domain.CabinetOrder paid = new com.aicabinet.trade.domain.CabinetOrder();
        paid.setStatus("PAID");
        paid.setPaidAmountCents(10_000);
        paid.setTotalAmountCents(10_000);
        when(orderMapper.findByDeviceIdAndCreatedAtBetween(any(), any(), any()))
                .thenReturn(java.util.List.of(paid));

        when(billMapper.update(any(), any())).thenReturn(1);
        int created = service.generateMonthly(java.time.YearMonth.of(2026, 10));

        assertEquals(1, created);
        verify(billMapper, never()).insert(any(MachinePayeeBill.class));
        // 复活走 CAS（限定仍 VOID），防并发结清后被整行写回 PENDING
        verify(billMapper).update(any(), any());
        assertEquals("PENDING", voided.getStatus());
        assertEquals(1_000L, voided.getAmountCents());
        assertEquals(10_000L, voided.getGmvCents());
    }

    /** 审计 §10#71：单柜异常不阻断整批（原本一个异常就中断循环，留半批）。 */
    @Test
    void generateMonthly_singleDeviceFailureDoesNotAbortBatch() {
        MachinePositionConfig bad = cfg(1000, "NONE", 0L, 1, "甲");
        bad.setDeviceId("DEV-BAD");
        MachinePositionConfig good = cfg(1000, "NONE", 0L, 1, "乙");
        good.setDeviceId("DEV-GOOD");
        when(configMapper.selectList(any())).thenReturn(java.util.List.of(bad, good));
        when(orderMapper.findByDeviceIdAndCreatedAtBetween(org.mockito.ArgumentMatchers.eq("DEV-BAD"), any(), any()))
                .thenThrow(new IllegalStateException("boom"));
        com.aicabinet.trade.domain.CabinetOrder paid = new com.aicabinet.trade.domain.CabinetOrder();
        paid.setStatus("PAID");
        paid.setPaidAmountCents(10_000);
        paid.setTotalAmountCents(10_000);
        when(orderMapper.findByDeviceIdAndCreatedAtBetween(org.mockito.ArgumentMatchers.eq("DEV-GOOD"), any(), any()))
                .thenReturn(java.util.List.of(paid));

        int created = service.generateMonthly(java.time.YearMonth.of(2026, 10));

        assertEquals(1, created);
        ArgumentCaptor<MachinePayeeBill> cap = ArgumentCaptor.forClass(MachinePayeeBill.class);
        verify(billMapper).insert(cap.capture());
        assertEquals("DEV-GOOD", cap.getValue().getDeviceId());
    }
}
