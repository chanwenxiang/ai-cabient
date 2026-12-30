package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

@TableName("order_revenue_split")
@Getter
@Setter
public class OrderRevenueSplit {

    @TableId(type = IdType.INPUT)
    private String splitId;

    private String orderId;

    private String merchantId;

    private String deviceId;

    private long grossCents;

    private long platformCents;

    private long merchantCents;

    /**
     * 本行生成/重算时生效的平台抽成费率（bps，10000 = 100%）。
     *
     * <p>2026-12-10 复审 #3 方案 A：退款/改单重算必须用「本行当时用的费率」，
     * 而不是当前系统配置 —— 否则历史低费率订单退款会被按今天的费率回溯抽成。
     * 迁移 {@code V560} 已用存量 {@code gross_cents}/{@code platform_cents} 反推回填。
     * {@code null} = 迁移前的未知行，重算时回落当前配置并把结果写回本列。
     */
    private Integer rateBps;

    /** 已因提现冻结延迟、尚未从商户钱包冲回的分账金额（分）。 */
    private long walletReversalPendingCents;

    /**
     * 差额调整轮次序号（V664）：钱包差额/平台补记/微信回退幂等键的不可变轮次元素。
     * 只按目标金额生成键时份额往返（100→80→100→80）第二轮会撞第一轮键被吞账。
     */
    private long adjustmentSeq;

    /**
     * 已入商户钱包、但不由 {@code merchantCents}+状态表达的待结算额（分，V664）：
     * 平台承担退款保留/补记的份额。提现 T+1 聚合按 settleAfter 一并扣减，
     * 防 split 落 VOIDED/仍 ACCRUED 时绕过待结算闸。
     */
    private long walletPendingSettleCents;

    private String status = "ACCRUED";

    private String wechatOutOrderNo;

    private String wechatTransactionId;

    private String failureReason;

    /** 已提交、待微信确认的分账回退单号 */
    private String wechatPendingReturnNo;

    /** 待确认的分账回退金额（分） */
    private Long wechatPendingReturnCents;

    private String settlementBatchNo;
    private LocalDate settleAfter;
    private Instant settledAt;

    private Instant createdAt;

}
