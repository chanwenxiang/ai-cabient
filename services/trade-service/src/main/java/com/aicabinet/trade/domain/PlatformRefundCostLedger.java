package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

/**
 * 平台退款成本台账（V605）：PLATFORM / VENDOR 责任退款时，商户本应被冲回的份额
 * 改由平台承担，一行一笔分账冲正事件。
 *
 * <p>{@code amountCents} 是<b>商户份额增量成本</b>（未冲回 / 补记的商户分成），
 * 不是消费者退款总额——平台份额的减少已由分账行重算体现，记全额会重复计成本。</p>
 *
 * <p>{@code idempotencyKey} 只由不可变业务元素拼成（splitId + 冲正前后商户份额），
 * 唯一索引 + ON CONFLICT DO NOTHING 兜并发重放。</p>
 */
@Data
@TableName("platform_refund_cost_ledger")
public class PlatformRefundCostLedger {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String idempotencyKey;

    private String orderId;

    private String splitId;

    private String merchantId;

    /** PLATFORM / VENDOR */
    private String responsibilityParty;

    /** FULL / PARTIAL */
    private String refundKind;

    private long amountCents;

    private Instant createdAt;
}
