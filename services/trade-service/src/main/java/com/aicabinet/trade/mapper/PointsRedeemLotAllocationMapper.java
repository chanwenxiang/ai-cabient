package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PointsRedeemLotAllocation;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/** V621：兑换扣分批次溯源 mapper。 */
@Mapper
public interface PointsRedeemLotAllocationMapper extends BaseTradeMapper<PointsRedeemLotAllocation> {

    default List<PointsRedeemLotAllocation> findByCouponId(Long couponId) {
        return selectList(Wrappers.<PointsRedeemLotAllocation>lambdaQuery()
                .eq(PointsRedeemLotAllocation::getCouponId, couponId)
                .orderByAsc(PointsRedeemLotAllocation::getAllocationId));
    }

    /** 某会员由指定订单积分批次兑出的全部溯源行（原单退款冻结未用券用）。 */
    default List<PointsRedeemLotAllocation> findByMemberAndLotSourceRef(Long memberId, String lotSourceRef) {
        return selectList(Wrappers.<PointsRedeemLotAllocation>lambdaQuery()
                .eq(PointsRedeemLotAllocation::getMemberId, memberId)
                .eq(PointsRedeemLotAllocation::getLotSourceRef, lotSourceRef));
    }
}
