package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.domain.PayoutAccountStatus;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Optional;

@Mapper
public interface PayoutAccountMapper extends BaseTradeMapper<PayoutAccount> {

    /** 某主体的全部账户（含停用），默认账户排最前。 */
    default List<PayoutAccount> findByOwner(String ownerType, String ownerId) {
        return selectList(Wrappers.<PayoutAccount>lambdaQuery()
                .eq(PayoutAccount::getOwnerType, ownerType)
                .eq(PayoutAccount::getOwnerId, ownerId)
                .orderByDesc(PayoutAccount::getIsDefault)
                .orderByDesc(PayoutAccount::getAccountId));
    }

    /** 某主体的可用（ACTIVE）账户。 */
    default List<PayoutAccount> findActiveByOwner(String ownerType, String ownerId) {
        return selectList(Wrappers.<PayoutAccount>lambdaQuery()
                .eq(PayoutAccount::getOwnerType, ownerType)
                .eq(PayoutAccount::getOwnerId, ownerId)
                .eq(PayoutAccount::getStatus, PayoutAccountStatus.ACTIVE)
                .orderByDesc(PayoutAccount::getIsDefault)
                .orderByAsc(PayoutAccount::getAccountId));
    }

    /**
     * 取默认账户（只认显式默认标记，无默认返回 empty 由上层 fail-closed）。
     */
    default Optional<PayoutAccount> findDefault(String ownerType, String ownerId) {
        // 只认显式默认标记：无默认时静默回落最早可用账户会把钱打到未经确认的
        // 收款人（停用默认已同事务晋升下一个，建户首个强制默认，无默认只剩
        // 历史/手工数据，应 fail-closed 提示先设默认）。
        return findActiveByOwner(ownerType, ownerId).stream()
                .filter(a -> Boolean.TRUE.equals(a.getIsDefault()))
                .findFirst();
    }

    /** 同渠道同掩码候选账户（单收款人拆账户限额聚合的候选集，含停用行）。 */
    default List<PayoutAccount> findByChannelAndMask(String channel, String accountNoMask) {
        return selectList(Wrappers.<PayoutAccount>lambdaQuery()
                .eq(PayoutAccount::getChannel, channel)
                .eq(PayoutAccount::getAccountNoMask, accountNoMask));
    }

    default Optional<PayoutAccount> findByAccountId(long accountId) {
        return Optional.ofNullable(selectById(accountId));
    }

    /**
     * 设默认账户：先把同主体同类型的其他默认全部取消，再置本条为默认。
     *
     * <p>用一次 UPDATE 完成两步，避免「先清后置」中间态被并发读看到 0 个默认。
     * DB 部分唯一索引是最终防线，这里只是让常态路径不撞约束。
     */
    @Update("""
            UPDATE payout_account
               SET is_default = CASE WHEN account_id = #{accountId} THEN TRUE ELSE FALSE END,
                   updated_at = NOW()
             WHERE owner_type = #{ownerType}
               AND owner_id = #{ownerId}
               AND account_type = #{accountType}
               AND status = 'ACTIVE'
            """)
    int switchDefault(@Param("ownerType") String ownerType,
                      @Param("ownerId") String ownerId,
                      @Param("accountType") String accountType,
                      @Param("accountId") long accountId);

    /**
     * 该主体该类型是否已存在其他账户（用于「新增时是否要校验重复」）。
     */
    default boolean existsByOwnerAndType(String ownerType, String ownerId, String accountType) {
        return selectCount(Wrappers.<PayoutAccount>lambdaQuery()
                .eq(PayoutAccount::getOwnerType, ownerType)
                .eq(PayoutAccount::getOwnerId, ownerId)
                .eq(PayoutAccount::getAccountType, accountType)) > 0;
    }

    /** 幂等键是否已被占用（同一笔打款不允许两个单号）。 */
    @Select("SELECT COUNT(1) FROM merchant_withdraw_request WHERE idem_key = #{idemKey}")
    int countByIdemKey(@Param("idemKey") String idemKey);
}
