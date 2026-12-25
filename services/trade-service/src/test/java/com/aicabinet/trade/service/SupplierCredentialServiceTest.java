package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** V612 供应商证照闸判定：有效/临期告警/宽限告警/硬拦。 */
class SupplierCredentialServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);

    private Supplier supplier(String biz, String food, LocalDate validUntil, LocalDate grace) {
        Supplier s = new Supplier();
        s.setSupplierId("SUP1");
        s.setSupplierName("测试供应商");
        s.setBusinessLicenseNo(biz);
        s.setFoodBusinessLicenseNo(food);
        s.setLicenseValidUntil(validUntil);
        s.setCredentialGraceUntil(grace);
        return s;
    }

    @Test
    void validLongTerm_ok() {
        assertEquals(SupplierCredentialService.Verdict.OK,
                SupplierCredentialService.evaluate(
                        supplier("9131", "JY131", TODAY.plusDays(90), null), TODAY));
    }

    @Test
    void expiringWithin30Days_warns() {
        assertEquals(SupplierCredentialService.Verdict.EXPIRING_SOON,
                SupplierCredentialService.evaluate(
                        supplier("9131", "JY131", TODAY.plusDays(30), null), TODAY));
        assertEquals(SupplierCredentialService.Verdict.OK,
                SupplierCredentialService.evaluate(
                        supplier("9131", "JY131", TODAY.plusDays(31), null), TODAY));
    }

    @Test
    void missingCredentialInGrace_warnsNotBlocked() {
        assertEquals(SupplierCredentialService.Verdict.GRACE_WARN,
                SupplierCredentialService.evaluate(
                        supplier(null, null, null, TODAY.plusDays(30)), TODAY));
    }

    @Test
    void missingCredentialAfterGrace_blocked() {
        assertEquals(SupplierCredentialService.Verdict.BLOCKED,
                SupplierCredentialService.evaluate(
                        supplier(null, null, null, TODAY.minusDays(1)), TODAY));
        // 新建供应商无宽限
        assertEquals(SupplierCredentialService.Verdict.BLOCKED,
                SupplierCredentialService.evaluate(supplier(null, null, null, null), TODAY));
    }

    @Test
    void expiredLicense_blockedWithoutGrace() {
        assertEquals(SupplierCredentialService.Verdict.BLOCKED,
                SupplierCredentialService.evaluate(
                        supplier("9131", "JY131", TODAY.minusDays(1), null), TODAY));
    }

    @Test
    void assertInboundAllowed_blockedThrowsAndAlerts() {
        OpsExceptionService ops = mock(OpsExceptionService.class);
        SupplierCredentialService svc = new SupplierCredentialService(null, ops);
        Supplier s = supplier(null, null, null, null);
        // 用真实今天判定：无证照无宽限恒 BLOCKED
        assertThrows(ResponseStatusException.class, () -> svc.assertInboundAllowed(s));
        verify(ops).report(eq("SUPPLIER_CREDENTIAL"), eq("HIGH"), any(), any(), any(), any());
    }
}
