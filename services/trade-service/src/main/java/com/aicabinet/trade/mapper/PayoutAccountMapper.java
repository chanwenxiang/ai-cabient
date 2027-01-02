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

    /** 按主键查账户并加 FOR UPDATE 行锁（须在事务内调用；在途守卫/账户编辑串行化用）。 */
    default Optional<PayoutAccount> findByAccountIdForUpdate(long accountId) {
        return Optional.ofNullable(selectOne(Wrappers.<PayoutAccount>lambdaQuery()
                .eq(PayoutAccount::getAccountId, accountId)
                .last("FOR UPDATE")));
    }

    /** 按主体默认账户加 FOR UPDATE 行锁（仅 ACTIVE）。 */
    default Optional<PayoutAccount> findDefaultForUpdate(String ownerType, String ownerId) {
        return Optional.ofNullable(selectOne(Wrappers.<PayoutAccount>lambdaQuery()
                .eq(PayoutAccount::getOwnerType, ownerType)
                .eq(PayoutAccount::getOwnerId, ownerId)
                .eq(PayoutAccount::getStatus, PayoutAccountStatus.ACTIVE)
                .eq(PayoutAccount::getIsDefault, true)
                .last("LIMIT 1 FOR UPDATE")));
    }

    /** 商户端新增幂等回放：同主体同 clientRequestNo。 */
    default Optional<PayoutAccount> findByOwnerAndClientRequestNo(String ownerType, String ownerId,
                                                                  String clientRequestNo) {
        if (clientRequestNo == null || clientRequestNo.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<PayoutAccount>lambdaQuery()
                .eq(PayoutAccount::getOwnerType, ownerType)
                .eq(PayoutAccount::getOwnerId, ownerId)
                .eq(PayoutAccount::getClientRequestNo, clientRequestNo.trim())));
    }

    /**
     * 乐观锁条件更新（编辑/停用）：WHERE account_id + version，成功后 version+1。
     * 返回 0 = 并发已被改，调用方必须 409 让用户刷新（不得静默覆盖）。
     */
    @Update("""
            UPDATE payout_account
               SET account_type = #{a.accountType},
                   channel = #{a.channel},
                   account_name = #{a.accountName},
                   account_no = #{a.accountNo},
                   account_no_mask = #{a.accountNoMask},
                   is_default = #{a.isDefault},
                   status = #{a.status},
                   reviewed_by = #{a.reviewedBy},
                   updated_at = #{a.updatedAt},
                   version = COALESCE(version, 0) + 1
             WHERE account_id = #{a.accountId}
               AND COALESCE(version, 0) = #{expectedVersion}
            """)
    int updateWithVersion(@Param("a") PayoutAccount account,
                          @Param("expectedVersion") int expectedVersion);

    /** 停用条件更新：仅在 ACTIVE 且版本未变时置 DISABLED（CAS，杜绝非条件 updateById）。 */
    @Update("""
            UPDATE payout_account
               SET status = 'DISABLED',
                   is_default = false,
                   reviewed_by = #{reviewedBy},
                   updated_at = #{now},
                   version = COALESCE(version, 0) + 1
             WHERE account_id = #{accountId}
               AND status = 'ACTIVE'
               AND COALESCE(version, 0) = #{expectedVersion}
            """)
    int disableWithVersion(@Param("accountId") long accountId,
                           @Param("expectedVersion") int expectedVersion,
                           @Param("reviewedBy") Long reviewedBy,
                           @Param("now") java.time.Instant now);

    /**
     * 设默认第一步：清掉同主体同类型其他 ACTIVE 默认（须在 @Transactional 内先于 markDefaultActive 调用）。
     *
     * <p>🔴 为什么不写一条 CASE UPDATE：uk_payout_account_default 是不可延迟的部分唯一索引，
     * PG 逐行检查索引；单条 UPDATE 若先把新行置 TRUE 再置旧行 FALSE（HOT 更新改变堆物理顺序后必然发生），
     * 中间瞬间出现两行 is_default=true 即报唯一冲突回滚。在同一事务内分两条 UPDATE：
     * 其他事务 READ COMMITTED 永远看不到未提交的中间 0 默认态，且索引层绝不出现双 TRUE。
     */
    @Update("""
            UPDATE payout_account
               SET is_default = false, updated_at = NOW()
             WHERE owner_type = #{ownerType}
               AND owner_id = #{ownerId}
               AND account_type = #{accountType}
               AND status = 'ACTIVE'
               AND is_default = true
               AND account_id <> #{accountId}
            """)
    int clearDefaultExcept(@Param("ownerType") String ownerType,
                           @Param("ownerId") String ownerId,
                           @Param("accountType") String accountType,
                           @Param("accountId") long accountId);

    /** 设默认第二步：置本条 ACTIVE 账户为默认（与 clearDefaultExcept 同事务原子提交）。 */
    @Update("""
            UPDATE payout_account
               SET is_default = true, updated_at = NOW()
             WHERE account_id = #{accountId}
               AND owner_type = #{ownerType}
               AND owner_id = #{ownerId}
               AND status = 'ACTIVE'
            """)
    int markDefaultActive(@Param("ownerType") String ownerType,
                          @Param("ownerId") String ownerId,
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
