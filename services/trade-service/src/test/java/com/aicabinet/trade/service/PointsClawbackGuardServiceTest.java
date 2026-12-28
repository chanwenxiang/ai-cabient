package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.aicabinet.trade.domain.PointsRedeemLotAllocation;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.PointsRedeemLotAllocationMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/** V621：原单退款冻结该单积分兑出的未用券；已核销券不冻（待扣兜底）。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PointsClawbackGuardServiceTest {

    static {
        // 纯 Mockito 环境不启动 MyBatis，freezeUnusedRedeemCouponsFromOrder 内
        // Wrappers.<UserCoupon>lambdaUpdate() 需要 TableInfo 列缓存（不依赖同 JVM 其他测试先跑）。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                UserCoupon.class);
    }

    @Mock PointsRedeemLotAllocationMapper allocationRepository;
    @Mock UserCouponMapper userCouponRepository;
    private PointsClawbackGuardService service;

    @BeforeEach
    void setUp() {
        service = new PointsClawbackGuardService(allocationRepository, userCouponRepository);
    }

    private static PointsRedeemLotAllocation alloc(long couponId, int points) {
        PointsRedeemLotAllocation a = new PointsRedeemLotAllocation();
        a.setCouponId(couponId);
        a.setMemberId(1L);
        a.setPoints(points);
        a.setLotSourceRef("ORDER-9");
        return a;
    }

    private static UserCoupon coupon(long id, String status, int pointsCost) {
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(id);
        uc.setStatus(status);
        uc.setPointsCost(pointsCost);
        return uc;
    }

    @Test
    void freeze_unusedCoupon_creditsPointsCost_usedCouponSkipped() {
        when(allocationRepository.findByMemberAndLotSourceRef(1L, "ORDER-9"))
                .thenReturn(List.of(alloc(10L, 60), alloc(10L, 40), alloc(11L, 50)));
        when(userCouponRepository.selectById(10L)).thenReturn(coupon(10L, "UNUSED", 100));
        when(userCouponRepository.selectById(11L)).thenReturn(coupon(11L, "USED", 50));
        when(userCouponRepository.update(any(), any())).thenReturn(1);

        int credit = service.freezeUnusedRedeemCouponsFromOrder(1L, "ORDER-9");

        assertEquals(100, credit, "未用券整张冻结抵偿其积分成本，已核销券不冻");
    }

    /** points_cost 存量为空：按溯源行合计抵偿，避免冻券 + 全额待扣双罚。 */
    @Test
    void freeze_nullPointsCost_creditsAllocationSum() {
        when(allocationRepository.findByMemberAndLotSourceRef(1L, "ORDER-9"))
                .thenReturn(List.of(alloc(10L, 60), alloc(10L, 40)));
        UserCoupon uc = coupon(10L, "UNUSED", 0);
        uc.setPointsCost(null);
        when(userCouponRepository.selectById(10L)).thenReturn(uc);
        when(userCouponRepository.update(any(), any())).thenReturn(1);

        assertEquals(100, service.freezeUnusedRedeemCouponsFromOrder(1L, "ORDER-9"));
    }

    @Test
    void freeze_noAllocations_zeroCredit() {
        when(allocationRepository.findByMemberAndLotSourceRef(1L, "ORDER-9"))
                .thenReturn(List.of());
        assertEquals(0, service.freezeUnusedRedeemCouponsFromOrder(1L, "ORDER-9"));
    }
}
