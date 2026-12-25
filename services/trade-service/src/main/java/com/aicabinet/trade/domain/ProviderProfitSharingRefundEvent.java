package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 服务商分账退款回退事件幂等台账（V630）。
 * 主键 (instruction_id, refund_event_id)：同一退款事件只累加一次
 * {@code refund_return_cents}，重放走 ON CONFLICT DO NOTHING 返回 0 行。
 * 金额一律整数分。
 */
@TableName("provider_profit_sharing_refund_event")
@Getter
@Setter
public class ProviderProfitSharingRefundEvent {
    private String instructionId;
    /** 退款事件键：退款单号/退款流水号等不可变业务标识，禁止随机后缀。 */
    private String refundEventId;
    private String orderId;
    private int refundCents;
    /** 本事件实际累加的回退分（封顶 platform_fee_cents 后的增量）。 */
    private int appliedReturnCents;
    private Instant createdAt;
}
