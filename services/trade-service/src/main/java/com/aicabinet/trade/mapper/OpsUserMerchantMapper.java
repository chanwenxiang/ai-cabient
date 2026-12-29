package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.OpsUserMerchant;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface OpsUserMerchantMapper extends BaseTradeMapper<OpsUserMerchant> {

    default List<OpsUserMerchant> findByIdUserId(Long userId) {
        return selectList(Wrappers.<OpsUserMerchant>lambdaQuery().eq(OpsUserMerchant::getUserId, userId));
    }

    /** 外部82条 8-2：账号列表整页批量取商户绑定，消除逐账号 N+1。 */
    default List<OpsUserMerchant> findByIdUserIdIn(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<OpsUserMerchant>lambdaQuery().in(OpsUserMerchant::getUserId, userIds));
    }

    default void deleteByIdUserId(Long userId) {
        delete(Wrappers.<OpsUserMerchant>lambdaQuery().eq(OpsUserMerchant::getUserId, userId));
    }

    default boolean existsByIdUserId(Long userId) {
        return selectCount(Wrappers.<OpsUserMerchant>lambdaQuery().eq(OpsUserMerchant::getUserId, userId)) > 0;
    }

    default List<OpsUserMerchant> findByMerchantIdIn(Collection<String> merchantIds) {
        if (merchantIds == null || merchantIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<OpsUserMerchant>lambdaQuery().in(OpsUserMerchant::getMerchantId, merchantIds));
    }

    /** G2-11 ⑦：按商户反查授权账号（走 idx_ops_user_merchant_merchant）。 */
    default List<OpsUserMerchant> findByMerchantId(String merchantId) {
        return selectList(Wrappers.<OpsUserMerchant>lambdaQuery()
                .eq(OpsUserMerchant::getMerchantId, merchantId)
                .orderByAsc(OpsUserMerchant::getUserId));
    }

    /** 通知只发给仍处于 ACTIVE 状态的操作员；停用/注销账号即使保留旧绑定也不收资金信息。 */
    @Select("""
            SELECT o.* FROM ops_user_merchant o
            JOIN user_info u ON u.user_id = o.user_id
            WHERE o.merchant_id = #{merchantId}
              AND u.status = 'ACTIVE'
              AND u.is_deleted = false
            ORDER BY o.user_id
            """)
    List<OpsUserMerchant> findActiveByMerchantId(String merchantId);

    /** G2-11 ⑦：单行回收——只摘掉这一条绑定，不动同账号的其它商户。 */
    default void deleteByIdUserIdAndMerchantId(Long userId, String merchantId) {
        delete(Wrappers.<OpsUserMerchant>lambdaQuery()
                .eq(OpsUserMerchant::getUserId, userId)
                .eq(OpsUserMerchant::getMerchantId, merchantId));
    }
}
