package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** V621：增长成本拆分（默认商户全担、余数归商户、合计恒等）与券来源归因。 */
class GrowthCostLedgerServiceTest {

    @Test
    void split_defaultMerchantBearsAll() {
        var s = GrowthCostLedgerService.split(1000, 0);
        assertEquals(0, s.platformCents());
        assertEquals(1000, s.merchantCents());
    }

    @Test
    void split_platformBps_floorRemainderToMerchant() {
        var s = GrowthCostLedgerService.split(999, 3333);
        assertEquals(332, s.platformCents());
        assertEquals(667, s.merchantCents());
        assertEquals(999, s.platformCents() + s.merchantCents());
    }

    @Test
    void split_platformFull() {
        var s = GrowthCostLedgerService.split(500, 10000);
        assertEquals(500, s.platformCents());
        assertEquals(0, s.merchantCents());
    }

    @Test
    void couponSourceType_attribution() {
        assertEquals(GrowthCostLedgerService.POINTS_REDEEM_COUPON,
                GrowthCostLedgerService.couponSourceType(Map.of("points_cost", 100)));
        assertEquals(GrowthCostLedgerService.INVITE,
                GrowthCostLedgerService.couponSourceType(Map.of("source_ref", "INVITE_INVITER:1")));
        assertEquals(GrowthCostLedgerService.RECALL,
                GrowthCostLedgerService.couponSourceType(Map.of("source_ref", "RECALL:9")));
        assertEquals(GrowthCostLedgerService.PROMOTION_ACTIVITY,
                GrowthCostLedgerService.couponSourceType(Map.of()));
        assertEquals(GrowthCostLedgerService.PROMOTION_ACTIVITY,
                GrowthCostLedgerService.couponSourceType(null));
    }
}
