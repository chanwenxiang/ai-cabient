package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.mapper.MerchantSettlementBillMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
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

import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商户管理员结算确认/异议钉测（2026-12-30 拍板）：
 * 仅商户管理员可写；确认幂等且异议处理中不可定版；
 * 异议进争议队列（ops_exception）带结算单引用、不改状态/金额、重复提出幂等。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MerchantSettlementBillMerchantReviewTest {

    static {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), MerchantSettlementBill.class);
    }

    private static final YearMonth MONTH = YearMonth.of(2026, 9);
    private static final String BILL_NO = "SB202609-M1";
    private static final Long ADMIN_ID = 7L;
    private static final Long STAFF_ID = 8L;

    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private MerchantSettlementBillMapper billRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private MerchantTeamAdminService merchantTeamAdminService;
    @Mock private MerchantPortalGuard merchantPortalGuard;

    private MerchantSettlementBillService service;

    @BeforeEach
    void setUp() {
        service = new MerchantSettlementBillService(splitRepository, billRepository,
                distributedLockService, permissionService, merchantScopeService, auditService);
        service.setOpsExceptionService(opsExceptionService);
        service.setMerchantTeamAdminService(merchantTeamAdminService);
        service.setMerchantPortalGuard(merchantPortalGuard);
        when(distributedLockService.tryLock(
                MerchantSettlementBillService.settlementBillLockKey(MONTH), 120, 5)).thenReturn(true);
        when(merchantTeamAdminService.isMerchantAdmin(ADMIN_ID)).thenReturn(true);
        when(merchantTeamAdminService.isMerchantAdmin(STAFF_ID)).thenReturn(false);
        when(opsExceptionService.hasOpen(any(), any())).thenReturn(false);
    }

    private MerchantSettlementBill bill(String status) {
        MerchantSettlementBill bill = new MerchantSettlementBill();
        bill.setMerchantId("M1");
        bill.setPeriodMonth(MONTH.atDay(1));
        bill.setBillNo(BILL_NO);
        bill.setStatus(status);
        bill.setOrderCount(3);
        bill.setGrossCents(1000);
        bill.setPlatformCents(100);
        bill.setMerchantCents(900);
        bill.setSettledCents(900);
        return bill;
    }

    private OpsExceptionDto card() {
        return new OpsExceptionDto("EX-1", "SETTLEMENT_ANOMALY", "HIGH", "OPEN",
                null, null, null, null, "商户结算单异议", "detail", null, null,
                null, null, null);
    }

    @Test
    void confirmByMerchantAdmin_adminPending_confirmsAndAuditsActor() {
        when(billRepository.selectList(any())).thenReturn(List.of(bill("PENDING")));
        when(billRepository.update(any(), any())).thenReturn(1);

        service.confirmByMerchantAdmin(ADMIN_ID, BILL_NO, 900L);

        verify(permissionService).requirePermission(ADMIN_ID, "merchant:settlements:view");
        verify(merchantPortalGuard).requireAccess(ADMIN_ID);
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLog(eq(ADMIN_ID), eq("MERCHANT_SETTLEMENT_BILL_CONFIRM"),
                eq("MERCHANT_SETTLEMENT_BILL"), eq(BILL_NO), detail.capture());
        assertTrue(detail.getValue().contains("actor=merchant_admin"), detail.getValue());

        // P1-8（2026-12-31）：确认只允许 set status/confirmed_at 两个目标列——
        // 传 patch 实体会把 primitive 金额/单数列写 0（M20 原缺陷），必须断言到 wrapper 的 SET 列。
        ArgumentCaptor<MerchantSettlementBill> entityCap = ArgumentCaptor.forClass(MerchantSettlementBill.class);
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper> wrapperCap =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(billRepository).update(entityCap.capture(), wrapperCap.capture());
        assertNull(entityCap.getValue(), "确认不得传 patch 实体（primitive 字段会被 MP 写成 0）");
        String sqlSet = wrapperCap.getValue().getSqlSet();
        assertTrue(sqlSet.contains("status="), sqlSet);
        assertTrue(sqlSet.contains("confirmed_at="), sqlSet);
        for (String col : new String[]{"order_count", "gross_cents", "platform_cents",
                "merchant_cents", "settled_cents", "pending_cents", "failed_count", "promotion_"}) {
            assertFalse(sqlSet.contains(col),
                    "确认只允许 set status/confirmed_at，不得碰 " + col + "：" + sqlSet);
        }
    }

    @Test
    void confirmByMerchantAdmin_nonAdmin_forbiddenNoWrite() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.confirmByMerchantAdmin(STAFF_ID, BILL_NO, 900L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(billRepository, never()).update(any(), any());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void confirmByMerchantAdmin_alreadyConfirmed_idempotentNoAudit() {
        when(billRepository.selectList(any())).thenReturn(List.of(bill("CONFIRMED")));

        MerchantSettlementBill result = service.confirmByMerchantAdmin(ADMIN_ID, BILL_NO, 900L);

        assertEquals("CONFIRMED", result.getStatus());
        verify(billRepository, never()).update(any(), any());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void confirm_openObjection_conflictNoWrite() {
        when(billRepository.selectList(any())).thenReturn(List.of(bill("PENDING")));
        when(opsExceptionService.hasOpen("SETTLEMENT_ANOMALY", "settle-objection:" + BILL_NO))
                .thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.confirmByMerchantAdmin(ADMIN_ID, BILL_NO, 900L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(billRepository, never()).update(any(), any());
    }

    @Test
    void object_pending_createsDisputeCardWithoutChangingBill() {
        MerchantSettlementBill bill = bill("PENDING");
        when(billRepository.selectList(any())).thenReturn(List.of(bill));
        when(opsExceptionService.report(eq("SETTLEMENT_ANOMALY"), eq("HIGH"), any(),
                eq("settle-objection:" + BILL_NO), any(), any())).thenReturn(card());

        var result = service.objectByMerchantAdmin(ADMIN_ID, BILL_NO, "商户分成少了 100 分");

        assertEquals(BILL_NO, result.billNo());
        assertEquals("PENDING", result.status());
        assertEquals("EX-1", result.exceptionId());
        assertFalse(result.alreadyOpen());
        // 不自动改账：结算单零写入，状态/金额原样
        verify(billRepository, never()).update(any(), any());
        assertEquals("PENDING", bill.getStatus());
        assertEquals(900, bill.getMerchantCents());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(opsExceptionService).report(eq("SETTLEMENT_ANOMALY"), eq("HIGH"), any(),
                eq("settle-objection:" + BILL_NO), any(), detail.capture());
        assertTrue(detail.getValue().contains("billNo=" + BILL_NO), detail.getValue());
        assertTrue(detail.getValue().contains("商户分成少了 100 分"), detail.getValue());
        assertTrue(detail.getValue().contains("不自动改账"), detail.getValue());
        verify(auditService).appendLog(eq(ADMIN_ID), eq("MERCHANT_SETTLEMENT_BILL_OBJECTION"),
                eq("MERCHANT_SETTLEMENT_BILL"), eq(BILL_NO), any());
    }

    @Test
    void object_alreadyOpen_idempotentCardButAuditsEveryObjection() {
        when(billRepository.selectList(any())).thenReturn(List.of(bill("PENDING")));
        when(opsExceptionService.hasOpen("SETTLEMENT_ANOMALY", "settle-objection:" + BILL_NO))
                .thenReturn(true);
        when(opsExceptionService.report(any(), any(), any(), any(), any(), any())).thenReturn(card());

        var result = service.objectByMerchantAdmin(ADMIN_ID, BILL_NO, "再次提出");

        assertTrue(result.alreadyOpen());
        assertEquals("EX-1", result.exceptionId());
        // 卡去重复用，但每次异议都落审计（含理由原文）：否则第二次理由被静默丢弃
        ArgumentCaptor<String> auditDetail = ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLog(eq(ADMIN_ID), eq("MERCHANT_SETTLEMENT_BILL_OBJECTION"),
                eq("MERCHANT_SETTLEMENT_BILL"), eq(BILL_NO), auditDetail.capture());
        assertTrue(auditDetail.getValue().contains("alreadyOpen=true"), auditDetail.getValue());
        assertTrue(auditDetail.getValue().contains("reason=再次提出"), auditDetail.getValue());
        verify(billRepository, never()).update(any(), any());
    }

    @Test
    void object_confirmedBill_allowedForAdjustmentPath() {
        when(billRepository.selectList(any())).thenReturn(List.of(bill("CONFIRMED")));
        when(opsExceptionService.report(any(), any(), any(), any(), any(), any())).thenReturn(card());

        var result = service.objectByMerchantAdmin(ADMIN_ID, BILL_NO, "确认后发现少算");

        assertEquals("CONFIRMED", result.status());
        verify(billRepository, never()).update(any(), any());
    }

    @Test
    void object_nonAdminOrBlankReasonOrVoided_rejectedNoCard() {
        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class,
                () -> service.objectByMerchantAdmin(STAFF_ID, BILL_NO, "理由"));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());

        ResponseStatusException blank = assertThrows(ResponseStatusException.class,
                () -> service.objectByMerchantAdmin(ADMIN_ID, BILL_NO, "  "));
        assertEquals(HttpStatus.BAD_REQUEST, blank.getStatusCode());

        when(billRepository.selectList(any())).thenReturn(List.of(bill("VOIDED")));
        ResponseStatusException voided = assertThrows(ResponseStatusException.class,
                () -> service.objectByMerchantAdmin(ADMIN_ID, BILL_NO, "理由"));
        assertEquals(HttpStatus.CONFLICT, voided.getStatusCode());

        verify(opsExceptionService, never()).report(any(), any(), any(), any(), any(), any());
    }
}
