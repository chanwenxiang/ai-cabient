package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.domain.UserCoupon;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * V618（C7）：券定义编辑不追溯已发券——核销抵扣/门槛/预算预留按发券快照。
 */
class CouponSnapshotTest {

    private final CouponService service = new CouponService(
            null, null, null, null, null, null, null, null, null, null, null);

    private static CouponDefinition def(int denomination, int minSpend) {
        CouponDefinition def = new CouponDefinition();
        def.setCouponName("满50减10");
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(denomination);
        def.setMinSpendCents(minSpend);
        def.setValidityDays(30);
        return def;
    }

    @Test
    void issuedCoupon_keepsSnapshotAfterDefinitionEdited() {
        CouponDefinition def = def(1000, 5000);
        UserCoupon uc = new UserCoupon();
        CouponService.applySnapshot(uc, def);

        // 运营把定义改成面额 2000、门槛 10000（只应影响新发）
        def.setDenominationCents(2000);
        def.setMinSpendCents(10000);
        def.setCouponName("满100减20");

        assertEquals(1000, service.resolveDiscount(uc, def, 6000), "已发券仍抵 10 元");
        assertEquals(5000, CouponService.effectiveMinSpendCents(uc, def), "已发券门槛仍 50 元");
        assertEquals(1000, CouponService.effectiveDenominationCents(uc, def));
        assertEquals("满50减10", CouponService.effectiveCouponName(uc, def));
        assertEquals(1000, CouponService.snapshotBudgetReserveCents(uc, def),
                "预算释放按发券预留额，不按编辑后定义多退");
    }

    @Test
    void percentOffSnapshot_keepsPercentAfterTypeEdited() {
        CouponDefinition def = new CouponDefinition();
        def.setCouponName("9折券");
        def.setCouponType("PERCENT_OFF");
        def.setDenominationCents(0);
        def.setDiscountPercent(10);
        def.setMinSpendCents(0);
        def.setValidityDays(7);
        UserCoupon uc = new UserCoupon();
        CouponService.applySnapshot(uc, def);

        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(500);
        def.setDiscountPercent(null);

        assertEquals(1000, service.resolveDiscount(uc, def, 10000), "已发折扣券仍按 10% 抵扣");
        assertEquals(1000, CouponService.snapshotBudgetReserveCents(uc, def));
    }

    @Test
    void missingSnapshot_fallsBackToDefinition() {
        CouponDefinition def = def(1000, 5000);
        UserCoupon uc = new UserCoupon();
        assertEquals(1000, service.resolveDiscount(uc, def, 6000));
        assertEquals(5000, CouponService.effectiveMinSpendCents(uc, def));
    }
}
