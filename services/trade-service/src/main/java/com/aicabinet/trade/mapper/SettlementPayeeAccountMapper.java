package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.SettlementPayeeAccount;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Optional;

@Mapper
public interface SettlementPayeeAccountMapper extends BaseTradeMapper<SettlementPayeeAccount> {
    SettlementPayeeAccount findByIdForUpdateRaw(@Param("accountId") Long accountId);

    default Optional<SettlementPayeeAccount> findByIdForUpdate(Long accountId) {
        return Optional.ofNullable(findByIdForUpdateRaw(accountId));
    }

    default List<SettlementPayeeAccount> findByPayeeId(Long payeeId) {
        return selectList(Wrappers.<SettlementPayeeAccount>lambdaQuery()
                .eq(SettlementPayeeAccount::getPayeeId, payeeId)
                .orderByDesc(SettlementPayeeAccount::getIsDefault)
                .orderByAsc(SettlementPayeeAccount::getAccountId));
    }

    default List<SettlementPayeeAccount> findByPayeeIds(java.util.Collection<Long> payeeIds) {
        if (payeeIds == null || payeeIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<SettlementPayeeAccount>lambdaQuery()
                .in(SettlementPayeeAccount::getPayeeId, payeeIds)
                .orderByDesc(SettlementPayeeAccount::getIsDefault)
                .orderByAsc(SettlementPayeeAccount::getAccountId));
    }

    default Optional<SettlementPayeeAccount> findDefault(Long payeeId) {
        return Optional.ofNullable(selectOne(Wrappers.<SettlementPayeeAccount>lambdaQuery()
                .eq(SettlementPayeeAccount::getPayeeId, payeeId)
                .eq(SettlementPayeeAccount::getIsDefault, true)
                .eq(SettlementPayeeAccount::getStatus, "ACTIVE")
                .last("LIMIT 1")));
    }

    @Update("UPDATE settlement_payee_account SET is_default = false, updated_at = NOW() "
            + "WHERE payee_id = #{payeeId} AND is_default = true")
    int clearDefault(@Param("payeeId") Long payeeId);
}
