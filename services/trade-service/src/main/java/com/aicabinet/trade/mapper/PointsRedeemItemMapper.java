package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PointsRedeemItem;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface PointsRedeemItemMapper extends BaseTradeMapper<PointsRedeemItem> {

    default List<PointsRedeemItem> findActiveOrdered() {
        return selectList(Wrappers.<PointsRedeemItem>lambdaQuery()
                // 存量小写 status 与兑换判定 equalsIgnoreCase 同口径，不静默下线
                .apply("UPPER(status) = 'ACTIVE'")
                .orderByAsc(PointsRedeemItem::getSortOrder)
                .orderByAsc(PointsRedeemItem::getItemId));
    }

    default List<PointsRedeemItem> findAllOrdered() {
        return selectList(Wrappers.<PointsRedeemItem>lambdaQuery()
                .orderByAsc(PointsRedeemItem::getSortOrder)
                .orderByAsc(PointsRedeemItem::getItemId));
    }

    PointsRedeemItem findByIdForUpdateRaw(@Param("itemId") Long itemId);

    /** 行锁读：兑换读配置与运营改配置互斥，防旧 pointsCost/perUserLimit/couponDefId 落账、
     *  及运营全字段 save 把并发 tryClaimStock 已递增的 redeemed_count 覆盖回旧值（库存复活）。 */
    default java.util.Optional<PointsRedeemItem> findByIdForUpdate(Long itemId) {
        return java.util.Optional.ofNullable(findByIdForUpdateRaw(itemId));
    }

    /** 原子扣减可兑库存，返回受影响行数（0 表示已兑完或已下架）。 */
    int tryClaimStock(@Param("itemId") Long itemId);
}
