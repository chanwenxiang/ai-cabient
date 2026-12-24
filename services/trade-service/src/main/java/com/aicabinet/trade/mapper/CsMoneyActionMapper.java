package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.CsMoneyAction;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CsMoneyActionMapper extends BaseTradeMapper<CsMoneyAction> {

    /** 计入日累计的状态（防拆单：待审批/已批准未执行同样占用额度）。 */
    List<String> DAILY_COUNTED_STATUSES =
            List.of("RESERVED", "PENDING_APPROVAL", "APPROVED", "EXECUTED");

    default long sumDailyCents(Long operatorId, Instant fromInclusive, Instant toExclusive) {
        List<CsMoneyAction> rows = selectList(Wrappers.<CsMoneyAction>lambdaQuery()
                .eq(CsMoneyAction::getOperatorId, operatorId)
                .in(CsMoneyAction::getStatus, DAILY_COUNTED_STATUSES)
                .ge(CsMoneyAction::getCreatedAt, fromInclusive)
                .lt(CsMoneyAction::getCreatedAt, toExclusive)
                .select(CsMoneyAction::getAmountCents));
        long sum = 0;
        for (CsMoneyAction row : rows) {
            sum += Math.max(0L, row.getAmountCents());
        }
        return sum;
    }

    /** 同一动钱意图的待审批/已批准记录（重试消费与防重复建单共用）。 */
    default Optional<CsMoneyAction> findOpenByIntent(Long operatorId, String actionType,
                                                     String bizRef, long amountCents) {
        List<CsMoneyAction> rows = selectList(Wrappers.<CsMoneyAction>lambdaQuery()
                .eq(CsMoneyAction::getOperatorId, operatorId)
                .eq(CsMoneyAction::getActionType, actionType)
                .eq(CsMoneyAction::getBizRef, bizRef)
                .eq(CsMoneyAction::getAmountCents, amountCents)
                .in(CsMoneyAction::getStatus, List.of("PENDING_APPROVAL", "APPROVED"))
                .orderByDesc(CsMoneyAction::getActionId)
                .last("LIMIT 1"));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    default List<CsMoneyAction> findPendingApprovals(int limit) {
        int lim = Math.max(1, Math.min(limit, 200));
        return selectList(Wrappers.<CsMoneyAction>lambdaQuery()
                .eq(CsMoneyAction::getStatus, "PENDING_APPROVAL")
                .orderByAsc(CsMoneyAction::getCreatedAt)
                .last("LIMIT " + lim));
    }
}
