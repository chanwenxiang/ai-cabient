package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.SettlementPayee;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface SettlementPayeeMapper extends BaseTradeMapper<SettlementPayee> {
    SettlementPayee findByIdForUpdateRaw(@Param("payeeId") Long payeeId);

    default Optional<SettlementPayee> findByIdForUpdate(Long payeeId) {
        return Optional.ofNullable(findByIdForUpdateRaw(payeeId));
    }

    default List<SettlementPayee> search(String category, String status, String keyword) {
        // LIKE 通配符转义：keyword=%/_ 不得变成全表匹配（PostgreSQL 默认转义符为反斜杠）。
        String q = keyword == null || keyword.isBlank() ? null
                : keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return selectList(Wrappers.<SettlementPayee>lambdaQuery()
                .eq(category != null && !category.isBlank(), SettlementPayee::getCategory, category)
                .eq(status != null && !status.isBlank(), SettlementPayee::getStatus, status)
                .and(q != null, w -> w.like(SettlementPayee::getPayeeName, q)
                        .or().like(SettlementPayee::getContactName, q)
                        .or().like(SettlementPayee::getContactPhone, q))
                .orderByDesc(SettlementPayee::getPayeeId));
    }
}
