package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ProviderProfitSharingRefundEvent;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

@Mapper
public interface ProviderProfitSharingRefundEventMapper
        extends BaseTradeMapper<ProviderProfitSharingRefundEvent> {

    /**
     * 幂等占位写入（V630）：同一 (instruction_id, refund_event_id) 只落一行。
     * 返回 1 = 本次首次处理可累加；0 = 重放，调用方不得再累加。
     * 用 ON CONFLICT DO NOTHING 而非捕获 DuplicateKeyException，
     * 避免 PostgreSQL 同事务内异常后事务被标记 aborted。
     */
    @Insert("""
            INSERT INTO provider_profit_sharing_refund_event
                (instruction_id, refund_event_id, order_id, refund_cents,
                 applied_return_cents, created_at)
            VALUES (#{instructionId}, #{refundEventId}, #{orderId}, #{refundCents},
                    #{appliedReturnCents}, #{createdAt})
            ON CONFLICT (instruction_id, refund_event_id) DO NOTHING
            """)
    int insertIfAbsent(@Param("instructionId") String instructionId,
                       @Param("refundEventId") String refundEventId,
                       @Param("orderId") String orderId,
                       @Param("refundCents") int refundCents,
                       @Param("appliedReturnCents") int appliedReturnCents,
                       @Param("createdAt") Instant createdAt);
}
