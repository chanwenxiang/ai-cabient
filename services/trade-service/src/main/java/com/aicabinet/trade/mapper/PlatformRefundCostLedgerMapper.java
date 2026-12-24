package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PlatformRefundCostLedger;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/** 平台退款成本台账（V605）：幂等入账。 */
@Mapper
public interface PlatformRefundCostLedgerMapper extends BaseTradeMapper<PlatformRefundCostLedger> {

    /** 同一冲正事件重放命中唯一键时静默跳过（不抛 DuplicateKey，避免毒化 PG 事务）。 */
    @Insert("""
            INSERT INTO platform_refund_cost_ledger
                (idempotency_key, order_id, split_id, merchant_id, responsibility_party,
                 refund_kind, amount_cents, created_at)
            VALUES
                (#{idempotencyKey}, #{orderId}, #{splitId}, #{merchantId}, #{responsibilityParty},
                 #{refundKind}, #{amountCents}, #{createdAt})
            ON CONFLICT (idempotency_key) DO NOTHING
            """)
    int insertIgnore(PlatformRefundCostLedger row);
}
